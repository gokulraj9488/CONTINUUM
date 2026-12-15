package com.continuum.integration.app;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Runs the connector cycle on a schedule (FR-C-08): every {@code
 * continuum.connectors.poll-interval} each registered source is probed, polled for events and read
 * back, independent of whether any event arrived. A change that no event announced is therefore
 * picked up within one interval.
 *
 * <p>One source failing does not stop the others; the failure is logged by class name only (no
 * payload) and counted. Cycles never overlap. Turned off with {@code
 * continuum.connectors.scheduled-polling=false}; tests that drive cycles by hand do that.
 *
 * <p>Metrics: {@code continuum.connector.cycles} (tags {@code source}, {@code health}), {@code
 * continuum.connector.cycle.failures} (tag {@code source}), and the gauge {@code
 * continuum.connector.healthy} (1 healthy, 0.5 degraded, 0 down) per source key and tenant.
 */
@Component
public final class ConnectorPollScheduler implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(ConnectorPollScheduler.class);

  private final ConnectorService connectors;
  private final MeterRegistry meters;
  private final boolean enabled;
  private final Duration interval;
  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicBoolean cycling = new AtomicBoolean(false);
  private final AtomicLong completedCycles = new AtomicLong();
  private final ConcurrentHashMap<String, AtomicInteger> health = new ConcurrentHashMap<>();
  private ScheduledExecutorService executor;

  public ConnectorPollScheduler(
      ConnectorService connectors,
      MeterRegistry meters,
      @Value("${continuum.connectors.scheduled-polling:true}") boolean enabled,
      @Value("${continuum.connectors.poll-interval:PT5M}") Duration interval) {
    if (interval.isNegative() || interval.isZero()) {
      throw new IllegalArgumentException("continuum.connectors.poll-interval must be positive");
    }
    this.connectors = connectors;
    this.meters = meters;
    this.enabled = enabled;
    this.interval = interval;
  }

  /**
   * One cycle over every registered source of every tenant. Returns the number of sources whose
   * cycle completed. Does nothing (returns -1) if a cycle is already running.
   */
  public int runCycle() {
    if (!cycling.compareAndSet(false, true)) {
      return -1;
    }
    int done = 0;
    try {
      for (UUID tenant : connectors.registeredTenants()) {
        for (String source : connectors.registeredSources(tenant)) {
          try {
            ConnectorService.Cycle c = connectors.pollNow(tenant, source);
            Counter.builder("continuum.connector.cycles")
                .tag("source", source)
                .tag("health", c.health())
                .register(meters)
                .increment();
            healthGauge(tenant, source).set(healthScore(c.health()));
            done++;
          } catch (RuntimeException e) {
            Counter.builder("continuum.connector.cycle.failures")
                .tag("source", source)
                .register(meters)
                .increment();
            log.warn(
                "Scheduled connector cycle failed for source {}: {}",
                source,
                e.getClass().getSimpleName());
          }
        }
      }
      completedCycles.incrementAndGet();
      return done;
    } finally {
      cycling.set(false);
    }
  }

  /** How many full scheduled or manual cycles have completed since start. */
  public long completedCycles() {
    return completedCycles.get();
  }

  private AtomicInteger healthGauge(UUID tenant, String source) {
    return health.computeIfAbsent(
        tenant + "|" + source,
        k -> {
          AtomicInteger value = new AtomicInteger(1000);
          meters.gauge(
              "continuum.connector.healthy",
              java.util.List.of(
                  io.micrometer.core.instrument.Tag.of("source", source),
                  io.micrometer.core.instrument.Tag.of("tenant", tenant.toString())),
              value,
              v -> v.get() / 1000.0);
          return value;
        });
  }

  private static int healthScore(String status) {
    return switch (status) {
      case "HEALTHY" -> 1000;
      case "DEGRADED" -> 500;
      default -> 0;
    };
  }

  @Override
  public void start() {
    if (!running.compareAndSet(false, true)) {
      return;
    }
    executor =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r, "continuum-connector-poller");
              t.setDaemon(true);
              return t;
            });
    executor.scheduleWithFixedDelay(
        () -> {
          try {
            runCycle();
          } catch (RuntimeException e) {
            log.error("Scheduled connector cycle failed: {}", e.getClass().getSimpleName());
          }
        },
        interval.toMillis(),
        interval.toMillis(),
        TimeUnit.MILLISECONDS);
  }

  @Override
  public void stop() {
    if (!running.compareAndSet(true, false)) {
      return;
    }
    executor.shutdown();
    try {
      executor.awaitTermination(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public boolean isRunning() {
    return running.get();
  }

  @Override
  public boolean isAutoStartup() {
    return enabled;
  }
}
