package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.SimpleRequest;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import com.continuum.platform.actor.ActorType;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

/**
 * P2-AC-09: the generated OpenAPI document is valid, matches the committed snapshot, and EVERY
 * operation is exercised by a contract test that validates the real request and the real response
 * (success and error) against the document. Operation coverage is computed from the document, so a
 * new operation without a contract test fails.
 */
class OpenApiContractIT extends MemoryIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Path SNAPSHOT = Path.of("docs", "api", "openapi.json");

  @LocalServerPort int port;

  @org.springframework.beans.factory.annotation.Autowired
  com.continuum.testsupport.TestSecretProvider testSecrets;

  /**
   * The in-process Entra stub the live-source operations are exercised against (synthetic only).
   */
  static final com.continuum.demo.EntraStubServer ENTRA_STUB =
      com.continuum.demo.EntraStubServer.start(
          "contract-test-entra-secret",
          List.of(
              new com.continuum.demo.EntraStubServer.StubUser(
                  "00000000-0000-0000-0000-000000000001", "c1@synthetic.test", true, "E1")),
          List.of(),
          10);

  @org.springframework.test.context.DynamicPropertySource
  static void entra(org.springframework.test.context.DynamicPropertyRegistry r) {
    r.add("continuum.assurance.entra.enabled", () -> "true");
    r.add("continuum.assurance.entra.graph-base-url", ENTRA_STUB::baseUrl);
    r.add("continuum.assurance.entra.login-base-url", ENTRA_STUB::baseUrl);
    r.add("continuum.assurance.entra.max-attempts", () -> "2");
    r.add("continuum.assurance.entra.base-backoff-millis", () -> "1");
  }

  @org.junit.jupiter.api.AfterAll
  static void stopEntraStub() {
    ENTRA_STUB.close();
  }

  private TestApi api;
  private OpenApiInteractionValidator validator;
  private String specText;
  private final TreeSet<String> covered = new TreeSet<>();

  @org.springframework.beans.factory.annotation.Autowired
  com.continuum.testsupport.TestSecretProvider secretProvider;

  @org.springframework.test.context.DynamicPropertySource
  static void webhookPolicy(org.springframework.test.context.DynamicPropertyRegistry r) {
    r.add("continuum.webhooks.allowed-hosts", () -> "hooks.example.test");
  }

  private TenantFixture tenant;
  private String admin;
  private String analyst;
  private String privacy;
  private String hris;
  private String newAnalystId;

  @BeforeEach
  void setUp() {
    api = new TestApi(port);
    specText = api.get(null, "/v3/api-docs").body();
    validator = OpenApiInteractionValidator.createForInlineApiSpecification(specText).build();
    tenant = newTenant();
    analyst(tenant, "analyst-1");
    source(tenant, "svc-hris", "hris");
    actor(tenant, "dpo", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    admin = tenant.tokenFor(tenant.adminSubject());
    analyst = tenant.tokenFor("analyst-1");
    hris = tenant.tokenFor("svc-hris");
    privacy = tenant.tokenFor("dpo");
  }

  /**
   * Performs a call, validates request and response against the spec, and records the operation as
   * covered.
   */
  private Response call(
      String operationId,
      String method,
      String path,
      String token,
      Object body,
      int expectedStatus) {
    return call(operationId, method, path, token, body, expectedStatus, false);
  }

  private Response call(
      String operationId,
      String method,
      String path,
      String token,
      Object body,
      int expectedStatus,
      boolean responseOnlyAndUnauthenticated,
      String... headers) {
    Response r =
        switch (method) {
          case "GET" -> api.get(token, path);
          case "POST" ->
              headers.length > 0
                  ? api.postWithHeaders(token, path, body, headers)
                  : api.post(token, path, body);
          case "PUT" -> api.put(token, path, body);
          default -> throw new IllegalArgumentException(method);
        };
    assertThat(r.status())
        .as(operationId + " " + path + " -> " + r.body())
        .isEqualTo(expectedStatus);

    var request =
        switch (method) {
          case "GET" -> SimpleRequest.Builder.get(path.split("\\?")[0]);
          case "PUT" ->
              SimpleRequest.Builder.put(path.split("\\?")[0])
                  .withContentType("application/json")
                  .withBody(JSON.writeValueAsString(body));
          default ->
              SimpleRequest.Builder.post(path.split("\\?")[0])
                  .withContentType("application/json")
                  .withBody(
                      body == null
                          ? ""
                          : body instanceof String s ? s : JSON.writeValueAsString(body));
        };
    if (token != null) {
      request.withAuthorization("Bearer " + token);
    }
    request.withAccept("application/json");
    if (path.contains("?")) {
      for (String pair : path.split("\\?")[1].split("&")) {
        String[] kv = pair.split("=", 2);
        request.withQueryParam(kv[0], kv[1]);
      }
    }
    var response = SimpleResponse.Builder.status(r.status()).withBody(r.body());
    String contentType = r.header("Content-Type");
    if (contentType != null) {
      response.withContentType(contentType.split(";")[0]);
    }
    // A deliberately malformed request (expected 400) cannot satisfy the request schema, so for
    // those only the
    // RESPONSE is validated against the document.
    ValidationReport report =
        (expectedStatus == 400 || responseOnlyAndUnauthenticated)
            ? validator.validateResponse(
                path.split("\\?")[0],
                com.atlassian.oai.validator.model.Request.Method.valueOf(method),
                response.build())
            : validator.validate(request.build(), response.build());
    assertThat(report.hasErrors())
        .as("contract violations for %s %s: %s", method, path, report.getMessages())
        .isFalse();
    covered.add(operationId);
    return r;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> spec(String text) {
    return JSON.readValue(text, Map.class);
  }

  private TreeSet<String> operationIdsInSpec() {
    TreeSet<String> ids = new TreeSet<>();
    @SuppressWarnings("unchecked")
    Map<String, Map<String, Map<String, Object>>> paths =
        (Map<String, Map<String, Map<String, Object>>>) spec(specText).get("paths");
    paths
        .values()
        .forEach(item -> item.values().forEach(op -> ids.add((String) op.get("operationId"))));
    return ids;
  }

  @Test
  void theGeneratedDocumentIsAValidOpenApi3SpecWithCompleteOperations() {
    Map<String, Object> s = spec(specText);
    assertThat((String) s.get("openapi")).startsWith("3.");
    @SuppressWarnings("unchecked")
    Map<String, Object> info = (Map<String, Object>) s.get("info");
    assertThat(info).containsKeys("title", "version");
    @SuppressWarnings("unchecked")
    Map<String, Map<String, Map<String, Object>>> paths =
        (Map<String, Map<String, Map<String, Object>>>) s.get("paths");
    assertThat(paths).isNotEmpty();
    paths.forEach(
        (path, item) ->
            item.forEach(
                (method, op) -> {
                  String where = method.toUpperCase() + " " + path;
                  assertThat(op.get("operationId")).as(where + " has an operationId").isNotNull();
                  assertThat((String) op.get("summary")).as(where + " has a summary").isNotBlank();
                  assertThat(op.get("tags")).as(where + " has tags").isNotNull();
                  @SuppressWarnings("unchecked")
                  Map<String, Object> responses = (Map<String, Object>) op.get("responses");
                  assertThat(responses.keySet())
                      .as(where + " documents success and error responses")
                      .contains("400", "401", "403", "404", "500");
                  assertThat(op.toString())
                      .as(where + " does not expose the server-derived command context")
                      .doesNotContain("CommandContext");
                }));
    assertThat(operationIdsInSpec()).hasSizeGreaterThanOrEqualTo(14);
  }

  @Test
  void theGeneratedDocumentMatchesTheCommittedSnapshot() throws IOException {
    Map<String, Object> canonical = sorted(spec(specText));
    canonical.remove("servers"); // contains the random test port
    // Jackson's pretty printer uses the platform line separator; normalise so the snapshot is
    // identical everywhere.
    String rendered =
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(canonical).replace("\r\n", "\n")
            + "\n";
    if (!Files.exists(SNAPSHOT) || Boolean.getBoolean("openapi.update")) {
      Files.createDirectories(SNAPSHOT.getParent());
      Files.writeString(SNAPSHOT, rendered, StandardCharsets.UTF_8);
      System.out.println("OpenAPI snapshot written to " + SNAPSHOT + " (commit it)");
      return;
    }
    String committed = Files.readString(SNAPSHOT, StandardCharsets.UTF_8).replace("\r\n", "\n");
    assertThat(rendered)
        .as("the API changed: review it, then regenerate with -Dopenapi.update=true")
        .isEqualTo(committed);
  }

  @Test
  void theGeneratedDocumentIsStableAfterTheApiHasServedTraffic() {
    String before = render(specText);
    // Serve some traffic, then generate the document again.
    api.get(analyst, "/api/v1/memory/entities/" + UUID.randomUUID());
    api.post(admin, "/api/v1/audit/verification", null);
    String after = render(api.get(null, "/v3/api-docs").body());
    assertThat(after)
        .as("the generated OpenAPI document must not depend on prior requests")
        .isEqualTo(before);
  }

  private static String render(String text) {
    Map<String, Object> canonical = sorted(spec(text));
    canonical.remove("servers");
    return JSON.writerWithDefaultPrettyPrinter()
        .writeValueAsString(canonical)
        .replace("\r\n", "\n");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> sorted(Map<String, Object> in) {
    TreeMap<String, Object> out = new TreeMap<>();
    in.forEach((k, v) -> out.put(k, sortValue(v)));
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Object sortValue(Object v) {
    if (v instanceof Map<?, ?> m) {
      return sorted((Map<String, Object>) m);
    }
    if (v instanceof List<?> l) {
      return l.stream().map(OpenApiContractIT::sortValue).toList();
    }
    return v;
  }

  @Test
  void everyOperationIsExercisedAndItsRealResponsesConformToTheDocument() {
    // platform
    Response newAnalyst =
        call(
            "createActor",
            "POST",
            "/api/v1/actors",
            admin,
            Map.of(
                "type",
                "HUMAN",
                "subject",
                "new-analyst",
                "displayName",
                "New Analyst",
                "roles",
                List.of("analyst")),
            201);
    newAnalystId = (String) newAnalyst.map().get("id");
    call(
        "createActor",
        "POST",
        "/api/v1/actors",
        admin,
        Map.of(
            "type",
            "HUMAN",
            "subject",
            "new-analyst",
            "displayName",
            "N",
            "roles",
            List.of("analyst")),
        409);
    call("listActors", "GET", "/api/v1/actors", admin, null, 200);
    call("listActors", "GET", "/api/v1/actors", analyst, null, 403);

    // memory: entities
    Response person =
        call(
            "createEntity",
            "POST",
            "/api/v1/memory/entities",
            analyst,
            Map.of("type", "PERSON"),
            201);
    call(
        "createEntity",
        "POST",
        "/api/v1/memory/entities",
        analyst,
        Map.of("type", "NOT_A_TYPE"),
        400);
    UUID personId = UUID.fromString((String) person.map().get("id"));
    Response account =
        call(
            "createEntity",
            "POST",
            "/api/v1/memory/entities",
            hris,
            Map.of("type", "IDENTITY_ACCOUNT"),
            201);
    UUID accountId = UUID.fromString((String) account.map().get("id"));
    call("getEntity", "GET", "/api/v1/memory/entities/" + personId, analyst, null, 200);
    call("getEntity", "GET", "/api/v1/memory/entities/" + UUID.randomUUID(), analyst, null, 404);

    // memory: facts
    Response fact =
        call(
            "recordFact",
            "POST",
            "/api/v1/memory/facts",
            hris,
            Map.of(
                "entityId",
                accountId.toString(),
                "predicate",
                "enabled",
                "value",
                true,
                "validFrom",
                "2026-03-01T09:00:00Z",
                "basis",
                "OBSERVED",
                "sourceSystemKey",
                "hris",
                "idempotencyKey",
                "e1"),
            201);
    call(
        "recordFact",
        "POST",
        "/api/v1/memory/facts",
        hris,
        Map.of(
            "entityId",
            accountId.toString(),
            "predicate",
            "enabled",
            "value",
            true,
            "validFrom",
            "2026-03-01T09:00:00Z",
            "basis",
            "OBSERVED",
            "sourceSystemKey",
            "hris",
            "idempotencyKey",
            "e1"),
        200);
    call(
        "recordFact",
        "POST",
        "/api/v1/memory/facts",
        analyst,
        Map.of(
            "entityId",
            accountId.toString(),
            "predicate",
            "enabled",
            "value",
            true,
            "validFrom",
            "2026-03-01T09:00:00Z",
            "basis",
            "OBSERVED",
            "sourceSystemKey",
            "hris"),
        403);
    call("recordFact", "POST", "/api/v1/memory/facts", analyst, Map.of("predicate", "x"), 400);
    call(
        "getEntityFacts",
        "GET",
        "/api/v1/memory/entities/" + accountId + "/facts?mode=CURRENT",
        analyst,
        null,
        200);
    call(
        "getEntityFacts",
        "GET",
        "/api/v1/memory/entities/"
            + accountId
            + "/facts?mode=WORLD_AT&validAt=2026-03-02T00:00:00Z",
        analyst,
        null,
        200);
    call(
        "getEntityFacts",
        "GET",
        "/api/v1/memory/entities/"
            + accountId
            + "/facts?mode=AS_OF&validAt=2026-03-02T00:00:00Z&knownAt=2026-03-02T00:00:00Z",
        analyst,
        null,
        200);
    call(
        "getEntityFacts",
        "GET",
        "/api/v1/memory/entities/" + UUID.randomUUID() + "/facts?mode=CURRENT",
        analyst,
        null,
        404);
    call("getFact", "GET", "/api/v1/memory/facts/" + fact.map().get("factId"), admin, null, 200);
    call("getFact", "GET", "/api/v1/memory/facts/" + UUID.randomUUID(), admin, null, 404);
    call("listStaleConclusions", "GET", "/api/v1/memory/conclusions/stale", admin, null, 200);
    call("listStaleConclusions", "GET", "/api/v1/memory/conclusions/stale", hris, null, 403);

    // memory: evidence
    Response evidence =
        call(
            "registerEvidence",
            "POST",
            "/api/v1/memory/evidence",
            analyst,
            Map.of(
                "evidenceType",
                "DOCUMENT",
                "title",
                "T",
                "sourceSystemKey",
                "grc",
                "retentionClass",
                "STANDARD",
                "sensitivity",
                "LOW"),
            201);
    call(
        "registerEvidence",
        "POST",
        "/api/v1/memory/evidence",
        analyst,
        Map.of("evidenceType", "BAD"),
        400);
    // memory: file import of obligations, policies, controls and risks (FR-M-12)
    Map<String, Object> grcFile =
        Map.of(
            "fileName",
            "grc.csv",
            "format",
            "CSV",
            "content",
            "ref,type,title,inherent_rating\nR-1,RISK,Unauthorised access,High\n");
    call("importGrcRecords", "POST", "/api/v1/memory/imports", analyst, grcFile, 200);
    call("importGrcRecords", "POST", "/api/v1/memory/imports", hris, grcFile, 403);
    call(
        "importGrcRecords",
        "POST",
        "/api/v1/memory/imports",
        analyst,
        Map.of("fileName", "grc.csv", "format", "CSV", "content", "ref,type\nR-1,ASSET\n"),
        400);
    call(
        "getEvidence",
        "GET",
        "/api/v1/memory/evidence/" + evidence.map().get("evidenceId"),
        analyst,
        null,
        200);
    call("getEvidence", "GET", "/api/v1/memory/evidence/" + UUID.randomUUID(), analyst, null, 404);
    // memory: retained evidence (FR-M-11, V038)
    Map<String, Object> retained = new java.util.HashMap<>();
    retained.put("evidenceType", "LOG_EXTRACT");
    retained.put("title", "Extract");
    retained.put("sourceSystemKey", "grc");
    retained.put("retentionClass", "STANDARD");
    retained.put("sensitivity", "LOW");
    retained.put("contentType", "text/plain");
    retained.put(
        "contentBase64",
        java.util.Base64.getEncoder()
            .encodeToString("line 1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    Response kept =
        call(
            "registerEvidenceWithContent",
            "POST",
            "/api/v1/memory/evidence/files",
            analyst,
            retained,
            201);
    Map<String, Object> badEncoding = new java.util.HashMap<>(retained);
    badEncoding.put("contentBase64", "***");
    call(
        "registerEvidenceWithContent",
        "POST",
        "/api/v1/memory/evidence/files",
        analyst,
        badEncoding,
        400);
    call(
        "registerEvidenceWithContent",
        "POST",
        "/api/v1/memory/evidence/files",
        admin,
        retained,
        403);
    call(
        "getEvidenceContent",
        "GET",
        "/api/v1/memory/evidence/" + kept.map().get("evidenceId") + "/content",
        analyst,
        null,
        200);
    call(
        "getEvidenceContent",
        "GET",
        "/api/v1/memory/evidence/" + evidence.map().get("evidenceId") + "/content",
        analyst,
        null,
        409);
    call(
        "getEvidenceContent",
        "GET",
        "/api/v1/memory/evidence/" + UUID.randomUUID() + "/content",
        analyst,
        null,
        404);

    // memory: erasure
    call(
        "eraseDataSubject",
        "POST",
        "/api/v1/memory/entities/" + personId + "/erasure",
        privacy,
        Map.of("reason", "request", "legalBasisReference", "GDPR 17"),
        200);
    call(
        "eraseDataSubject",
        "POST",
        "/api/v1/memory/entities/" + personId + "/erasure",
        analyst,
        Map.of("reason", "r", "legalBasisReference", "b"),
        403);
    call(
        "eraseDataSubject",
        "POST",
        "/api/v1/memory/entities/" + UUID.randomUUID() + "/erasure",
        privacy,
        Map.of("reason", "r", "legalBasisReference", "b"),
        404);

    // audit and outbox
    call(
        "listAuditRecords",
        "GET",
        "/api/v1/audit/records?afterSequence=0&limit=50",
        admin,
        null,
        200);
    call("listAuditRecords", "GET", "/api/v1/audit/records", analyst, null, 403);
    call("verifyAuditChain", "POST", "/api/v1/audit/verification", admin, null, 200);
    call("verifyAuditChain", "POST", "/api/v1/audit/verification", analyst, null, 403);
    call("listDeadOutboxEvents", "GET", "/api/v1/outbox/dead", admin, null, 200);
    call("listDeadOutboxEvents", "GET", "/api/v1/outbox/dead", analyst, null, 403);

    phase3Operations();
    phase4Operations();
    phase5Operations();
    productEvolutionOperations();
    assuranceOperations();

    TreeSet<String> missing = new TreeSet<>(operationIdsInSpec());
    missing.removeAll(covered);
    assertThat(missing).as("operations in the document without a contract test").isEmpty();
    System.out.printf(
        "P2-AC-09 evidence: %d of %d operations covered by contract tests%n",
        covered.size(), operationIdsInSpec().size());
  }

  private static String envelope(String id, String type, String time, String source, Object data) {
    return JSON.writeValueAsString(
        Map.of(
            "specversion",
            "1.0",
            "id",
            id,
            "source",
            "urn:t",
            "type",
            type,
            "time",
            time,
            "sourcesystem",
            source,
            "connectorversion",
            "1",
            "data",
            data));
  }

  /** Phase 3 operations: integration, resolution, intelligence, replay, webhooks. */
  private void phase3Operations() {
    String stamp = "2026-03-01T09:00:00Z";
    UUID hrisActor = actorDirectory.findBySubject(tenant.id(), "svc-hris").orElseThrow().id();
    actor(tenant, "svc-idp", ActorType.SYSTEM, List.of("source_system"), List.of("idp"));
    UUID idpActor = actorDirectory.findBySubject(tenant.id(), "svc-idp").orElseThrow().id();
    actor(tenant, "intadmin", ActorType.HUMAN, List.of("integration_admin"), List.of());
    String intAdmin = tenant.tokenFor("intadmin");

    // sources
    call(
        "registerSource",
        "POST",
        "/api/v1/integration/sources",
        admin,
        Map.of(
            "key",
            "hris",
            "displayName",
            "HRIS",
            "kind",
            "HRIS",
            "actorId",
            hrisActor.toString(),
            "connectorVersion",
            "1"),
        201);
    Response idpSource =
        call(
            "registerSource",
            "POST",
            "/api/v1/integration/sources",
            admin,
            Map.of(
                "key",
                "idp",
                "displayName",
                "IDP",
                "kind",
                "IDP",
                "actorId",
                idpActor.toString(),
                "connectorVersion",
                "1"),
            201);
    call(
        "registerSource",
        "POST",
        "/api/v1/integration/sources",
        admin,
        Map.of(
            "key",
            "x",
            "displayName",
            "X",
            "kind",
            "NOPE",
            "actorId",
            hrisActor.toString(),
            "connectorVersion",
            "1"),
        400);
    call(
        "registerSource",
        "POST",
        "/api/v1/integration/sources",
        analyst,
        Map.of(
            "key",
            "y",
            "displayName",
            "Y",
            "kind",
            "HRIS",
            "actorId",
            hrisActor.toString(),
            "connectorVersion",
            "1"),
        403);
    call("listSources", "GET", "/api/v1/integration/sources", admin, null, 200);
    call("listSources", "GET", "/api/v1/integration/sources", analyst, null, 403);
    String idpSourceId = (String) idpSource.map().get("sourceId");
    call(
        "setSourceState",
        "POST",
        "/api/v1/integration/sources/" + idpSourceId + "/state",
        admin,
        Map.of("state", "SUSPENDED", "reason", "test"),
        200);
    call(
        "setSourceState",
        "POST",
        "/api/v1/integration/sources/" + idpSourceId + "/state",
        admin,
        Map.of("state", "ACTIVE"),
        200);
    call(
        "setSourceState",
        "POST",
        "/api/v1/integration/sources/" + idpSourceId + "/state",
        admin,
        Map.of("state", "BOGUS"),
        400);
    call(
        "setSourceState",
        "POST",
        "/api/v1/integration/sources/" + UUID.randomUUID() + "/state",
        admin,
        Map.of("state", "ACTIVE"),
        404);

    // rules first, so the events below produce findings
    call("installBuiltInRules", "POST", "/api/v1/intelligence/rules/builtin", admin, null, 200);
    call("installBuiltInRules", "POST", "/api/v1/intelligence/rules/builtin", analyst, null, 403);

    // event ingestion: connector token with scopes, and the signed webhook
    String hrisToken =
        com.continuum.testsupport.TestTokens.tokenWithScope(
            tenant.issuer(),
            tenant.claim(),
            "svc-hris",
            "continuum.events.ingest continuum.source:hris");
    String idpToken =
        com.continuum.testsupport.TestTokens.tokenWithScope(
            tenant.issuer(),
            tenant.claim(),
            "svc-idp",
            "continuum.events.ingest continuum.source:idp");
    String start =
        envelope(
            "h1",
            "person.employment.started",
            stamp,
            "hris",
            Map.of("personRef", "E1", "effectiveAt", stamp, "email", "c@example.test"));
    Response accepted =
        call("ingestEvent", "POST", "/api/v1/integration/events", hrisToken, start, 202);
    call("ingestEvent", "POST", "/api/v1/integration/events", hrisToken, start, 200);
    call("ingestEvent", "POST", "/api/v1/integration/events", hrisToken, "{}", 400);
    call("ingestEvent", "POST", "/api/v1/integration/events", hris, start, 403);
    call(
        "ingestEvent",
        "POST",
        "/api/v1/integration/events",
        idpToken,
        envelope(
            "i1",
            "identity.account.created",
            stamp,
            "idp",
            Map.of(
                "accountRef",
                "acct-1",
                "accountIdentifier",
                "c",
                "effectiveAt",
                stamp,
                "enabled",
                true,
                "privileged",
                true,
                "email",
                "c@example.test")),
        202);

    UUID hrisSourceId =
        UUID.fromString(
            (String)
                api.get(admin, "/api/v1/integration/sources").list().stream()
                    .filter(m -> "hris".equals(m.get("key")))
                    .findFirst()
                    .orElseThrow()
                    .get("sourceId"));
    byte[] secret = secretProvider.randomKey();
    secretProvider.put("inbound-" + hrisSourceId, 1, secret);
    String signedBody =
        envelope(
            "w1",
            "person.employment.started",
            stamp,
            "hris",
            Map.of("personRef", "E2", "effectiveAt", stamp));
    long ts = java.time.Instant.now().getEpochSecond();
    String sig =
        com.continuum.integration.security.WebhookAuthenticator.sign(
            secret, ts, signedBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    String webhookPath = "/api/v1/integration/webhooks/" + tenant.slug() + "/hris";
    call(
        "receiveSignedWebhook",
        "POST",
        webhookPath,
        null,
        signedBody,
        202,
        true,
        "X-Continuum-Timestamp",
        Long.toString(ts),
        "X-Continuum-Signature",
        sig);
    call(
        "receiveSignedWebhook",
        "POST",
        webhookPath,
        null,
        signedBody,
        200,
        true,
        "X-Continuum-Timestamp",
        Long.toString(ts),
        "X-Continuum-Signature",
        sig);
    call(
        "receiveSignedWebhook",
        "POST",
        webhookPath,
        null,
        signedBody,
        401,
        true,
        "X-Continuum-Timestamp",
        Long.toString(ts),
        "X-Continuum-Signature",
        "v1=00");
    worker();

    String eventId = (String) accepted.map().get("eventId");
    call("listEvents", "GET", "/api/v1/integration/events?limit=10", admin, null, 200);
    call("listEvents", "GET", "/api/v1/integration/events", analyst, null, 403);
    call("getEventStatus", "GET", "/api/v1/integration/events/" + eventId, admin, null, 200);
    call(
        "getEventStatus",
        "GET",
        "/api/v1/integration/events/" + UUID.randomUUID(),
        admin,
        null,
        404);
    call(
        "readRawEvent",
        "GET",
        "/api/v1/integration/events/" + eventId + "/raw",
        intAdmin,
        null,
        200);
    call("readRawEvent", "GET", "/api/v1/integration/events/" + eventId + "/raw", admin, null, 403);
    call("listRejections", "GET", "/api/v1/integration/rejections", admin, null, 200);
    call("listPolicyRollouts", "GET", "/api/v1/platform/policy-rollouts", admin, null, 200);
    call("listPolicyRollouts", "GET", "/api/v1/platform/policy-rollouts", hris, null, 403);
    // FR-A-02: per-tenant roles and permissions
    call("getTenantPolicy", "GET", "/api/v1/platform/policy", admin, null, 200);
    call("getTenantPolicy", "GET", "/api/v1/platform/policy", hris, null, 403);
    Map<String, Object> defineRole =
        Map.of(
            "reason",
            "Access reviewers read the audit log",
            "grant",
            List.of(Map.of("role", "custom_access_reviewer", "action", "audit.read")),
            "revoke",
            List.of());
    call("changeTenantPolicy", "POST", "/api/v1/platform/policy/changes", admin, defineRole, 201);
    call("changeTenantPolicy", "POST", "/api/v1/platform/policy/changes", admin, defineRole, 409);
    call(
        "changeTenantPolicy",
        "POST",
        "/api/v1/platform/policy/changes",
        admin,
        Map.of(
            "reason",
            "x",
            "grant",
            List.of(Map.of("role", "ai_system", "action", "audit.read")),
            "revoke",
            List.of()),
        400);
    call("changeTenantPolicy", "POST", "/api/v1/platform/policy/changes", analyst, defineRole, 403);

    Map<String, Object> assign =
        Map.of("customRoles", List.of("custom_access_reviewer"), "reason", "Q1 review");
    call(
        "setCustomRoles",
        "PUT",
        "/api/v1/platform/actors/" + newAnalystId + "/custom-roles",
        admin,
        assign,
        200);
    call(
        "setCustomRoles",
        "PUT",
        "/api/v1/platform/actors/" + newAnalystId + "/custom-roles",
        analyst,
        assign,
        403);
    call(
        "setCustomRoles",
        "PUT",
        "/api/v1/platform/actors/" + UUID.randomUUID() + "/custom-roles",
        admin,
        assign,
        404);

    // identity matches
    Response pending =
        call("listPendingMatches", "GET", "/api/v1/memory/matches", analyst, null, 200);
    call("listPendingMatches", "GET", "/api/v1/memory/matches", hris, null, 403);
    String matchId = (String) pending.list().get(0).get("matchId");
    call(
        "decideMatch",
        "POST",
        "/api/v1/memory/matches/" + matchId + "/decision",
        analyst,
        Map.of("decision", "NOPE"),
        400);
    call(
        "decideMatch",
        "POST",
        "/api/v1/memory/matches/" + UUID.randomUUID() + "/decision",
        analyst,
        Map.of("decision", "REJECTED"),
        404);
    call(
        "decideMatch",
        "POST",
        "/api/v1/memory/matches/" + matchId + "/decision",
        analyst,
        Map.of("decision", "REJECTED", "reason", "other person"),
        200);
    call(
        "decideMatch",
        "POST",
        "/api/v1/memory/matches/" + matchId + "/decision",
        analyst,
        Map.of("decision", "CONFIRMED"),
        409);

    // rules
    String doc =
        "{\"ruleKey\":\"R-CONTRACT-1\",\"rootType\":\"PERSON\",\"triggers\":[{\"predicate\":\"employment_status\",\"root\":\"self\"}],"
            + "\"conditions\":[{\"op\":\"fact\",\"entity\":\"root\",\"predicate\":\"employment_status\",\"test\":{\"eq\":\"TERMINATED\"}}],"
            + "\"output\":{\"findingType\":\"CONTRACT_TEST\",\"severity\":{\"base\":\"LOW\"}}}";
    call("createRuleVersion", "POST", "/api/v1/intelligence/rules", analyst, doc, 201);
    call(
        "createRuleVersion",
        "POST",
        "/api/v1/intelligence/rules",
        analyst,
        "{\"ruleKey\":\"bad\"}",
        400);
    call("createRuleVersion", "POST", "/api/v1/intelligence/rules", hris, doc, 403);
    call("listRules", "GET", "/api/v1/intelligence/rules", analyst, null, 200);
    call("listRules", "GET", "/api/v1/intelligence/rules", hris, null, 403);
    call(
        "getRuleVersion",
        "GET",
        "/api/v1/intelligence/rules/R-CONTRACT-1/versions/1",
        analyst,
        null,
        200);
    call(
        "getRuleVersion",
        "GET",
        "/api/v1/intelligence/rules/R-CONTRACT-1/versions/9",
        analyst,
        null,
        404);
    call(
        "activateRuleVersion",
        "POST",
        "/api/v1/intelligence/rules/R-CONTRACT-1/versions/1/activation",
        admin,
        null,
        200);
    call(
        "activateRuleVersion",
        "POST",
        "/api/v1/intelligence/rules/R-CONTRACT-1/versions/1/activation",
        analyst,
        null,
        403);
    call(
        "activateRuleVersion",
        "POST",
        "/api/v1/intelligence/rules/R-NOPE/versions/1/activation",
        admin,
        null,
        404);
    call(
        "deactivateRule",
        "POST",
        "/api/v1/intelligence/rules/R-CONTRACT-1/deactivation",
        admin,
        null,
        200);
    call(
        "deactivateRule",
        "POST",
        "/api/v1/intelligence/rules/R-NOPE/deactivation",
        admin,
        null,
        404);

    // findings and evaluations
    Response findings =
        call("listFindings", "GET", "/api/v1/intelligence/findings?limit=20", analyst, null, 200);
    call("listFindings", "GET", "/api/v1/intelligence/findings", hris, null, 403);
    String findingId = (String) findings.list().get(0).get("findingId");
    Response finding =
        call("getFinding", "GET", "/api/v1/intelligence/findings/" + findingId, analyst, null, 200);
    call(
        "getFinding",
        "GET",
        "/api/v1/intelligence/findings/" + UUID.randomUUID(),
        analyst,
        null,
        404);
    @SuppressWarnings("unchecked")
    String evaluationId =
        (String)
            ((Map<String, Object>) ((List<Object>) finding.map().get("versions")).get(0))
                .get("evaluationId");
    call(
        "getEvaluation",
        "GET",
        "/api/v1/intelligence/evaluations/" + evaluationId,
        analyst,
        null,
        200);
    call(
        "getEvaluation",
        "GET",
        "/api/v1/intelligence/evaluations/" + UUID.randomUUID(),
        analyst,
        null,
        404);

    // dry-run, replay, runs
    Response dry =
        call(
            "dryRunRule",
            "POST",
            "/api/v1/intelligence/runs/dry-run",
            analyst,
            Map.of(
                "ruleKey",
                "R-ACCESS-001",
                "version",
                1,
                "from",
                "2026-01-01T00:00:00Z",
                "to",
                "2030-01-01T00:00:00Z"),
            200);
    call(
        "dryRunRule",
        "POST",
        "/api/v1/intelligence/runs/dry-run",
        analyst,
        Map.of(
            "ruleKey",
            "R-ACCESS-001",
            "version",
            1,
            "from",
            "2030-01-01T00:00:00Z",
            "to",
            "2026-01-01T00:00:00Z"),
        400);
    call(
        "dryRunRule",
        "POST",
        "/api/v1/intelligence/runs/dry-run",
        hris,
        Map.of(
            "ruleKey",
            "R-ACCESS-001",
            "version",
            1,
            "from",
            "2026-01-01T00:00:00Z",
            "to",
            "2030-01-01T00:00:00Z"),
        403);
    call(
        "replayRule",
        "POST",
        "/api/v1/intelligence/runs/replay",
        analyst,
        Map.of("ruleKey", "R-ACCESS-001", "version", 1),
        200);
    call(
        "replayRule",
        "POST",
        "/api/v1/intelligence/runs/replay",
        analyst,
        Map.of("ruleKey", "R-NOPE", "version", 1),
        404);
    call(
        "getRun", "GET", "/api/v1/intelligence/runs/" + dry.map().get("runId"), analyst, null, 200);
    call("getRun", "GET", "/api/v1/intelligence/runs/" + UUID.randomUUID(), analyst, null, 404);

    // webhooks
    secretProvider.put("outbound-contract", 1, secretProvider.randomKey());
    Response sub =
        call(
            "createWebhookSubscription",
            "POST",
            "/api/v1/intelligence/webhooks",
            admin,
            Map.of(
                "name",
                "siem",
                "url",
                "https://hooks.example.test/a",
                "secretRef",
                "outbound-contract"),
            201);
    call(
        "createWebhookSubscription",
        "POST",
        "/api/v1/intelligence/webhooks",
        admin,
        Map.of(
            "name", "bad", "url", "http://evil.example.test/a", "secretRef", "outbound-contract"),
        400);
    call(
        "createWebhookSubscription",
        "POST",
        "/api/v1/intelligence/webhooks",
        analyst,
        Map.of(
            "name", "x", "url", "https://hooks.example.test/a", "secretRef", "outbound-contract"),
        403);
    call("listWebhookSubscriptions", "GET", "/api/v1/intelligence/webhooks", admin, null, 200);
    String subId = (String) sub.map().get("subscriptionId");
    call(
        "listWebhookDeliveries",
        "GET",
        "/api/v1/intelligence/webhooks/" + subId + "/deliveries",
        admin,
        null,
        200);
    call(
        "listWebhookDeliveries",
        "GET",
        "/api/v1/intelligence/webhooks/" + UUID.randomUUID() + "/deliveries",
        admin,
        null,
        404);
    call(
        "disableWebhookSubscription",
        "POST",
        "/api/v1/intelligence/webhooks/" + subId + "/disable",
        admin,
        null,
        200);
    call(
        "disableWebhookSubscription",
        "POST",
        "/api/v1/intelligence/webhooks/" + UUID.randomUUID() + "/disable",
        admin,
        null,
        404);
  }

  /** Phase 4 operations: investigations, actions and claims, approvals, verification, outcomes. */
  @SuppressWarnings("unchecked")
  private void phase4Operations() {
    actor(tenant, "iam-1", ActorType.HUMAN, List.of("action_owner"), List.of());
    actor(tenant, "verifier-1", ActorType.HUMAN, List.of("verifier"), List.of());
    actor(tenant, "approver-1", ActorType.HUMAN, List.of("approver"), List.of());
    actor(tenant, "risk-1", ActorType.HUMAN, List.of("risk_acceptor"), List.of());
    actor(tenant, "auditor-1", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    String iam = tenant.tokenFor("iam-1");
    String verifier = tenant.tokenFor("verifier-1");
    String approver = tenant.tokenFor("approver-1");
    String risk = tenant.tokenFor("risk-1");
    String auditor = tenant.tokenFor("auditor-1");
    UUID iamId = actorDirectory.findBySubject(tenant.id(), "iam-1").orElseThrow().id();
    String base = "/api/v1/investigations";
    String evidenceId =
        evidence
            .register(
                contextFor(tenant, "analyst-1"),
                new com.continuum.memory.app.EvidenceService.RegisterEvidence(
                    "DOCUMENT",
                    "Disable ticket",
                    "d",
                    "grc",
                    "ref-p4",
                    "a".repeat(64),
                    null,
                    "STANDARD",
                    "LOW",
                    null))
            .evidenceId()
            .toString();

    String findingId =
        (String)
            call(
                    "listFindings",
                    "GET",
                    "/api/v1/intelligence/findings?limit=20",
                    analyst,
                    null,
                    200)
                .list()
                .get(0)
                .get("findingId");

    // creation, listing, reading
    call("createInvestigation", "POST", base, hris, Map.of("findingId", findingId), 403);
    call("createInvestigation", "POST", base, analyst, Map.of(), 400);
    Response created =
        call("createInvestigation", "POST", base, analyst, Map.of("findingId", findingId), 201);
    String id = (String) created.map().get("investigationId");
    call("createInvestigation", "POST", base, analyst, Map.of("findingId", findingId), 200);
    // FR-I-01: manually, without a finding; findings are linked later, at most one case each.
    String manualId =
        (String)
            call("createInvestigation", "POST", base, analyst, Map.of("title", "Manual case"), 201)
                .map()
                .get("investigationId");
    call(
        "linkInvestigationFinding",
        "POST",
        base + "/" + id + "/findings",
        analyst,
        Map.of("findingId", findingId),
        200);
    call(
        "linkInvestigationFinding",
        "POST",
        base + "/" + manualId + "/findings",
        analyst,
        Map.of("findingId", findingId),
        409);
    call(
        "linkInvestigationFinding",
        "POST",
        base + "/" + manualId + "/findings",
        hris,
        Map.of("findingId", findingId),
        403);
    call("listInvestigations", "GET", base + "?limit=10", analyst, null, 200);
    call("listInvestigations", "GET", base, hris, null, 403);
    call("getInvestigation", "GET", base + "/" + id, analyst, null, 200);
    call("getInvestigation", "GET", base + "/" + UUID.randomUUID(), analyst, null, 404);
    call("getInvestigationTimeline", "GET", base + "/" + id + "/timeline", analyst, null, 200);
    call(
        "updateInvestigationDetails",
        "POST",
        base + "/" + id + "/details",
        analyst,
        Map.of("hypothesis", "Sync delay"),
        200);
    call("startInvestigation", "POST", base + "/" + id + "/start", analyst, null, 200);

    // actions, approval of a high-impact action, claims
    Map<String, Object> action =
        Map.of(
            "description", "Disable the account",
            "assigneeId", iamId.toString(),
            "acceptanceCriteria", "The account is disabled",
            "impactClass", "MEDIUM");
    call("requestRemediationAction", "POST", base + "/" + id + "/actions", hris, action, 403);
    Response first =
        call(
            "requestRemediationAction", "POST", base + "/" + id + "/actions", analyst, action, 201);
    String firstId = (String) first.map().get("actionId");
    Response high =
        call(
            "requestRemediationAction",
            "POST",
            base + "/" + id + "/actions",
            analyst,
            Map.of(
                "description", "Rotate the credentials",
                "assigneeId", iamId.toString(),
                "acceptanceCriteria", "Credentials rotated",
                "impactClass", "HIGH"),
            201);
    String highId = (String) high.map().get("actionId");
    String requestId = (String) high.map().get("approvalRequestId");
    Response request =
        call(
            "getApprovalRequest",
            "GET",
            base + "/approval-requests/" + requestId,
            approver,
            null,
            200);
    call(
        "getApprovalRequest",
        "GET",
        base + "/approval-requests/" + UUID.randomUUID(),
        approver,
        null,
        404);
    String hash = (String) request.map().get("packageHash");
    call(
        "decideApprovalRequest",
        "POST",
        base + "/approval-requests/" + requestId + "/decision",
        analyst,
        Map.of("decision", "APPROVED", "justification", "ok", "packageHash", hash),
        403);
    call(
        "decideApprovalRequest",
        "POST",
        base + "/approval-requests/" + requestId + "/decision",
        approver,
        Map.of("decision", "APPROVED", "justification", "Reviewed", "packageHash", hash),
        200);
    call("startRemediationAction", "POST", base + "/actions/" + firstId + "/start", iam, null, 200);
    call(
        "startRemediationAction",
        "POST",
        base + "/actions/" + UUID.randomUUID() + "/start",
        iam,
        null,
        404);
    call(
        "withdrawRemediationAction",
        "POST",
        base + "/actions/" + highId + "/withdraw",
        analyst,
        Map.of("reason", "Not needed"),
        200);

    // verification
    Response requirement =
        call(
            "defineVerificationRequirement",
            "POST",
            base + "/" + id + "/verification-requirements",
            analyst,
            Map.of(
                "predicate",
                Map.of("description", "Reviewed by someone else"),
                "method",
                "INDEPENDENT_ATTESTATION"),
            201);
    String requirementId = (String) requirement.map().get("requirementId");
    call(
        "claimRemediationAction",
        "POST",
        base + "/actions/" + firstId + "/claims",
        hris,
        Map.of("statement", "Done"),
        403);
    call(
        "claimRemediationAction",
        "POST",
        base + "/actions/" + firstId + "/claims",
        iam,
        Map.of("statement", "I disabled the account"),
        201);
    call(
        "runVerification",
        "POST",
        base + "/verification-requirements/" + requirementId + "/runs",
        analyst,
        null,
        409);
    call(
        "requestVerificationException",
        "POST",
        base + "/" + id + "/verification-exceptions",
        analyst,
        Map.of("requirementId", requirementId, "justification", "Source unavailable"),
        201);
    call(
        "attestVerification",
        "POST",
        base + "/verification-requirements/" + requirementId + "/attestations",
        iam,
        Map.of("result", "VERIFIED", "statement", "Confirmed", "evidenceIds", List.of(evidenceId)),
        403);
    call(
        "attestVerification",
        "POST",
        base + "/verification-requirements/" + requirementId + "/attestations",
        verifier,
        Map.of(
            "result",
            "VERIFIED",
            "statement",
            "Confirmed in the console",
            "evidenceIds",
            List.of(evidenceId)),
        201);

    // outcomes, export, reopening, risk acceptance
    call(
        "recordInvestigationOutcome",
        "POST",
        base + "/" + id + "/outcomes",
        hris,
        Map.of("kind", "RESOLVED_VERIFIED", "summary", "Done"),
        403);
    call(
        "recordInvestigationOutcome",
        "POST",
        base + "/" + id + "/outcomes",
        analyst,
        Map.of("kind", "RISK_ACCEPTED", "summary", "No"),
        400);
    call(
        "recordInvestigationOutcome",
        "POST",
        base + "/" + id + "/outcomes",
        analyst,
        Map.of("kind", "RESOLVED_VERIFIED", "summary", "Account disabled and verified"),
        200);
    call("exportInvestigation", "GET", base + "/" + id + "/export", auditor, null, 200);
    call("exportInvestigation", "GET", base + "/" + id + "/export", analyst, null, 403);
    call("exportInvestigationPdf", "GET", base + "/" + id + "/export/pdf", auditor, null, 200);
    call("exportInvestigationPdf", "GET", base + "/" + id + "/export/pdf", analyst, null, 403);
    call(
        "reopenInvestigation",
        "POST",
        base + "/" + id + "/reopen",
        analyst,
        Map.of("reason", "New information"),
        200);
    call(
        "reopenInvestigation",
        "POST",
        base + "/" + id + "/reopen",
        analyst,
        Map.of("reason", "Again"),
        409);
    call("startInvestigation", "POST", base + "/" + id + "/start", analyst, null, 200);
    templateOperations(id, iamId, auditor);
    Instant expiry = Instant.now().plus(java.time.Duration.ofDays(90));
    Response proposal =
        call(
            "proposeRiskAcceptance",
            "POST",
            base + "/" + id + "/risk-acceptance-proposals",
            analyst,
            Map.of(
                "justification", "Compensating control in place", "expiresAt", expiry.toString()),
            201);
    String riskRequest = (String) proposal.map().get("requestId");
    String riskHash = (String) proposal.map().get("packageHash");
    call(
        "decideApprovalRequest",
        "POST",
        base + "/approval-requests/" + riskRequest + "/decision",
        approver,
        Map.of("decision", "APPROVED", "justification", "ok", "packageHash", riskHash),
        403);
    call(
        "decideApprovalRequest",
        "POST",
        base + "/approval-requests/" + riskRequest + "/decision",
        risk,
        Map.of(
            "decision",
            "APPROVED",
            "justification",
            "Accepted until expiry",
            "packageHash",
            riskHash),
        200);
    call(
        "listMyInvestigationNotifications", "GET", base + "/notifications?limit=5", iam, null, 200);
    call("listMyInvestigationNotifications", "GET", base + "/notifications", hris, null, 403);
  }

  /** FR-I-14: investigation templates, applied to an investigation that is being investigated. */
  private void templateOperations(String investigationId, UUID assigneeId, String auditor) {
    String base = "/api/v1/investigation-templates";
    Map<String, Object> template =
        Map.of(
            "name",
            "Leaver with active access",
            "ruleKey",
            "leaver-active-access",
            "hypothesis",
            "The leaver's account was not disabled at departure",
            "actions",
            List.of(
                Map.of(
                    "key", "disable",
                    "description", "Disable the account",
                    "acceptanceCriteria", "The account is disabled",
                    "impactClass", "MEDIUM",
                    "dueInDays", 2)),
            "requirements",
            List.of(
                Map.of(
                    "actionKey", "disable",
                    "method", "INDEPENDENT_ATTESTATION",
                    "predicate", Map.of("statement", "Someone else confirms it"))));
    call("createInvestigationTemplate", "POST", base, hris, template, 403);
    call("createInvestigationTemplate", "POST", base, analyst, Map.of("name", "x"), 400);
    Response created = call("createInvestigationTemplate", "POST", base, analyst, template, 201);
    String templateId = (String) created.map().get("templateId");
    call(
        "listInvestigationTemplates",
        "GET",
        base + "?ruleKey=leaver-active-access",
        auditor,
        null,
        200);
    call("listInvestigationTemplates", "GET", base, hris, null, 403);
    call("getInvestigationTemplate", "GET", base + "/" + templateId, analyst, null, 200);
    call("getInvestigationTemplate", "GET", base + "/" + UUID.randomUUID(), analyst, null, 404);
    Map<String, Object> revised = new java.util.HashMap<>(template);
    revised.put("expectedVersion", 1);
    revised.put("description", "Version 2");
    call(
        "reviseInvestigationTemplate",
        "POST",
        base + "/" + templateId + "/versions",
        analyst,
        revised,
        201);
    call(
        "reviseInvestigationTemplate",
        "POST",
        base + "/" + templateId + "/versions",
        analyst,
        revised,
        409);
    String apply = "/api/v1/investigations/" + investigationId + "/template-applications";
    Map<String, Object> body =
        Map.of("templateId", templateId, "assigneeId", assigneeId.toString());
    call("applyInvestigationTemplate", "POST", apply, hris, body, 403);
    call(
        "applyInvestigationTemplate",
        "POST",
        apply,
        analyst,
        Map.of("templateId", templateId),
        400);
    call("applyInvestigationTemplate", "POST", apply, analyst, body, 201);
  }

  private void phase5Operations() {
    String auditor = tenant.tokenFor("auditor-1");
    String findingId =
        (String)
            call(
                    "listFindings",
                    "GET",
                    "/api/v1/intelligence/findings?limit=20",
                    analyst,
                    null,
                    200)
                .list()
                .get(0)
                .get("findingId");

    // AI policy: read, switch on with the stub routed for every capability, concurrency conflict.
    call("getAiPolicy", "GET", "/api/v1/ai/policy", analyst, null, 403);
    Response policy = call("getAiPolicy", "GET", "/api/v1/ai/policy", admin, null, 200);
    int version = ((Number) policy.map().get("version")).intValue();
    var on = com.continuum.platform.ai.policy.AiPolicy.defaults().toJson(JSON);
    on.put("enabled", true);
    on.putArray("allowedProviders").add("stub");
    for (String cap :
        List.of("CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION", "DRAFT_NARRATIVE")) {
      ((tools.jackson.databind.node.ObjectNode) on.path("routes")).putArray(cap).add("stub-a");
    }
    call("updateAiPolicy", "POST", "/api/v1/ai/policy", admin, Map.of("policy", on), 400);
    call(
        "updateAiPolicy",
        "POST",
        "/api/v1/ai/policy",
        admin,
        Map.of("expectedVersion", version + 7, "policy", on),
        409);
    call(
        "updateAiPolicy",
        "POST",
        "/api/v1/ai/policy",
        analyst,
        Map.of("expectedVersion", version, "policy", on),
        403);
    call(
        "updateAiPolicy",
        "POST",
        "/api/v1/ai/policy",
        admin,
        Map.of("expectedVersion", version, "policy", on),
        200);
    call("getAiBudget", "GET", "/api/v1/ai/budget", analyst, null, 200);
    call("getAiBudget", "GET", "/api/v1/ai/budget", hris, null, 403);
    call("listAiModels", "GET", "/api/v1/ai/catalogue", admin, null, 200);
    call("listAiModels", "GET", "/api/v1/ai/catalogue", analyst, null, 403);

    // A request, processed by the worker; then the enrichment, its trace and feedback.
    String base = "/api/v1/enrichment";
    call(
        "requestEnrichment",
        "POST",
        base + "/requests",
        analyst,
        Map.of("subjectKind", "FINDING", "subjectId", findingId, "capability", "NOT_A_CAPABILITY"),
        400);
    call(
        "requestEnrichment",
        "POST",
        base + "/requests",
        analyst,
        Map.of(
            "subjectKind",
            "FINDING",
            "subjectId",
            UUID.randomUUID().toString(),
            "capability",
            "CONSEQUENCE_ANALYSIS"),
        404);
    call(
        "requestEnrichment",
        "POST",
        base + "/requests",
        auditor,
        Map.of(
            "subjectKind", "FINDING", "subjectId", findingId, "capability", "CONSEQUENCE_ANALYSIS"),
        403);
    call(
        "requestEnrichment",
        "POST",
        base + "/requests",
        analyst,
        Map.of(
            "subjectKind", "FINDING", "subjectId", findingId, "capability", "CONSEQUENCE_ANALYSIS"),
        202);
    worker();
    Response list =
        call(
            "listEnrichments",
            "GET",
            base + "/enrichments?subjectKind=FINDING&subjectId=" + findingId,
            analyst,
            null,
            200);
    call(
        "listEnrichments",
        "GET",
        base + "/enrichments?subjectKind=THING&subjectId=" + findingId,
        analyst,
        null,
        400);
    call(
        "listEnrichments",
        "GET",
        base + "/enrichments?subjectKind=FINDING&subjectId=" + findingId,
        hris,
        null,
        403);
    @SuppressWarnings("unchecked")
    Map<String, Object> consequence =
        ((List<Map<String, Object>>) list.map().get("capabilities")).get(0);
    @SuppressWarnings("unchecked")
    String enrichmentId =
        (String) ((Map<String, Object>) consequence.get("latestEnrichment")).get("enrichmentId");
    call("getEnrichment", "GET", base + "/enrichments/" + enrichmentId, analyst, null, 200);
    call("getEnrichment", "GET", base + "/enrichments/" + UUID.randomUUID(), analyst, null, 404);
    call("getEnrichment", "GET", base + "/enrichments/" + enrichmentId, hris, null, 403);
    call(
        "getEnrichmentTrace",
        "GET",
        base + "/enrichments/" + enrichmentId + "/trace",
        auditor,
        null,
        200);
    call(
        "getEnrichmentTrace",
        "GET",
        base + "/enrichments/" + enrichmentId + "/trace",
        hris,
        null,
        403);
    call(
        "recordEnrichmentFeedback",
        "POST",
        base + "/enrichments/" + enrichmentId + "/feedback",
        analyst,
        Map.of("rating", "NOT_A_RATING"),
        400);
    call(
        "recordEnrichmentFeedback",
        "POST",
        base + "/enrichments/" + enrichmentId + "/feedback",
        auditor,
        Map.of("rating", "USEFUL_CORRECT"),
        403);
    call(
        "recordEnrichmentFeedback",
        "POST",
        base + "/enrichments/" + UUID.randomUUID() + "/feedback",
        analyst,
        Map.of("rating", "USEFUL_CORRECT"),
        404);
    call(
        "recordEnrichmentFeedback",
        "POST",
        base + "/enrichments/" + enrichmentId + "/feedback",
        analyst,
        Map.of(
            "statementId", "S1", "rating", "USEFUL_WITH_ERRORS", "correctionText", "Overstated."),
        201);
  }

  /** AP-2: the assurance operations, each exercised with real requests and validated responses. */
  private void assuranceOperations() {
    actor(tenant, "approver-ap2", ActorType.HUMAN, List.of("approver"), List.of());
    String approver = tenant.tokenFor("approver-ap2");
    String as = "/api/v1/assurance";
    var enc = java.util.Base64.getEncoder();
    java.nio.charset.Charset u8 = java.nio.charset.StandardCharsets.UTF_8;
    String asOf = java.time.Instant.now().minus(java.time.Duration.ofDays(1)).toString();

    Map<String, Object> ev = new LinkedHashMap<>();
    ev.put("logicalRef", "oa-evidence");
    ev.put("purpose", "ASSESSMENT_EVIDENCE");
    ev.put("sourceSystem", "synthetic-grc");
    ev.put("contentType", "text/plain");
    ev.put("sensitivity", "MEDIUM");
    ev.put("contentBase64", enc.encodeToString("review sign-off".getBytes(u8)));
    Response evR = call("ingestEvidence", "POST", as + "/evidence", analyst, ev, 201);
    call("ingestEvidence", "POST", as + "/evidence", analyst, Map.of("logicalRef", ""), 400);
    call("ingestEvidence", "POST", as + "/evidence", admin, ev, 403);
    String evId = (String) evR.map().get("evidenceId");
    call("listAssuranceEvidence", "GET", as + "/evidence?limit=50", analyst, null, 200);
    call("getAssuranceEvidence", "GET", as + "/evidence/" + evId, analyst, null, 200);
    call("getAssuranceEvidence", "GET", as + "/evidence/" + UUID.randomUUID(), analyst, null, 404);
    call("listEvidenceDeletions", "GET", as + "/evidence/deletions", analyst, null, 200);
    call("verifyEvidence", "POST", as + "/evidence/" + evId + "/verify", analyst, null, 200);
    call("readEvidenceContent", "GET", as + "/evidence/" + evId + "/content", analyst, null, 200);
    call("getRetention", "GET", as + "/retention", admin, null, 200);
    call("setRetention", "PUT", as + "/retention/LOW", privacy, Map.of("days", 400), 200);
    call("setRetention", "PUT", as + "/retention/LOW", analyst, Map.of("days", 400), 403);

    // hold, release, purge on a second item
    Map<String, Object> ev2 = new LinkedHashMap<>(ev);
    ev2.put("logicalRef", "oa-evidence-2");
    String ev2Id =
        (String)
            call("ingestEvidence", "POST", as + "/evidence", analyst, ev2, 201)
                .map()
                .get("evidenceId");
    call(
        "placeEvidenceHold",
        "POST",
        as + "/evidence/" + ev2Id + "/hold",
        privacy,
        Map.of("reason", "audit"),
        200);
    call(
        "purgeEvidence",
        "POST",
        as + "/evidence/" + ev2Id + "/purge",
        privacy,
        Map.of("reason", "x", "early", true),
        409);
    call(
        "releaseEvidenceHold",
        "POST",
        as + "/evidence/" + ev2Id + "/hold/release",
        privacy,
        Map.of("reason", "done"),
        200);
    call(
        "purgeEvidence",
        "POST",
        as + "/evidence/" + ev2Id + "/purge",
        privacy,
        Map.of("reason", "cleanup", "early", true),
        200);

    // populations
    String hr =
        "employee_id,employment_status,start_date,end_date,source_record_id\nE1,ACTIVE,2020-01-01,,H1\n";
    String idp =
        "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n"
            + "aws,root-e1,E1,ENABLED,true,Administrator,I1\n";
    String[] snaps = new String[2];
    int i = 0;
    for (String[] k : new String[][] {{"HR", hr}, {"IDENTITY", idp}}) {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("kind", k[0]);
      body.put("logicalRef", "oa-" + k[0]);
      body.put("sourceSystem", "synthetic");
      body.put("asOf", asOf);
      body.put("contentBase64", enc.encodeToString(k[1].getBytes(u8)));
      snaps[i++] =
          (String)
              call("importSnapshot", "POST", as + "/snapshots", analyst, body, 201)
                  .map()
                  .get("snapshotId");
    }
    call("importSnapshot", "POST", as + "/snapshots", analyst, Map.of("kind", "HR"), 400);
    call("listSnapshots", "GET", as + "/snapshots?limit=50", analyst, null, 200);
    call("getSnapshot", "GET", as + "/snapshots/" + snaps[0], analyst, null, 200);
    call("getSnapshot", "GET", as + "/snapshots/" + UUID.randomUUID(), analyst, null, 404);

    // assessment
    Map<String, Object> asm = new LinkedHashMap<>();
    asm.put("schemaVersion", "1");
    asm.put("controlFamily", "PRIVILEGED_ACCESS_REVIEW");
    asm.put("sourceSystem", "synthetic-grc");
    asm.put("sourceRef", "OA-ASM");
    asm.put("controlRef", "PAR-QUARTERLY");
    asm.put("asOf", asOf);
    asm.put("conclusion", "PASSED");
    asm.put("producedBy", Map.of("kind", "HUMAN", "name", "IT Security"));
    asm.put("declaredPrivilegedAccountCount", 1);
    asm.put(
        "claims",
        List.of(
            Map.of(
                "key", "c1",
                "type", "NO_TERMINATED_HOLDERS",
                "statement", "No leaver holds privileged access")));
    asm.put(
        "reviewedAccounts",
        List.of(Map.of("provider", "aws", "accountId", "root-e1", "outcome", "RETAINED")));
    asm.put("evidenceRefs", List.of("oa-evidence"));
    String asmJson = JSON.writeValueAsString(asm);
    Response aR = call("submitAssessment", "POST", as + "/assessments", analyst, asmJson, 201);
    call("submitAssessment", "POST", as + "/assessments", analyst, "{}", 400);
    String versionId = (String) aR.map().get("versionId");
    call("listAssessments", "GET", as + "/assessments?limit=50", analyst, null, 200);
    call("getAssessment", "GET", as + "/assessments/" + versionId, analyst, null, 200);
    call("getAssessment", "GET", as + "/assessments/" + UUID.randomUUID(), analyst, null, 404);
    call("listControlTests", "GET", as + "/tests", analyst, null, 200);

    // run, replay, review
    Response run =
        call(
            "startAssuranceRun",
            "POST",
            as + "/runs",
            analyst,
            Map.of(
                "versionId", versionId, "hrSnapshotId", snaps[0], "identitySnapshotId", snaps[1]),
            201);
    String runId = (String) ((Map<?, ?>) run.map().get("run")).get("runId");
    call("startAssuranceRun", "POST", as + "/runs", analyst, Map.of(), 400);
    call("listAssuranceRuns", "GET", as + "/runs?limit=50", analyst, null, 200);
    call("getAssuranceRun", "GET", as + "/runs/" + runId, analyst, null, 200);
    call("getAssuranceRun", "GET", as + "/runs/" + UUID.randomUUID(), analyst, null, 404);
    call("replayAssuranceRun", "POST", as + "/runs/" + runId + "/replay", analyst, null, 200);
    call(
        "recordRunReview",
        "POST",
        as + "/runs/" + runId + "/reviews",
        approver,
        Map.of("disposition", "ACCEPT"),
        201);
    call(
        "recordRunReview",
        "POST",
        as + "/runs/" + runId + "/reviews",
        analyst,
        Map.of("disposition", "ACCEPT"),
        403);
    call("listRunReviews", "GET", as + "/runs/" + runId + "/reviews", approver, null, 200);

    // AP-3 change intelligence: staleness, reassessment, investigation of a finding
    call("getRunStaleness", "GET", as + "/runs/" + runId + "/staleness", analyst, null, 200);
    call(
        "getRunStaleness",
        "GET",
        as + "/runs/" + UUID.randomUUID() + "/staleness",
        analyst,
        null,
        404);
    asm.put("sourceRef", "OA-ASM2");
    asm.put("declaredPrivilegedAccountCount", 2);
    Response aR2 =
        call(
            "submitAssessment",
            "POST",
            as + "/assessments",
            analyst,
            JSON.writeValueAsString(asm),
            201);
    Response run2 =
        call(
            "startAssuranceRun",
            "POST",
            as + "/runs",
            analyst,
            Map.of(
                "versionId",
                aR2.map().get("versionId"),
                "hrSnapshotId",
                snaps[0],
                "identitySnapshotId",
                snaps[1]),
            201);
    String run2Id = (String) ((Map<?, ?>) run2.map().get("run")).get("runId");
    List<?> run2Findings = (List<?>) run2.map().get("findings");
    assertThat(run2Findings).as("the declared-count defect yields a finding").isNotEmpty();
    int findingNo = ((Number) ((Map<?, ?>) run2Findings.get(0)).get("findingNo")).intValue();
    String findingPath = as + "/runs/" + run2Id + "/findings/" + findingNo + "/investigation";
    Response opened =
        call("openInvestigationFromFinding", "POST", findingPath, analyst, Map.of(), 201);
    call("openInvestigationFromFinding", "POST", findingPath, approver, Map.of(), 403);
    call(
        "openInvestigationFromFinding",
        "POST",
        as + "/runs/" + run2Id + "/findings/9999/investigation",
        analyst,
        Map.of(),
        404);
    String investigationId = (String) opened.map().get("investigationId");
    call(
        "linkFindingToInvestigation",
        "POST",
        as + "/investigations/" + investigationId + "/findings",
        analyst,
        Map.of("runId", run2Id, "findingNo", findingNo),
        201);
    call(
        "linkFindingToInvestigation",
        "POST",
        as + "/investigations/" + investigationId + "/findings",
        analyst,
        Map.of(),
        400);
    call(
        "explainAssuranceInvestigation",
        "GET",
        as + "/investigations/" + investigationId + "/explanation",
        analyst,
        null,
        200);
    call(
        "explainAssuranceInvestigation",
        "GET",
        as + "/investigations/" + UUID.randomUUID() + "/explanation",
        analyst,
        null,
        404);
    call(
        "reassessAssuranceRun",
        "POST",
        as + "/runs/" + run2Id + "/reassess",
        analyst,
        Map.of("reason", "contract test"),
        201);
    call(
        "reassessAssuranceRun",
        "POST",
        as + "/runs/" + run2Id + "/reassess",
        analyst,
        Map.of(),
        400);
    call(
        "reassessAssuranceRun",
        "POST",
        as + "/runs/" + run2Id + "/reassess",
        approver,
        Map.of("reason", "not allowed"),
        403);
    call(
        "listRunReassessments",
        "GET",
        as + "/runs/" + run2Id + "/reassessments",
        analyst,
        null,
        200);

    // AP-3 live source: Microsoft Entra ID (read-only) against the in-process stub
    testSecrets.put("contractentra", 1, "contract-test-entra-secret".getBytes(u8));
    String src = as + "/sources";
    Map<String, Object> entraCfg =
        Map.of(
            "directoryId",
            "11111111-1111-1111-1111-111111111111",
            "clientId",
            "22222222-2222-2222-2222-222222222222",
            "secretRef",
            "contractentra");
    call("listSnapshotSources", "GET", src, analyst, null, 200);
    call("configureEntraSource", "PUT", src + "/entra-id", admin, entraCfg, 200);
    call("configureEntraSource", "PUT", src + "/entra-id", analyst, entraCfg, 403);
    call("configureEntraSource", "PUT", src + "/entra-id", admin, Map.of(), 400);
    Response synced = call("syncEntraSource", "POST", src + "/entra-id/sync", analyst, null, 200);
    assertThat(synced.map().get("status")).isEqualTo("SUCCEEDED");
    call("listEntraFetches", "GET", src + "/entra-id/fetches?limit=10", analyst, null, 200);
    call(
        "scheduleEntraSync",
        "PUT",
        src + "/entra-id/schedule",
        admin,
        Map.of("intervalHours", 6),
        200);
    call(
        "scheduleEntraSync",
        "PUT",
        src + "/entra-id/schedule",
        analyst,
        Map.of("intervalHours", 6),
        403);
    call(
        "scheduleEntraSync",
        "PUT",
        src + "/entra-id/schedule",
        admin,
        Map.of("intervalHours", 5),
        400);

    // erasure (last: it removes the synthetic subjects used above)
    call(
        "eraseAssuranceSubjects",
        "POST",
        as + "/subjects/erase",
        privacy,
        Map.of("subjects", List.of("E1", "root-e1"), "reason", "data subject request"),
        200);
    call(
        "eraseAssuranceSubjects",
        "POST",
        as + "/subjects/erase",
        analyst,
        Map.of("subjects", List.of("E1"), "reason", "x"),
        403);
    call(
        "eraseAssuranceSubjects",
        "POST",
        as + "/subjects/erase",
        privacy,
        Map.of("subjects", List.of(), "reason", "x"),
        400);
    call("listAssuranceErasures", "GET", as + "/erasures", privacy, null, 200);
    call("listAssuranceErasures", "GET", as + "/erasures", analyst, null, 403);
  }

  /** Product evolution: trust, AI providers, evidence and recommendation lists. */
  private void productEvolutionOperations() {
    worker();
    call("trustSummary", "GET", "/api/v1/trust/summary", analyst, null, 200);
    call("trustSummary", "GET", "/api/v1/trust/summary", hris, null, 403);
    call("listSignatures", "GET", "/api/v1/trust/signatures?limit=20", analyst, null, 200);
    call("listSignatures", "GET", "/api/v1/trust/signatures", hris, null, 403);
    call("listSigningKeys", "GET", "/api/v1/trust/public-keys", null, null, 200, true);
    call(
        "verifyRecord",
        "POST",
        "/api/v1/trust/verify",
        analyst,
        Map.of("recordType", "investigation.outcome", "recordId", UUID.randomUUID().toString()),
        200);
    call("verifyRecord", "POST", "/api/v1/trust/verify", analyst, Map.of("recordType", ""), 400);
    call("listDecisionRecords", "GET", "/api/v1/trust/decisions?limit=20", analyst, null, 200);
    call(
        "getDecisionRecord",
        "GET",
        "/api/v1/trust/decisions/" + UUID.randomUUID(),
        analyst,
        null,
        404);
    call(
        "replayDecisionRecord",
        "POST",
        "/api/v1/trust/decisions/" + UUID.randomUUID() + "/replay",
        analyst,
        null,
        404);
    call("listAiProviders", "GET", "/api/v1/ai/providers", analyst, null, 200);
    call("listAiProviders", "GET", "/api/v1/ai/providers", hris, null, 403);
    call("aiProviderUsage", "GET", "/api/v1/ai/providers/usage", admin, null, 200);
    call(
        "setAiCredential",
        "PUT",
        "/api/v1/ai/providers/stub/credential",
        admin,
        Map.of("apiKey", "not-a-real-key-0123456789"),
        400);
    call(
        "revokeAiCredential",
        "POST",
        "/api/v1/ai/providers/stub/credential/revoke",
        admin,
        null,
        400);
    call("testAiProvider", "POST", "/api/v1/ai/providers/stub/test", admin, Map.of(), 200);
    call("testAiProvider", "POST", "/api/v1/ai/providers/stub/test", analyst, Map.of(), 403);
    call("listEvidence", "GET", "/api/v1/memory/evidence?limit=20", analyst, null, 200);
    call("listEvidence", "GET", "/api/v1/memory/evidence", hris, null, 403);
    call("listRecentEnrichments", "GET", "/api/v1/enrichment/recent?limit=20", analyst, null, 200);
    call("listRecentEnrichments", "GET", "/api/v1/enrichment/recent", hris, null, 403);
  }

  private void worker() {
    for (int i = 0; i < 40; i++) {
      if (worker.pollOnce() == 0) {
        return;
      }
    }
  }
}
