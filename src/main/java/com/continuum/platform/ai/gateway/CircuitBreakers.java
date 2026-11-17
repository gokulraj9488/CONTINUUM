package com.continuum.platform.ai.gateway;

import com.continuum.platform.ai.AiProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One circuit breaker per provider and application instance (section 5.6). It opens after {@code
 * consecutiveFailures} transient failures in a row, or when at least {@code failureRate} of the
 * calls in the last {@code windowDuration} failed (with at least half a window of calls), and on
 * any permanent failure. It stays open for {@code openDuration}, then lets one probe through
 * (half-open). State is in memory, which is correct for the single-instance deployment that ADR-005
 * documents.
 */
final class CircuitBreakers {

  enum State {
    CLOSED,
    OPEN,
    HALF_OPEN
  }

  private static final class Circuit {
    State state = State.CLOSED;
    int consecutive;
    Instant openUntil = Instant.MIN;
    boolean probeInFlight;
    Instant probeStartedAt = Instant.MIN;
    final Deque<Instant> calls = new ArrayDeque<>();
    final Deque<Instant> failures = new ArrayDeque<>();
  }

  private final AiProperties.Circuit config;
  private final Map<String, Circuit> circuits = new ConcurrentHashMap<>();

  CircuitBreakers(AiProperties.Circuit config) {
    this.config = config;
  }

  private Circuit of(String provider) {
    return circuits.computeIfAbsent(provider, p -> new Circuit());
  }

  /** Whether a call to the provider may start now; a half-open circuit admits one probe. */
  synchronized boolean tryAcquire(String provider, Instant now) {
    Circuit c = of(provider);
    if (c.state == State.OPEN) {
      if (now.isBefore(c.openUntil)) {
        return false;
      }
      c.state = State.HALF_OPEN;
      c.probeInFlight = false;
    }
    if (c.state == State.HALF_OPEN) {
      // A probe that never reported back (its transaction failed before the call) expires.
      if (c.probeInFlight && now.isBefore(c.probeStartedAt.plus(config.openDuration()))) {
        return false;
      }
      c.probeInFlight = true;
      c.probeStartedAt = now;
    }
    return true;
  }

  synchronized void success(String provider, Instant now) {
    Circuit c = of(provider);
    record(c, now, false);
    c.consecutive = 0;
    c.state = State.CLOSED;
    c.probeInFlight = false;
  }

  /** A transient failure, or a permanent one ({@code forceOpen}). */
  synchronized void failure(String provider, Instant now, boolean forceOpen) {
    Circuit c = of(provider);
    record(c, now, true);
    c.consecutive++;
    boolean rateExceeded =
        c.calls.size() >= Math.max(2, config.window() / 2)
            && c.failures.size() >= Math.ceil(c.calls.size() * config.failureRate());
    if (forceOpen
        || c.state == State.HALF_OPEN
        || c.consecutive >= config.consecutiveFailures()
        || rateExceeded) {
      c.state = State.OPEN;
      c.openUntil = now.plus(config.openDuration());
      c.probeInFlight = false;
    }
  }

  /** A call that ended without saying anything about provider health (refusal, bad output). */
  synchronized void neutral(String provider) {
    Circuit c = of(provider);
    if (c.state == State.HALF_OPEN) {
      c.state = State.CLOSED;
    }
    c.probeInFlight = false;
  }

  /**
   * The admitted call never reached the provider (the tenant's budget refused it): the probe slot
   * is freed and the state is left as it was. Unlike {@link #neutral}, a half-open circuit stays
   * half- open, because nothing was learned about the provider (reviewer finding D7).
   */
  synchronized void release(String provider) {
    of(provider).probeInFlight = false;
  }

  synchronized State state(String provider, Instant now) {
    Circuit c = of(provider);
    if (c.state == State.OPEN && !now.isBefore(c.openUntil)) {
      return State.HALF_OPEN;
    }
    return c.state;
  }

  synchronized void reset() {
    circuits.clear();
  }

  private void record(Circuit c, Instant now, boolean failed) {
    Duration window = config.windowDuration();
    c.calls.addLast(now);
    if (failed) {
      c.failures.addLast(now);
    }
    Instant cutoff = now.minus(window);
    while (!c.calls.isEmpty()
        && (c.calls.peekFirst().isBefore(cutoff) || c.calls.size() > config.window())) {
      c.calls.removeFirst();
    }
    while (!c.failures.isEmpty() && c.failures.peekFirst().isBefore(cutoff)) {
      c.failures.removeFirst();
    }
    while (c.failures.size() > c.calls.size()) {
      c.failures.removeFirst();
    }
  }
}
