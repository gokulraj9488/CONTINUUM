package com.continuum.assurance.app;

import com.continuum.assurance.domain.AssuranceModel;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.AssessmentRow;
import com.continuum.assurance.persistence.AssuranceRepository.EvidenceRow;
import com.continuum.assurance.persistence.AssuranceRepository.VersionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Structured assessment submissions. Every accepted submission becomes an immutable version whose
 * claims are ASSERTED (made by their producer, not verified by anyone). Re-submitting the same
 * source reference creates the next version; identical content is recognised and not duplicated.
 */
@Service
public class AssessmentService {

  public record Submission(
      UUID assessmentId,
      UUID versionId,
      int versionNo,
      String contentHash,
      boolean duplicate,
      String status) {}

  public record ClaimView(String key, String type, String statement, Long value, String basis) {}

  public record AccountView(String provider, String accountId, String outcome) {}

  public record EvidenceRef(String logicalRef, UUID evidenceId) {}

  /** What a stored submission is: claims, and explicitly NOT a verified conclusion. */
  @io.swagger.v3.oas.annotations.media.Schema(name = "AssuranceVersionView")
  public record VersionView(
      UUID versionId,
      UUID assessmentId,
      int versionNo,
      String schemaVersion,
      String controlRef,
      String sourceSystem,
      String sourceRef,
      Instant asOf,
      String conclusion,
      int declaredCount,
      Map<String, Object> producedBy,
      String contentHash,
      Instant submittedAt,
      UUID submittedBy,
      int claimCount,
      int accountCount,
      String assuranceStatus,
      boolean independentlyVerified,
      List<ClaimView> claims,
      List<EvidenceRef> evidence,
      List<AccountView> accounts,
      String controlFamily) {}

  private static final String ASSERTED_ONLY =
      "IMPORTED_ASSERTION: not independently verified. Only a completed assurance run tests these claims.";

  private final AssuranceRepository repository;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;
  private final JsonMapper json;
  private final SubjectVault vault;
  private final AssessmentCodecs codecs;

  public AssessmentService(
      AssuranceRepository repository,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock,
      JsonMapper json,
      SubjectVault vault,
      AssessmentCodecs codecs) {
    this.codecs = codecs;
    this.vault = vault;
    this.repository = repository;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
    this.json = json;
  }

