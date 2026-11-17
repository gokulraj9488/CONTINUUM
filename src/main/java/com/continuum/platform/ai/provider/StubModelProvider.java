package com.continuum.platform.ai.provider;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The deterministic in-process model used by CI, the demonstration and fault injection. It reads
 * the context package it is given and answers within the output contract, citing aliases of that
 * package, so a healthy stub produces schema-valid, correctly cited output. Faults can be scripted
 * per call or drawn from a seeded profile (failure and timeout rates, latency range).
 *
 * <p>Latency is reported, and handed to a latency sink instead of sleeping: tests advance their
 * clock by it, so a 20-second provider delay costs no wall-clock time. The production profile
 * refuses to start with the stub enabled.
 *
 * <p>Every request received is kept (the last 1,000) so that tests can prove what was, and was not,
 * sent to a provider (privacy canaries, P5-AC-06).
 */
public final class StubModelProvider implements ModelProvider {

  /** Scripted behaviours of one call. */
  public enum Fault {
    NONE,
    TIMEOUT,
    RATE_LIMITED,
    SERVER_ERROR,
    PERMANENT_AUTH,
    MALFORMED_ENVELOPE,
    REFUSAL,
    MALFORMED_JSON,
    SCHEMA_INVALID,
    UNCITED_CLAIM,
    FOREIGN_CITATION,
    WRONG_CITATION_TYPE,
    UNDECLARED_ALIAS_IN_TEXT,
    INSTRUCTION_ECHO,
    ALL_HYPOTHESES,
    ONLY_INVALID_CLAIMS,
    /** The provider accepted the request, then this process died (throws {@link Crash}). */
    CRASH_AFTER_ACCEPT,
    /** A valid answer whose response reports no token usage (some providers omit it). */
    NO_USAGE
  }

  /**
   * A seeded random fault profile: the share of calls that fail transiently (5xx), the share that
   * time out, and the latency range.
   */
  public record Profile(
      double transientRate,
      double timeoutRate,
      Duration minLatency,
      Duration maxLatency,
      long seed) {
    public static final Profile HEALTHY = new Profile(0, 0, Duration.ZERO, Duration.ZERO, 1L);
  }

  /**
   * Simulates the death of the process during a provider call. Not an exception: nothing handles
   * it.
   */
  public static final class Crash extends Error {
    private static final long serialVersionUID = 1L;

    public Crash() {
      super("simulated crash after the provider accepted the request", null, false, false);
    }
  }

  private final String id;
  private final JsonMapper json = JsonMapper.builder().build();
  private final Deque<Fault> scripted = new ArrayDeque<>();
  private final Deque<ProviderRequest> received = new ArrayDeque<>();
  private final AtomicInteger calls = new AtomicInteger();
  private final Object lock = new Object();
  private Profile profile = Profile.HEALTHY;
  private Random random = new Random(1L);
  private Consumer<Duration> latencySink = d -> {};

  public StubModelProvider(String id) {
    this.id = id;
  }

  @Override
  public String id() {
    return id;
  }

  @Override
  public boolean hosted() {
    return false;
  }

  /** Queues faults for the next calls, in order. */
  public StubModelProvider script(Fault... faults) {
    synchronized (lock) {
      scripted.addAll(List.of(faults));
    }
    return this;
  }

  public StubModelProvider profile(Profile p) {
    synchronized (lock) {
      this.profile = p;
      this.random = new Random(p.seed());
    }
    return this;
  }

  /** Where reported latency goes (a test clock); by default nowhere. */
  public StubModelProvider onLatency(Consumer<Duration> sink) {
    synchronized (lock) {
      this.latencySink = sink;
    }
    return this;
  }

  public void reset() {
    synchronized (lock) {
      scripted.clear();
      received.clear();
      calls.set(0);
      profile = Profile.HEALTHY;
      random = new Random(1L);
      latencySink = d -> {};
    }
  }

  public int callCount() {
    return calls.get();
  }

  public List<ProviderRequest> received() {
    synchronized (lock) {
      return new ArrayList<>(received);
    }
  }

  @Override
  public ProviderResponse generate(ProviderRequest request) throws ProviderFailure {
    Fault fault;
    Duration latency;
    Consumer<Duration> sink;
    synchronized (lock) {
      calls.incrementAndGet();
      received.addLast(request);
      while (received.size() > 1_000) {
        received.removeFirst();
      }
      fault = scripted.isEmpty() ? drawn() : scripted.removeFirst();
      latency = latency();
      sink = latencySink;
    }
    sink.accept(latency);
    switch (fault) {
      case TIMEOUT ->
          throw new ProviderFailure(
              ProviderFailure.Kind.TRANSIENT, "TIMEOUT", ProviderFailure.Billing.POSSIBLY_BILLED);
      case RATE_LIMITED ->
          throw new ProviderFailure(
              ProviderFailure.Kind.TRANSIENT, "RATE_LIMITED", ProviderFailure.Billing.NOT_BILLED);
      case SERVER_ERROR ->
          throw new ProviderFailure(
              ProviderFailure.Kind.TRANSIENT,
              "SERVER_ERROR",
              ProviderFailure.Billing.POSSIBLY_BILLED);
      case PERMANENT_AUTH ->
          throw new ProviderFailure(
              ProviderFailure.Kind.PERMANENT, "AUTH", ProviderFailure.Billing.NOT_BILLED);
      case MALFORMED_ENVELOPE ->
          throw new ProviderFailure(
              ProviderFailure.Kind.MALFORMED, "ENVELOPE", ProviderFailure.Billing.POSSIBLY_BILLED);
      case REFUSAL ->
          throw new ProviderFailure(
              ProviderFailure.Kind.REFUSED,
              "SAFETY",
              ProviderFailure.Billing.POSSIBLY_BILLED,
              new ProviderResponse.Usage(estimateTokens(request), 0, true));
      case CRASH_AFTER_ACCEPT -> throw new Crash();
      default -> {
        // a normal or a content fault: answer
      }
    }
    String text = StubResponses.respond(json, request.userContent(), fault);
    int in = estimateTokens(request);
    int out = Math.max(1, (int) Math.ceil(text.length() / 4.0));
    return new ProviderResponse(
        text,
        "STOP",
        fault == Fault.NO_USAGE ? null : new ProviderResponse.Usage(in, out, true),
        "stub-1",
        "stub-" + request.requestId(),
        latency);
  }

  private Fault drawn() {
    if (profile.transientRate() <= 0 && profile.timeoutRate() <= 0) {
      return Fault.NONE;
    }
    double r = random.nextDouble();
    if (r < profile.timeoutRate()) {
      return Fault.TIMEOUT;
    }
    if (r < profile.timeoutRate() + profile.transientRate()) {
      return Fault.SERVER_ERROR;
    }
    return Fault.NONE;
  }

  private Duration latency() {
    long min = profile.minLatency().toMillis();
    long max = profile.maxLatency().toMillis();
    if (max <= 0) {
      return Duration.ZERO;
    }
    return Duration.ofMillis(min + (long) (random.nextDouble() * Math.max(0, max - min)));
  }

  private static int estimateTokens(ProviderRequest r) {
    int chars =
        (r.systemInstructions() == null ? 0 : r.systemInstructions().length())
            + (r.userContent() == null ? 0 : r.userContent().length());
    return Math.max(1, (int) Math.ceil(chars / 4.0));
  }
}
