package com.continuum.investigation.app;

import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Read-only accessors of the investigation record for a caller that already runs inside a tenant
 * transaction (AI enrichment). This class has no write path: it cannot create, transition, claim,
 * approve, verify or close anything.
 */
@Service
public class InvestigationReadService {

  /** How an earlier finding's investigation went, for similar-case retrieval. */
  public record CaseOutcome(
      UUID findingId,
      UUID investigationId,
      String state,
      String outcome,
      Instant openedAt,
      Instant lastStateAt) {}

  private final AuthorisationService authorisation;
  private final InvestigationRepository repository;
  private final InvestigationSupport support;

  public InvestigationReadService(
      AuthorisationService authorisation,
      InvestigationRepository repository,
      InvestigationSupport support) {
    this.authorisation = authorisation;
    this.repository = repository;
    this.support = support;
  }

  /** The current view of an investigation. */
  public InvestigationView viewWithinCommand(CommandContext ctx, UUID investigationId) {
    authorisation.require(ctx, Action.INVESTIGATION_READ);
    return support.view(investigationId, null, false);
  }

  /** The investigation a finding belongs to, if any, with its state and outcome. */
  public Optional<CaseOutcome> caseOfFindingWithinCommand(CommandContext ctx, UUID findingId) {
    authorisation.require(ctx, Action.INVESTIGATION_READ);
    return repository
        .investigationOfFinding(findingId)
        .map(
            id -> {
              InvestigationView v = support.view(id, null, false);
              Instant last =
                  repository.latestState(id).map(s -> s.recordedAt()).orElse(v.createdAt());
              return new CaseOutcome(findingId, id, v.state(), v.outcome(), v.createdAt(), last);
            });
  }
}
