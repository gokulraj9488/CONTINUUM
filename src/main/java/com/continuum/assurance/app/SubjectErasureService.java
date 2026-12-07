package com.continuum.assurance.app;

import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.ErasureRow;
import com.continuum.assurance.persistence.AssuranceRepository.SubjectEvidence;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Erasure of named subjects (a data-subject request, or an end to a lawful purpose).
 *
 * <p>Tenant-scoped, authorised (privacy administrators, humans only), transactional and idempotent:
 * repeating a request erases nothing more and says so. A legal hold on any evidence that still
 * holds the subject refuses the whole request; nothing is partly erased. The audit record and the
 * erasure record hold counts and ids only, never the identifiers.
 */
@Service
public class SubjectErasureService {

  /** Erasure outcome. No identifier appears here or anywhere it is stored. */
  @io.swagger.v3.oas.annotations.media.Schema(name = "AssuranceErasureView")
  public record ErasureView(
      UUID erasureId,
      String kind,
      UUID evidenceId,
      int subjectsErased,
      int populationRowsRemoved,
      int runsNoLongerReproducible,
      String reason,
      UUID performedBy,
      Instant performedAt,
      String note) {}

  static final String NOTE =
      "Derived and signed records keep only opaque tokens that no longer resolve. Original uploaded"
          + " files are deleted only when purgeOriginals is set or by their own evidence purge.";

  private final AssuranceRepository repository;
  private final AssuranceEvidenceService evidence;
  private final SubjectVault vault;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;

  public SubjectErasureService(
      AssuranceRepository repository,
      AssuranceEvidenceService evidence,
      SubjectVault vault,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock) {
    this.repository = repository;
    this.evidence = evidence;
    this.vault = vault;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
  }

  public ErasureView erase(
      CommandContext ctx, List<String> subjects, String reason, boolean purgeOriginals) {
    TreeSet<String> ids = new TreeSet<>();
    if (subjects != null) {
      for (String s : subjects) {
        if (s == null || s.isBlank() || s.length() > 200) {
          throw new ValidationException(
              "SUBJECT_INVALID", "Each subject must be 1 to 200 characters");
        }
        ids.add(s);
      }
    }
    if (ids.isEmpty() || ids.size() > 100) {
      throw new ValidationException("SUBJECT_COUNT_INVALID", "Give 1 to 100 subjects");
    }
    if (reason == null || reason.isBlank() || reason.length() > 500) {
      throw new ValidationException(
          "REASON_REQUIRED", "A reason of 1 to 500 characters is required");
    }
    String why = reason.trim();
    return runner.execute(
        ctx,
        "assurance.subject.erase",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_SUBJECT_ERASE);
          Instant now = clock.instant();
          List<SubjectEvidence> holders = repository.evidenceContaining(ids);
          if (holders.stream().anyMatch(SubjectEvidence::legalHold)) {
            throw new ConflictException(
                "LEGAL_HOLD",
                "Evidence holding this subject is under legal hold; release the hold first");
          }
          if (purgeOriginals) {
            for (SubjectEvidence h : holders) {
              evidence.purgeAndErase(
                  ctx, h.evidenceId(), "subject erasure request: " + why, true, now);
            }
          }
          UUID erasureId =
              repository.eraseSubjects(
                  vault.lookupsOf(ctx.tenantId(), ids),
                  List.copyOf(ids),
                  true,
                  "SUBJECT_REQUEST",
                  null,
                  ctx.actor().id(),
                  why,
                  now);
          ErasureRow row =
              repository.erasures(500).stream()
                  .filter(r -> r.erasureId().equals(erasureId))
                  .findFirst()
                  .orElseThrow();
          scope
              .detail("erasureId", erasureId.toString())
              .detail("subjectsRequested", ids.size())
              .detail("subjectsErased", row.subjectsErased())
              .detail("populationRowsRemoved", row.populationRowsRemoved())
              .detail("evidenceItemsPurged", purgeOriginals ? holders.size() : 0);
          return view(row);
        });
  }

  public List<ErasureView> list(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_ERASURE_READ);
          return repository.erasures(Math.min(Math.max(limit, 1), 500)).stream()
              .map(SubjectErasureService::view)
              .toList();
        });
  }

  private static ErasureView view(ErasureRow r) {
    return new ErasureView(
        r.erasureId(),
        r.kind(),
        r.evidenceId(),
        r.subjectsErased(),
        r.populationRowsRemoved(),
        r.runsAffected(),
        r.reason(),
        r.performedBy(),
        r.performedAt(),
        NOTE);
  }
}
