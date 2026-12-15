package com.continuum.intelligence.app;

import com.continuum.integration.app.EventProvenanceService.EventRef;
import com.continuum.intelligence.domain.EvaluationResult;
import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.FindingRow;
import com.continuum.intelligence.persistence.IntelligenceRepository.FindingVersionRow;
import com.continuum.memory.app.EntityService;
import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.tenancy.TenantContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Creates and updates findings from evaluation results.
 *
 * <p>A finding is an assessed condition with evidence. It is not an investigation and not proof
 * that anything happened outside CONTINUUM. A condition that is no longer observed is recorded as
 * such; it is never called resolved or verified, which belongs to a later phase. Equivalent
 * repeated results attach to the open finding and create nothing new. Every change is a new,
 * immutable version, and every version registers a derived conclusion fact whose dependencies are
 * the facts the evaluation relied on, so the staleness machinery of memory applies to it.
 */
@Service
public class FindingService {

  /** A finding's condition was observed again after it had cleared: a new episode began. */
  public static final String RECURRED_EVENT = "intelligence.finding.recurred";

  static final String NOT_OBSERVED = "CONDITION_NOT_CURRENTLY_OBSERVED";
  private static final String LINKAGE_NOTE =
      "Relationships listed show linkage between records. They do not show that one caused another.";

  /** What triggered an evaluation, for the finding's provenance. */
  public record Trigger(String kind, String ref, EventRef event) {}

  public record Applied(UUID findingId, int version, String action) {}

  private final IntelligenceRepository repository;
  private final EntityService entities;
  private final FactCommandService facts;
  private final MemoryQueryService queries;
  private final JsonMapper json;
  private final com.continuum.platform.outbox.OutboxPublisher outbox;

  public FindingService(
      IntelligenceRepository repository,
      EntityService entities,
      FactCommandService facts,
      MemoryQueryService queries,
      JsonMapper json,
      com.continuum.platform.outbox.OutboxPublisher outbox) {
    this.repository = repository;
    this.entities = entities;
    this.facts = facts;
    this.queries = queries;
    this.json = json;
    this.outbox = outbox;
  }

  public Optional<Applied> apply(
      CommandContext ctx,
      CommandScope scope,
      int ruleVersion,
      EvaluationResult result,
      UUID evaluationId,
      Trigger trigger,
      Instant now) {
    String key = findingKey(result);
    Optional<FindingRow> episode = repository.latestEpisode(key);
    Optional<FindingVersionRow> latest =
        episode.flatMap(f -> repository.latestVersion(f.findingId()));
    boolean open = latest.isPresent() && !latest.get().assessment().equals(NOT_OBSERVED);

    switch (result.outcome()) {
      case MATCH -> {
        if (!open) {
          UUID id = UUID.randomUUID();
          int ep = episode.map(f -> f.episode() + 1).orElse(1);
          repository.insertFinding(
              id,
              key,
              ep,
              episode.map(FindingRow::findingId).orElse(null),
              result.ruleKey(),
              result.findingType(),
              result.rootEntityId(),
              now,
              scope.commandId());
          link(id, trigger, now, scope);
          writeVersion(
              ctx, scope, id, 1, "OPEN_ASSESSED", result, ruleVersion, evaluationId, trigger, now);
          if (episode.isPresent()) {
            // FR-I-10: the condition is observed again after it had cleared. An investigation that
            // was closed as resolved and verified on the earlier episode is contradicted by this.
            Map<String, Object> recurred = new LinkedHashMap<>();
            recurred.put("findingId", id.toString());
            recurred.put("predecessorId", episode.get().findingId().toString());
            recurred.put("episode", ep);
            recurred.put("ruleKey", result.ruleKey());
            outbox.publish(
                ctx,
                "finding",
                id.toString(),
                RECURRED_EVENT,
                episode.get().findingId().toString(),
                recurred);
          }
          return Optional.of(new Applied(id, 1, "CREATED"));
        }
        UUID id = latest.get().findingId();
        link(id, trigger, now, scope);
        if (contentHash(result).equals(storedContentHash(latest.get()))
            && latest.get().assessment().equals("OPEN_ASSESSED")) {
          return Optional.of(new Applied(id, latest.get().version(), "LINKED"));
        }
        int next = latest.get().version() + 1;
        writeVersion(
            ctx, scope, id, next, "OPEN_ASSESSED", result, ruleVersion, evaluationId, trigger, now);
        return Optional.of(new Applied(id, next, "UPDATED"));
      }
      case NO_MATCH -> {
        if (open) {
          UUID id = latest.get().findingId();
          link(id, trigger, now, scope);
          int next = latest.get().version() + 1;
          writeVersion(
              ctx, scope, id, next, NOT_OBSERVED, result, ruleVersion, evaluationId, trigger, now);
          return Optional.of(new Applied(id, next, "CLEARED"));
        }
        return Optional.empty();
      }
      default -> {
        if (open) {
          link(latest.get().findingId(), trigger, now, scope);
          return Optional.of(
              new Applied(latest.get().findingId(), latest.get().version(), "LINKED"));
        }
        return Optional.empty();
      }
    }
  }

