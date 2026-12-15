package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.MemoryQueryService.Mode;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ConflictException;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestTokens;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * The ingestion path end to end on real PostgreSQL: authentication and scopes, tenant binding,
 * validation, idempotency, encryption at rest, normalisation with provenance, identity resolution,
 * late events, failure classes, retries and raw payload access.
 */
class EventIngestionIT extends IntegrationFlowTest {

  private static final Instant T = Instant.parse("2026-03-01T09:00:00Z");

  private static Map<String, Object> started(String ref, String name, String email) {
    Map<String, Object> d = of("personRef", ref, "effectiveAt", T.toString());
    if (name != null) {
      d.put("displayName", name);
    }
    if (email != null) {
      d.put("email", email);
    }
    return d;
  }

  private UUID personOf(CommandContext ctx, UUID eventId) {
    return subjectOf(ctx, integration.status(ctx, eventId).factIds().get(0));
  }

  @Test
  void acceptedEventIsEncryptedAtRestAndNormalisedWithFullProvenance() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    String body =
        envelope(
            hris, "person.employment.started", "evt-1", T, started("E1", "Alice Example", null));
    Response r = send(hris, body);
    assertThat(r.status()).isEqualTo(202);
    assertThat(r.map()).containsEntry("duplicate", false).containsEntry("status", "RECEIVED");
    UUID eventId = eventIdOf(r);

    // Encrypted at rest: no readable payload, a 96-bit nonce and a key reference with a version.
    var row =
        superuser()
            .sql(
                "select payload_ciphertext, payload_nonce, key_ref, key_version from integration.raw_payload where event_id = :e")
            .param("e", eventId)
            .query(
                (rs, i) ->
                    new Object[] {rs.getBytes(1), rs.getBytes(2), rs.getString(3), rs.getInt(4)})
            .single();
    String stored = new String((byte[]) row[0], StandardCharsets.ISO_8859_1);
    assertThat(stored).doesNotContain("Alice Example").doesNotContain("E1").doesNotContain("evt-1");
    assertThat((byte[]) row[1]).hasSize(12);
    assertThat(row[2]).isEqualTo("payload-default");
    assertThat(row[3])
        .as("NFR-09: sealed under the tenant's own key derived from master version 1")
        .isEqualTo(com.continuum.platform.secret.TenantKeys.derivedVersion(1));

    CommandContext admin = admin(t);
    assertThat(integration.status(admin, eventId).status()).isEqualTo("RECEIVED");
    drain();
    var status = integration.status(admin, eventId);
    assertThat(status.status()).isEqualTo("NORMALISED");
    assertThat(status.factIds()).isNotEmpty();
    assertThat(status.history().get(status.history().size() - 1).mappingVersion())
        .as("the mapping version that produced the facts is recorded with the event")
        .isNotBlank();
    assertThat(
            superuser()
                .sql(
                    "select count(*) from integration.event_fact_link where event_id = :e and mapping_version is not null")
                .param("e", eventId)
                .query(Long.class)
                .single())
        .as("every event-to-fact link records the mapping version")
        .isEqualTo(status.factIds().size());

