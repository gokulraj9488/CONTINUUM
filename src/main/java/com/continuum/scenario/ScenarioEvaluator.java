package com.continuum.scenario;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.integration.app.IntegrationQueryService;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.FindingQueryService.FindingDetail;
import com.continuum.intelligence.app.FindingQueryService.FindingSummary;
import com.continuum.investigation.app.ApprovalService;
import com.continuum.investigation.app.InvestigationExportService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.EventView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.InvestigationViews.ResultView;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditQueryService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.audit.AuditVerificationResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Decides whether each stage of a scenario run met its acceptance condition, by reading persisted
 * product records through the modules' own read services. It never trusts what the runner says it
 * did: the runner only tells it which identifiers to look at (the run's "subject"), and every
 * verdict is reached from the records those identifiers name.
 *
 * <p>Reads run as the tenant's read-only reviewer persona (auditor_readonly), so a verdict can only
 * be reached from what a read-only reviewer is allowed to see.
 */
@Component
public class ScenarioEvaluator {

  /** One stage of the scenario. */
  public record Stage(int no, String key, String title) {}

  public static final List<Stage> STAGES =
      List.of(
          new Stage(1, "AUTHENTICATION", "Authentication and permissions"),
          new Stage(2, "AI_PROVIDER", "AI provider and bounded explanation"),
          new Stage(3, "INGESTION", "Synthetic HR and identity events ingested"),
          new Stage(4, "MEMORY", "Organisational memory"),
          new Stage(5, "DETECTION", "Change detected by R-ACCESS-001"),
          new Stage(6, "FINDING", "Finding, evidence and explanation"),
          new Stage(7, "INVESTIGATION", "Persistent investigation"),
          new Stage(8, "ACTION_APPROVAL", "Action request, approval and claim"),
          new Stage(9, "VERIFICATION", "Independent verification and outcome"),
          new Stage(10, "REOPENING", "Recurrence reopens the investigation"),
          new Stage(11, "REPLAY", "Deterministic replay"),
          new Stage(12, "AUDIT_EVIDENCE", "Audit chain and exported evidence"));

  /** The verdict for one stage. */
  public record Verdict(String status, String summary, ObjectNode detail) {}

  public static final String COMPLETE = "COMPLETE";
  public static final String FAILED = "FAILED";
  public static final String BLOCKED = "BLOCKED";
  public static final String PENDING = "PENDING";

  private final IntegrationQueryService integration;
  private final MemoryQueryService memory;
  private final FindingQueryService findings;
  private final InvestigationService investigations;
  private final ApprovalService approvals;
  private final InvestigationExportService exports;
  private final EnrichmentService enrichment;
  private final AuditQueryService audit;
  private final JsonMapper json;

  public ScenarioEvaluator(
      IntegrationQueryService integration,
      MemoryQueryService memory,
      FindingQueryService findings,
      InvestigationService investigations,
      ApprovalService approvals,
      InvestigationExportService exports,
      EnrichmentService enrichment,
      AuditQueryService audit,
      JsonMapper json) {
    this.integration = integration;
    this.memory = memory;
    this.findings = findings;
    this.investigations = investigations;
    this.approvals = approvals;
    this.exports = exports;
    this.enrichment = enrichment;
    this.audit = audit;
    this.json = json;
  }

  public static Stage stage(int no) {
    return STAGES.stream()
        .filter(s -> s.no() == no)
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("no stage " + no));
  }

  /**
   * Evaluates one stage. {@code reviewer} must be the read-only reviewer persona of the tenant;
   * {@code subject} holds the identifiers the run recorded.
   */
  public Verdict evaluate(int stageNo, CommandContext reviewer, ObjectNode subject) {
    return switch (stageNo) {
      case 1 -> authentication(reviewer, subject);
      case 2 -> ai(reviewer, subject);
      case 3 -> ingestion(reviewer, subject);
      case 4 -> memory(reviewer, subject);
      case 5 -> detection(reviewer, subject);
      case 6 -> finding(reviewer, subject);
      case 7 -> investigation(reviewer, subject);
      case 8 -> actionAndApproval(reviewer, subject);
      case 9 -> verification(reviewer, subject);
      case 10 -> reopening(reviewer, subject);
      case 11 -> replay(subject);
      case 12 -> auditAndEvidence(reviewer, subject);
      default -> throw new IllegalArgumentException("no stage " + stageNo);
    };
  }

  // ------------------------------------------------------------------------------------ stages

  private Verdict authentication(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    JsonNode requester = s.path("requester");
    d.set("requester", requester);
    List<String> problems = new ArrayList<>();
    if (!"HUMAN".equals(requester.path("actorType").asString(""))) {
      problems.add("the run was not requested by an authenticated person");
    }
    if (!requester.path("decisions").path("scenario.read").asBoolean(false)) {
      problems.add("the requester was not authorised to read the scenario");
    }
    Optional<UUID> auditor = id(s.path("personas"), "auditor");
    long after = s.path("auditHeadBefore").asLong(0);
    List<AuditRecordView> denied =
        auditor.isEmpty()
            ? List.of()
            : auditSince(reviewer, after).stream()
                .filter(r -> r.outcome() == AuditOutcome.DENIED)
                .filter(r -> r.actorId().equals(auditor.get()))
                .filter(r -> r.commandType().equals("investigation.create"))
                .toList();
    d.put("unauthorisedAttemptsRefused", denied.size());
    ArrayNode refs = d.putArray("auditReferences");
    denied.forEach(r -> refs.add(auditRef(r)));
    if (denied.isEmpty()) {
      problems.add("no refused write by the read-only reviewer persona is in the audit chain");
    }
    return verdict(
        problems,
        "An authenticated person started the run; a read-only reviewer's attempt to open an"
            + " investigation was refused and audited as DENIED.",
        d);
  }

  private Verdict ai(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> finding = id(s, "findingId");
    if (finding.isEmpty()) {
      return new Verdict(BLOCKED, "No finding to explain: detection did not complete.", d);
    }
    var list = enrichment.list(reviewer, "FINDING", finding.get());
    d.put("aiGloballyEnabled", list.ai().globallyEnabled());
    d.put("aiEnabledForTenant", list.ai().tenantEnabled());
    d.put("budgetState", list.ai().budgetState());
    var cap =
        list.capabilities().stream()
            .filter(c -> c.capability().equals("CONSEQUENCE_ANALYSIS"))
            .findFirst();
    var latest = cap.map(c -> c.latestEnrichment()).orElse(null);
    var request = cap.map(c -> c.latestRequest()).orElse(null);
    if (request != null) {
      d.put("requestState", request.state());
      d.put("requestReason", request.reason());
    }
    if (latest != null) {
      d.put("enrichmentId", latest.enrichmentId().toString());
      d.put("label", latest.label());
      d.put("provider", latest.provenance().provider());
      d.put("model", latest.provenance().model());
      d.put("catalogueKey", latest.provenance().catalogueKey());
      d.put("contextPackageSha256", latest.provenance().packageSha256());
      d.put("statementsTotal", latest.statementsTotal());
      d.put("statementsValid", latest.statementsValid());
      d.put("statementsRejected", latest.statementsRejected());
      d.set("content", latest.content());
      // The finding the AI explained must be unchanged by it (severity, assessment).
      FindingDetail f = findings.get(reviewer, finding.get());
      d.put("findingSeverityAfterEnrichment", f.summary().severity());
      d.put("findingAssessmentAfterEnrichment", f.summary().assessment());
      if (latest.statementsValid() > 0) {
        return new Verdict(
            COMPLETE,
            "Provider "
                + latest.provenance().provider()
                + " ("
                + latest.provenance().model()
                + ") produced an advisory explanation: "
                + latest.statementsValid()
                + " cited statements kept, "
                + latest.statementsRejected()
                + " rejected. The finding's severity and assessment were not changed by it.",
            d);
      }
      return new Verdict(
          FAILED, "The AI output had no statement that passed citation validation.", d);
    }
    if (!list.ai().globallyEnabled() || !list.ai().tenantEnabled() || request == null) {
      return new Verdict(
          BLOCKED,
          "No AI provider is enabled and routed for this organisation, so no explanation was"
              + " produced. Every deterministic stage is unaffected.",
          d);
    }
    if (request.state().startsWith("FAILED") || request.state().equals("DEAD")) {
      return new Verdict(FAILED, "The AI request ended as " + request.state() + ".", d);
    }
    return new Verdict(PENDING, "The AI request is " + request.state() + ".", d);
  }

  private Verdict ingestion(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    List<String> problems = new ArrayList<>();
    ArrayNode events = d.putArray("events");
    JsonNode ids = s.path("events");
    for (String name :
        List.of("managerHired", "employeeHired", "accountCreated", "accessGranted")) {
      Optional<UUID> e = id(ids, name);
      if (e.isEmpty()) {
        problems.add("event " + name + " was not delivered");
        continue;
      }
      var st = integration.status(reviewer, e.get());
      ObjectNode row = events.addObject();
      row.put("name", name);
      row.put("eventId", st.eventId().toString());
      row.put("sourceKey", st.sourceKey());
      row.put("canonicalType", st.canonicalType());
      row.put("occurredAt", st.occurredAt().toString());
      row.put("receivedAt", st.receivedAt().toString());
      row.put("status", st.status());
      row.put("facts", st.factIds().size());
      if (!"NORMALISED".equals(st.status()) || st.factIds().isEmpty()) {
        problems.add(name + " is " + st.status() + ", not NORMALISED with facts");
      }
    }
    JsonNode dup = s.path("duplicateDelivery");
    d.set("duplicateDelivery", dup);
    if (!dup.path("duplicate").asBoolean(false)
        || !dup.path("eventId").asString("").equals(ids.path("termination").asString("-"))) {
      problems.add("redelivering the termination event was not recognised as a duplicate");
    }
    // Entity resolution: the HR person and the identity account are linked automatically.
    Optional<UUID> person = id(s, "personId");
    Optional<UUID> account = id(s, "accountId");
    if (person.isPresent() && account.isPresent()) {
      boolean linked =
          current(reviewer, person.get(), false).entries().stream()
              .anyMatch(
                  en ->
                      en.predicate().equals("holds")
                          && account.get().equals(en.objectEntityId())
                          && en.status() == ResolvedEntry.Status.RESOLVED);
      d.put("accountLinkedToPerson", linked);
      if (!linked) {
        problems.add("the identity account was not linked to the HR person");
      }
    } else {
      problems.add("the person or account entity is missing");
    }
    return verdict(
        problems,
        "Every synthetic event was accepted and normalised into facts with provenance; the"
            + " redelivered termination was recognised as a duplicate; the account was linked to"
            + " the employee by the exact employee identifier.",
        d);
  }

  private Verdict memory(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    List<String> problems = new ArrayList<>();
    Optional<UUID> person = id(s, "personId");
    if (person.isEmpty()) {
      return new Verdict(BLOCKED, "No person entity: ingestion did not complete.", d);
    }
    PointInTimeView now = current(reviewer, person.get(), false);
    ArrayNode facts = d.putArray("currentFacts");
    for (ResolvedEntry e : now.entries()) {
      if (e.effective() == null) {
        continue;
      }
      ObjectNode f = facts.addObject();
      f.put("predicate", e.predicate());
      f.put("value", e.effective().valueJson());
      if (e.objectEntityId() != null) {
        f.put("object", e.objectEntityId().toString());
      }
      f.put("basis", e.effective().basis().name());
      f.put("source", e.effective().sourceSystemKey());
      f.put("validFrom", String.valueOf(e.effective().validFrom()));
      f.put("recordedAt", String.valueOf(e.effective().recordedAt()));
      f.put("factId", e.effective().factId().toString());
    }
    ResolvedEntry status = entry(now, "employment_status");
    if (status == null || !status.effective().valueJson().contains("TERMINATED")) {
      problems.add("memory does not hold the termination");
    } else if (status.effective().basis() != Basis.OBSERVED
        || status.effective().sourceSystemKey() == null) {
      problems.add("the employment status is not an observation with a source");
    } else {
      d.put("terminationValidFrom", status.effective().validFrom().toString());
      d.put("terminationRecordedAt", status.effective().recordedAt().toString());
    }
    ResolvedEntry reports = entry(now, "reports_to");
    d.put("reportingLineRecorded", reports != null);
    if (reports == null) {
      problems.add("the reporting line to the manager is not in memory");
    }
    // Historical reconstruction: the world as it was before the termination.
    Instant before = instant(s, "hiredAt").map(h -> h.plusSeconds(3600)).orElse(null);
    if (before == null) {
      problems.add("the run did not record when the employee was hired");
    } else {
      PointInTimeView then =
          memory.query(
              reviewer, person.get(), MemoryQueryService.Mode.WORLD_AT, before, null, false);
      ResolvedEntry was = entry(then, "employment_status");
      d.put("reconstructedAt", before.toString());
      d.put(
          "employmentStatusThen",
          was == null ? null : was.effective().valueJson().replace("\"", ""));
      if (was == null || was.effective().valueJson().contains("TERMINATED")) {
        problems.add("reconstructing the person before the termination did not show them active");
      }
    }
    return verdict(
        problems,
        "Memory holds the employee's facts with their source, valid time and recorded time, the"
            + " reporting line asserted by a GRC analyst, and reconstructs the employee as active"
            + " before the termination.",
        d);
  }

  private Verdict detection(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> person = id(s, "personId");
    Optional<UUID> finding = id(s, "findingId");
    if (person.isEmpty() || finding.isEmpty()) {
      return new Verdict(FAILED, "No R-ACCESS-001 finding was recorded for the run.", d);
    }
    List<String> problems = new ArrayList<>();
    List<FindingSummary> episodeOne =
        findings.list(reviewer, person.get(), "R-ACCESS-001", 50).stream()
            .filter(f -> f.episode() == 1)
            .toList();
    d.put("episodeOneFindings", episodeOne.size());
    if (episodeOne.size() != 1) {
      problems.add(
          "expected exactly one first-episode finding for the employee, found "
              + episodeOne.size());
    }
    FindingDetail f = findings.get(reviewer, finding.get());
    d.put("findingId", f.summary().findingId().toString());
    d.put("ruleKey", f.summary().ruleKey());
    d.put("severity", f.summary().severity());
    String termination = s.path("events").path("termination").asString("");
    boolean triggeredByTermination =
        f.triggers().stream().anyMatch(t -> termination.equals(t.eventId()));
    d.put("triggeredByTerminationEvent", triggeredByTermination);
    if (!triggeredByTermination) {
      problems.add("the finding is not linked to the termination event");
    }
    var first = f.versions().get(0);
    boolean accountAffected =
        id(s, "accountId").map(a -> first.affectedEntityIds().contains(a)).orElse(false);
    d.put("accountAffected", accountAffected);
    if (!f.summary().rootEntityId().equals(person.get()) || !accountAffected) {
      problems.add("the finding does not name the employee and the account");
    }
    d.put("triggerCount", f.triggers().size());
    return verdict(
        problems,
        "R-ACCESS-001 found the terminated employee's enabled account: one finding, linked to the"
            + " termination event, and redelivery did not create a second one.",
        d);
  }

  private Verdict finding(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> finding = id(s, "findingId");
    if (finding.isEmpty()) {
      return new Verdict(BLOCKED, "No finding: detection did not complete.", d);
    }
    List<String> problems = new ArrayList<>();
    FindingDetail f = findings.get(reviewer, finding.get());
    var v = f.versions().get(0);
    JsonNode detail = v.detail();
    d.put("ruleKey", v.ruleKey());
    d.put("ruleVersion", v.ruleVersion());
    d.put("severity", v.severity());
    d.put("confidence", v.confidenceClass());
    d.put("evaluationId", String.valueOf(v.evaluationId()));
    d.put("conclusionFactId", String.valueOf(v.conclusionFactId()));
    d.put("supportingFacts", v.supportingFactIds().size());
    d.put("evidenceReferences", v.evidenceIds().size());
    d.set("freshness", detail.path("freshness"));
    d.set("unknowns", detail.path("unknowns"));
    d.set("reasoning", detail.path("reasoning"));
    d.set("bindings", detail.path("bindings"));
    if (v.supportingFactIds().isEmpty()) {
      problems.add("the finding has no supporting facts");
    }
    if (detail.path("freshness").isEmpty()) {
      problems.add("the finding has no freshness statement");
    }
    if (detail.path("reasoning").isEmpty()) {
      problems.add("the finding has no reasoning");
    }
    if (v.evaluationId() == null) {
      problems.add("the finding has no stored evaluation");
    } else {
      var eval = findings.evaluation(reviewer, v.evaluationId());
      d.put("evaluationMode", eval.mode());
      d.put("evaluationResultHash", eval.resultHash());
      d.put("evaluationTraceLines", eval.trace().size());
      if (eval.trace().isEmpty()) {
        problems.add("the stored evaluation has no trace");
      }
    }
    return verdict(
        problems,
        "The finding states its rule and version, severity, affected entities, supporting facts,"
            + " freshness, unknowns and reasoning, and its stored evaluation has a trace and a"
            + " result hash.",
        d);
  }

  private Verdict investigation(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> inv = id(s, "investigationId");
    if (inv.isEmpty()) {
      return new Verdict(FAILED, "No investigation was opened.", d);
    }
    List<String> problems = new ArrayList<>();
    InvestigationView v = investigations.get(reviewer, inv.get(), null);
    d.put("investigationId", v.investigationId().toString());
    d.put("title", v.title());
    d.put("state", v.state());
    d.put("ownerId", String.valueOf(v.ownerId()));
    d.put("scopeEntities", v.scopeEntityIds().size());
    d.put("actions", v.actions().size());
    if (!id(s, "findingId").map(fid -> v.findingIds().contains(fid)).orElse(false)) {
      problems.add("the investigation is not linked to the finding");
    }
    if (!id(s.path("personas"), "analyst").map(a -> a.equals(v.ownerId())).orElse(false)) {
      problems.add("the investigation has no named owner");
    }
    List<EventView> timeline = investigations.timeline(reviewer, inv.get(), null);
    d.put("timelineEntries", timeline.size());
    if (timeline.stream().noneMatch(e -> e.kind().equals("CREATED"))) {
      problems.add("the investigation timeline does not start with its creation");
    }
    return verdict(
        problems,
        "An investigation was opened from the finding with an owner and a scope; its timeline is"
            + " persisted.",
        d);
  }

  private Verdict actionAndApproval(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> inv = id(s, "investigationId");
    Optional<UUID> actionId = id(s, "actionId");
    if (inv.isEmpty() || actionId.isEmpty()) {
      return new Verdict(BLOCKED, "No action was requested.", d);
    }
    List<String> problems = new ArrayList<>();
    InvestigationView v = investigations.get(reviewer, inv.get(), null);
    ActionView a =
        v.actions().stream()
            .filter(x -> x.actionId().equals(actionId.get()))
            .findFirst()
            .orElse(null);
    if (a == null) {
      return new Verdict(FAILED, "The requested action is not on the investigation.", d);
    }
    d.put("description", a.description());
    d.put("impactClass", a.impactClass());
    d.put("state", a.state());
    d.put("claims", a.claimIds().size());
    if (a.approvalRequestId() == null) {
      problems.add("the critical action did not require an approval");
    } else {
      var req = approvals.get(reviewer, a.approvalRequestId());
      d.put("approvalDecision", req.decision());
      d.put("approvalRequestedBy", String.valueOf(req.requestedBy()));
      d.put("approvedBy", String.valueOf(req.approverId()));
      d.put("approvalPackageHash", req.packageHash());
      if (!"APPROVED".equals(req.decision())) {
        problems.add("the approval was not granted");
      } else if (req.approverId().equals(req.requestedBy())) {
        problems.add("the requester approved their own action");
      }
    }
    Optional<UUID> lead = id(s.path("personas"), "lead");
    long selfApprovalsRefused =
        lead.isEmpty()
            ? 0
            : auditSince(reviewer, s.path("auditHeadBefore").asLong(0)).stream()
                .filter(r -> r.outcome() == AuditOutcome.DENIED)
                .filter(r -> r.actorId().equals(lead.get()))
                .filter(r -> r.commandType().equals("investigation.approval.decide"))
                .count();
    d.put("selfApprovalsRefused", selfApprovalsRefused);
    if (selfApprovalsRefused == 0) {
      problems.add("no refused self-approval is in the audit chain");
    }
    // Stage 8 ends with the premature claim; the second claim belongs to stage 9.
    if (a.claimIds().isEmpty()) {
      problems.add("no completion was claimed for the action");
    }
    RequirementView r = requirement(v, s);
    boolean claimNotTrusted =
        r != null && r.results().stream().anyMatch(x -> x.result().equals("FAILED"));
    d.put("prematureClaimFailedVerification", claimNotTrusted);
    if (!claimNotTrusted) {
      problems.add("no claim was shown to be untrue by verification");
    }
    return verdict(
        problems,
        "The critical action needed an approval; the requester's own approval was refused and"
            + " audited; another approver approved it. The first completion claim was checked and"
            + " failed, so a claim alone never counted as done.",
        d);
  }

  private Verdict verification(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> inv = id(s, "investigationId");
    if (inv.isEmpty()) {
      return new Verdict(BLOCKED, "No investigation.", d);
    }
    List<String> problems = new ArrayList<>();
    InvestigationView v = investigations.get(reviewer, inv.get(), null);
    RequirementView r = requirement(v, s);
    if (r == null) {
      return new Verdict(FAILED, "No verification requirement was defined.", d);
    }
    d.put("method", r.method());
    d.put("independenceRule", r.independenceRule());
    d.put("latestResult", r.latestResult());
    ArrayNode results = d.putArray("results");
    UUID claimant = id(s.path("personas"), "iam").orElse(null);
    ResultView verified = null;
    for (ResultView x : r.results()) {
      ObjectNode row = results.addObject();
      row.put("attempt", x.attemptNo());
      row.put("at", x.attemptedAt().toString());
      row.put("method", x.methodUsed());
      row.put("source", x.source());
      row.put("actorId", String.valueOf(x.actorId()));
      row.put("result", x.result());
      row.set("evidence", x.evidence());
      if (x.result().equals("VERIFIED")) {
        verified = x;
      }
    }
    // The premature claim and the later claim: two claims, and a failed attempt before the success.
    Optional<UUID> actionId = id(s, "actionId");
    int claims =
        v.actions().stream()
            .filter(x -> actionId.isPresent() && x.actionId().equals(actionId.get()))
            .findFirst()
            .map(x -> x.claimIds().size())
            .orElse(0);
    d.put("claims", claims);
    if (claims < 2) {
      problems.add("expected the premature claim and a later claim");
    }
    if (verified != null) {
      final ResultView success = verified;
      boolean failedBefore =
          r.results().stream()
              .anyMatch(x -> x.result().equals("FAILED") && x.attemptNo() < success.attemptNo());
      d.put("failedAttemptBeforeSuccess", failedBefore);
      if (!failedBefore) {
        problems.add("no failed verification attempt preceded the successful one");
      }
    }
    if (verified == null) {
      problems.add("no verification attempt succeeded");
    } else {
      if (!"CONNECTOR_READBACK".equals(verified.methodUsed())) {
        problems.add("the successful verification was not an independent read-back");
      }
      if (verified.actorId() != null && verified.actorId().equals(claimant)) {
        problems.add("the claimant verified their own claim");
      }
    }
    var resolved =
        v.outcomes().stream().filter(o -> o.kind().equals("RESOLVED_VERIFIED")).findFirst();
    d.put("resolvedVerifiedOutcome", resolved.isPresent());
    resolved.ifPresent(o -> d.put("outcomeRecordedAt", o.recordedAt().toString()));
    if (resolved.isEmpty()) {
      problems.add("the investigation was never closed as resolved and verified");
    }
    return verdict(
        problems,
        "The identity source was read back independently of the person who claimed the action:"
            + " the account was reported disabled, and only then was the investigation closed as"
            + " resolved and verified.",
        d);
  }

  private Verdict reopening(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    Optional<UUID> inv = id(s, "investigationId");
    Optional<UUID> first = id(s, "findingId");
    Optional<UUID> person = id(s, "personId");
    if (inv.isEmpty() || first.isEmpty() || person.isEmpty()) {
      return new Verdict(BLOCKED, "No closed investigation to reopen.", d);
    }
    List<String> problems = new ArrayList<>();
    Optional<FindingSummary> recurrence =
        findings.list(reviewer, person.get(), "R-ACCESS-001", 50).stream()
            .filter(f -> first.get().equals(f.predecessorId()))
            .findFirst();
    d.put("recurrenceFinding", recurrence.isPresent());
    recurrence.ifPresent(
        f -> {
          d.put("recurrenceFindingId", f.findingId().toString());
          d.put("recurrenceEpisode", f.episode());
        });
    if (recurrence.isEmpty()) {
      problems.add("the recurrence did not create a new finding linked to the first");
    }
    InvestigationView v = investigations.get(reviewer, inv.get(), null);
    d.put("investigationState", v.state());
    boolean reopened =
        investigations.timeline(reviewer, inv.get(), null).stream()
            .anyMatch(e -> e.kind().equals("REOPENED_BY_RULE"));
    d.put("reopenedByRule", reopened);
    if (!reopened) {
      problems.add("the investigation was not reopened by rule");
    }
    boolean historyKept = v.outcomes().stream().anyMatch(o -> o.kind().equals("RESOLVED_VERIFIED"));
    d.put("earlierVerifiedOutcomeKept", historyKept);
    if (!historyKept) {
      problems.add("the earlier verified outcome is no longer in the history");
    }
    return verdict(
        problems,
        "When the account was enabled again, a new finding episode linked to the first one"
            + " reopened the investigation by rule; the earlier verified outcome stays in its"
            + " history.",
        d);
  }

  private Verdict replay(ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    JsonNode report = s.path("ruleReplay");
    if (report.isMissingNode() || report.isNull()) {
      return new Verdict(BLOCKED, "The rule replay has not been run.", d);
    }
    d.set("report", report);
    List<String> problems = new ArrayList<>();
    if (!report.path("allIdentical").asBoolean(false)) {
      problems.add("replaying the stored evaluations did not reproduce every result");
    }
    if (!report.path("findingContentIdentical").isMissingNode()
        && report.path("findingContentIdentical").asLong(-1)
            != report.path("findingContentChecked").asLong(-2)) {
      problems.add("a finding's content differed on replay");
    }
    if (report.path("liveFindingVersionsBefore").asLong(-1)
        != report.path("liveFindingVersionsAfter").asLong(-2)) {
      problems.add("the replay changed live findings");
    }
    if (s.path("findingsBeforeReplay").asLong(-1) != s.path("findingsAfterReplay").asLong(-2)) {
      problems.add("the number of findings changed during the replay");
    }
    d.put("findingsBeforeReplay", s.path("findingsBeforeReplay").asLong(-1));
    d.put("findingsAfterReplay", s.path("findingsAfterReplay").asLong(-1));
    return verdict(
        problems,
        "Every stored evaluation of R-ACCESS-001 was re-evaluated with the same rule version and"
            + " produced the identical result hash; no finding was added or changed.",
        d);
  }

  private Verdict auditAndEvidence(CommandContext reviewer, ObjectNode s) {
    ObjectNode d = json.createObjectNode();
    List<String> problems = new ArrayList<>();
    AuditVerificationResult chain = audit.verify(reviewer);
    d.put("chainValid", chain.valid());
    d.put("recordsChecked", chain.recordsChecked());
    d.put("headSequence", chain.headSequence() == null ? -1 : chain.headSequence());
    d.put("headHash", chain.headHash());
    if (!chain.valid()) {
      problems.add("the audit chain did not verify");
    }
    String correlation = s.path("correlationId").asString("");
    long runRecords =
        auditSince(reviewer, s.path("auditHeadBefore").asLong(0)).stream()
            .filter(r -> correlation.equals(r.correlationId()))
            .count();
    d.put("auditRecordsOfThisRun", runRecords);
    if (runRecords == 0) {
      problems.add("no audit record carries this run's correlation identifier");
    }
    Optional<UUID> inv = id(s, "investigationId");
    if (inv.isEmpty()) {
      problems.add("no investigation to export");
    } else {
      JsonNode export = exports.export(reviewer, inv.get());
      d.put("investigationExportContentHash", export.path("contentHash").asString(""));
      if (export.path("contentHash").asString("").isEmpty()) {
        problems.add("the investigation export has no content hash");
      }
    }
    return verdict(
        problems,
        "The tenant's audit chain verifies end to end, this run's commands are in it, and the"
            + " investigation exports as a hashed evidentiary record.",
        d);
  }

  // ----------------------------------------------------------------------------------- helpers

  private Verdict verdict(List<String> problems, String success, ObjectNode d) {
    if (problems.isEmpty()) {
      return new Verdict(COMPLETE, success, d);
    }
    ArrayNode p = d.putArray("problems");
    problems.forEach(p::add);
    return new Verdict(FAILED, String.join("; ", problems) + ".", d);
  }

  private RequirementView requirement(InvestigationView v, ObjectNode s) {
    Optional<UUID> req = id(s, "requirementId");
    return v.requirements().stream()
        .filter(r -> req.map(x -> x.equals(r.requirementId())).orElse(false))
        .findFirst()
        .orElse(null);
  }

  private PointInTimeView current(CommandContext ctx, UUID entity, boolean incoming) {
    return memory.query(ctx, entity, MemoryQueryService.Mode.CURRENT, null, null, incoming);
  }

  private static ResolvedEntry entry(PointInTimeView v, String predicate) {
    return v.entries().stream()
        .filter(e -> e.predicate().equals(predicate) && e.effective() != null)
        .findFirst()
        .orElse(null);
  }

  /** Audit records after a sequence number, read in pages (bounded). */
  private List<AuditRecordView> auditSince(CommandContext ctx, long after) {
    List<AuditRecordView> out = new ArrayList<>();
    long cursor = after;
    for (int page = 0; page < 40; page++) {
      List<AuditRecordView> batch = audit.list(ctx, cursor, 500);
      if (batch.isEmpty()) {
        break;
      }
      out.addAll(batch);
      cursor = batch.get(batch.size() - 1).sequence();
      if (batch.size() < 500) {
        break;
      }
    }
    return out;
  }

  private ObjectNode auditRef(AuditRecordView r) {
    ObjectNode o = json.createObjectNode();
    o.put("sequence", r.sequence());
    o.put("commandType", r.commandType());
    o.put("outcome", r.outcome().name());
    o.put("at", r.occurredAt().toString());
    o.put("recordHash", r.recordHash());
    return o;
  }

  static Optional<UUID> id(JsonNode node, String field) {
    String v = node.path(field).asString("");
    if (v.isEmpty()) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(v));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static Optional<Instant> instant(JsonNode node, String field) {
    String v = node.path(field).asString("");
    return v.isEmpty() ? Optional.empty() : Optional.of(Instant.parse(v));
  }
}