  /** A supporting fact of the finding's current conclusion was superseded. */
  public Optional<Applied> markStale(
      CommandContext ctx, CommandScope scope, UUID findingId, UUID causeFactId, Instant now) {
    Optional<FindingVersionRow> latest = repository.latestVersion(findingId);
    if (latest.isEmpty() || !latest.get().assessment().equals("OPEN_ASSESSED")) {
      return Optional.empty();
    }
    FindingVersionRow v = latest.get();
    Map<String, Object> detail = new LinkedHashMap<>(json.readValue(v.detailJson(), Map.class));
    detail.put("staleCause", causeFactId.toString());
    int next = v.version() + 1;
    UUID conclusion =
        conclusion(
            ctx, scope, findingId, "STALE_PENDING_REASSESSMENT", next, v.supportingFactIds(), now);
    repository.insertVersion(
        new FindingVersionRow(
            findingId,
            next,
            "STALE_PENDING_REASSESSMENT",
            v.severity(),
            v.confidenceClass(),
            v.confidenceScore(),
            v.evaluationId(),
            v.ruleKey(),
            v.ruleVersion(),
            v.affectedEntityIds(),
            v.supportingFactIds(),
            v.evidenceIds(),
            json.writeValueAsString(detail),
            conclusion,
            now),
        scope.commandId());
    announce(
        ctx,
        findingId,
        next,
        "STALE_PENDING_REASSESSMENT",
        v.severity(),
        v.ruleKey(),
        null,
        null,
        v.ruleVersion(),
        bindingsHash(detail));
    return Optional.of(new Applied(findingId, next, "STALE"));
  }

  /**
   * Every finding version is announced once, in the same transaction: {@code
   * intelligence.finding.changed} for subscribers (webhooks), and {@code
   * intelligence.finding.recorded} for AI enrichment (Phase 5). The second event is only a row in
   * the outbox: nothing in this transaction waits for, calls or depends on AI (P5-AC-04), and its
   * partition key keeps enrichment from ever delaying the finding's other events.
   */
  private void announce(
      CommandContext ctx,
      UUID findingId,
      int version,
      String assessment,
      String severity,
      String ruleKey,
      String findingType,
      UUID root,
      int ruleVersion,
      String bindingsHash) {
    Map<String, Object> recorded = new LinkedHashMap<>();
    recorded.put("findingId", findingId.toString());
    recorded.put("version", version);
    recorded.put("assessment", assessment);
    recorded.put("ruleKey", ruleKey);
    recorded.put("bindingsHash", bindingsHash);
    outbox.publish(
        ctx.correlationId(),
        "finding",
        findingId.toString(),
        "intelligence.finding.recorded",
        "enrichment-trigger:" + findingId,
        recorded,
        null);
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("findingId", findingId.toString());
    p.put("version", version);
    p.put("assessment", assessment);
    p.put("severity", severity);
    p.put("ruleKey", ruleKey);
    p.put("ruleVersion", ruleVersion);
    if (findingType != null) {
      p.put("findingType", findingType);
    }
    if (root != null) {
      p.put("rootEntityId", root.toString());
    }
    outbox.publish(
        ctx,
        "finding",
        findingId.toString(),
        "intelligence.finding.changed",
        findingId.toString(),
        p);
  }

  private void link(UUID findingId, Trigger trigger, Instant now, CommandScope scope) {
    repository.insertTrigger(
        findingId,
        trigger.kind(),
        trigger.ref(),
        trigger.event() == null ? null : trigger.event().eventId(),
        now,
        scope.commandId());
  }

