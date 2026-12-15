package com.continuum.demo;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.time.TimeSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * One isolated demonstration organisation per visitor (docs/DEMO_GUIDE.md).
 *
 * <p>A visitor who starts the demonstration gets a sandbox: a new tenant, provisioned by the
 * narrowly privileged {@code continuum_provisioner} login and bound to the demonstration issuer
 * only, seeded with the signature scenario through the real services ({@link DemoScenario}). The
 * visitor receives an unguessable sandbox secret; with it, the console obtains short-lived tokens
 * for the sandbox's predefined personas, and for nothing else. Tenant isolation, row-level
 * security, roles and separation of duty apply to a sandbox exactly as to any tenant. Nothing a
 * visitor does can reach another sandbox or the scenario's baseline: starting again creates a new
 * sandbox.
 *
 * <p>Limits: sandboxes live in this process (the synthetic connectors are in memory), so a restart
 * ends them; at most {@code max-sandboxes} are created per process and {@code max-creates-per-hour}
 * across all visitors; the demonstration database is reset with the deployment.
 */
@Service
@ConditionalOnProperty(name = "continuum.demo.enabled", havingValue = "true")
public class DemoSandboxService {

  private static final Logger log = LoggerFactory.getLogger(DemoSandboxService.class);
  private static final String ORGANISATION = "Northwind Assurance (demonstration)";
  private static final SecureRandom RANDOM = new SecureRandom();

  /** A sandbox as the visitor's console receives it. The secret is shown once. */
  public record Created(
      UUID sandboxId,
      String secret,
      Instant expiresAt,
      String organisation,
      List<PersonaView> personas,
      Map<String, String> directory) {}

  public record PersonaView(String key, String name, String title, String role, String actorId) {}

  /** A persona's token, with the sandbox's description (so a console can rebuild its view). */
  @io.swagger.v3.oas.annotations.media.Schema(name = "DemoToken")
  public record Token(
      String token,
      Instant expiresAt,
      String organisation,
      String persona,
      List<PersonaView> personas,
      Map<String, String> directory) {}

  /** A sandbox seeded ahead of time and not yet handed to a visitor. */
  private record Prepared(UUID tenantId, String slug, DemoScenario.Seeded seeded) {}

  private record Sandbox(
      UUID id,
      UUID tenantId,
      String slug,
      byte[] secretHash,
      Instant expiresAt,
      DemoScenario.Seeded seeded) {}

  private final DemoProperties properties;
  private final DemoScenario scenario;
  private final DemoTokenIssuer tokens;
  private final Clock clock;
  private final Map<UUID, Sandbox> sandboxes = new ConcurrentHashMap<>();
  private final Map<UUID, UUID> sandboxOfTenant = new ConcurrentHashMap<>();
  private final Deque<Instant> recentCreates = new ArrayDeque<>();
  private final AtomicInteger created = new AtomicInteger();
  private final AtomicInteger provisioned = new AtomicInteger();
  private final Semaphore seeding;
  private final java.util.concurrent.ConcurrentLinkedQueue<Prepared> pool =
      new java.util.concurrent.ConcurrentLinkedQueue<>();
  private final java.util.concurrent.atomic.AtomicBoolean refilling =
      new java.util.concurrent.atomic.AtomicBoolean(false);

  public DemoSandboxService(
      DemoProperties properties, DemoScenario scenario, DemoTokenIssuer tokens, Clock clock) {
    this.properties = properties;
    this.scenario = scenario;
    this.tokens = tokens;
    this.clock = clock;
    this.seeding = new Semaphore(Math.max(1, properties.maxConcurrentSeeding()));
  }

