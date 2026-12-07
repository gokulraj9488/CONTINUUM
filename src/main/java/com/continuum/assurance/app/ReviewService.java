package com.continuum.assurance.app;

import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.ReviewRow;
import com.continuum.assurance.persistence.AssuranceRepository.RunRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Human review of a machine verdict. The machine verdict (SUPPORTED, QUALIFIED, UNSUPPORTED,
 * INCONCLUSIVE) and the human disposition (ACCEPT, REJECT, QUALIFY) are separate things: this
 * service only ever adds dispositions, and never alters a verdict.
 *
 * <p>Reviews are append-only. A correction is a new review that supersedes the latest one; the
 * reviewer of an assessment cannot be its submitter; every review is signed through the trust
 * module (the signature trigger on {@code assurance.review}).
 */
@Service
public class ReviewService {

  public static final Set<String> DISPOSITIONS = Set.of("ACCEPT", "REJECT", "QUALIFY");

  public record RecordCommand(
      String disposition,
      String reason,
      List<Integer> findingNos,
      List<UUID> evidenceIds,
      UUID supersedesReviewId) {}

  public record ReviewView(
      UUID reviewId,
      UUID runId,
      UUID versionId,
      String verdictReviewed,
      String disposition,
      String reason,
      UUID reviewedBy,
      Instant reviewedAt,
      UUID supersedesReviewId,
      boolean current,
      List<Integer> findingNos,
      List<String> evidenceIds,
      String signedRecordType,
      String signedRecordId) {}

  private final AssuranceRepository repository;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;
  private final JsonMapper json;
  private final SubjectVault vault;

  public ReviewService(
      AssuranceRepository repository,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock,
      JsonMapper json,
      SubjectVault vault) {
    this.vault = vault;
    this.repository = repository;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
    this.json = json;
  }

