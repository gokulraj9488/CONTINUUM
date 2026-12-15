package com.continuum.investigation.app;

import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.FindingQueryService.FindingDetail;
import com.continuum.intelligence.app.FindingQueryService.VersionView;
import com.continuum.investigation.app.InvestigationViews.EventView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.NotificationView;
import com.continuum.investigation.app.InvestigationViews.SummaryView;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.InvestigationRow;
import com.continuum.investigation.persistence.InvestigationRepository.VersionRow;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Investigations: creation from a finding, ownership, scope and hypothesis, the first transition,
 * human reopening, and the read side (current and as of an instant). Every change is a command with
 * exactly one audit record, and every change is a new insert-only row.
 */
@Service
public class InvestigationService {

  /**
   * From a finding (everything else optional), or manually without one (FR-I-01): then the title is
   * required and the scope, owner, hypothesis and priority (default MEDIUM) are as given.
   */
  public record CreateCommand(
      UUID findingId,
      String title,
      UUID ownerId,
      List<UUID> scopeEntityIds,
      String hypothesis,
      String priority) {}

  /**
   * A change of owner, scope or hypothesis; null fields keep their current value. {@code
   * expectedVersion}, when given, is the {@code detailsVersion} the person's change was based on:
   * if the details changed since, the command is refused (DETAILS_VERSION_CONFLICT) instead of
   * silently replacing someone else's change (reviewer finding D12). It is optional so that
   * existing clients keep working; the console always sends it.
   */
  public record DetailsCommand(
      UUID ownerId, List<UUID> scopeEntityIds, String hypothesis, Integer expectedVersion) {
    public DetailsCommand(UUID ownerId, List<UUID> scopeEntityIds, String hypothesis) {
      this(ownerId, scopeEntityIds, hypothesis, null);
    }
  }

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final FindingQueryService findings;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;

  public InvestigationService(
      InvestigationRepository repository,
      InvestigationSupport support,
      FindingQueryService findings,
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation) {
    this.repository = repository;
    this.support = support;
    this.findings = findings;
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
  }