  /**
   * Hands a visitor a sandbox: one seeded ahead from the warm pool when there is one, otherwise one
   * seeded now. Anonymous; bounded by the rate and capacity limits.
   */
  public Created create() {
    admit();
    Prepared p = pool.poll();
    if (p == null) {
      p = prepare();
    }
    refillLater();
    String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(32));
    Instant expiresAt = TimeSupport.now(clock).plus(properties.sandboxTtl());
    Sandbox s =
        new Sandbox(UUID.randomUUID(), p.tenantId(), p.slug(), hash(secret), expiresAt, p.seeded());
    sandboxes.put(s.id(), s);
    sandboxOfTenant.put(s.tenantId(), s.id());
    return new Created(
        s.id(), secret, expiresAt, ORGANISATION, personasOf(s.seeded()), directoryOf(s.seeded()));
  }

  /** Provisions and seeds one sandbox (counted against the capacity). */
  private Prepared prepare() {
    try {
      if (!seeding.tryAcquire(90, TimeUnit.SECONDS)) {
        throw new ConflictException(
            "DEMO_BUSY", "Many visitors are starting the demonstration; try again in a minute");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ConflictException("DEMO_BUSY", "Interrupted");
    }
    try {
      String slug = "demo-" + HexFormat.of().formatHex(bytes(6));
      String adminSubject = DemoScenario.subjectOf("admin");
      UUID tenantId = provision(slug, adminSubject);
      long started = System.nanoTime();
      DemoScenario.Seeded seeded = scenario.seed(tenantId, adminSubject);
      provisioned.incrementAndGet();
      log.info(
          "Demonstration sandbox {} seeded in {} ms ({} provisioned by this process)",
          slug,
          Duration.ofNanos(System.nanoTime() - started).toMillis(),
          provisioned.get());
      return new Prepared(tenantId, slug, seeded);
    } finally {
      seeding.release();
    }
  }

  /** Tops the warm pool up in the background, within the capacity. */
  public void refillLater() {
    if (properties.warmPoolSize() <= 0 || !refilling.compareAndSet(false, true)) {
      return;
    }
    Thread.ofVirtual()
        .name("continuum-demo-pool")
        .start(
            () -> {
              try {
                while (pool.size() < properties.warmPoolSize()
                    && provisioned.get() + pool.size() < properties.maxSandboxes()) {
                  pool.add(prepare());
                }
              } catch (RuntimeException e) {
                log.warn("Demonstration warm pool not refilled: {}", e.getClass().getSimpleName());
              } finally {
                refilling.set(false);
              }
            });
  }

  /** Starts filling the warm pool once the application is ready. */
  @org.springframework.context.event.EventListener(
      org.springframework.boot.context.event.ApplicationReadyEvent.class)
  public void onReady() {
    refillLater();
  }

  /** A token for one predefined persona of the sandbox, for the holder of the sandbox secret. */
  public Token token(UUID sandboxId, String secret, String personaKey) {
    Sandbox s = live(sandboxId);
    if (secret == null || !MessageDigest.isEqual(hash(secret), s.secretHash())) {
      // The same answer as for an unknown sandbox: no hint that the identifier exists.
      throw new NotFoundException("Demonstration sandbox not found or expired");
    }
    String subject = s.seeded().subjects().get(personaKey);
    if (subject == null) {
      throw new NotFoundException("No such demonstration person");
    }
    return new Token(
        tokens.issue(s.slug(), subject, s.expiresAt()),
        s.expiresAt(),
        ORGANISATION,
        personaKey,
        personasOf(s.seeded()),
        directoryOf(s.seeded()));
  }

  /** The synthetic identity provider's accounts of the caller's own sandbox. */
  public List<Map<String, Object>> accounts(CommandContext ctx) {
    return scenario.accounts(ofCaller(ctx).seeded());
  }

  /**
   * Disables or enables an account at the caller's sandbox's synthetic identity provider. This is
   * the external system, not CONTINUUM: nothing in CONTINUUM changes until it observes the provider
   * (a read-back, or the provider's own report, delivered like a webhook).
   */
  public Map<String, Object> setEnabled(CommandContext ctx, String accountRef, boolean enabled) {
    Sandbox s = ofCaller(ctx);
    boolean known = s.seeded().accounts().stream().anyMatch(a -> a.ref().equals(accountRef));
    if (!known) {
      throw new NotFoundException("No such account at the demonstration identity provider");
    }
    if (enabled) {
      s.seeded().idp().enable(accountRef, TimeSupport.now(clock));
      // Reported by the provider, as its webhook would: CONTINUUM ingests it in the background.
      Thread.ofVirtual().start(() -> scenario.pollIdp(s.tenantId()));
    } else {
      s.seeded().idp().disable(accountRef, TimeSupport.now(clock));
    }
    return Map.of("accountRef", accountRef, "enabled", enabled);
  }

  /** The controlled organisational change of the guided tour (synthetic HR republishes). */
  public Map<String, Object> publishOrgChange(CommandContext ctx) {
    return scenario.publishOrgChange(ofCaller(ctx).seeded(), ctx);
  }

  /** The revised identity export of the guided tour (the leaver's privileged account disabled). */
  public Map<String, Object> publishIdentityChange(CommandContext ctx) {
    return scenario.publishIdentityChange(ofCaller(ctx).seeded(), ctx);
  }

  private Sandbox ofCaller(CommandContext ctx) {
    UUID id = sandboxOfTenant.get(ctx.tenantId());
    if (id == null) {
      throw new NotFoundException("This organisation is not a demonstration sandbox");
    }
    return live(id);
  }

  private Sandbox live(UUID sandboxId) {
    Sandbox s = sandboxId == null ? null : sandboxes.get(sandboxId);
    if (s == null || !TimeSupport.now(clock).isBefore(s.expiresAt())) {
      throw new NotFoundException("Demonstration sandbox not found or expired");
    }
    return s;
  }

  /** Applies the capacity and rate limits to one more sandbox (package-private for tests). */
  synchronized void admit() {
    Instant now = TimeSupport.now(clock);
    while (!recentCreates.isEmpty()
        && recentCreates.peekFirst().isBefore(now.minus(Duration.ofHours(1)))) {
      recentCreates.removeFirst();
    }
    if (created.get() >= properties.maxSandboxes()) {
      throw new ConflictException(
          "DEMO_CAPACITY",
          "The demonstration is at capacity until its next reset; please try again later");
    }
    if (recentCreates.size() >= properties.maxCreatesPerHour()) {
      throw new ConflictException(
          "DEMO_RATE_LIMITED", "Too many demonstrations were started recently; try again later");
    }
    recentCreates.addLast(now);
    created.incrementAndGet();
  }

  private UUID provision(String slug, String adminSubject) {
    DemoProperties.Provisioner p = properties.provisioner();
    try (Connection c = DriverManager.getConnection(p.url(), p.username(), p.password());
        PreparedStatement ps =
            c.prepareStatement("SELECT platform.provision_tenant(?, ?, ?, ?, ?, ?)")) {
      ps.setString(1, slug);
      ps.setString(2, ORGANISATION);
      ps.setString(3, properties.issuer());
      ps.setString(4, slug);
      ps.setString(5, adminSubject);
      ps.setString(6, "Tenant Administrator");
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getObject(1, UUID.class);
      }
    } catch (SQLException e) {
      throw new IllegalStateException("the demonstration organisation could not be provisioned", e);
    }
  }

  Optional<UUID> tenantOf(UUID sandboxId) {
    return Optional.ofNullable(sandboxes.get(sandboxId)).map(Sandbox::tenantId);
  }

  private static List<PersonaView> personasOf(DemoScenario.Seeded seeded) {
    return seeded.personas().stream()
        .map(
            x ->
                new PersonaView(
                    x.key(),
                    x.name(),
                    x.title(),
                    String.join(" + ", x.roles()),
                    seeded.actorIds().get(x.key()).toString()))
        .toList();
  }

  private static Map<String, String> directoryOf(DemoScenario.Seeded seeded) {
    Map<String, String> directory = new java.util.LinkedHashMap<>();
    seeded.directory().forEach((k, v) -> directory.put(k.toString(), v));
    return directory;
  }

  private static byte[] bytes(int n) {
    byte[] b = new byte[n];
    RANDOM.nextBytes(b);
    return b;
  }

  private static byte[] hash(String s) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