  public ReviewView record(CommandContext ctx, UUID runId, RecordCommand cmd) {
    if (cmd.disposition() == null || !DISPOSITIONS.contains(cmd.disposition())) {
      throw new ValidationException(
          "DISPOSITION_INVALID", "disposition must be ACCEPT, REJECT or QUALIFY");
    }
    boolean needsReason = !"ACCEPT".equals(cmd.disposition());
    String reason = cmd.reason() == null ? null : cmd.reason().trim();
    if (needsReason && (reason == null || reason.isEmpty())) {
      throw new ValidationException(
          "REASON_REQUIRED", "A reason is required for REJECT and QUALIFY");
    }
    if (reason != null && reason.length() > 2000) {
      throw new ValidationException("REASON_TOO_LONG", "The reason may be at most 2000 characters");
    }
    return runner.execute(
        ctx,
        "assurance.review.record",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_REVIEW_RECORD);
          RunRow run =
              repository.run(runId).orElseThrow(() -> new NotFoundException("Run not found"));
          if (!"COMPLETED".equals(run.status()) || run.verdict() == null) {
            throw new ConflictException(
                "RUN_NOT_COMPLETED", "Only a completed run can be reviewed");
          }
          var version = repository.version(run.versionId()).orElseThrow();
          if (version.submittedBy().equals(ctx.actor().id())) {
            throw new ConflictException(
                "SELF_REVIEW", "The person who submitted an assessment cannot review it");
          }
          List<ReviewRow> existing = repository.reviews(runId);
          ReviewRow latest = latest(existing);
          if (latest == null && cmd.supersedesReviewId() != null) {
            throw new ConflictException(
                "NOTHING_TO_SUPERSEDE", "This run has no review to supersede");
          }
          if (latest != null
              && (cmd.supersedesReviewId() == null
                  || !cmd.supersedesReviewId().equals(latest.reviewId()))) {
            throw new ConflictException(
                "REVIEW_EXISTS",
                "This run already has a review; a correction must supersede the latest one ("
                    + latest.reviewId()
                    + ")");
          }
          // References must exist in this run / tenant; nothing is accepted on trust.
          List<Integer> findingNos = cmd.findingNos() == null ? List.of() : cmd.findingNos();
          Set<Integer> known = new HashSet<>();
          repository.findings(runId).forEach(f -> known.add(f.findingNo()));
          for (Integer n : findingNos) {
            if (n == null || !known.contains(n)) {
              throw new ValidationException("FINDING_REF_INVALID", "Unknown finding number: " + n);
            }
          }
          List<UUID> evidenceIds = cmd.evidenceIds() == null ? List.of() : cmd.evidenceIds();
          for (UUID e : evidenceIds) {
            if (e == null || repository.evidence(e).isEmpty()) {
              throw new ValidationException("EVIDENCE_REF_INVALID", "Unknown evidence reference");
            }
          }
          // The reason is free text a reviewer typed. Any subject of this run named in it is stored
          // as its token, so erasing the subject also removes it from this signed record.
          String storedReason = protectReason(ctx.tenantId(), runId, reason);
          UUID id = UUID.randomUUID();
          Instant now = clock.instant();
          repository.insertReview(
              new ReviewRow(
                  id,
                  runId,
                  run.versionId(),
                  run.verdict(),
                  cmd.disposition(),
                  storedReason,
                  ctx.actor().id(),
                  now,
                  cmd.supersedesReviewId(),
                  write(findingNos),
                  write(evidenceIds)));
          scope
              .detail("reviewId", id.toString())
              .detail("runId", runId.toString())
              .detail("disposition", cmd.disposition())
              .detail("verdictReviewed", run.verdict());
          ReviewRow saved = repository.review(id).orElseThrow();
          return view(
              saved,
              id,
              vault.revealer(ctx.tenantId(), java.util.Collections.singletonList(saved.reason())));
        });
  }

  public List<ReviewView> list(CommandContext ctx, UUID runId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          if (repository.run(runId).isEmpty()) {
            throw new NotFoundException("Run not found");
          }
          return forRun(runId);
        });
  }

  /** Reviews of a run in order; must run inside a tenant transaction. */
  List<ReviewView> forRun(UUID runId) {
    List<ReviewRow> rows = repository.reviews(runId);
    ReviewRow latest = latest(rows);
    SubjectVault.Revealer reveal =
        vault.revealer(
            com.continuum.platform.tenancy.TenantContext.require(),
            rows.stream().map(ReviewRow::reason).toList());
    return rows.stream()
        .map(r -> view(r, latest == null ? null : latest.reviewId(), reveal))
        .toList();
  }

  private String protectReason(java.util.UUID tenant, UUID runId, String reason) {
    if (reason == null || reason.isEmpty()) {
      return reason;
    }
    List<String> stored = new java.util.ArrayList<>();
    repository
        .entries(runId)
        .forEach(
            e -> {
              stored.add(e.accountId());
              stored.add(e.employeeRef());
            });
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("~S:([a-z2-7]{26})~")
            .matcher(String.join(" ", stored.stream().filter(java.util.Objects::nonNull).toList()));
    java.util.Set<String> tokens = new java.util.TreeSet<>();
    while (m.find()) {
      tokens.add(m.group(1));
    }
    java.util.Map<String, String> byId = new java.util.HashMap<>();
    vault.resolve(tenant, tokens).forEach((token, id) -> byId.put(id, token));
    return SubjectVault.protect(reason, byId);
  }

  /** UNREVIEWED, or the disposition of the review nothing supersedes. */
  String state(UUID runId) {
    ReviewRow latest = latest(repository.reviews(runId));
    return latest == null ? "UNREVIEWED" : latest.disposition();
  }

  private static ReviewRow latest(List<ReviewRow> rows) {
    Set<UUID> superseded = new HashSet<>();
    rows.forEach(r -> superseded.add(r.supersedesReviewId()));
    return rows.stream().filter(r -> !superseded.contains(r.reviewId())).findFirst().orElse(null);
  }

  private ReviewView view(ReviewRow r, UUID currentId, SubjectVault.Revealer reveal) {
    return new ReviewView(
        r.reviewId(),
        r.runId(),
        r.versionId(),
        r.verdictReviewed(),
        r.disposition(),
        reveal.text(r.reason()),
        r.reviewedBy(),
        r.reviewedAt(),
        r.supersedesReviewId(),
        r.reviewId().equals(currentId),
        ints(r.findingNos()),
        strings(r.evidenceIds()),
        "assurance.review",
        r.reviewId().toString());
  }

  private List<Integer> ints(String text) {
    List<Integer> out = new java.util.ArrayList<>();
    for (JsonNode n : tree(text)) {
      out.add(n.asInt());
    }
    return List.copyOf(out);
  }

  private List<String> strings(String text) {
    List<String> out = new java.util.ArrayList<>();
    for (JsonNode n : tree(text)) {
      out.add(n.asString());
    }
    return List.copyOf(out);
  }

  private JsonNode tree(String text) {
    try {
      return json.readTree(text);
    } catch (JacksonException e) {
      return json.nullNode();
    }
  }

  private String write(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (JacksonException e) {
      throw new IllegalStateException(e);
    }
  }
}
