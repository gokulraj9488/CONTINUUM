package com.continuum.investigation.app;

import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.ApprovalRequestView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.OutcomeView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.InvestigationViews.ResultView;
import com.continuum.investigation.domain.InvestigationStateMachine;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.domain.Lifecycle.OutcomeKind;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.ActionRow;
import com.continuum.investigation.persistence.InvestigationRepository.ApprovalRow;
import com.continuum.investigation.persistence.InvestigationRepository.InvestigationRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequestRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequirementRow;
import com.continuum.investigation.persistence.InvestigationRepository.ResultRow;
import com.continuum.investigation.persistence.InvestigationRepository.StateRow;
import com.continuum.investigation.persistence.InvestigationRepository.VersionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared behaviour of the investigation services: the one place a state transition is recorded (so
 * the state machine is enforced and the timeline written for every transition), and the one place a
 * read model is assembled (current, or as of an instant). Every method runs inside a tenant
 * transaction opened by the caller.
 */
@Component
public class InvestigationSupport {

  private final InvestigationRepository repository;
  private final Clock clock;
  private final JsonMapper json;
  private final OutboxPublisher outbox;

  /** Published after every investigation state change, for outbound webhooks (FR-X-05). */
  public static final String CHANGED_EVENT = "investigation.changed";

  public InvestigationSupport(
      InvestigationRepository repository, Clock clock, JsonMapper json, OutboxPublisher outbox) {
    this.repository = repository;
    this.clock = clock;
    this.json = json;
    this.outbox = outbox;
  }

  public Instant now() {
    return TimeSupport.now(clock);
  }

  public String toJson(Object value) {
    return json.writeValueAsString(value);
  }

  public JsonNode tree(String jsonText) {
    return jsonText == null ? null : json.readTree(jsonText);
  }

  /**
   * A canonical text of a JSON value: object members sorted by name, no whitespace. Stored JSONB
   * does not keep the order or spacing it was written with, so a hash is taken over this form,
   * which can be recomputed from what the database returns.
   */
  public static String canonical(JsonNode node) {
    StringBuilder out = new StringBuilder();
    appendCanonical(node, out);
    return out.toString();
  }

  private static void appendCanonical(JsonNode node, StringBuilder out) {
    if (node.isObject()) {
      List<String> names = new ArrayList<>(node.propertyNames());
      java.util.Collections.sort(names);
      out.append('{');
      boolean first = true;
      for (String name : names) {
        if (!first) {
          out.append(',');
        }
        first = false;
        out.append(new tools.jackson.databind.node.StringNode(name)).append(':');
        appendCanonical(node.get(name), out);
      }
      out.append('}');
    } else if (node.isArray()) {
      out.append('[');
      for (int i = 0; i < node.size(); i++) {
        if (i > 0) {
          out.append(',');
        }
        appendCanonical(node.get(i), out);
      }
      out.append(']');
    } else {
      out.append(node.toString());
    }
  }