  private void writeVersion(
      CommandContext ctx,
      CommandScope scope,
      UUID findingId,
      int version,
      String assessment,
      EvaluationResult r,
      int ruleVersion,
      UUID evaluationId,
      Trigger trigger,
      Instant now) {
    Optional<FindingVersionRow> previous = repository.latestVersion(findingId);
    boolean cleared = assessment.equals(NOT_OBSERVED);
    String severity = cleared && previous.isPresent() ? previous.get().severity() : r.severity();
    String cclass =
        cleared && previous.isPresent() ? previous.get().confidenceClass() : r.confidenceClass();
    double cscore =
        cleared && previous.isPresent() ? previous.get().confidenceScore() : r.confidence();
    List<UUID> evidence = queries.evidenceOfFactsWithinCommand(ctx, r.citedFactIds());
    UUID conclusion = conclusion(ctx, scope, findingId, assessment, version, r.citedFactIds(), now);
    Map<String, Object> detail = detail(r, ruleVersion, trigger, now);
    repository.insertVersion(
        new FindingVersionRow(
            findingId,
            version,
            assessment,
            severity == null ? "LOW" : severity,
            cclass,
            cscore,
            evaluationId,
            r.ruleKey(),
            ruleVersion,
            cleared && previous.isPresent() ? previous.get().affectedEntityIds() : r.affected(),
            r.citedFactIds(),
            evidence,
            json.writeValueAsString(detail),
            conclusion,
            now),
        scope.commandId());
    announce(
        ctx,
        findingId,
        version,
        assessment,
        severity == null ? "LOW" : severity,
        r.ruleKey(),
        r.findingType(),
        r.rootEntityId(),
        ruleVersion,
        bindingsHash(detail));
    scope.detail("findingId", findingId);
    scope.detail("findingVersion", version);
    scope.detail("assessment", assessment);
  }

  /** The derived conclusion fact of one finding version, depending on the facts evaluated. */
  private UUID conclusion(
      CommandContext ctx,
      CommandScope scope,
      UUID findingId,
      String assessment,
      int version,
      List<UUID> dependsOn,
      Instant now) {
    entities.createWithinCommand(ctx, "FINDING", findingId, scope);
    return facts
        .recordWithinCommand(
            ctx,
            new RecordFactCommand(
                findingId,
                "finding_state",
                null,
                assessment + ":v" + version,
                now,
                null,
                Basis.DERIVED,
                Confidence.HIGH,
                TimePrecision.INSTANT,
                null,
                null,
                "finding-" + findingId + "-v" + version,
                List.of(),
                dependsOn),
            scope)
        .factId();
  }

