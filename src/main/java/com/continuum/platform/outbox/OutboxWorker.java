package com.continuum.platform.outbox;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.config.ContinuumProperties;
import com.continuum.platform.outbox.internal.OutboxWorkerRepository;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reliable background processing for the transactional outbox (ADR-005).
 *
 * <p>Delivery is at-least-once. Exactly-once <em>effect</em> comes from idempotent consumption: the
 * handler runs in the same tenant transaction that records {@code (consumer, event)} in {@code
 * processed_event}, so a redelivered event is recognised and skipped. A failed event is retried
 * with exponential backoff and, after the configured number of attempts, parked as DEAD where it
 * stays visible through the API and metrics.
 *
 * <p>Ordering per partition key holds for a single worker instance (documented limitation). A
 * claimed batch is processed with <em>tenant affinity</em>: each tenant's events run one after the
 * other in claim order on one thread, while different tenants run in parallel (up to {@code
 * continuum.outbox.parallelism}). Tenants never share a transaction or data, so this changes
 * throughput and nothing else: per-tenant order, idempotency and audit are exactly as before. The
 * claim itself already guarantees at most one pending event per partition key in a batch.
 *
 * <p>Two lanes (ADR-023, P5-AC-04). The <em>core</em> lane delivers every deterministic event as
 * described above. The <em>external</em> lane delivers only the events of handlers that wait on a
 * remote service ({@link OutboxLane#EXTERNAL}: AI model calls, webhook deliveries). It has its own
 * scheduler thread and its own bounded pool ({@code continuum.outbox.external.parallelism}); it
 * claims only as many events as it has free slots, at most {@code
 * continuum.outbox.external.per-tenant-limit} per tenant per claim, and does not wait for running
 * calls before claiming again. Events beyond that capacity stay PENDING in the outbox, which is the
 * lane's durable queue (backpressure without loss). The core lane never claims an external event,
 * so a slow, failing or timing-out remote service cannot delay finding creation.
 */
@Component
public final class OutboxWorker implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);
  static final String SYSTEM_SUBJECT = "system:continuum";

  private final OutboxWorkerRepository repository;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final TenantTransactions transactions;
  private final JdbcClient appJdbc;
  private final ContinuumProperties.Outbox config;
  private final Clock clock;
  private final Map<String, OutboxHandler> handlers = new HashMap<>();
  private final Map<String, Actor> systemActors = new ConcurrentHashMap<>();
  private final OutboxCheckpoints checkpoints;
  private final Counter processed;
  private final Counter failed;
  private final Counter dead;
  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicBoolean polling = new AtomicBoolean(false);
  private final AtomicBoolean externalPolling = new AtomicBoolean(false);
  private final int parallelism;
  private final int externalParallelism;
  private final int externalPerTenant;
  private final Set<String> externalTypes;
  private final Semaphore externalSlots;
  private final AtomicInteger externalInFlight = new AtomicInteger();
  private final Counter externalProcessed;
  private ExecutorService tenantPool;
  private ExecutorService externalPool;
  private ScheduledExecutorService executor;
  private ScheduledExecutorService externalExecutor;

  public OutboxWorker(
      OutboxWorkerRepository repository,
      CommandRunner runner,
      AuthorisationService authorisation,
      TenantTransactions transactions,
      JdbcClient appJdbc,
      ContinuumProperties properties,
      Clock clock,
      List<OutboxHandler> handlerBeans,
      MeterRegistry meters,
      @Value("${continuum.outbox.parallelism:1}") int parallelism,
      @Value("${continuum.outbox.external.parallelism:4}") int externalParallelism,
      @Value("${continuum.outbox.external.per-tenant-limit:2}") int externalPerTenant,
      org.springframework.beans.factory.ObjectProvider<OutboxCheckpoints> checkpoints) {
    if (parallelism < 1) {
      throw new IllegalArgumentException("continuum.outbox.parallelism must be at least 1");
    }
    if (externalParallelism < 1 || externalPerTenant < 1) {
      throw new IllegalArgumentException(
          "continuum.outbox.external.parallelism and per-tenant-limit must be at least 1");
    }
    this.externalParallelism = externalParallelism;
    this.externalPerTenant = externalPerTenant;
    this.externalSlots = new Semaphore(externalParallelism);
    this.checkpoints = checkpoints.getIfAvailable(() -> OutboxCheckpoints.NONE);
    this.parallelism = parallelism;
    this.repository = repository;
    this.runner = runner;
    this.authorisation = authorisation;
    this.transactions = transactions;
    this.appJdbc = appJdbc;
    this.config = properties.outbox();
    this.clock = clock;
    Set<String> external = new TreeSet<>();
    for (OutboxHandler h : handlerBeans) {
      if (handlers.put(h.eventType(), h) != null) {
        throw new IllegalStateException(
            "More than one handler registered for event type " + h.eventType());
      }
      if (h.lane() == OutboxLane.EXTERNAL) {
        external.add(h.eventType());
      }
    }
    this.externalTypes = Collections.unmodifiableSet(external);
    this.processed = meters.counter("continuum.outbox.processed");
    this.failed = meters.counter("continuum.outbox.failed");
    this.dead = meters.counter("continuum.outbox.dead");
    meters.gauge("continuum.outbox.pending", this, w -> w.statusCount("PENDING"));
    meters.gauge("continuum.outbox.dead.current", this, w -> w.statusCount("DEAD"));
    this.externalProcessed = meters.counter("continuum.outbox.external.processed");
    meters.gauge("continuum.outbox.external.in_flight", externalInFlight);
    meters.gauge("continuum.outbox.external.pending", this, OutboxWorker::externalBacklog);
  }

  private double externalBacklog() {
    try {
      return repository.pendingOf(externalTypes);
    } catch (RuntimeException e) {
      return Double.NaN;
    }
  }

  /** Event types delivered by the external lane (for tests and diagnostics). */
  public Set<String> externalEventTypes() {
    return externalTypes;
  }

  private double statusCount(String status) {
    try {
      return repository.countsByStatus().getOrDefault(status, 0L);
    } catch (RuntimeException e) {
      return Double.NaN;
    }
  }

  /**
   * Claims and processes one batch of each lane, core first, and waits for both. Returns the number
   * of events claimed. Tests use it to drive the pipeline deterministically; the running worker
   * polls the two lanes independently instead.
   */
  public int pollOnce() {
    return pollCore() + pollExternalInOrder();
  }

  /**
   * One external-lane claim processed on the calling thread with tenant affinity, in claim order,
   * as the core lane does: deterministic, for {@link #pollOnce()}. The running worker uses the
   * concurrent dispatcher instead.
   */
  private int pollExternalInOrder() {
    if (externalTypes.isEmpty() || !externalPolling.compareAndSet(false, true)) {
      return 0;
    }
    try {
      Instant now = TimeSupport.now(clock);
      List<OutboxEvent> claimed =
          repository.claim(
              externalParallelism,
              now,
              now.plus(config.lockDuration()),
              externalTypes,
              true,
              externalPerTenant);
      processBatch(claimed);
      return claimed.size();
    } finally {
      externalPolling.set(false);
    }
  }

  /**
   * Claims and processes one batch of the core lane. Concurrent calls are collapsed so a batch is
   * never processed by two overlapping polls of the same instance.
   */
  public int pollCore() {
    if (!polling.compareAndSet(false, true)) {
      return 0;
    }
    try {
      Instant now = TimeSupport.now(clock);
      List<OutboxEvent> batch =
          repository.claim(
              config.batchSize(),
              now,
              now.plus(config.lockDuration()),
              externalTypes,
              false,
              config.batchSize());
      processBatch(batch);
      return batch.size();
    } finally {
      polling.set(false);
    }
  }

  /**
   * Claims as many external-lane events as there are free slots, runs them, and waits for those
   * just claimed. Returns the number claimed.
   */
  public int pollExternal() {
    return dispatchExternal(true);
  }

  /**
   * Claims up to the number of free external slots and runs each claimed event on the external
   * pool. With {@code wait} the call returns when they are done (tests); without it, it returns at
   * once and each slot is released when its event finishes (the running worker), so a long call
   * occupies one slot and never stops the lane from using its other slots.
   */
  private int dispatchExternal(boolean wait) {
    if (externalTypes.isEmpty() || !externalPolling.compareAndSet(false, true)) {
      return 0;
    }
    List<Future<?>> futures = new ArrayList<>();
    int claimedCount = 0;
    try {
      int free = externalSlots.availablePermits();
      if (free == 0 || !externalSlots.tryAcquire(free)) {
        return 0;
      }
      List<OutboxEvent> claimed;
      try {
        Instant now = TimeSupport.now(clock);
        claimed =
            repository.claim(
                free, now, now.plus(config.lockDuration()), externalTypes, true, externalPerTenant);
      } catch (RuntimeException e) {
        externalSlots.release(free);
        throw e;
      }
      externalSlots.release(free - claimed.size());
      claimedCount = claimed.size();
      for (OutboxEvent event : claimed) {
        externalInFlight.incrementAndGet();
        try {
          futures.add(externalPool().submit(() -> runExternal(event)));
        } catch (RejectedExecutionException e) {
          // Shutting down: the event stays claimed and is redelivered when its lease expires.
          externalInFlight.decrementAndGet();
          externalSlots.release();
        }
      }
    } finally {
      externalPolling.set(false);
    }
    if (wait) {
      Error died = null;
      for (Future<?> f : futures) {
        try {
          f.get();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        } catch (ExecutionException e) {
          if (e.getCause() instanceof Error err && died == null) {
            died = err;
          } else {
            log.error("Outbox external task failed: {}", e.getCause().getClass().getSimpleName());
          }
        }
      }
      if (died != null) {
        // As on the core lane, an Error (a simulated or real process death) reaches the caller.
        throw died;
      }
    }
    return claimedCount;
  }

  private void runExternal(OutboxEvent event) {
    try {
      process(event);
      externalProcessed.increment();
    } catch (Error e) {
      // The event stays claimed and is redelivered when its lease expires.
      log.error("Outbox external event {} abandoned: {}", event.id(), e.getClass().getSimpleName());
      throw e;
    } finally {
      externalInFlight.decrementAndGet();
      externalSlots.release();
    }
  }

  private synchronized ExecutorService externalPool() {
    if (externalPool == null || externalPool.isShutdown()) {
      externalPool =
          Executors.newFixedThreadPool(
              externalParallelism,
              r -> {
                Thread t = new Thread(r, "continuum-outbox-external");
                t.setDaemon(true);
                return t;
              });
    }
    return externalPool;
  }

  /** Created on first use and again after a stop, so the worker can be stopped and restarted. */
  private synchronized ExecutorService pool() {
    if (tenantPool == null || tenantPool.isShutdown()) {
      tenantPool =
          Executors.newFixedThreadPool(
              parallelism,
              r -> {
                Thread t = new Thread(r, "continuum-outbox-tenant");
                t.setDaemon(true);
                return t;
              });
    }
    return tenantPool;
  }

  /** Runs each tenant's events in claim order; different tenants in parallel. */
  private void processBatch(List<OutboxEvent> batch) {
    if (parallelism < 2 || batch.size() < 2) {
      for (OutboxEvent event : batch) {
        process(event);
      }
      return;
    }
    Map<UUID, List<OutboxEvent>> byTenant = new LinkedHashMap<>();
    for (OutboxEvent event : batch) {
      byTenant.computeIfAbsent(event.tenantId(), t -> new ArrayList<>()).add(event);
    }
    if (byTenant.size() == 1) {
      batch.forEach(this::process);
      return;
    }
    List<Future<?>> futures = new ArrayList<>();
    for (List<OutboxEvent> events : byTenant.values()) {
      futures.add(pool().submit(() -> events.forEach(this::process)));
    }
    for (Future<?> f : futures) {
      try {
        f.get();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (java.util.concurrent.ExecutionException e) {
        // process() records its own failures; anything else is a defect worth surfacing
        log.error("Outbox tenant task failed: {}", e.getCause().getClass().getSimpleName());
      }
    }
  }

  private void process(OutboxEvent event) {
    OutboxHandler handler = handlers.get(event.eventType());
    try {
      if (handler == null) {
        throw new IllegalStateException("No handler for event type " + event.eventType());
      }
      CommandContext ctx =
          new CommandContext(
              event.tenantId(),
              systemActor(event.tenantId(), handler.actorSubject()),
              event.correlationId());
      if (handler instanceof TwoPhaseOutboxHandler<?, ?> twoPhase) {
        processTwoPhase(event, twoPhase, ctx);
        repository.markDone(event, TimeSupport.now(clock));
        processed.increment();
        return;
      }
      runner.execute(
          ctx,
          handler.commandType(),
          scope -> {
            scope.detail("outboxEventId", event.id());
            scope.detail("eventType", event.eventType());
            scope.detail("attempt", event.attempts());
            authorisation.require(ctx, handler.requiredAction());
            if (!markProcessed(handler.consumer(), event.id())) {
              scope.outcome(AuditOutcome.DUPLICATE);
              return null;
            }
            handler.handle(event, scope, ctx);
            return null;
          });
      repository.markDone(event, TimeSupport.now(clock));
      processed.increment();
    } catch (RuntimeException e) {
      handleFailure(event, e);
    }
  }

  /**
   * Prepare in one transaction, call with no transaction and no tenant context, complete in a new
   * transaction. Idempotency: a processed event never reaches prepare, and completion records the
   * event as processed atomically with its effects. A crash between the steps leaves the event
   * claimed; it is delivered again when its lease expires and the handler's prepare recognises the
   * unfinished call.
   */
  private <P, R> void processTwoPhase(
      OutboxEvent event, TwoPhaseOutboxHandler<P, R> handler, CommandContext ctx) {
    java.util.Optional<P> prepared =
        runner.execute(
            ctx,
            handler.commandType(),
            scope -> {
              scope.detail("outboxEventId", event.id());
              scope.detail("eventType", event.eventType());
              scope.detail("attempt", event.attempts());
              authorisation.require(ctx, handler.requiredAction());
              if (alreadyProcessed(handler.consumer(), event.id())) {
                scope.outcome(AuditOutcome.DUPLICATE);
                return java.util.Optional.<P>empty();
              }
              java.util.Optional<P> p = handler.prepare(event, scope, ctx);
              if (p.isEmpty()) {
                markProcessed(handler.consumer(), event.id());
              }
              return p;
            });
    checkpoints.afterPrepareCommitted(event);
    if (prepared.isEmpty()) {
      return;
    }
    R result = handler.call(prepared.get());
    checkpoints.afterCallReturned(event);
    runner.execute(
        ctx,
        handler.completeCommandType(),
        scope -> {
          scope.detail("outboxEventId", event.id());
          scope.detail("eventType", event.eventType());
          scope.detail("attempt", event.attempts());
          authorisation.require(ctx, handler.requiredAction());
          if (!markProcessed(handler.consumer(), event.id())) {
            scope.outcome(AuditOutcome.DUPLICATE);
            return null;
          }
          handler.complete(event, prepared.get(), result, scope, ctx);
          return null;
        });
    checkpoints.afterCompleteCommitted(event);
  }

  private boolean alreadyProcessed(String consumer, UUID eventId) {
    return appJdbc
        .sql(
            """
            SELECT EXISTS (SELECT 1 FROM platform.processed_event
                            WHERE tenant_id = :tenant AND consumer = :consumer AND event_id = :event)
            """)
        .param("tenant", TenantContext.require())
        .param("consumer", consumer)
        .param("event", eventId)
        .query(Boolean.class)
        .single();
  }

  private boolean markProcessed(String consumer, UUID eventId) {
    return appJdbc
            .sql(
                """
                INSERT INTO platform.processed_event (tenant_id, consumer, event_id, processed_at)
                VALUES (:tenant, :consumer, :event, :now)
                ON CONFLICT DO NOTHING
                """)
            .param("tenant", TenantContext.require())
            .param("consumer", consumer)
            .param("event", eventId)
            .param("now", TimeSupport.toDb(TimeSupport.now(clock)))
            .update()
        == 1;
  }

  private void handleFailure(OutboxEvent event, RuntimeException e) {
    boolean exhausted = event.attempts() >= config.maxAttempts();
    boolean recorded = false;
    Duration backoff =
        config.retryBackoffBase().multipliedBy(1L << Math.min(event.attempts() - 1, 10));
    Instant now = TimeSupport.now(clock);
    try {
      repository.markFailed(event, exhausted, now.plus(backoff), safeError(e));
      recorded = true;
    } catch (RuntimeException updateFailure) {
      log.error(
          "Could not record failure of outbox event {} (tenant {}): {}",
          event.id(),
          event.tenantId(),
          updateFailure.getClass().getSimpleName());
    }
    failed.increment();
    if (exhausted) {
      dead.increment();
      if (recorded) {
        notifyDead(event);
      }
      log.error(
          "Outbox event {} of type {} for tenant {} is DEAD after {} attempts: {}",
          event.id(),
          event.eventType(),
          event.tenantId(),
          event.attempts(),
          safeError(e));
    } else {
      log.warn(
          "Outbox event {} of type {} failed on attempt {}: {}",
          event.id(),
          event.eventType(),
          event.attempts(),
          safeError(e));
    }
  }

  /**
   * Lets the handler close the state it owns for a DEAD event, in its own audited tenant
   * transaction. A failure here is logged; the event stays DEAD and visible either way.
   */
  private void notifyDead(OutboxEvent event) {
    OutboxHandler handler = handlers.get(event.eventType());
    if (handler == null) {
      return;
    }
    try {
      CommandContext ctx =
          new CommandContext(
              event.tenantId(),
              systemActor(event.tenantId(), handler.actorSubject()),
              event.correlationId());
      runner.execute(
          ctx,
          handler.commandType() + ".dead",
          scope -> {
            scope.detail("outboxEventId", event.id());
            scope.detail("eventType", event.eventType());
            scope.detail("attempt", event.attempts());
            authorisation.require(ctx, handler.requiredAction());
            handler.onDead(event, scope, ctx);
            return null;
          });
    } catch (RuntimeException deadFailure) {
      log.error(
          "Could not close the state of DEAD outbox event {} (tenant {}): {}",
          event.id(),
          event.tenantId(),
          safeError(deadFailure));
    }
  }

  /**
   * Class name and SQLState only. Exception messages can embed row values, so they are never
   * stored.
   */
  static String safeError(Throwable e) {
    StringBuilder out = new StringBuilder(e.getClass().getSimpleName());
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof SQLException sql && sql.getSQLState() != null) {
        out.append(" sqlstate=").append(sql.getSQLState());
        break;
      }
    }
    return out.toString();
  }

  private Actor systemActor(UUID tenantId, String subject) {
    String key = tenantId + "|" + subject;
    Actor known = systemActors.get(key);
    if (known != null) {
      return known;
    }
    Actor loaded =
        transactions.executeReadOnly(
            tenantId,
            () -> {
              UUID id =
                  appJdbc
                      .sql(
                          """
                          SELECT id FROM platform.actor
                           WHERE tenant_id = :tenant AND subject = :subject AND actor_type = 'SYSTEM'
                          """)
                      .param("tenant", tenantId)
                      .param("subject", subject)
                      .query((rs, i) -> rs.getObject("id", UUID.class))
                      .single();
              return new Actor(id, ActorType.SYSTEM, subject);
            });
    Actor raced = systemActors.putIfAbsent(key, loaded);
    return raced != null ? raced : loaded;
  }

  @Override
  public void start() {
    if (!running.compareAndSet(false, true)) {
      return;
    }
    executor =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r, "continuum-outbox-worker");
              t.setDaemon(true);
              return t;
            });
    executor.scheduleWithFixedDelay(
        () -> {
          try {
            // With a backlog, keep claiming batches instead of waiting a full interval between
            // them: the interval is how often an idle worker looks, not a throughput limit.
            int claimed;
            do {
              claimed = pollCore();
            } while (claimed >= config.batchSize() && running.get());
          } catch (RuntimeException e) {
            log.error("Outbox poll failed: {}", e.getClass().getSimpleName());
          }
        },
        0,
        config.pollInterval().toMillis(),
        TimeUnit.MILLISECONDS);
    if (!externalTypes.isEmpty()) {
      externalExecutor =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread t = new Thread(r, "continuum-outbox-external-poller");
                t.setDaemon(true);
                return t;
              });
      externalExecutor.scheduleWithFixedDelay(
          () -> {
            try {
              dispatchExternal(false);
            } catch (RuntimeException e) {
              log.error("Outbox external poll failed: {}", e.getClass().getSimpleName());
            }
          },
          0,
          config.pollInterval().toMillis(),
          TimeUnit.MILLISECONDS);
    }
  }

  @Override
  public void stop() {
    if (!running.compareAndSet(true, false)) {
      return;
    }
    executor.shutdown();
    if (externalExecutor != null) {
      externalExecutor.shutdown();
    }
    ExecutorService ext;
    synchronized (this) {
      if (tenantPool != null) {
        tenantPool.shutdown();
      }
      if (externalPool != null) {
        externalPool.shutdown();
      }
      ext = externalPool;
    }
    awaitQuietly(executor);
    awaitQuietly(externalExecutor);
    // Calls in progress finish (bounded by the provider timeout) or are abandoned after 10 seconds;
    // an abandoned event stays claimed and is redelivered after its lease, where the handler's
    // prepare step recognises the unfinished call.
    awaitQuietly(ext);
  }

  private static void awaitQuietly(ExecutorService service) {
    if (service == null) {
      return;
    }
    try {
      if (!service.awaitTermination(10, TimeUnit.SECONDS)) {
        service.shutdownNow();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      service.shutdownNow();
    }
  }

  @Override
  public boolean isRunning() {
    return running.get();
  }

  /**
   * The worker is started automatically only when enabled by configuration; tests start it
   * explicitly.
   */
  @Override
  public boolean isAutoStartup() {
    return config.workerEnabled();
  }
}