    UUID person = subjectOf(admin, status.factIds().get(0));
    var fact = queries.factDetail(admin, status.factIds().get(0)).fact();
    assertThat(fact.basis()).isEqualTo(Basis.OBSERVED);
    assertThat(fact.sourceSystemKey()).isEqualTo("hris");
    assertThat(fact.sourceRecordRef()).isEqualTo("evt-1");
    assertThat(fact.actorId()).isEqualTo(hris.actor().actor().id());
    assertThat(entry(current(admin, person), "employment_status").effective().valueJson())
        .contains("ACTIVE");
  }

  @Test
  void theEnvelopeCorrelationIdIsCarriedToTheStoredEventAndToTheOutbox() throws Exception {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    var body =
        (tools.jackson.databind.node.ObjectNode)
            JSON.readTree(
                envelope(
                    hris,
                    "person.employment.started",
                    "evt-corr",
                    T,
                    started("E-corr", "Corr Person", null)));
    body.put("correlationid", "corr-test-123");
    Response r = send(hris, body.toString());
    assertThat(r.status()).isEqualTo(202);
    UUID eventId = eventIdOf(r);
    assertThat(
            superuser()
                .sql("select correlation_id from integration.raw_event where event_id = :e")
                .param("e", eventId)
                .query(String.class)
                .single())
        .isEqualTo("corr-test-123");
    assertThat(
            superuser()
                .sql(
                    "select count(*) from platform.outbox where tenant_id = :t and correlation_id = 'corr-test-123'")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .as("the outbox rows of the accepted event carry the correlation id")
        .isGreaterThan(0);
  }

  @Test
  void duplicateDeliveryCreatesNeitherASecondEventNorSecondFacts() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    String body =
        envelope(hris, "person.employment.started", "evt-dup", T, started("E2", "Bob", null));
    UUID first = eventIdOf(send(hris, body));
    drain();
    int facts = integration.status(admin(t), first).factIds().size();
    Response again = send(hris, body);
    assertThat(again.status()).isEqualTo(200);
    assertThat(again.map()).containsEntry("duplicate", true);
    assertThat(eventIdOf(again)).isEqualTo(first);
    drain();
    assertThat(integration.status(admin(t), first).factIds()).hasSize(facts);
    assertThat(
            superuser()
                .sql("select count(*) from integration.raw_event where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void theSameDedupKeyWithDifferentContentIsAConflictAndIsRecorded() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    assertThat(
            send(
                    hris,
                    envelope(
                        hris, "person.employment.started", "evt-k", T, started("E3", "Carl", null)))
                .status())
        .isEqualTo(202);
    Response r =
        send(
            hris,
            envelope(hris, "person.employment.started", "evt-k", T, started("E3", "Other", null)));
    assertThat(r.status()).isEqualTo(409);
    assertThat(r.map()).containsEntry("code", "EVENT_KEY_REUSED");
    assertThat(integration.recentRejections(admin(t), 10)).contains("EVENT_KEY_REUSED");
  }

  @Test
  void tenantIsTakenFromTheTokenNeverFromThePayload() {
    TenantFixture t = newTenant();
    TenantFixture other = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    Map<String, Object> m =
        new LinkedHashMap<>(
            JSON.readValue(
                envelope(hris, "person.employment.started", "evt-t1", T, started("E4", null, null)),
                Map.class));
    m.put("tenantid", other.id().toString());
    Response bad = send(hris, JSON.writeValueAsString(m));
    assertThat(bad.status()).isEqualTo(400);
    assertThat(bad.map()).containsEntry("code", "TENANT_MISMATCH");
    assertThat(
            superuser()
                .sql("select count(*) from integration.raw_event where tenant_id = :t")
                .param("t", other.id())
                .query(Long.class)
                .single())
        .as("nothing was stored for the tenant named in the payload")
        .isZero();

    m.put("id", "evt-t2");
    m.put("tenantid", t.id().toString());
    assertThat(send(hris, JSON.writeValueAsString(m)).status())
        .as("a matching assertion is accepted")
        .isEqualTo(202);
  }

  @Test
  void connectorScopesAndTheRegisteredActorAreEnforced() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    String body =
        envelope(hris, "person.employment.started", "evt-s1", T, started("E5", null, null));
    TestApi api = new TestApi(port);
    String subject = hris.actorSubject();

    String noScope = TestTokens.token(t.issuer(), t.claim(), subject);
    String ingestOnly =
        TestTokens.tokenWithScope(t.issuer(), t.claim(), subject, "continuum.events.ingest");
    String otherSource =
        TestTokens.tokenWithScope(
            t.issuer(), t.claim(), subject, "continuum.events.ingest continuum.source:other");
    for (String token : List.of(noScope, ingestOnly, otherSource)) {
      assertThat(api.post(token, "/api/v1/integration/events", body).status()).isEqualTo(403);
    }

    // A different SYSTEM actor that also holds the source grant is still not the registered actor.
    CommandContext impostor = source(t, "impostor", "hris");
    String token =
        TestTokens.tokenWithScope(
            t.issuer(),
            t.claim(),
            impostor.actor().subject(),
            "continuum.events.ingest continuum.source:hris");
    assertThat(api.post(token, "/api/v1/integration/events", body).status()).isEqualTo(403);

    // A human, even a tenant administrator, cannot ingest.
    String human =
        TestTokens.tokenWithScope(
            t.issuer(),
            t.claim(),
            t.adminSubject(),
            "continuum.events.ingest continuum.source:hris");
    assertThat(api.post(human, "/api/v1/integration/events", body).status()).isEqualTo(403);

    assertThat(send(hris, body).status()).as("the real connector still works").isEqualTo(202);
  }

  @Test
  void forgedExpiredAndMissingTokensAreRejectedBeforeAnythingIsStored() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    String body =
        envelope(hris, "person.employment.started", "evt-a1", T, started("E6", null, null));
    TestApi api = new TestApi(port);
    assertThat(api.post(null, "/api/v1/integration/events", body).status()).isEqualTo(401);
    assertThat(
            api.post(
                    TestTokens.forged(t.issuer(), t.claim(), hris.actorSubject()),
                    "/api/v1/integration/events",
                    body)
                .status())
        .isEqualTo(401);
    assertThat(
            api.post(
                    TestTokens.expired(t.issuer(), t.claim(), hris.actorSubject()),
                    "/api/v1/integration/events",
                    body)
                .status())
        .isEqualTo(401);
    assertThat(
            superuser()
                .sql("select count(*) from integration.raw_event where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void aSuspendedSourceIsRefusedAndCanBeReactivated() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    sources.setState(admin(t), hris.sourceId(), "SUSPENDED", "investigation");
    Response r =
        send(
            hris,
            envelope(hris, "person.employment.started", "evt-x1", T, started("E7", null, null)));
    assertThat(r.status()).isEqualTo(400);
    assertThat(r.map()).containsEntry("code", "SOURCE_SUSPENDED");
    sources.setState(admin(t), hris.sourceId(), "ACTIVE", null);
    assertThat(
            send(
                    hris,
                    envelope(
                        hris, "person.employment.started", "evt-x2", T, started("E7", null, null)))
                .status())
        .isEqualTo(202);
  }

  @Test
  void invalidEnvelopesAreRefusedWithStableCodesAndRecordedWithoutPayload() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("{not json", "ENVELOPE_INVALID_JSON");
    expected.put(
        envelope(hris, "person.employment.exploded", "b1", T, started("E8", null, null)),
        "UNKNOWN_EVENT_TYPE");
    expected.put(
        mutate(hris, "b2", m -> m.put("schemaversion", "2.0")), "UNSUPPORTED_SCHEMA_VERSION");
    expected.put(mutate(hris, "b3", m -> m.put("surprise", "x")), "UNKNOWN_ATTRIBUTE");
    expected.put(mutate(hris, "b4", m -> m.put("specversion", "0.3")), "UNSUPPORTED_SPECVERSION");
    expected.put(
        mutate(hris, "b5", m -> ((Map<String, Object>) m.get("data")).remove("personRef")),
        "PAYLOAD_FIELD_REQUIRED");
    expected.put(
        mutate(hris, "b6", m -> ((Map<String, Object>) m.get("data")).put("extra", "x")),
        "PAYLOAD_FIELD_UNKNOWN");
    expected.put(mutate(hris, "b7", m -> m.put("time", "yesterday")), "TIMESTAMP_INVALID");
    expected.put(
        mutate(hris, "b8", m -> m.put("time", Instant.now().plus(Duration.ofHours(2)).toString())),
        "EVENT_TIME_IN_FUTURE");
    expected.put(mutate(hris, "b9", m -> m.put("sourcesystem", "BAD KEY")), "SOURCE_KEY_INVALID");
    for (var e : expected.entrySet()) {
      Response r = send(hris, e.getKey());
      assertThat(r.status()).as(e.getValue()).isEqualTo(400);
      assertThat(r.map()).as(e.getValue()).containsEntry("code", e.getValue());
    }
    assertThat(integration.recentRejections(admin(t), 50))
        .contains("UNKNOWN_EVENT_TYPE", "PAYLOAD_FIELD_UNKNOWN");
    assertThat(
            superuser()
                .sql("select count(*) from integration.raw_event where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .as("a refused event is never stored as an event")
        .isZero();

    // A later minor version of a supported major is accepted.
    assertThat(send(hris, mutate(hris, "b10", m -> m.put("schemaversion", "1.7"))).status())
        .isEqualTo(202);
  }

  @SuppressWarnings("unchecked")
  private String mutate(Src s, String id, java.util.function.Consumer<Map<String, Object>> change) {
    Map<String, Object> m =
        new LinkedHashMap<>(
            JSON.readValue(
                envelope(s, "person.employment.started", id, T, started("EM-" + id, null, null)),
                Map.class));
    m.put("data", new LinkedHashMap<>((Map<String, Object>) m.get("data")));
    change.accept(m);
    return JSON.writeValueAsString(m);
  }

  @Test
  void anExactCrossSourceIdentifierLinksTheHolderAutomatically() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    CommandContext admin = admin(t);
    UUID hrEvent =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.started",
                    "h1",
                    T,
                    started("E10", "Dana Exact", null))));
    UUID idEvent =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.created",
                    "i1",
                    T,
                    of(
                        "accountRef",
                        "acct-10",
                        "accountIdentifier",
                        "dana",
                        "effectiveAt",
                        T.toString(),
                        "enabled",
                        true,
                        "employeeId",
                        "E10"))));
    drain();
    assertThat(integration.status(admin, idEvent).status()).isEqualTo("NORMALISED");
    UUID person = personOf(admin, hrEvent);
    var holds = entry(current(admin, person), "holds");
    assertThat(holds.effective().basis()).isEqualTo(Basis.OBSERVED);
    assertThat(holds.effective().sourceSystemKey()).isEqualTo("idp");
    assertThat(matches.pending(humanWithRole(t, "an1", "analyst"), 100)).isEmpty();
  }

  @Test
  void aStrongMatchIsOnlyAProposalUntilAHumanConfirmsIt() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    CommandContext admin = admin(t);
    CommandContext analyst = humanWithRole(t, "an2", "analyst");
    UUID hrEvent =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.started",
                    "h2",
                    T,
                    started("E11", "Eve", "eve@example.test"))));
    UUID idEvent =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.created",
                    "i2",
                    T,
                    of(
                        "accountRef",
                        "acct-11",
                        "accountIdentifier",
                        "eve",
                        "effectiveAt",
                        T.toString(),
                        "enabled",
                        true,
                        "email",
                        "eve@example.test"))));
    drain();
    assertThat(integration.status(admin, idEvent).status()).isEqualTo("REVIEW_REQUIRED");
    UUID person = personOf(admin, hrEvent);
    assertThat(current(admin, person).entries().stream().map(e -> e.predicate()))
        .as("a strong match does not create a link by itself")
        .doesNotContain("holds");

    var pending = matches.pending(analyst, 100);
    assertThat(pending).hasSize(1);
    assertThat(pending.get(0).classification()).isEqualTo("STRONG");
    assertThat(pending.get(0).candidateEntityId()).isEqualTo(person);

    matches.decide(analyst, pending.get(0).matchId(), "CONFIRMED", "checked with HR");
    var holds = entry(current(admin, person), "holds");
    assertThat(holds.effective().basis())
        .as("a human confirmation is an assertion")
        .isEqualTo(Basis.ASSERTED);
    assertThat(holds.effective().actorId()).isEqualTo(analyst.actor().id());
    assertThat(matches.pending(analyst, 100)).isEmpty();
    assertThatThrownBy(() -> matches.decide(analyst, pending.get(0).matchId(), "REJECTED", null))
        .isInstanceOf(ConflictException.class);
  }

  @Test
  void anAmbiguousMatchIsNeverResolvedAutomatically() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    CommandContext admin = admin(t);
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "h3",
            T,
            started("E12a", "Twin A", "twin@example.test")));
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "h4",
            T,
            started("E12b", "Twin B", "twin@example.test")));
    UUID idEvent =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.created",
                    "i3",
                    T,
                    of(
                        "accountRef",
                        "acct-12",
                        "accountIdentifier",
                        "twin",
                        "effectiveAt",
                        T.toString(),
                        "enabled",
                        true,
                        "email",
                        "twin@example.test"))));
    drain();
    assertThat(integration.status(admin, idEvent).status()).isEqualTo("REVIEW_REQUIRED");
    var pending = matches.pending(humanWithRole(t, "an3", "analyst"), 100);
    assertThat(pending).hasSize(2);
    assertThat(pending).allMatch(m -> m.classification().equals("AMBIGUOUS"));
    assertThat(
            superuser()
                .sql(
                    "select count(*) from memory.fact where tenant_id = :t and predicate = 'holds'")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void lateAndOutOfOrderEventsLandAtTheirOwnValidTime() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    CommandContext admin = admin(t);
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-11T00:00:00Z");
    // The termination arrives first, then the (older) start event arrives late.
    UUID term =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.terminated",
                    "o1",
                    end,
                    of("personRef", "E13", "effectiveAt", end.toString()))));
    drain();
    UUID late =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.started",
                    "o2",
                    start,
                    of("personRef", "E13", "effectiveAt", start.toString()))));
    drain();
    assertThat(integration.status(admin, late).status()).isEqualTo("NORMALISED");
    UUID person = personOf(admin, term);
    PointInTimeView during =
        queries.query(
            admin, person, Mode.WORLD_AT, Instant.parse("2026-01-05T00:00:00Z"), null, false);
    PointInTimeView after =
        queries.query(
            admin, person, Mode.WORLD_AT, Instant.parse("2026-01-12T00:00:00Z"), null, false);
    assertThat(entry(during, "employment_status").effective().valueJson()).contains("ACTIVE");
    assertThat(entry(after, "employment_status").effective().valueJson())
        .as("the late, older event did not overwrite the newer state")
        .contains("TERMINATED");
  }

  @Test
  void anEntitlementRevocationIsAPermanentMappingFailureNotASilentDrop() {
    TenantFixture t = newTenant();
    Src idp = registerSource(t, "idp", "IDP");
    UUID eventId =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.entitlement_changed",
                    "r1",
                    T,
                    of(
                        "accountRef",
                        "acct-14",
                        "assetRef",
                        "erp",
                        "granted",
                        false,
                        "effectiveAt",
                        T.toString()))));
    drain();
    var status = integration.status(admin(t), eventId);
    assertThat(status.status()).isEqualTo("FAILED_PERMANENT");
    assertThat(status.failureClass()).isEqualTo("MAPPING");
    assertThat(status.factIds()).isEmpty();
  }

  @Test
  void aTransientFailureIsRetriedAndRecoversOrEndsDead() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    CommandContext admin = admin(t);
    byte[] key = secrets.versions("payload-default").get(0).value();
    UUID recovering =
        eventIdOf(
            send(
                hris,
                envelope(hris, "person.employment.started", "f1", T, started("E15", null, null))));
    secrets.remove("payload-default");
    worker.pollOnce();
    assertThat(integration.status(admin, recovering).status()).isEqualTo("RETRYING");
    secrets.put("payload-default", 1, key);
    clock.advance(Duration.ofSeconds(5));
    drain();
    assertThat(integration.status(admin, recovering).status()).isEqualTo("NORMALISED");

    UUID doomed =
        eventIdOf(
            send(
                hris,
                envelope(hris, "person.employment.started", "f2", T, started("E16", null, null))));
    secrets.remove("payload-default");
    for (int i = 0; i < 12; i++) {
      worker.pollOnce();
      clock.advance(Duration.ofMinutes(10));
    }
    assertThat(integration.status(admin, doomed).status()).isEqualTo("DEAD");
    secrets.put("payload-default", 1, key);
  }

  @Test
  void rawPayloadsAreReadableOnlyByIntegrationAdminsAndAuditorsAndEveryReadIsAudited() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    UUID eventId =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.started",
                    "p1",
                    T,
                    started("E17", "Frank Raw", null))));
    humanWithRole(t, "intadmin", "integration_admin");
    humanWithRole(t, "an4", "analyst");
    humanWithRole(t, "aud", "auditor_readonly");
    TestApi api = new TestApi(port);
    String path = "/api/v1/integration/events/" + eventId + "/raw";

    Response ok = api.get(t.tokenFor("intadmin"), path);
    assertThat(ok.status()).isEqualTo(200);
    assertThat(ok.body()).contains("Frank Raw");
    assertThat(api.get(t.tokenFor("aud"), path).status()).isEqualTo(200);
    assertThat(api.get(t.tokenFor("an4"), path).status()).as("analyst").isEqualTo(403);
    assertThat(api.get(t.tokenFor(t.adminSubject()), path).status())
        .as("tenant admin")
        .isEqualTo(403);
    assertThat(api.get(ingestToken(hris), path).status()).as("the source itself").isEqualTo(403);

    TenantFixture other = newTenant();
    humanWithRole(other, "intadmin", "integration_admin");
    assertThat(api.get(other.tokenFor("intadmin"), path).status())
        .as("another tenant's integration admin")
        .isEqualTo(404);

    var reads =
        auditRecords(admin(t)).stream()
            .filter(a -> a.commandType().equals("integration.rawevent.read"))
            .toList();
    assertThat(reads).as("every attempt, allowed or denied, is audited").hasSize(5);
    assertThat(reads.stream().filter(a -> a.outcome().name().equals("SUCCESS"))).hasSize(2);
    assertThat(reads.stream().filter(a -> a.outcome().name().equals("DENIED"))).hasSize(3);
  }

  @Test
  void concurrentDeliveryOfTheSameEventYieldsExactlyOneEvent() throws Exception {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    String body = envelope(hris, "person.employment.started", "c1", T, started("E18", null, null));
    ExecutorService pool = Executors.newFixedThreadPool(8);
    List<Future<Response>> futures = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      Callable<Response> call = () -> send(hris, body);
      futures.add(pool.submit(call));
    }
    int created = 0;
    int duplicates = 0;
    for (Future<Response> f : futures) {
      Response r = f.get();
      if (r.status() == 202) {
        created++;
      } else if (r.status() == 200) {
        duplicates++;
      }
    }
    pool.shutdown();
    assertThat(created).isEqualTo(1);
    assertThat(duplicates).isEqualTo(7);
    drain();
    assertThat(
            superuser()
                .sql(
                    "select count(*) from integration.event_fact_link l join integration.raw_event e"
                        + " on e.event_id = l.event_id where e.tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .as("facts were created once")
        .isGreaterThan(0L);
    assertThat(
            superuser()
                .sql("select count(*) from integration.raw_event where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void aRegisteredSourceNeedsAGrantedSystemActor() {
    TenantFixture t = newTenant();
    CommandContext noGrant =
        actor(
            t,
            "svc-nogrant",
            com.continuum.platform.actor.ActorType.SYSTEM,
            List.of("source_system"),
            List.of());
    assertThatThrownBy(
            () ->
                sources.register(
                    admin(t),
                    new com.continuum.integration.app.SourceSystemService.RegisterSource(
                        "hris", "x", "HRIS", noGrant.actor().id(), "1")))
        .hasMessageContaining("grant");
  }
}
