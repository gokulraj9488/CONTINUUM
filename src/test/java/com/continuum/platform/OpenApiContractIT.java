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

  private TestApi api;
  private OpenApiInteractionValidator validator;
  private String specText;
  private final TreeSet<String> covered = new TreeSet<>();

  private TenantFixture tenant;
  private String admin;
  private String analyst;
  private String privacy;
  private String hris;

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
    Response r =
        switch (method) {
          case "GET" -> api.get(token, path);
          case "POST" -> api.post(token, path, body);
          default -> throw new IllegalArgumentException(method);
        };
    assertThat(r.status())
        .as(operationId + " " + path + " -> " + r.body())
        .isEqualTo(expectedStatus);

    var request =
        switch (method) {
          case "GET" -> SimpleRequest.Builder.get(path.split("\\?")[0]);
          default ->
              SimpleRequest.Builder.post(path.split("\\?")[0])
                  .withContentType("application/json")
                  .withBody(
                      body == null
                          ? ""
                          : body instanceof String s ? s : JSON.writeValueAsString(body));
        };
    request.withAuthorization("Bearer " + token).withAccept("application/json");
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
        expectedStatus == 400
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
    call(
        "getEvidence",
        "GET",
        "/api/v1/memory/evidence/" + evidence.map().get("evidenceId"),
        analyst,
        null,
        200);
    call("getEvidence", "GET", "/api/v1/memory/evidence/" + UUID.randomUUID(), analyst, null, 404);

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

    TreeSet<String> missing = new TreeSet<>(operationIdsInSpec());
    missing.removeAll(covered);
    assertThat(missing).as("operations in the document without a contract test").isEmpty();
    System.out.printf(
        "P2-AC-09 evidence: %d of %d operations covered by contract tests%n",
        covered.size(), operationIdsInSpec().size());
  }
}