  /**
   * Creates an investigation from a finding, owned and scoped, in state OPEN (it passes through
   * PROPOSED when the owner is assigned). A finding belongs to at most one investigation: asking
   * again returns the existing one and creates nothing (AC-11).
   */
  public InvestigationView create(CommandContext ctx, CreateCommand cmd) {
    if (cmd == null) {
      throw new ValidationException("BODY_REQUIRED", "A request body is required");
    }
    if (cmd.findingId() == null) {
      return createManually(ctx, cmd);
    }
    return runner.execute(
        ctx,
        "investigation.create",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_CREATE);
          scope.detail("findingId", cmd.findingId());
          FindingDetail finding = findings.getWithinCommand(ctx, cmd.findingId());
          Optional<UUID> existing = repository.investigationOfFinding(cmd.findingId());
          if (existing.isPresent()) {
            scope.detail("investigationId", existing.get());
            scope.detail("alreadyExisted", true);
            scope.outcome(AuditOutcome.DUPLICATE);
            return support.view(existing.get(), null, true);
          }
          VersionView latest = finding.versions().get(finding.versions().size() - 1);
          UUID id = UUID.randomUUID();
          UUID owner = cmd.ownerId() != null ? cmd.ownerId() : ctx.actor().id();
          String priority = cmd.priority() != null ? cmd.priority() : latest.severity();
          requirePriority(priority);
          String title =
              cmd.title() != null && !cmd.title().isBlank()
                  ? cmd.title()
                  : "Investigation of " + finding.summary().findingType();
          List<UUID> scopeIds = cmd.scopeEntityIds() != null ? cmd.scopeEntityIds() : List.of();
          if (scopeIds.isEmpty()) {
            Set<UUID> defaults = new LinkedHashSet<>();
            defaults.add(finding.summary().rootEntityId());
            defaults.addAll(latest.affectedEntityIds());
            scopeIds = new ArrayList<>(defaults);
          }
          var now = support.now();
          repository.insertInvestigation(
              id, title, priority, ctx.actor().id(), now, scope.commandId());
          repository.insertVersion(
              id, 1, owner, scopeIds, cmd.hypothesis(), ctx.actor().id(), now, scope.commandId());
          repository.linkFinding(id, cmd.findingId(), ctx.actor().id(), now, scope.commandId());
          repository.insertState(
              id,
              InvestigationState.PROPOSED.name(),
              null,
              null,
              ctx.actor().id(),
              now,
              scope.commandId());
          support.event(ctx, scope, id, "CREATED", Map.of("findingId", cmd.findingId().toString()));
          support.event(ctx, scope, id, "OWNER_ASSIGNED", Map.of("ownerId", owner.toString()));
          support.transition(ctx, scope, id, InvestigationState.OPEN, null, "owner assigned");
          scope.detail("investigationId", id);
          scope.detail("ownerId", owner);
          return support.view(id, null, false);
        });
  }

  /**
   * FR-I-01: an investigation opened by a person without a finding (for example from an audit
   * observation or a tip-off). Same lifecycle, authorisation, versions, events and audit as one
   * opened from a finding; findings can be linked to it later ({@link #linkFinding}).
   */
  private InvestigationView createManually(CommandContext ctx, CreateCommand cmd) {
    String title = cmd.title() == null ? "" : cmd.title().strip();
    if (title.isEmpty() || title.length() > 200) {
      throw new ValidationException(
          "TITLE_REQUIRED", "An investigation opened without a finding needs a title (1-200)");
    }
    if (cmd.hypothesis() != null && cmd.hypothesis().length() > 4000) {
      throw new ValidationException("HYPOTHESIS_TOO_LONG", "The hypothesis is too long");
    }
    List<UUID> scopeIds = cmd.scopeEntityIds() == null ? List.of() : cmd.scopeEntityIds();
    if (scopeIds.size() > 100 || scopeIds.stream().anyMatch(java.util.Objects::isNull)) {
      throw new ValidationException("SCOPE_INVALID", "At most 100 scope entities, none empty");
    }
    return runner.execute(
        ctx,
        "investigation.create",
        scope -> {
          scope.detail("manual", true);
          UUID id =
              open(
                  ctx,
                  scope,
                  title,
                  cmd.ownerId(),
                  new ArrayList<>(new LinkedHashSet<>(scopeIds)),
                  cmd.hypothesis(),
                  cmd.priority() != null ? cmd.priority() : "MEDIUM",
                  Map.of("origin", "MANUAL"));
          scope.detail("ownerId", support.currentVersion(id).ownerId());
          return support.view(id, null, false);
        });
  }

  /**
   * Links a further finding to an open investigation (FR-I-01: "from one or more findings"). A
   * finding belongs to at most one investigation: linking it again to the same one changes nothing;
   * a finding already in another investigation is refused.
   */
  public InvestigationView linkFinding(CommandContext ctx, UUID id, UUID findingId) {
    if (findingId == null) {
      throw new ValidationException("FINDING_REQUIRED", "findingId is required");
    }
    return runner.execute(
        ctx,
        "investigation.finding.link",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_UPDATE);
          scope.detail("investigationId", id);
          scope.detail("findingId", findingId);
          support.requireInvestigation(id);
          if (support.currentState(id) == InvestigationState.CLOSED) {
            throw new ConflictException(
                "INVESTIGATION_CLOSED",
                "A closed investigation must be reopened before it is changed");
          }
          findings.getWithinCommand(ctx, findingId);
          Optional<UUID> existing = repository.investigationOfFinding(findingId);
          if (existing.isPresent()) {
            if (existing.get().equals(id)) {
              scope.detail("alreadyLinked", true);
              scope.outcome(AuditOutcome.DUPLICATE);
              return support.view(id, null, false);
            }
            throw new ConflictException(
                "FINDING_ALREADY_INVESTIGATED",
                "This finding already belongs to another investigation");
          }
          repository.linkFinding(id, findingId, ctx.actor().id(), support.now(), scope.commandId());
          support.event(
              ctx, scope, id, "FINDING_LINKED", Map.of("findingId", findingId.toString()));
          return support.view(id, null, false);
        });
  }

  /**
   * A case opened by another module's source (AP-3: an assurance finding) rather than by a finding
   * of the intelligence module. The investigation keeps the same lifecycle, versions, events and
   * history; {@code source} is the provenance recorded on its CREATED event (identifiers and codes
   * only).
   */
  public record SourceCommand(
      String title, UUID ownerId, String hypothesis, String priority, Map<String, Object> source) {}

  /**
   * Opens an investigation inside the caller's command: the caller's module records its own link in
   * the same transaction. Returns the new investigation's id.
   */
  public UUID openFromSourceWithinCommand(
      CommandContext ctx, CommandScope scope, SourceCommand cmd) {
    if (cmd.title() == null || cmd.title().isBlank()) {
      throw new ValidationException("TITLE_REQUIRED", "title is required");
    }
    return open(
        ctx,
        scope,
        cmd.title(),
        cmd.ownerId(),
        List.of(),
        cmd.hypothesis(),
        cmd.priority() != null ? cmd.priority() : "MEDIUM",
        cmd.source());
  }

  private UUID open(
      CommandContext ctx,
      CommandScope scope,
      String title,
      UUID ownerId,
      List<UUID> scopeIds,
      String hypothesis,
      String priority,
      Map<String, Object> source) {
    authorisation.require(ctx, Action.INVESTIGATION_CREATE);
    requirePriority(priority);
    UUID id = UUID.randomUUID();
    UUID owner = ownerId != null ? ownerId : ctx.actor().id();
    var now = support.now();
    repository.insertInvestigation(id, title, priority, ctx.actor().id(), now, scope.commandId());
    repository.insertVersion(
        id, 1, owner, scopeIds, hypothesis, ctx.actor().id(), now, scope.commandId());
    repository.insertState(
        id,
        InvestigationState.PROPOSED.name(),
        null,
        null,
        ctx.actor().id(),
        now,
        scope.commandId());
    support.event(ctx, scope, id, "CREATED", source == null ? Map.of() : source);
    support.event(ctx, scope, id, "OWNER_ASSIGNED", Map.of("ownerId", owner.toString()));
    support.transition(ctx, scope, id, InvestigationState.OPEN, null, "owner assigned");
    scope.detail("investigationId", id);
    return id;
  }

  /**
   * Appends a provenance entry to an existing investigation's timeline, inside the caller's
   * command.
   */
  public void noteSourceEventWithinCommand(
      CommandContext ctx,
      CommandScope scope,
      UUID investigationId,
      String kind,
      Map<String, Object> details) {
    authorisation.require(ctx, Action.INVESTIGATION_UPDATE);
    repository
        .findInvestigation(investigationId)
        .orElseThrow(
            () -> new com.continuum.platform.error.NotFoundException("Investigation not found"));
    support.event(ctx, scope, investigationId, kind, details);
  }

  private static void requirePriority(String priority) {
    if (!Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL").contains(priority)) {
      throw new ValidationException(
          "PRIORITY_INVALID", "priority must be LOW, MEDIUM, HIGH or CRITICAL");
    }
  }

  /** Changes the owner, scope or hypothesis (a new version; the earlier versions stay). */
  public InvestigationView updateDetails(CommandContext ctx, UUID id, DetailsCommand cmd) {
    return runner.execute(
        ctx,
        "investigation.update",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_UPDATE);
          scope.detail("investigationId", id);
          support.requireInvestigation(id);
          if (support.currentState(id) == InvestigationState.CLOSED) {
            throw new ConflictException(
                "INVESTIGATION_CLOSED",
                "A closed investigation must be reopened before it is changed");
          }
          VersionRow current = support.currentVersion(id);
          if (cmd.expectedVersion() != null && cmd.expectedVersion() != current.version()) {
            throw new ConflictException(
                "DETAILS_VERSION_CONFLICT",
                "The investigation's details changed since you loaded them; reload and apply your change again");
          }
          UUID owner = cmd.ownerId() != null ? cmd.ownerId() : current.ownerId();
          List<UUID> scopeIds =
              cmd.scopeEntityIds() != null ? cmd.scopeEntityIds() : current.scopeEntityIds();
          String hypothesis = cmd.hypothesis() != null ? cmd.hypothesis() : current.hypothesis();
          try {
            repository.insertVersion(
                id,
                current.version() + 1,
                owner,
                scopeIds,
                hypothesis,
                ctx.actor().id(),
                support.now(),
                scope.commandId());
          } catch (org.springframework.dao.DuplicateKeyException raced) {
            // Two changes based on the same version at the same moment: the second is refused.
            throw new ConflictException(
                "DETAILS_VERSION_CONFLICT",
                "The investigation's details changed since you loaded them; reload and apply your change again");
          }
          Map<String, Object> payload = new LinkedHashMap<>();
          payload.put("version", current.version() + 1);
          if (cmd.ownerId() != null && !cmd.ownerId().equals(current.ownerId())) {
            payload.put("ownerId", owner.toString());
          }
          support.event(ctx, scope, id, "DETAILS_CHANGED", payload);
          return support.view(id, null, false);
        });
  }

  /** OPEN to INVESTIGATING: analysis started. */
  public InvestigationView start(CommandContext ctx, UUID id) {
    return runner.execute(
        ctx,
        "investigation.start",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_UPDATE);
          scope.detail("investigationId", id);
          support.requireInvestigation(id);
          support.transition(
              ctx, scope, id, InvestigationState.INVESTIGATING, null, "analysis started");
          return support.view(id, null, false);
        });
  }

  /** CLOSED to OPEN by an authorised person; the earlier closure stays in the history. */
  public InvestigationView reopen(CommandContext ctx, UUID id, String reason) {
    if (reason == null || reason.isBlank()) {
      throw new ValidationException("REASON_REQUIRED", "A reason is required to reopen");
    }
    return runner.execute(
        ctx,
        "investigation.reopen",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_REOPEN);
          scope.detail("investigationId", id);
          support.requireInvestigation(id);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new com.continuum.platform.error.AuthorisationDeniedException(
                Action.INVESTIGATION_REOPEN.code(), "Only a person may reopen by decision");
          }
          support.transition(ctx, scope, id, InvestigationState.OPEN, null, reason);
          support.event(ctx, scope, id, "REOPENED_BY_PERSON", Map.of());
          return support.view(id, null, false);
        });
  }

  // ------------------------------------------------------------------ reads

  public InvestigationView get(CommandContext ctx, UUID id, Instant asOf) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_READ);
          return support.view(id, asOf, false);
        });
  }

  public List<SummaryView> list(CommandContext ctx, String state, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_READ);
          List<SummaryView> out = new ArrayList<>();
          for (InvestigationRow i :
              repository.listInvestigations(state, Math.max(1, Math.min(limit, 500)))) {
            var s = repository.latestState(i.investigationId()).orElseThrow();
            out.add(
                new SummaryView(
                    i.investigationId(),
                    i.title(),
                    i.priority(),
                    s.state(),
                    support.currentVersion(i.investigationId()).ownerId()));
          }
          return out;
        });
  }

  public List<EventView> timeline(CommandContext ctx, UUID id, Instant asOf) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_READ);
          support.requireInvestigation(id);
          return repository.events(id, asOf).stream()
              .map(
                  e ->
                      new EventView(
                          e.seq(),
                          e.kind(),
                          e.actorId(),
                          e.recordedAt(),
                          support.tree(e.payloadJson())))
              .toList();
        });
  }

  /** Notifications addressed to the caller. */
  public List<NotificationView> myNotifications(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_READ);
          return repository
              .notificationsFor(ctx.actor().id(), Math.max(1, Math.min(limit, 200)))
              .stream()
              .map(
                  n ->
                      new NotificationView(
                          n.seq(),
                          n.kind(),
                          n.investigationId(),
                          n.subjectId(),
                          support.tree(n.detailJson()),
                          n.createdAt()))
              .toList();
        });
  }
}
