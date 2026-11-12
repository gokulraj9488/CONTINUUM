package com.continuum.integration.connector.synthetic;

import com.continuum.integration.connector.Connector;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base of the synthetic connectors. A synthetic connector is a reference implementation of the
 * contract driven by a script, not a mock and not a real integration: it emits deterministic
 * canonical events, answers read-back from its own authoritative state, and reports a health status
 * that a scenario can set. Nothing here talks to a real system.
 */
public abstract class SyntheticSource implements Connector {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String sourceKey;
  private final List<String> queue = new ArrayList<>();
  private int counter = 0;
  private HealthStatus health;
  private Instant lastSuccess;
  private volatile Clock clock = Clock.systemUTC();

  protected SyntheticSource(String sourceKey) {
    this.sourceKey = sourceKey;
    this.health = new HealthStatus("HEALTHY", null, 0, "synthetic source");
  }

  /** Scenarios and tests use the application's clock so observation times are reproducible. */
  public void useClock(Clock clock) {
    this.clock = clock;
  }

  protected Clock clock() {
    return clock;
  }

  @Override
  public String sourceKey() {
    return sourceKey;
  }

  @Override
  public String connectorVersion() {
    return "synthetic-1.0.0";
  }

  @Override
  public Set<Capability> capabilities() {
    return Set.of(Capability.EVENTS, Capability.READBACK, Capability.HEALTH, Capability.MAPPING);
  }

  /** Scenario control: the status the next probe will report. */
  public synchronized void setHealth(String status, Integer lagSeconds, Instant now) {
    if (status.equals("HEALTHY")) {
      lastSuccess = now;
    }
    this.health = new HealthStatus(status, lastSuccess, lagSeconds, "synthetic source");
  }

  @Override
  public synchronized HealthStatus probe() {
    return health;
  }

  @Override
  public synchronized PollResult poll(String cursor, int max) {
    int from = cursor == null ? 0 : Integer.parseInt(cursor);
    int to = Math.min(queue.size(), from + Math.max(1, max));
    return new PollResult(new ArrayList<>(queue.subList(from, to)), Integer.toString(to));
  }

  /** The envelopes emitted so far (for tests and for pushing through the HTTP endpoints). */
  public synchronized List<String> emitted() {
    return List.copyOf(queue);
  }

  /** Builds a canonical envelope for a script step and queues it. */
  protected synchronized String emit(String type, Instant time, Map<String, Object> data) {
    counter++;
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("specversion", "1.0");
    m.put("id", sourceKey + "-evt-" + counter);
    m.put("source", "urn:continuum:synthetic:" + sourceKey);
    m.put("type", type);
    m.put("time", time.toString());
    m.put("datacontenttype", "application/json");
    m.put("sourcesystem", sourceKey);
    m.put("connectorversion", connectorVersion());
    m.put("data", data);
    String envelope = JSON.writeValueAsString(m);
    queue.add(envelope);
    lastSuccess = time;
    return envelope;
  }

  protected static Map<String, Object> data(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }
}
