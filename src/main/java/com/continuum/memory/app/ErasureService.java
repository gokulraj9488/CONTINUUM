package com.continuum.memory.app;

import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.ErasureRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Controlled personal-data erasure (WP10). Explicitly authorised (privacy_admin only), audited as
 * one command, and executed by a narrowly scoped database function. The reason and legal-basis
 * reference are stored in the insert-only erasure request. The audit record holds identifiers and
 * counts only, never the erased content.
 *
 * <p>Limits (documented in PHASE2_SECURITY_REVIEW.md): erasure clears content in the live tables.
 * It does not reach backups, WAL archives, replicas, tuples awaiting vacuum, application logs or
 * external systems.
 */
@Service
public class ErasureService {

  public record ErasureOutcome(
      UUID requestId, int entitiesInScope, int factsCleared, int evidenceCleared) {}

  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final ErasureRepository erasures;
  private final Clock clock;
  private final java.util.List<com.continuum.memory.domain.ErasureParticipant> participants;

  public ErasureService(
      CommandRunner runner,
      AuthorisationService authorisation,
      EntityRepository entities,
      ErasureRepository erasures,
      Clock clock,
      java.util.List<com.continuum.memory.domain.ErasureParticipant> participants) {
    this.runner = runner;
    this.authorisation = authorisation;
    this.entities = entities;
    this.erasures = erasures;
    this.clock = clock;
    this.participants = java.util.List.copyOf(participants);
  }

  public ErasureOutcome erase(
      CommandContext ctx, UUID subjectEntityId, String reason, String legalBasisReference) {
    return runner.execute(
        ctx,
        "memory.erasure.execute",
        scope -> {
          authorisation.require(ctx, Action.ERASURE_EXECUTE);
          if (reason == null || reason.isBlank() || reason.length() > 1000) {
            throw new ValidationException(
                "REASON_REQUIRED", "reason is required (1 to 1000 characters)");
          }
          if (legalBasisReference == null
              || legalBasisReference.isBlank()
              || legalBasisReference.length() > 500) {
            throw new ValidationException(
                "LEGAL_BASIS_REQUIRED", "legalBasisReference is required (1 to 500 characters)");
          }
          var subject =
              entities
                  .find(subjectEntityId)
                  .orElseThrow(() -> new NotFoundException("Entity not found"));
          if (!"PERSON".equals(subject.type())) {
            throw new ValidationException(
                "SUBJECT_NOT_PERSON", "Only a PERSON can be erased as a data subject");
          }
          UUID requestId =
              erasures.insertRequest(
                  subjectEntityId,
                  ctx.actor().id(),
                  reason,
                  legalBasisReference,
                  TimeSupport.now(clock),
                  scope.commandId());
          var counts = erasures.execute(requestId);
          scope.detail("erasureRequestId", requestId);
          scope.detail("subjectEntityId", subjectEntityId);
          scope.detail("entitiesInScope", counts.entitiesInScope());
          scope.detail("factsCleared", counts.factsCleared());
          scope.detail("evidenceCleared", counts.evidenceCleared());
          for (com.continuum.memory.domain.ErasureParticipant p : participants) {
            scope.detail(p.name() + "Cleared", p.erase(requestId));
          }
          return new ErasureOutcome(
              requestId, counts.entitiesInScope(), counts.factsCleared(), counts.evidenceCleared());
        });
  }
}
