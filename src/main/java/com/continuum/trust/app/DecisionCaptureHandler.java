package com.continuum.trust.app;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.trust.domain.CanonicalJson;
import com.continuum.trust.persistence.TrustRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Captures a replayable decision record when a person disposes of something that matters (event
 * trust.decision.capture, raised by the V027 triggers): an AI recommendation reviewed, an approval
 * decided, an investigation outcome recorded.
 *
 * <p>The record REFERENCES the provenance the product already stores, with fingerprints that replay
 * re-checks: the recommendation (the enrichment row and its digest), the context package (id and
 * content SHA-256), the model invocation (provider, model, template id, version and SHA-256), the
 * rule versions and cited evidence of the findings, the tenant policy version, the reviewer, the
 * disposition and when it was made. Free text a person wrote (a justification, a correction) is
 * referenced, never copied, so erasure keeps working. The record itself is then signed like any
 * other.
 */
@Component
public class DecisionCaptureHandler implements OutboxHandler {

  public static final String EVENT = "trust.decision.capture";

  private final TrustRepository repository;
  private final JsonMapper json;

  public DecisionCaptureHandler(TrustRepository repository) {
    this.repository = repository;
    this.json = TrustJson.reader();
  }

  @Override
  public String consumer() {
    return "trust.decision";
  }

  @Override
  public String eventType() {
    return EVENT;
  }

  @Override
  public String commandType() {
    return "trust.decision.capture";
  }

  @Override
  public Action requiredAction() {
    return Action.TRUST_SIGN;
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope) {
    throw new UnsupportedOperationException("handled with its command context");
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
    JsonNode p = json.readTree(event.payloadJson());
    String type = p.path("decisionType").asString("");
    String id = p.path("recordId").asString("");
    scope.detail("decisionType", type);
    scope.detail("subjectId", id);
    if (repository.decisionExists(type, id)) {
      return;
    }
    switch (type) {
      case "AI_RECOMMENDATION_REVIEW" -> captureAiReview(id);
      case "APPROVAL_DECISION" -> captureApproval(id);
      case "INVESTIGATION_OUTCOME" -> captureOutcome(id);
      default -> throw new IllegalStateException("Unknown decision type");
    }
  }

  private void captureAiReview(String feedbackId) {
    Map<String, Object> r = repository.aiReview(feedbackId).orElseThrow();
    ObjectNode recommendation = json.createObjectNode();
    recommendation.put("recordType", "enrichment.enrichment");
    recommendation.put("enrichmentId", str(r, "enrichment_id"));
    recommendation.put("capability", str(r, "capability"));
    recommendation.put("statementId", str(r, "statement_id"));
    recommendation.set("content", json.readTree(str(r, "content")));
    recommendation.put("subjectKind", str(r, "subject_kind"));
    recommendation.put("subjectId", str(r, "subject_id"));
    recommendation.put(
        "recordDigest",
        digestOf(TrustRepository.SIGNABLE.get("enrichment.enrichment"), str(r, "enrichment_id")));
    ObjectNode context = json.createObjectNode();
    context.put("contextPackageId", str(r, "package_id"));
    context.put("contentSha256", str(r, "content_sha256"));
    context.put("schemaVersion", str(r, "schema_version"));
    context.put("retrievalVersion", str(r, "retrieval_version"));
    ObjectNode model = json.createObjectNode();
    model.put("invocationId", str(r, "invocation_id"));
    model.put("providerId", str(r, "provider_id"));
    model.put("catalogueKey", str(r, "catalogue_key"));
    model.put("modelId", str(r, "model_id"));
    model.put("templateId", str(r, "template_id"));
    model.put("templateVersion", String.valueOf(r.get("template_version")));
    model.put("templateSha256", str(r, "template_sha256"));
    model.put("renderedRequestSha256", str(r, "rendered_request_sha256"));
    model.put(
        "deterministicTestModel",
        "stub".equals(str(r, "provider_id")) || str(r, "provider_id").startsWith("stub"));
    UUID finding =
        "FINDING".equalsIgnoreCase(str(r, "subject_kind")) ? uuid(str(r, "subject_id")) : null;
    Rules rules = rules(finding, null);
    ObjectNode rationale = null;
    if (Boolean.TRUE.equals(r.get("has_correction"))) {
      rationale = json.createObjectNode();
      rationale.put("recordType", "enrichment.feedback");
      rationale.put("field", "correction_text");
      rationale.put("recordId", feedbackId);
    }
    store(
        "AI_RECOMMENDATION_REVIEW",
        "enrichment.feedback",
        feedbackId,
        recommendation,
        rules.evidence,
        context,
        model,
        rules.rules,
        uuid(str(r, "rater_id")),
        str(r, "rating"),
        rationale,
        Instant.parse(str(r, "rated_at")));
  }

