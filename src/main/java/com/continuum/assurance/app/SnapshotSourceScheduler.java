package com.continuum.assurance.app;

import com.continuum.platform.actor.ActorMembershipService;
import com.continuum.platform.tenancy.TenantDirectory;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Runs the Entra ID synchronisation on each tenant's own schedule (AP3-R5c, ADR-032).
 *
 * <p>Every tick it asks {@link TenantDirectory} for the active tenants and, for each one in turn,
 * lets {@link SnapshotSourceService#syncIfDue} read that tenant's schedule inside its own tenant
 * transaction and, if due, synchronise as the tenant's system actor. A failure of one tenant is
 * logged by class name only, counted, and never stops the others. Cycles never overlap, and a
 * database lock stops a second instance from running the same tenant at the same time.
 *
 * <p>Off unless {@code continuum.assurance.entra.scheduled-sync.enabled=true} (and the source
 * itself is enabled); every tenant's schedule is off until an administrator sets one.
 *
 * <p>Metrics: {@code continuum.assurance.sync} (tags {@code result}, {@code trigger=SCHEDULED}).
 */
@Component
public final class SnapshotSourceScheduler implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(SnapshotSourceScheduler.class);

  private final SnapshotSourceService service;
  private final TenantDirectory tenants;
  private final ActorMembershipService members;
  private final MeterRegistry meters;
  private final boolean enabled;
  private final Duration tick;
  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicBoolean cycling = new AtomicBoolean(false);
  private ScheduledExecutorService executor;

  public SnapshotSourceScheduler(
      SnapshotSourceService service,
      TenantDirectory tenants,
      ActorMembershipService members,
      MeterRegistry meters,
      @Value("${continuum.assurance.entra.scheduled-sync.enabled:false}") boolean enabled,
      @Value("${continuum.assurance.entra.scheduled-sync.tick:PT1M}") Duration tick) {
    if (tick.isNegative() || tick.isZero()) {
      throw new IllegalArgumentException("scheduled-sync.tick must be positive");
    }
    this.service = service;
    this.tenants = tenants;
    this.members = members;
    this.meters = meters;
    this.enabled = enabled;
    this.tick = tick;
  }

  /**
   * One pass over every active tenant. Returns the number of tenants synchronised, or -1 if a pass
   * is running.
   */
  public int runCycle() {
    if (!cycling.compareAndSet(false, true)) {
      return -1;
    }
    int synced = 0;
    try {
      for (UUID tenant : tenants.activeTenants()) {
        try {
          var outcome =
              service.syncIfDue(
                  tenant, () -> members.systemContext(tenant, "scheduled-entra-sync"));
          if (outcome != SnapshotSourceService.ScheduledOutcome.NOT_DUE) {
            count(outcome.name());
          }
          if (outcome == SnapshotSourceService.ScheduledOutcome.SYNCED) {
            synced++;
          }
        } catch (RuntimeException e) {
          count("ERROR");
          log.warn(
              "Scheduled Entra synchronisation failed for a tenant: {}",
              e.getClass().getSimpleName());
        }
      }
      return synced;
    } finally {
      cycling.set(false);
    }
  }

  private void count(String result) {
    Counter.builder("continuum.assurance.sync")
        .tag("result", result)
        .tag("trigger", "SCHEDULED")
        .register(meters)
        .increment();
  }

  @Override
  public void start() {
    if (!enabled || !running.compareAndSet(false, true)) {
      return;
    }
    executor =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r, "continuum-entra-sync");
              t.setDaemon(true);
              return t;
            });
    executor.scheduleWithFixedDelay(
        () -> {
          try {
            runCycle();
          } catch (RuntimeException e) {
            log.warn(
                "Scheduled Entra synchronisation pass failed: {}", e.getClass().getSimpleName());
          }
        },
        tick.toMillis(),
        tick.toMillis(),
        TimeUnit.MILLISECONDS);
    log.info("Scheduled Entra synchronisation started (tick {})", tick);
  }

  @Override
  public void stop() {
    running.set(false);
    if (executor != null) {
      executor.shutdownNow();
    }
  }

  @Override
  public boolean isRunning() {
    return running.get();
  }
}
