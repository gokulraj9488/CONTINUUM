package com.continuum.memory.resolution;

import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.memory.resolution.ResolutionRepository.MatchRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Human review of proposed identity matches. A confirmation records an ASSERTED relationship
 * attributed to the deciding person, so by basis precedence it can never pose as an observation. A
 * rejection records the decision only. Each match is decided once.
 */
@Service
public class EntityMatchService {

  public record MatchView(
      UUID matchId,
      UUID resolutionId,
      UUID subjectEntityId,
      UUID candidateEntityId,
      String relationship,
      String ruleKey,
      int score,
      String classification,
      String decision) {
    static MatchView of(MatchRow r) {
      return new MatchView(
          r.matchId(),
          r.resolutionId(),
          r.subjectEntityId(),
          r.candidateEntityId(),
          r.relationship(),
          r.ruleKey(),
          r.score(),
          r.classification(),
          r.decision());
    }
  }

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final ResolutionRepository repository;
  private final FactCommandService facts;
  private final com.continuum.platform.outbox.OutboxPublisher outbox;
  private final Clock clock;

  public EntityMatchService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      ResolutionRepository repository,
      FactCommandService facts,
      com.continuum.platform.outbox.OutboxPublisher outbox,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.facts = facts;
    this.outbox = outbox;
    this.clock = clock;
  }

  public List<MatchView> pending(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.MATCH_READ);
          return repository.pendingReviews(Math.max(1, Math.min(limit, 500))).stream()
              .map(MatchView::of)
              .toList();
        });
  }

  public MatchView decide(CommandContext ctx, UUID matchId, String decision, String reason) {
    return runner.execute(
        ctx,
        "memory.match.decide",
        scope -> {
          authorisation.require(ctx, Action.MATCH_DECIDE);
          if (!"CONFIRMED".equals(decision) && !"REJECTED".equals(decision)) {
            throw new ValidationException("DECISION_INVALID", "The decision is invalid");
          }
          MatchRow match =
              repository
                  .findMatch(matchId)
                  .orElseThrow(() -> new NotFoundException("Match not found"));
          if (match.decision() != null) {
            throw new ConflictException("MATCH_DECIDED", "This match was already decided");
          }
          if (match.candidateEntityId() == null
              || "EXACT".equals(match.classification())
              || "NONE".equals(match.classification())) {
            throw new ValidationException("MATCH_NOT_REVIEWABLE", "This match is not reviewable");
          }
          UUID factId = null;
          var now = TimeSupport.now(clock);
          if ("CONFIRMED".equals(decision)) {
            // The candidate is the holder, the subject is the account: candidate -holds-> subject.
            factId =
                facts
                    .recordWithinCommand(
                        ctx,
                        new RecordFactCommand(
                            match.candidateEntityId(),
                            match.relationship(),
                            match.subjectEntityId(),
                            null,
                            match.recordedAt(),
                            null,
                            Basis.ASSERTED,
                            Confidence.HIGH,
                            TimePrecision.INSTANT,
                            null,
                            null,
                            "match-" + matchId,
                            List.of(),
                            List.of()),
                        scope)
                    .factId();
          }
          repository.insertDecision(
              matchId,
              decision,
              ctx.actor().id(),
              reason == null ? null : reason.substring(0, Math.min(reason.length(), 500)),
              factId,
              now,
              scope.commandId());
          outbox.publish(
              ctx,
              "entity.match",
              matchId.toString(),
              "memory.match.decided",
              match.subjectEntityId().toString(),
              java.util.Map.of(
                  "matchId",
                  matchId.toString(),
                  "subjectEntityId",
                  match.subjectEntityId().toString()));
          scope.detail("matchId", matchId);
          scope.detail("decision", decision);
          scope.detail("classification", match.classification());
          return MatchView.of(repository.findMatch(matchId).orElseThrow());
        });
  }
}