  public Submission submit(CommandContext ctx, String body) {
    if (body == null || body.isBlank()) {
      throw new ValidationException("ASSESSMENT_EMPTY", "The submission is empty");
    }
    return runner.execute(
        ctx,
        "assurance.assessment.submit",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_ASSESSMENT_SUBMIT);
          AssessmentParser.Parsed p = AssessmentParser.parse(json, body, codecs);

          // Every cited reference must resolve to stored, non-deleted evidence; pin the exact item.
          List<Map<String, Object>> evidence = new ArrayList<>();
          List<AssuranceRepository.RefRow> pinned = new ArrayList<>();
          for (String ref : p.evidenceRefs()) {
            EvidenceRow e =
                repository
                    .latestEvidence(ref, "ASSESSMENT_EVIDENCE")
                    .orElseThrow(
                        () ->
                            new ValidationException(
                                "EVIDENCE_REF_UNRESOLVED",
                                "Evidence reference '"
                                    + ref
                                    + "' does not resolve to stored evidence"));
            Map<String, Object> x = new TreeMap<>();
            x.put("ref", ref);
            x.put("evidenceId", e.evidenceId().toString());
            x.put("sha256", e.sha256Hex());
            evidence.add(x);
            pinned.add(new AssuranceRepository.RefRow(ref, e.evidenceId()));
          }

          // Identifiers never reach a stored or signed record: they become vault tokens. The hash
          // is
          // keyed and taken over the original content so identical re-submissions are recognised.
          UUID tenant = ctx.tenantId();
          Map<String, String> tokens =
              vault.tokensFor(
                  tenant,
                  p.accounts().stream().map(AssuranceModel.AssessedAccount::accountId).toList());
          AssessmentParser.Parsed q = protect(p, tokens);
          String content;
          byte[] hash;
          try {
            hash =
                vault.contentHash(
                    tenant,
                    json.writeValueAsString(
                        AssessmentParser.canonicalContent(p, evidence, codecs)));
            content =
                json.writeValueAsString(AssessmentParser.canonicalContent(q, evidence, codecs));
          } catch (JacksonException e) {
            throw new IllegalStateException("Could not serialise the assessment", e);
          }

          Instant now = clock.instant();
          AssessmentRow assessment =
              repository.assessmentBySource(q.sourceSystem(), q.sourceRef()).orElse(null);
          int versionNo = 1;
          if (assessment == null) {
            assessment =
                new AssessmentRow(
                    UUID.randomUUID(), q.sourceSystem(), q.sourceRef(), q.controlRef(), now);
            repository.insertAssessment(assessment);
          } else {
            VersionRow latest = repository.latestVersion(assessment.assessmentId()).orElseThrow();
            if (!latest.controlFamily().equals(q.family())) {
              throw new ConflictException(
                  "ASSESSMENT_FAMILY_CHANGED",
                  "This source was first submitted as "
                      + latest.controlFamily()
                      + "; a later version cannot change the control family");
            }
            if (java.util.Arrays.equals(latest.contentHash(), hash)) {
              scope.outcome(AuditOutcome.DUPLICATE);
              scope.detail("versionId", latest.versionId().toString()).detail("duplicate", true);
              return new Submission(
                  assessment.assessmentId(),
                  latest.versionId(),
                  latest.versionNo(),
                  latest.contentHashHex(),
                  true,
                  "ASSERTED");
            }
            versionNo = latest.versionNo() + 1;
          }

          UUID versionId = UUID.randomUUID();
          Map<String, Object> by = new TreeMap<>();
          by.put("kind", q.producedByKind());
          by.put("name", q.producedByName());
          repository.insertVersion(
              new VersionRow(
                  versionId,
                  assessment.assessmentId(),
                  versionNo,
                  "1",
                  q.controlRef(),
                  q.sourceSystem(),
                  q.sourceRef(),
                  q.asOf(),
                  q.conclusion(),
                  q.declaredCount(),
                  write(by),
                  content,
                  hash,
                  now,
                  ctx.actor().id(),
                  q.family()));
          for (AssuranceRepository.RefRow r : pinned) {
            repository.insertRef(versionId, r.logicalRef(), r.evidenceId());
          }
          q.claims()
              .forEach(
                  c ->
                      repository.insertClaim(
                          versionId,
                          new AssuranceRepository.ClaimRow(
                              c.key(), c.type(), c.statement(), c.value(), "ASSERTED")));
          q.accounts()
              .forEach(
                  a ->
                      repository.insertAccount(
                          versionId,
                          new AssuranceRepository.AccountRow(
                              a.provider(), a.accountId(), a.reviewOutcome())));
          scope
              .detail("assessmentId", assessment.assessmentId().toString())
              .detail("versionId", versionId.toString())
              .detail("versionNo", versionNo)
              .detail("claims", q.claims().size())
              .detail("accounts", q.accounts().size())
              .detail("evidenceRefs", pinned.size());
          return new Submission(
              assessment.assessmentId(),
              versionId,
              versionNo,
              java.util.HexFormat.of().formatHex(hash),
              false,
              "ASSERTED");
        });
  }

  public List<VersionView> list(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_ASSESSMENT_READ);
          return repository.versions(Math.min(Math.max(limit, 1), 500)).stream()
              .map(v -> view(v, false))
              .toList();
        });
  }

  public VersionView get(CommandContext ctx, UUID versionId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_ASSESSMENT_READ);
          VersionRow v =
              repository
                  .version(versionId)
                  .orElseThrow(() -> new NotFoundException("Assessment version not found"));
          return view(v, true);
        });
  }

  private VersionView view(VersionRow v, boolean detail) {
    List<AssuranceRepository.ClaimRow> claimRows = repository.claims(v.versionId());
    List<AssuranceRepository.AccountRow> accounts = repository.accounts(v.versionId());
    List<String> texts = new ArrayList<>();
    texts.add(v.conclusion());
    claimRows.forEach(c -> texts.add(c.statement()));
    if (detail) {
      accounts.stream().limit(2000).forEach(a -> texts.add(a.accountId()));
    }
    SubjectVault.Revealer reveal =
        vault.revealer(com.continuum.platform.tenancy.TenantContext.require(), texts);
    List<ClaimView> claims =
        claimRows.stream()
            .map(
                c ->
                    new ClaimView(
                        c.key(), c.type(), reveal.text(c.statement()), c.value(), c.basis()))
            .toList();
    List<EvidenceRef> refs =
        repository.refs(v.versionId()).stream()
            .map(r -> new EvidenceRef(r.logicalRef(), r.evidenceId()))
            .toList();
    Map<String, Object> by;
    try {
      by = json.readValue(v.producedBy(), new tools.jackson.core.type.TypeReference<>() {});
    } catch (JacksonException e) {
      by = Map.of();
    }
    return new VersionView(
        v.versionId(),
        v.assessmentId(),
        v.versionNo(),
        v.schemaVersion(),
        v.controlRef(),
        v.sourceSystemKey(),
        v.sourceRef(),
        v.asOf(),
        reveal.text(v.conclusion()),
        v.declaredCount(),
        by,
        v.contentHashHex(),
        v.submittedAt(),
        v.submittedBy(),
        claims.size(),
        accounts.size(),
        ASSERTED_ONLY,
        false,
        claims,
        refs,
        detail
            ? accounts.stream()
                .limit(2000)
                .map(
                    a ->
                        new AccountView(
                            a.provider(), reveal.text(a.accountId()), a.reviewOutcome()))
                .toList()
            : List.of(),
        v.controlFamily());
  }

  /** The same submission with every account identifier replaced by its vault token. */
  private static AssessmentParser.Parsed protect(
      AssessmentParser.Parsed p, Map<String, String> tokens) {
    List<AssuranceModel.Claim> claims =
        p.claims().stream()
            .map(
                c ->
                    new AssuranceModel.Claim(
                        c.key(), c.type(), SubjectVault.protect(c.statement(), tokens), c.value()))
            .toList();
    List<AssuranceModel.AssessedAccount> accounts =
        p.accounts().stream()
            .map(
                a ->
                    new AssuranceModel.AssessedAccount(
                        a.provider(),
                        SubjectVault.stored(tokens.get(a.accountId())),
                        a.reviewOutcome()))
            .toList();
    return new AssessmentParser.Parsed(
        p.family(),
        p.sourceSystem(),
        p.sourceRef(),
        p.controlRef(),
        p.asOf(),
        SubjectVault.protect(p.conclusion(), tokens),
        p.producedByKind(),
        p.producedByName(),
        p.declaredCount(),
        claims,
        accounts,
        p.evidenceRefs(),
        p.campaign());
  }

  private String write(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (JacksonException e) {
      throw new IllegalStateException(e);
    }
  }
}
