package com.continuum.assurance.app;

import com.continuum.assurance.AssuranceProperties;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.FetchRow;
import com.continuum.assurance.persistence.AssuranceRepository.ScheduleRow;
import com.continuum.assurance.persistence.AssuranceRepository.SourceConfigRow;
import com.continuum.assurance.source.EntraProperties;
import com.continuum.assurance.source.SnapshotSource;
import com.continuum.assurance.source.SnapshotSource.Credentials;
import com.continuum.assurance.source.SnapshotSource.FailureClass;
import com.continuum.assurance.source.SnapshotSource.FetchResult;
import com.continuum.assurance.source.SyncSchedule;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Live snapshot sources (AP-3 M4, ADR-032). A synchronisation reads a complete population from the
 * source, hands it to the existing import path ({@link PopulationService}: hashing, provenance,
 * validation, tokenisation, retention, audit), and records what happened. A failed, throttled-out
 * or incomplete read records a failure and produces no snapshot. The connection holds only a secret
 * <em>reference</em>; the secret is resolved through {@link SecretProvider} for the one fetch and
 * is never stored, logged or returned. No network call is made inside a database transaction.
 */
@Service
public class SnapshotSourceService {

  private static final Pattern GUID =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final Pattern REF = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,99}$");

  public record ConfigCommand(String directoryId, String clientId, String secretRef) {}

  public record ConfigView(
      String sourceKey,
      String directoryId,
      String clientId,
      String secretRef,
      UUID configuredBy,
      Instant configuredAt) {}

  public record FetchView(
      UUID fetchId,
      String sourceKey,
      String status,
      String failureClass,
      String message,
      int pages,
      int users,
      int roles,
      int attempts,
      int invalidRecords,
      int duplicates,
      UUID snapshotId,
      Boolean snapshotUsable,
      Instant startedAt,
      Instant completedAt,
      UUID requestedBy,
      String triggerKind) {}

  public record SourceStatus(
      String sourceKey,
      boolean enabledByDeployment,
      ConfigView configuration,
      String health,
      Instant lastSuccessAt,
      UUID lastSnapshotId,
      Instant lastFailureAt,
      String lastFailureClass,
      int consecutiveFailures,
      Long lagSeconds,
      String note,
      Integer scheduleIntervalHours,
      String scheduleState,
      Instant nextDueAt) {}

  public static final String ENTRA = "entra-id";

  private final AssuranceRepository repository;
  private final PopulationService populations;
  private final Map<String, SnapshotSource> sources;
  private final EntraProperties entra;
  private final AssuranceProperties assurance;
  private final SecretProvider secrets;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;
  private final com.continuum.platform.tenancy.AdvisoryLocks locks;
  private final Set<String> running = ConcurrentHashMap.newKeySet();

  public SnapshotSourceService(
      AssuranceRepository repository,
      PopulationService populations,
      List<SnapshotSource> sources,
      EntraProperties entra,
      AssuranceProperties assurance,
      SecretProvider secrets,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock,
      com.continuum.platform.tenancy.AdvisoryLocks locks) {
    this.locks = locks;
    this.repository = repository;
    this.populations = populations;
    this.sources =
        sources.stream().collect(Collectors.toMap(SnapshotSource::key, Function.identity()));
    this.entra = entra;
    this.assurance = assurance;
    this.secrets = secrets;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
  }

  // ------------------------------------------------------------------------------ configuration

  public ConfigView configure(CommandContext ctx, ConfigCommand cmd) {
    if (cmd == null
        || cmd.directoryId() == null
        || !GUID.matcher(cmd.directoryId()).matches()
        || cmd.clientId() == null
        || !GUID.matcher(cmd.clientId()).matches()) {
      throw new ValidationException(
          "SOURCE_CONFIG_INVALID", "directoryId and clientId must be directory GUIDs");
    }
    if (cmd.secretRef() == null || !REF.matcher(cmd.secretRef()).matches()) {
      throw new ValidationException(
          "SOURCE_SECRET_REF_INVALID", "secretRef is not a valid reference name");
    }
    return runner.execute(
        ctx,
        "assurance.source.configure",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_SOURCE_MANAGE);
          if (secrets.current(cmd.secretRef()).isEmpty()) {
            throw new ValidationException(
                "SOURCE_SECRET_UNAVAILABLE",
                "The secret reference is not available to this deployment");
          }
          SourceConfigRow row =
              new SourceConfigRow(
                  UUID.randomUUID(),
                  ENTRA,
                  cmd.directoryId().toLowerCase(java.util.Locale.ROOT),
                  cmd.clientId().toLowerCase(java.util.Locale.ROOT),
                  cmd.secretRef(),
                  ctx.actor().id(),
                  clock.instant());
          repository.insertSourceConfig(row);
          scope.detail("source", ENTRA).detail("directoryId", row.directoryId());
          return configView(row);
        });
  }

  // ----------------------------------------------------------------------------------- status

  public List<SourceStatus> status(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_SOURCE_READ);
          return List.of(statusOf(ENTRA));
        });
  }

  private SourceStatus statusOf(String key) {
    Optional<SourceConfigRow> cfg = repository.latestSourceConfig(key);
    List<FetchRow> recent = repository.recentFetches(key, 50);
    FetchRow lastOk =
        recent.stream().filter(f -> "SUCCEEDED".equals(f.status())).findFirst().orElse(null);
    FetchRow lastBad =
        recent.stream().filter(f -> "FAILED".equals(f.status())).findFirst().orElse(null);
    int consecutive = 0;
    for (FetchRow f : recent) {
      if ("FAILED".equals(f.status())) {
        consecutive++;
      } else {
        break;
      }
    }
    ScheduleRow schedule = repository.latestSchedule(key).orElse(null);
    SyncSchedule.Decision decision =
        SyncSchedule.decide(
            schedule == null ? null : schedule.intervalHours(),
            schedule == null ? null : schedule.setAt(),
            cfg.isPresent(),
            recent.isEmpty() ? null : recent.get(0).completedAt(),
            consecutive,
            clock.instant());
    Long lag =
        lastOk == null ? null : Duration.between(lastOk.completedAt(), clock.instant()).toSeconds();
    String health;
    String note;
    if (!entra.enabled()) {
      health = "DISABLED";
      note = "The Entra source is switched off for this deployment.";
    } else if (cfg.isEmpty()) {
      health = "NOT_CONFIGURED";
      note = "No directory is configured for this tenant.";
    } else if (recent.isEmpty()) {
      health = "NEVER_SYNCED";
      note = "Configured, but never synchronised.";
    } else if (consecutive > 0) {
      health = "FAILING";
      note = "The most recent synchronisation failed; no snapshot was produced from it.";
    } else if (lag != null && lag > Duration.ofDays(assurance.identityMaxAgeDays()).toSeconds()) {
      health = "LAGGING";
      note = "The last successful synchronisation is older than the identity freshness policy.";
    } else {
      health = "HEALTHY";
      note = "The last synchronisation completed and produced a snapshot.";
    }
    return new SourceStatus(
        key,
        entra.enabled(),
        cfg.map(SnapshotSourceService::configView).orElse(null),
        health,
        lastOk == null ? null : lastOk.completedAt(),
        lastOk == null ? null : lastOk.snapshotId(),
        lastBad == null ? null : lastBad.completedAt(),
        lastBad == null ? null : lastBad.failureClass(),
        consecutive,
        lag,
        note,
        schedule == null ? null : schedule.intervalHours(),
        decision.state().name(),
        decision.nextDueAt());
  }

  public List<FetchView> fetches(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_SOURCE_READ);
          return repository.recentFetches(ENTRA, Math.min(Math.max(limit, 1), 200)).stream()
              .map(f -> fetchView(f, null))
              .toList();
        });
  }

  // -------------------------------------------------------------------------------------- sync

  /** Synchronises now (a person asks). */
  public FetchView sync(CommandContext ctx) {
    return runSync(ctx, "MANUAL");
  }

  // ---------------------------------------------------------------------------------- schedule

  /** Sets how often the source is synchronised: 0 (off), 1, 6, 12 or 24 hours. Off by default. */
  public SourceStatus setSchedule(CommandContext ctx, int intervalHours) {
    if (!Set.of(0, 1, 6, 12, 24).contains(intervalHours)) {
      throw new ValidationException(
          "SCHEDULE_INVALID", "intervalHours must be 0 (off), 1, 6, 12 or 24");
    }
    runner.execute(
        ctx,
        "assurance.source.schedule",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_SOURCE_MANAGE);
          if (intervalHours > 0 && repository.latestSourceConfig(ENTRA).isEmpty()) {
            throw new ConflictException(
                "SOURCE_NOT_CONFIGURED", "Configure the directory before scheduling");
          }
          repository.insertSchedule(
              new ScheduleRow(
                  UUID.randomUUID(), ENTRA, intervalHours, ctx.actor().id(), clock.instant()));
          scope.detail("source", ENTRA).detail("intervalHours", intervalHours);
          return null;
        });
    return status(ctx).get(0);
  }

  /** What the scheduler did for one tenant. */
  public enum ScheduledOutcome {
    NOT_DUE,
    SYNCED,
    FAILED,
    BUSY
  }

  /**
   * One scheduled step for one tenant, as that tenant's system actor: reads the tenant's schedule
   * in its own tenant transaction and, if a synchronisation is due, runs the same path as a manual
   * one (so every guarantee of it applies). The failure of one tenant is the caller's to contain.
   */
  public ScheduledOutcome syncIfDue(
      UUID tenantId, java.util.function.Supplier<CommandContext> system) {
    if (!entra.enabled()) {
      return ScheduledOutcome.NOT_DUE;
    }
    // A lock held for the whole step stops a second API instance from running the same tenant at
    // the
    // same time (the in-process guard in runSync covers one instance only).
    return locks
        .tryWith("entra-sync/" + tenantId, () -> dueAndRun(tenantId, system))
        .orElse(ScheduledOutcome.BUSY);
  }

  private ScheduledOutcome dueAndRun(
      UUID tenantId, java.util.function.Supplier<CommandContext> system) {
    if (!entra.enabled()) {
      return ScheduledOutcome.NOT_DUE;
    }
    SyncSchedule.Decision decision =
        transactions.executeReadOnly(
            tenantId,
            () -> {
              ScheduleRow schedule = repository.latestSchedule(ENTRA).orElse(null);
              List<FetchRow> recent = repository.recentFetches(ENTRA, 50);
              int consecutive = 0;
              for (FetchRow f : recent) {
                if (!"FAILED".equals(f.status())) {
                  break;
                }
                consecutive++;
              }
              return SyncSchedule.decide(
                  schedule == null ? null : schedule.intervalHours(),
                  schedule == null ? null : schedule.setAt(),
                  repository.latestSourceConfig(ENTRA).isPresent(),
                  recent.isEmpty() ? null : recent.get(0).completedAt(),
                  consecutive,
                  clock.instant());
            });
    if (decision.state() != SyncSchedule.State.DUE) {
      return ScheduledOutcome.NOT_DUE;
    }
    try {
      FetchView v = runSync(system.get(), "SCHEDULED");
      return "SUCCEEDED".equals(v.status()) ? ScheduledOutcome.SYNCED : ScheduledOutcome.FAILED;
    } catch (ConflictException e) {
      if ("SYNC_IN_PROGRESS".equals(e.code())) {
        return ScheduledOutcome.BUSY;
      }
      throw e;
    }
  }

  // -------------------------------------------------------------------------------------- sync

  private FetchView runSync(CommandContext ctx, String trigger) {
    SnapshotSource source = sources.get(ENTRA);
    SourceConfigRow cfg =
        transactions.executeReadOnly(
            ctx.tenantId(),
            () -> {
              authorisation.require(ctx, Action.ASSURANCE_SOURCE_SYNC);
              if (!entra.enabled()) {
                throw new ConflictException(
                    "CONNECTOR_DISABLED", "The Entra source is switched off for this deployment");
              }
              return repository
                  .latestSourceConfig(ENTRA)
                  .orElseThrow(
                      () ->
                          new ConflictException(
                              "SOURCE_NOT_CONFIGURED",
                              "No directory is configured for this tenant"));
            });
    String lock = ctx.tenantId() + "/" + ENTRA;
    if (!running.add(lock)) {
      throw new ConflictException("SYNC_IN_PROGRESS", "A synchronisation is already running");
    }
    try {
      Instant started = clock.instant();
      FetchResult result;
      Optional<SecretVersion> secret = secrets.current(cfg.secretRef());
      if (secret.isEmpty()) {
        // Fail closed: no secret, no request.
        result =
            FetchResult.failed(
                FailureClass.AUTH_FAILED,
                "The connection's secret is not available",
                new SnapshotSource.Stats(0, 0, 0, 0, 0, 0));
      } else {
        result =
            source.fetch(new Credentials(cfg.directoryId(), cfg.clientId(), secret.get().value()));
      }
      Instant completed = clock.instant();

      UUID snapshotId = null;
      Boolean usable = null;
      FailureClass failure = result.failure();
      String message = result.message();
      if (result.complete()) {
        try {
          PopulationService.SnapshotView snap =
              populations.importSnapshot(
                  ctx,
                  new PopulationService.ImportCommand(
                      source.kind(),
                      "entra-id/" + cfg.directoryId() + "/" + completed.toEpochMilli(),
                      source.key(),
                      completed,
                      null,
                      result.content()));
          snapshotId = snap.snapshotId();
          usable = snap.usableForAssurance();
        } catch (RuntimeException e) {
          failure = FailureClass.INVALID_DATA;
          message = "The population could not be imported";
        }
      }
      return record(ctx, result, failure, message, snapshotId, usable, started, completed, trigger);
    } finally {
      running.remove(lock);
    }
  }

  private FetchView record(
      CommandContext ctx,
      FetchResult r,
      FailureClass failure,
      String message,
      UUID snapshotId,
      Boolean usable,
      Instant started,
      Instant completed,
      String trigger) {
    return runner.execute(
        ctx,
        "assurance.source.sync",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_SOURCE_SYNC);
          boolean ok = failure == null && snapshotId != null;
          FetchRow row =
              new FetchRow(
                  UUID.randomUUID(),
                  ENTRA,
                  ok ? "SUCCEEDED" : "FAILED",
                  ok ? null : (failure == null ? FailureClass.UNEXPECTED_RESPONSE : failure).name(),
                  ok ? "Complete population imported as a snapshot" : message,
                  r.stats().pages(),
                  r.stats().users(),
                  r.stats().roles(),
                  r.stats().attempts(),
                  r.stats().invalid(),
                  r.stats().duplicates(),
                  ok ? snapshotId : null,
                  started,
                  completed,
                  ctx.actor().id(),
                  trigger);
          repository.insertFetch(row);
          scope
              .detail("source", ENTRA)
              .detail("status", row.status())
              .detail("failureClass", row.failureClass() == null ? "NONE" : row.failureClass())
              .detail("users", row.users())
              .detail("attempts", row.attempts());
          return fetchView(row, usable);
        });
  }

  private static ConfigView configView(SourceConfigRow r) {
    return new ConfigView(
        r.sourceKey(),
        r.directoryId(),
        r.clientId(),
        r.secretRef(),
        r.configuredBy(),
        r.configuredAt());
  }

  private static FetchView fetchView(FetchRow f, Boolean usable) {
    return new FetchView(
        f.fetchId(),
        f.sourceKey(),
        f.status(),
        f.failureClass(),
        f.message(),
        f.pages(),
        f.users(),
        f.roles(),
        f.attempts(),
        f.invalidRecords(),
        f.duplicates(),
        f.snapshotId(),
        usable,
        f.startedAt(),
        f.completedAt(),
        f.requestedBy(),
        f.triggerKind());
  }
}