  private void captureApproval(String approvalId) {
    Map<String, Object> r = repository.approval(approvalId).orElseThrow();
    ObjectNode recommendation = json.createObjectNode();
    recommendation.put("recordType", "investigation.approval_request");
    recommendation.put("requestId", str(r, "request_id"));
    recommendation.put("subjectKind", str(r, "subject_kind"));
    recommendation.put("subjectId", str(r, "subject_id"));
    recommendation.put("packageHash", str(r, "package_hash"));
    ObjectNode context = json.createObjectNode();
    context.put("investigationId", str(r, "investigation_id"));
    context.put("packageHashSeenByApprover", str(r, "package_hash_seen"));
    context.put(
        "approverSawRequestedPackage", str(r, "package_hash").equals(str(r, "package_hash_seen")));
    Rules rules = rules(null, uuid(str(r, "investigation_id")));
    ObjectNode rationale = null;
    if (Boolean.TRUE.equals(r.get("has_justification"))) {
      rationale = json.createObjectNode();
      rationale.put("recordType", "investigation.approval");
      rationale.put("field", "justification");
      rationale.put("recordId", approvalId);
    }
    store(
        "APPROVAL_DECISION",
        "investigation.approval",
        approvalId,
        recommendation,
        rules.evidence,
        context,
        null,
        rules.rules,
        uuid(str(r, "approver_id")),
        str(r, "decision"),
        rationale,
        Instant.parse(str(r, "decided_at")));
  }

  private void captureOutcome(String outcomeId) {
    Map<String, Object> r = repository.outcome(outcomeId).orElseThrow();
    ObjectNode recommendation = json.createObjectNode();
    recommendation.put("recordType", "investigation.outcome");
    recommendation.put("investigationId", str(r, "investigation_id"));
    recommendation.put("kind", str(r, "kind"));
    if (r.get("approval_id") != null) {
      recommendation.put("approvalId", str(r, "approval_id"));
    }
    ObjectNode context = json.createObjectNode();
    context.put("investigationId", str(r, "investigation_id"));
    Rules rules = rules(null, uuid(str(r, "investigation_id")));
    ObjectNode rationale = null;
    if (Boolean.TRUE.equals(r.get("has_summary"))) {
      rationale = json.createObjectNode();
      rationale.put("recordType", "investigation.outcome");
      rationale.put("field", "summary");
      rationale.put("recordId", outcomeId);
    }
    store(
        "INVESTIGATION_OUTCOME",
        "investigation.outcome",
        outcomeId,
        recommendation,
        rules.evidence,
        context,
        null,
        rules.rules,
        uuid(str(r, "recorded_by")),
        str(r, "kind"),
        rationale,
        Instant.parse(str(r, "recorded_at")));
  }

  private record Rules(ArrayNode rules, ArrayNode evidence) {}

  private Rules rules(UUID findingId, UUID investigationId) {
    ArrayNode rules = json.createArrayNode();
    ArrayNode evidence = json.createArrayNode();
    if (findingId == null && investigationId == null) {
      return new Rules(rules, evidence);
    }
    List<String> seen = new ArrayList<>();
    for (Map<String, Object> f : repository.findingRules(findingId, investigationId)) {
      ObjectNode o = rules.addObject();
      o.put("findingId", str(f, "finding_id"));
      o.put("findingVersion", String.valueOf(f.get("version")));
      o.put("ruleKey", str(f, "rule_key"));
      o.put("ruleVersion", String.valueOf(f.get("rule_version")));
      for (JsonNode e : json.readTree(str(f, "evidence_ids"))) {
        String ev = e.asString();
        if (!seen.contains(ev)) {
          seen.add(ev);
          ObjectNode ref = evidence.addObject();
          ref.put("recordType", "memory.evidence");
          ref.put("evidenceId", ev);
        }
      }
    }
    return new Rules(rules, evidence);
  }

  private void store(
      String type,
      String subjectType,
      String subjectId,
      ObjectNode recommendation,
      ArrayNode evidence,
      ObjectNode context,
      ObjectNode model,
      ArrayNode rules,
      UUID reviewer,
      String disposition,
      ObjectNode rationale,
      Instant decidedAt) {
    Integer policyVersion = repository.policyVersion();
    Map<String, Object> snapshot = new LinkedHashMap<>();
    snapshot.put("decisionType", type);
    snapshot.put("subjectType", subjectType);
    snapshot.put("subjectId", subjectId);
    snapshot.put("recommendation", recommendation);
    snapshot.put("evidenceRefs", evidence);
    snapshot.put("context", context);
    snapshot.put("model", model);
    snapshot.put("rules", rules);
    snapshot.put("policyVersion", policyVersion);
    snapshot.put("reviewerId", reviewer == null ? null : reviewer.toString());
    snapshot.put("disposition", disposition);
    snapshot.put("rationaleRef", rationale);
    snapshot.put("decidedAt", decidedAt.toString());
    byte[] digest = CanonicalJson.sha256(CanonicalJson.bytes(json.valueToTree(snapshot)));
    repository.insertDecision(
        UUID.randomUUID(),
        type,
        subjectType,
        subjectId,
        json.writeValueAsString(recommendation),
        json.writeValueAsString(evidence),
        json.writeValueAsString(context),
        model == null ? null : json.writeValueAsString(model),
        json.writeValueAsString(rules),
        policyVersion,
        reviewer,
        disposition,
        rationale == null ? null : json.writeValueAsString(rationale),
        decidedAt,
        digest);
  }

  /** Canonical digest of a stored record, hex (what replay re-computes). */
  String digestOf(TrustRepository.Signable s, String id) {
    return repository
        .recordJson(s, id)
        .map(
            j ->
                java.util.HexFormat.of()
                    .formatHex(CanonicalJson.sha256(CanonicalJson.bytes(json.readTree(j)))))
        .orElse(null);
  }

  private static String str(Map<String, Object> m, String k) {
    Object v = m.get(k);
    return v == null ? null : String.valueOf(v);
  }

  private static UUID uuid(String s) {
    try {
      return s == null ? null : UUID.fromString(s);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