  private Map<String, Object> detail(
      EvaluationResult r, int ruleVersion, Trigger trigger, Instant now) {
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("findingType", r.findingType());
    d.put("ruleKey", r.ruleKey());
    d.put("ruleVersion", ruleVersion);
    d.put("outcome", r.outcome().name());
    d.put("evaluationTime", now.toString());
    d.put("resultHash", r.resultHash());
    d.put("contentHash", contentHash(r));
    d.put("affectedEntities", ids(r.affected()));
    Map<String, Object> bindings = new LinkedHashMap<>();
    r.bindings().forEach((k, v) -> bindings.put(k, ids(v)));
    d.put("bindings", bindings);
    d.put(
        "paths",
        r.paths().stream()
            .map(
                p -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("step", p.name());
                  m.put("from", p.from().toString());
                  m.put("predicate", p.predicate());
                  m.put("direction", p.direction());
                  m.put("to", p.to().toString());
                  m.put("factId", p.factId().toString());
                  return m;
                })
            .toList());
    d.put(
        "unknowns",
        r.unknowns().stream()
            .map(
                u -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("code", u.code());
                  m.put("statement", unknownText(u.code()));
                  if (u.entityId() != null) {
                    m.put("entityId", u.entityId().toString());
                  }
                  if (u.predicate() != null) {
                    m.put("predicate", u.predicate());
                  }
                  return m;
                })
            .toList());
    d.put(
        "freshness",
        r.freshness().stream()
            .map(
                f -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("entityId", f.entityId().toString());
                  m.put("predicate", f.predicate());
                  m.put("factId", f.factId().toString());
                  m.put("observedAt", f.observedAt().toString());
                  m.put("ageSeconds", f.ageSeconds());
                  m.put("maxAgeSeconds", f.maxAgeSeconds());
                  m.put("stale", f.stale());
                  m.put(
                      "statement",
                      f.stale()
                          ? "The state of '"
                              + f.predicate()
                              + "' was last observed "
                              + f.ageSeconds()
                              + " seconds before this evaluation, which is older than the rule's freshness policy of "
                              + f.maxAgeSeconds()
                              + " seconds. It may have changed since."
                          : "The state of '"
                              + f.predicate()
                              + "' was observed within the rule's freshness policy.");
                  return m;
                })
            .toList());
    if (trigger.event() != null) {
      Map<String, Object> e = new LinkedHashMap<>();
      e.put("eventId", trigger.event().eventId().toString());
      e.put("canonicalType", trigger.event().canonicalType());
      e.put("occurredAt", trigger.event().occurredAt().toString());
      e.put("receivedAt", trigger.event().receivedAt().toString());
      e.put("sourceKey", trigger.event().sourceKey());
      d.put("triggeringEvent", e);
    }
    d.put("trigger", Map.of("kind", trigger.kind(), "ref", trigger.ref()));
    d.put("reasoning", r.trace());
    d.put(
        "confidenceNote",
        "A deterministic heuristic over fact basis, confidence, freshness and unknowns. It is not a probability.");
    d.put("linkageNote", LINKAGE_NOTE);
    return d;
  }

  /**
   * A hash of the version's bindings (binding names and the sorted entity ids of each), so that a
   * consumer can tell whether the entities a finding concerns changed between versions.
   */
  @SuppressWarnings("unchecked")
  static String bindingsHash(Map<String, Object> detail) {
    Object b = detail.get("bindings");
    if (!(b instanceof Map<?, ?> bindings)) {
      return sha256Hex("");
    }
    java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>();
    ((Map<String, Object>) bindings)
        .forEach(
            (k, v) -> {
              List<String> ids =
                  v instanceof List<?> l
                      ? l.stream().map(String::valueOf).sorted().toList()
                      : List.of();
              sorted.put(k, String.join(",", ids));
            });
    return sha256Hex(sorted.toString());
  }

  private static String unknownText(String code) {
    return switch (code) {
      case "NO_ASSET_LINKED" -> "No asset reachable by the affected account is recorded.";
      case "NO_CONTROL_LINKED" -> "No control that protects the reachable assets is recorded.";
      case "NO_RISK_LINKED" -> "No risk mitigated by the linked controls is recorded.";
      case "NO_OBLIGATION_LINKED" ->
          "No obligation satisfied through the linked controls is recorded.";
      case "NO_FACT" -> "A fact the rule needs is not recorded.";
      case "DISPUTED_FACT" -> "Sources disagree about a fact the rule needs.";
      case "IDENTITY_UNCONFIRMED" -> "An identity match has not been confirmed by a person.";
      case "SOURCE_DEGRADED" ->
          "A source this finding relies on reported degraded health, so its state may be out of date.";
      case "TRUNCATED" -> "More related records exist than the analysis limit allows.";
      default -> "Information the rule needed was not available.";
    };
  }

  private static List<String> ids(List<UUID> ids) {
    return ids.stream().map(UUID::toString).toList();
  }

  // ---------------------------------------------------------------- identity of a finding

  private static String findingKey(EvaluationResult r) {
    return keyFor(TenantContext.require(), r);
  }

  /** The stable identity of the condition a result describes. */
  static String keyFor(UUID tenant, EvaluationResult r) {
    return sha256Hex(tenant + "|" + r.ruleKey() + "|" + r.findingType() + "|" + r.rootEntityId());
  }

  /**
   * Content that matters for "is this the same finding as before"; excludes time-dependent ages.
   */
  static String contentHash(EvaluationResult r) {
    String unknowns =
        r.unknowns().stream()
            .map(u -> u.code() + ":" + u.entityId())
            .sorted()
            .collect(Collectors.joining(","));
    String stale =
        r.freshness().stream()
            .filter(f -> f.stale())
            .map(f -> f.entityId() + ":" + f.predicate())
            .sorted()
            .collect(Collectors.joining(","));
    String cited =
        r.citedFactIds().stream().map(UUID::toString).sorted().collect(Collectors.joining(","));
    String affected =
        r.affected().stream().map(UUID::toString).sorted().collect(Collectors.joining(","));
    return sha256Hex(
        String.join(
            "|",
            String.valueOf(r.severity()),
            r.confidenceClass(),
            affected,
            cited,
            unknowns,
            stale));
  }

  private String storedContentHash(FindingVersionRow v) {
    Object h = json.readValue(v.detailJson(), Map.class).get("contentHash");
    return h == null ? "" : h.toString();
  }

  static String sha256Hex(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
