package com.continuum.testsupport;

import com.continuum.integration.app.IntegrationQueryService;
import com.continuum.integration.app.SourceSystemService;
import com.continuum.integration.app.SourceSystemService.RegisterSource;
import com.continuum.memory.resolution.EntityMatchService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.TestApi.Response;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/** Helpers for tests that drive events through the real ingestion and normalisation pipeline. */
public abstract class IntegrationFlowTest extends MemoryIntegrationTest {

  protected static final JsonMapper JSON = JsonMapper.builder().build();

  /** A registered source system and the actor that is allowed to send for it. */
  public record Src(
      TenantFixture tenant, String key, String actorSubject, UUID sourceId, CommandContext actor) {}

  @org.springframework.boot.test.web.server.LocalServerPort protected int port;

  @Autowired protected SourceSystemService sources;
  @Autowired protected IntegrationQueryService integration;
  @Autowired protected EntityMatchService matches;
  @Autowired protected TestSecretProvider secrets;

  protected Src registerSource(TenantFixture t, String key, String kind) {
    String subject = "svc-" + key + "-" + UUID.randomUUID().toString().substring(0, 6);
    CommandContext actor = source(t, subject, key);
    var view =
        sources.register(
            admin(t),
            new RegisterSource(key, "Synthetic " + key, kind, actor.actor().id(), "1.0.0"));
    return new Src(t, key, subject, view.sourceId(), actor);
  }

  protected String ingestToken(Src s) {
    return TestTokens.tokenWithScope(
        s.tenant().issuer(),
        s.tenant().claim(),
        s.actorSubject(),
        "continuum.events.ingest continuum.source:" + s.key());
  }

  protected static String envelope(
      Src s, String type, String id, Instant time, Map<String, Object> data) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("specversion", "1.0");
    m.put("id", id);
    m.put("source", "urn:test:" + s.key());
    m.put("type", type);
    m.put("time", time.toString());
    m.put("datacontenttype", "application/json");
    m.put("sourcesystem", s.key());
    m.put("connectorversion", "1.0.0");
    m.put("data", data);
    return JSON.writeValueAsString(m);
  }

  private TestApi sharedApi;
  private final java.util.concurrent.ConcurrentHashMap<String, String> tokens =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** One HTTP client for the whole test, so a load test does not create thousands of clients. */
  protected synchronized TestApi api() {
    if (sharedApi == null) {
      sharedApi = new TestApi(port);
    }
    return sharedApi;
  }

  protected Response send(Src s, String body) {
    String token =
        tokens.computeIfAbsent(
            s.tenant().id() + s.key() + (System.currentTimeMillis() / 240_000),
            k -> ingestToken(s));
    return api().post(token, "/api/v1/integration/events", body);
  }

  protected Map<String, Object> map(Response r) {
    return r.map();
  }

  protected static Map<String, Object> of(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  /** Runs the outbox worker until the pipeline is quiet, so asynchronous stages complete. */
  protected void drain() {
    for (int i = 0; i < 40; i++) {
      if (worker.pollOnce() == 0) {
        return;
      }
    }
  }

  protected UUID eventIdOf(Response r) {
    return UUID.fromString((String) r.map().get("eventId"));
  }

  protected CommandContext humanWithRole(TenantFixture t, String subject, String role) {
    return actor(t, subject, ActorType.HUMAN, List.of(role), List.of());
  }

  /** The entity a fact belongs to. */
  protected UUID subjectOf(CommandContext ctx, UUID factId) {
    return queries.factDetail(ctx, factId).fact().subjectEntityId();
  }
}
