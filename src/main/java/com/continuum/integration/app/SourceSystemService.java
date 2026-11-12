package com.continuum.integration.app;

import com.continuum.integration.persistence.IntegrationRepository;
import com.continuum.integration.persistence.IntegrationRepository.SourceRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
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
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Registers and manages source systems. A source is bound to exactly one SYSTEM actor that holds a
 * SOURCE_SYSTEM grant for the same key, so the authority to write observed facts for a source and
 * the authority to send its events cannot drift apart. Suspending a source stops ingestion at once.
 */
@Service
public class SourceSystemService {

  private static final Pattern KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,62}$");
  private static final Set<String> KINDS = Set.of("HRIS", "IDP", "OTHER");

  public record RegisterSource(
      String key, String displayName, String kind, UUID actorId, String connectorVersion) {}

  public record SourceView(
      UUID sourceId,
      String key,
      String displayName,
      String kind,
      UUID actorId,
      String connectorVersion,
      String state) {
    static SourceView of(SourceRow r) {
      return new SourceView(
          r.sourceId(),
          r.sourceKey(),
          r.displayName(),
          r.kind(),
          r.actorId(),
          r.connectorVersion(),
          r.state());
    }
  }

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final IntegrationRepository repository;
  private final Clock clock;

  public SourceSystemService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      IntegrationRepository repository,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.clock = clock;
  }

  public SourceView register(CommandContext ctx, RegisterSource cmd) {
    return runner.execute(
        ctx,
        "integration.source.register",
        scope -> {
          authorisation.require(ctx, Action.INTEGRATION_SOURCE_MANAGE);
          if (cmd.key() == null || !KEY.matcher(cmd.key()).matches()) {
            throw new ValidationException("SOURCE_KEY_INVALID", "The source key is invalid");
          }
          if (cmd.kind() == null || !KINDS.contains(cmd.kind())) {
            throw new ValidationException("SOURCE_KIND_INVALID", "The source kind is invalid");
          }
          if (cmd.displayName() == null
              || cmd.displayName().isBlank()
              || cmd.displayName().length() > 200
              || cmd.connectorVersion() == null
              || cmd.connectorVersion().isBlank()
              || cmd.connectorVersion().length() > 64
              || cmd.actorId() == null) {
            throw new ValidationException("SOURCE_INVALID", "The source definition is invalid");
          }
          if (!repository.actorMayWriteSource(cmd.actorId(), cmd.key())) {
            throw new ValidationException(
                "SOURCE_ACTOR_NOT_AUTHORISED",
                "The actor must be a system actor holding a source-system grant for this key");
          }
          if (repository.findSourceByKey(cmd.key()).isPresent()) {
            throw new ConflictException("SOURCE_EXISTS", "A source with this key already exists");
          }
          UUID id = UUID.randomUUID();
          var now = TimeSupport.now(clock);
          repository.insertSource(
              id,
              cmd.key(),
              cmd.displayName(),
              cmd.kind(),
              cmd.actorId(),
              cmd.connectorVersion(),
              now,
              ctx.actor().id(),
              scope.commandId());
          repository.insertSourceState(
              id, "ACTIVE", null, now, ctx.actor().id(), scope.commandId());
          scope.detail("sourceId", id);
          scope.detail("sourceKey", cmd.key());
          scope.detail("kind", cmd.kind());
          return SourceView.of(repository.findSourceById(id).orElseThrow());
        });
  }

  public SourceView setState(CommandContext ctx, UUID sourceId, String state, String reason) {
    return runner.execute(
        ctx,
        "integration.source.state",
        scope -> {
          authorisation.require(ctx, Action.INTEGRATION_SOURCE_MANAGE);
          if (!"ACTIVE".equals(state) && !"SUSPENDED".equals(state)) {
            throw new ValidationException("SOURCE_STATE_INVALID", "The state is invalid");
          }
          SourceRow row =
              repository
                  .findSourceById(sourceId)
                  .orElseThrow(() -> new NotFoundException("Source not found"));
          if (row.state().equals(state)) {
            scope.outcome(AuditOutcome.DUPLICATE);
            return SourceView.of(row);
          }
          repository.insertSourceState(
              sourceId,
              state,
              reason == null ? null : reason.substring(0, Math.min(reason.length(), 500)),
              TimeSupport.now(clock),
              ctx.actor().id(),
              scope.commandId());
          scope.detail("sourceId", sourceId);
          scope.detail("state", state);
          return SourceView.of(repository.findSourceById(sourceId).orElseThrow());
        });
  }

  public List<SourceView> list(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INTEGRATION_SOURCE_READ);
          return repository.listSources().stream().map(SourceView::of).toList();
        });
  }
}