  /** SHA-256 of the canonical form of {@code node}. */
  public static byte[] canonicalHash(JsonNode node) {
    try {
      return java.security.MessageDigest.getInstance("SHA-256")
          .digest(canonical(node).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public JsonNode treeOf(Object value) {
    return json.valueToTree(value);
  }

  public InvestigationRow requireInvestigation(UUID id) {
    return repository
        .findInvestigation(id)
        .orElseThrow(() -> new NotFoundException("Investigation not found"));
  }

  public InvestigationState currentState(UUID id) {
    return repository
        .latestState(id)
        .map(s -> InvestigationState.valueOf(s.state()))
        .orElseThrow(() -> new NotFoundException("Investigation not found"));
  }

  public VersionRow currentVersion(UUID id) {
    return repository
        .latestVersion(id)
        .orElseThrow(() -> new NotFoundException("Investigation not found"));
  }

  /** Appends a timeline entry. Details are identifiers, codes and counts, never personal text. */
  public void event(
      CommandContext ctx,
      CommandScope scope,
      UUID investigationId,
      String kind,
      Map<String, Object> payload) {
    repository.insertEvent(
        investigationId, kind, ctx.actor().id(), now(), toJson(payload), scope.commandId());
  }

  /**
   * Records a transition after checking it against the state machine. A transition the diagram does
   * not allow is a conflict (HTTP 409, audited as REJECTED); nothing is written.
   */
  public void transition(
      CommandContext ctx,
      CommandScope scope,
      UUID investigationId,
      InvestigationState to,
      OutcomeKind outcome,
      String reason) {
    InvestigationState from = currentState(investigationId);
    if (!InvestigationStateMachine.allowed(from, to)) {
      throw new ConflictException(
          "TRANSITION_NOT_ALLOWED", "The investigation cannot move from " + from + " to " + to);
    }
    repository.insertState(
        investigationId,
        to.name(),
        outcome == null ? null : outcome.name(),
        reason,
        ctx.actor().id(),
        now(),
        scope.commandId());
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("from", from.name());
    payload.put("to", to.name());
    if (outcome != null) {
      payload.put("outcome", outcome.name());
    }
    if (reason != null) {
      payload.put("reason", reason);
    }
    event(ctx, scope, investigationId, "STATE_CHANGED", payload);
    // FR-X-05: subscribers learn of every state change. Identifiers and codes only: the reason may
    // be a person's text and is never sent. The state row's sequence makes each change unique.
    Map<String, Object> changed = new LinkedHashMap<>();
    changed.put("investigationId", investigationId.toString());
    changed.put("from", from.name());
    changed.put("to", to.name());
    if (outcome != null) {
      changed.put("outcome", outcome.name());
    }
    changed.put("version", repository.latestState(investigationId).orElseThrow().seq());
    outbox.publish(
        ctx,
        "investigation",
        investigationId.toString(),
        CHANGED_EVENT,
        investigationId.toString(),
        changed);
  }

  /** The latest state of every action of the investigation, excluding withdrawn ones. */
  public List<ActionRow> openActions(UUID investigationId) {
    List<ActionRow> open = new ArrayList<>();
    for (ActionRow a : repository.actionsOf(investigationId, null)) {
      String state = repository.actionStateAsOf(a.actionId(), null).orElseThrow().state();
      if (!state.equals("WITHDRAWN") && !state.equals("VERIFIED")) {
        open.add(a);
      }
    }
    return open;
  }

  public String actionState(UUID actionId, Instant asOf) {
    return repository.actionStateAsOf(actionId, asOf).map(s -> s.state()).orElse("REQUESTED");
  }

  // ------------------------------------------------------------------ read models

  /** The approval request an action is waiting for, when it needed one. */
  private Optional<RequestRow> requestFor(UUID investigationId, UUID actionId) {
    return repository.requestsOf(investigationId).stream()
        .filter(r -> r.subjectKind().equals("ACTION") && r.subjectId().equals(actionId))
        .findFirst();
  }

  public ActionView actionView(ActionRow a, Instant asOf) {
    List<UUID> claims =
        repository.claimsOf(a.actionId()).stream()
            .filter(c -> asOf == null || !c.claimedAt().isAfter(asOf))
            .map(c -> c.claimId())
            .toList();
    return new ActionView(
        a.actionId(),
        a.description(),
        a.assigneeId(),
        a.acceptanceCriteria(),
        a.dueAt(),
        a.impactClass(),
        actionState(a.actionId(), asOf),
        a.requestedBy(),
        requestFor(a.investigationId(), a.actionId()).map(r -> r.requestId()).orElse(null),
        claims);
  }

  public RequirementView requirementView(RequirementRow r, Instant asOf) {
    List<ResultRow> results = repository.resultsOf(r.requirementId(), asOf);
    List<ResultView> views =
        results.stream()
            .map(
                x ->
                    new ResultView(
                        x.resultId(),
                        x.attemptNo(),
                        x.attemptedAt(),
                        x.methodUsed(),
                        x.source(),
                        x.actorId(),
                        x.result(),
                        tree(x.evidenceJson()),
                        x.failureReason()))
            .toList();
    return new RequirementView(
        r.requirementId(),
        r.actionId(),
        tree(r.predicateJson()),
        r.method(),
        r.independenceRule(),
        tree(r.timingJson()),
        tree(r.retryPolicyJson()),
        r.required(),
        results.isEmpty() ? null : results.get(results.size() - 1).result(),
        results.size(),
        views);
  }

  /** The investigation as it was at {@code asOf} (as it is now when null). */
  public InvestigationView view(UUID id, Instant asOf, boolean alreadyExisted) {
    InvestigationRow inv = requireInvestigation(id);
    StateRow state =
        repository
            .stateAsOf(id, asOf)
            .orElseThrow(() -> new NotFoundException("The investigation did not exist then"));
    VersionRow version =
        repository
            .versionAsOf(id, asOf)
            .orElseThrow(() -> new NotFoundException("The investigation did not exist then"));
    List<OutcomeView> outcomes =
        repository.outcomesOf(id, asOf).stream()
            .map(
                o ->
                    new OutcomeView(
                        o.outcomeId(),
                        o.kind(),
                        o.recordedBy(),
                        o.recordedAt(),
                        o.summary(),
                        o.approvalId(),
                        o.expiryAt(),
                        o.referenceId()))
            .toList();
    return new InvestigationView(
        id,
        inv.title(),
        inv.priority(),
        state.state(),
        state.outcomeKind(),
        version.ownerId(),
        version.scopeEntityIds(),
        version.hypothesis(),
        repository.findingsOf(id),
        repository.actionsOf(id, asOf).stream().map(a -> actionView(a, asOf)).toList(),
        repository.requirementsOf(id, asOf).stream().map(r -> requirementView(r, asOf)).toList(),
        outcomes,
        inv.createdAt(),
        asOf,
        alreadyExisted,
        version.version());
  }

  public ApprovalRequestView requestView(RequestRow r) {
    Optional<ApprovalRow> decision = repository.approvalOfRequest(r.requestId());
    return new ApprovalRequestView(
        r.requestId(),
        r.investigationId(),
        r.subjectKind(),
        r.subjectId(),
        r.requestedBy(),
        r.requestedAt(),
        tree(r.packageJson()),
        r.packageHashHex(),
        decision.map(ApprovalRow::decision).orElse(null),
        decision.map(ApprovalRow::approverId).orElse(null),
        decision.map(ApprovalRow::decidedAt).orElse(null));
  }
}
