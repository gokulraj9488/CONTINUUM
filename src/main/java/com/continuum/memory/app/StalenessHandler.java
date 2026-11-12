package com.continuum.memory.app;

import com.continuum.memory.persistence.FactRepository;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Flags conclusions as stale when an input fact has been superseded (FR-M-06). Nothing is
 * recomputed or deleted: the flag says "an input changed, review this". Idempotent: a conclusion is
 * flagged at most once per causing fact, and the worker records each event as processed in the same
 * transaction.
 */
@Component
public class StalenessHandler implements OutboxHandler {

  public static final String EVENT_TYPE = "memory.fact.superseded";

  private final FactRepository facts;
  private final com.continuum.platform.outbox.OutboxPublisher outbox;
  private final JsonMapper json;
  private final Clock clock;

  public StalenessHandler(
      FactRepository facts,
      com.continuum.platform.outbox.OutboxPublisher outbox,
      JsonMapper json,
      Clock clock) {
    this.facts = facts;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
  }

  @Override
  public String consumer() {
    return "memory.staleness";
  }

  @Override
  public String eventType() {
    return EVENT_TYPE;
  }

  @Override
  public String commandType() {
    return "memory.conclusion.flag_stale";
  }

  @Override
  public Action requiredAction() {
    return Action.CONCLUSION_FLAG;
  }

  @Override
  @SuppressWarnings("unchecked")
  public void handle(OutboxEvent event, CommandScope scope) {
    Map<String, Object> payload = json.readValue(event.payloadJson(), Map.class);
    UUID superseding = UUID.fromString((String) payload.get("supersedingFactId"));
    List<UUID> superseded =
        ((List<String>) payload.get("supersededFactIds")).stream().map(UUID::fromString).toList();
    int flagged =
        facts.flagStale(superseded, superseding, TimeSupport.now(clock), scope.commandId());
    if (flagged > 0) {
      // Announce the flagged conclusions so that whatever owns them can reassess them.
      List<String> ids =
          facts.conclusionsFlaggedBy(superseding, scope.commandId()).stream()
              .map(UUID::toString)
              .toList();
      outbox.publish(
          event.correlationId(),
          "fact",
          superseding.toString(),
          "memory.conclusion.flagged",
          event.partitionKey(),
          Map.of("causeFactId", superseding.toString(), "conclusionFactIds", ids),
          null);
    }
    scope.detail("supersedingFactId", superseding);
    scope.detail("supersededCount", superseded.size());
    scope.detail("conclusionsFlagged", flagged);
  }
}
