package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestTokens;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * WP1/WP6/WP7 over real HTTP: authentication, error conventions, endpoints, correlation ids, safe
 * logging.
 */
@ExtendWith(OutputCaptureExtension.class)
class ApiIT extends MemoryIntegrationTest {

  @LocalServerPort int port;

  private TestApi api;
  private TenantFixture tenant;
  private String adminToken;
  private String analystToken;
  private String hrisToken;

  @BeforeEach
  void setUp() {
    api = new TestApi(port);
    tenant = newTenant();
    analyst(tenant, "analyst-1");
    source(tenant, "svc-hris", "hris");
    adminToken = tenant.tokenFor(tenant.adminSubject());
    analystToken = tenant.tokenFor("analyst-1");
    hrisToken = tenant.tokenFor("svc-hris");
  }

  // ------------------------------------------------------------------ authentication

  @Test
  void aRequestWithoutATokenIsRejectedWithAProblemResponse() {
    Response r = api.get(null, "/api/v1/actors");
    assertThat(r.status()).isEqualTo(401);
    assertThat(r.header("Content-Type")).startsWith("application/problem+json");
    assertThat(r.header("WWW-Authenticate")).isEqualTo("Bearer");
    Map<String, Object> p = r.map();
    assertThat(p).containsEntry("status", 401).containsEntry("code", "UNAUTHENTICATED");
    assertThat(p.get("type")).isEqualTo("urn:continuum:problem:unauthenticated");
    assertThat(p.get("correlationId")).isNotNull();
  }

  @Test
  void malformedExpiredForgedAndIncompleteTokensAreAllRejected() {
    assertThat(api.get("not-a-jwt", "/api/v1/actors").status()).isEqualTo(401);
    assertThat(
            api.get(
                    TestTokens.expired(tenant.issuer(), tenant.claim(), tenant.adminSubject()),
                    "/api/v1/actors")
                .status())
        .isEqualTo(401);
    assertThat(
            api.get(
                    TestTokens.forged(tenant.issuer(), tenant.claim(), tenant.adminSubject()),
                    "/api/v1/actors")
                .status())
        .as("a validly shaped token signed by an untrusted key")
        .isEqualTo(401);
    assertThat(
            api.get(
                    TestTokens.token(tenant.issuer(), null, tenant.adminSubject()),
                    "/api/v1/actors")
                .status())
        .as("no tenant claim")
        .isEqualTo(401);
  }

  @Test
  void aTokenForAnUnknownTenantOrAnUnregisteredSubjectGetsTheSameGenericRejection() {
    Response unknownTenant =
        api.get(TestTokens.token(tenant.issuer(), "no-such-tenant", "x"), "/api/v1/actors");
    Response unknownSubject =
        api.get(TestTokens.token(tenant.issuer(), tenant.claim(), "stranger"), "/api/v1/actors");
    Response wrongIssuer =
        api.get(
            TestTokens.token("https://evil.example", tenant.claim(), tenant.adminSubject()),
            "/api/v1/actors");
    for (Response r : List.of(unknownTenant, unknownSubject, wrongIssuer)) {
      assertThat(r.status()).isEqualTo(401);
      assertThat(r.map().get("detail")).isEqualTo("Authentication is required");
    }
  }

  @Test
  void theTenantComesOnlyFromTheTokenNeverFromTheRequest() {
    TenantFixture other = newTenant();
    Response viaHeader =
        api.getWithHeaders(
            adminToken,
            "/api/v1/actors?tenantId=" + other.id(),
            "X-Tenant-Id",
            other.id().toString());
    assertThat(viaHeader.status()).isEqualTo(200);
    assertThat(viaHeader.list())
        .extracting(a -> a.get("subject"))
        .contains(tenant.adminSubject())
        .doesNotContain(other.adminSubject());

    Response bodyTenant =
        api.post(
            analystToken,
            "/api/v1/memory/entities",
            Map.of("type", "PERSON", "tenantId", other.id().toString()));
    assertThat(bodyTenant.status()).isEqualTo(201);
    UUID id = UUID.fromString((String) bodyTenant.map().get("id"));
    assertThat(api.get(tenant.tokenFor("analyst-1"), "/api/v1/memory/entities/" + id).status())
        .isEqualTo(200);
    assertThat(
            api.get(other.tokenFor(other.adminSubject()), "/api/v1/memory/entities/" + id).status())
        .isEqualTo(404);
  }

  // ------------------------------------------------------------------ platform endpoints

  @Test
  void healthEndpointsArePublicAndExposeNoDetails() {
    for (String path :
        List.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
      Response r = api.get(null, path);
      assertThat(r.status()).as(path).isEqualTo(200);
      assertThat(r.map()).as(path).containsEntry("status", "UP");
      assertThat(r.body())
          .as(path)
          .doesNotContain("jdbc")
          .doesNotContain("password")
          .doesNotContain("postgres");
    }
  }

  @Test
  void otherActuatorEndpointsAreNotExposed() {
    for (String path :
        List.of("/actuator/env", "/actuator/beans", "/actuator/heapdump", "/actuator/loggers")) {
      assertThat(api.get(adminToken, path).status()).as(path).isIn(401, 404);
    }
  }

  @Test
  void correlationIdsAreEchoedWhenWellFormedAndReplacedWhenHostile() {
    Response ok =
        api.getWithHeaders(adminToken, "/api/v1/actors", "X-Correlation-Id", "req-123.abc_DEF");
    assertThat(ok.header("X-Correlation-Id")).isEqualTo("req-123.abc_DEF");
    Response hostile =
        api.getWithHeaders(adminToken, "/api/v1/actors", "X-Correlation-Id", "x".repeat(200));
    assertThat(hostile.header("X-Correlation-Id")).hasSize(36).isNotEqualTo("x".repeat(200));
    Response generated = api.get(adminToken, "/api/v1/actors");
    assertThat(generated.header("X-Correlation-Id")).isNotBlank();
  }

  @Test
  void errorResponsesCarryTheCorrelationIdAndNeverLeakInternals() {
    Response r =
        api.getWithHeaders(analystToken, "/api/v1/audit/records", "X-Correlation-Id", "trace-1");
    assertThat(r.status()).isEqualTo(403);
    Map<String, Object> p = r.map();
    assertThat(p).containsEntry("correlationId", "trace-1").containsEntry("code", "FORBIDDEN");
    assertThat(r.body())
        .doesNotContain("Exception")
        .doesNotContain("at com.")
        .doesNotContain("SELECT")
        .doesNotContain("policy v1");
  }

  // ------------------------------------------------------------------ the memory API end to end

  @Test
  void theSignatureMemoryFlowWorksOverHttp() {
    // An HR system actor reports an observation; an analyst records a claim; the state is read back
    // by mode.
    UUID acct =
        UUID.fromString(
            (String)
                api.post(hrisToken, "/api/v1/memory/entities", Map.of("type", "IDENTITY_ACCOUNT"))
                    .map()
                    .get("id"));

    Map<String, Object> obs =
        Map.of(
            "entityId",
            acct.toString(),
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
            "evt-1");
    Response created = api.post(hrisToken, "/api/v1/memory/facts", obs);
    assertThat(created.status()).isEqualTo(201);
    Response repeated = api.post(hrisToken, "/api/v1/memory/facts", obs);
    assertThat(repeated.status()).as("a repeated source event is recognised").isEqualTo(200);
    assertThat(repeated.map()).containsEntry("duplicate", true);

    Map<String, Object> claim =
        Map.of(
            "entityId",
            acct.toString(),
            "predicate",
            "enabled",
            "value",
            false,
            "validFrom",
            "2026-03-10T14:30:00Z",
            "basis",
            "ASSERTED");
    Response claimed = api.post(analystToken, "/api/v1/memory/facts", claim);
    assertThat(claimed.status()).isEqualTo(201);
    assertThat((List<?>) claimed.map().get("conflictingFactIds")).hasSize(1);

    Response view =
        api.get(analystToken, "/api/v1/memory/entities/" + acct + "/facts?mode=CURRENT");
    assertThat(view.status()).isEqualTo(200);
    Map<String, Object> v = view.map();
    assertThat(v).containsEntry("mode", "CURRENT");
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> entries = (List<Map<String, Object>>) v.get("entries");
    assertThat(entries).hasSize(1);
    assertThat(entries.get(0)).containsEntry("status", "RESOLVED");
    @SuppressWarnings("unchecked")
    Map<String, Object> effective = (Map<String, Object>) entries.get(0).get("effective");
    assertThat(effective).containsEntry("basis", "OBSERVED").containsEntry("valueJson", "true");
    assertThat((List<?>) entries.get(0).get("contested"))
        .as("the claim is visible but does not win")
        .hasSize(1);

    Response world =
        api.get(
            analystToken,
            "/api/v1/memory/entities/"
                + acct
                + "/facts?mode=WORLD_AT&validAt=2026-03-02T00:00:00Z");
    assertThat(world.status()).isEqualTo(200);
    assertThat(world.map()).containsEntry("mode", "WORLD_AT");

    String factId = (String) created.map().get("factId");
    Response detail = api.get(adminToken, "/api/v1/memory/facts/" + factId);
    assertThat(detail.status()).isEqualTo(200);
    @SuppressWarnings("unchecked")
    Map<String, Object> fact = (Map<String, Object>) detail.map().get("fact");
    assertThat(fact)
        .containsEntry("sourceSystemKey", "hris")
        .containsEntry("authorisationRef", "v1:r26");

    Response verify = api.post(adminToken, "/api/v1/audit/verification", null);
    assertThat(verify.status()).isEqualTo(200);
    assertThat(verify.map()).containsEntry("valid", true);
  }

  @Test
  void humansCannotWriteObservedFactsOverHttpEither() {
    UUID acct =
        UUID.fromString(
            (String)
                api.post(hrisToken, "/api/v1/memory/entities", Map.of("type", "IDENTITY_ACCOUNT"))
                    .map()
                    .get("id"));
    Response r =
        api.post(
            analystToken,
            "/api/v1/memory/facts",
            Map.of(
                "entityId",
                acct.toString(),
                "predicate",
                "enabled",
                "value",
                true,
                "validFrom",
                "2026-03-01T00:00:00Z",
                "basis",
                "OBSERVED",
                "sourceSystemKey",
                "hris"));
    assertThat(r.status()).isEqualTo(403);
  }

  @Test
  void evidenceMetadataRoundTripsAndNeverClaimsVerification() {
    Response r =
        api.post(
            analystToken,
            "/api/v1/memory/evidence",
            Map.of(
                "evidenceType",
                "DOCUMENT",
                "title",
                "Policy v3",
                "sourceSystemKey",
                "grc-export",
                "sourceReference",
                "doc-77",
                "declaredSha256",
                "ab".repeat(32),
                "retentionClass",
                "STANDARD",
                "sensitivity",
                "LOW"));
    assertThat(r.status()).isEqualTo(201);
    Map<String, Object> e = r.map();
    assertThat(e)
        .containsEntry("hashVerified", false)
        .containsEntry("storageStatus", "REFERENCE_ONLY");
    assertThat(api.get(analystToken, "/api/v1/memory/evidence/" + e.get("evidenceId")).status())
        .isEqualTo(200);
  }

  // ------------------------------------------------------------------ error conventions

  @Test
  void invalidInputProducesConsistentBadRequestProblems() {
    assertThat(api.post(analystToken, "/api/v1/memory/entities", Map.of()).status()).isEqualTo(400);
    Response malformed = api.post(analystToken, "/api/v1/memory/entities", "{not json");
    assertThat(malformed.status()).isEqualTo(400);
    assertThat(malformed.map()).containsEntry("code", "MALFORMED_REQUEST");
    Response missing =
        api.post(analystToken, "/api/v1/memory/facts", Map.of("predicate", "enabled"));
    assertThat(missing.status()).isEqualTo(400);
    assertThat(missing.map()).containsEntry("code", "VALIDATION_FAILED");
    assertThat((List<?>) missing.map().get("violations")).isNotEmpty();
    assertThat(api.get(analystToken, "/api/v1/memory/entities/not-a-uuid").status()).isEqualTo(400);
    assertThat(
            api.post(analystToken, "/api/v1/memory/entities", Map.of("type", "NO_SUCH_TYPE")).map())
        .containsEntry("code", "ENTITY_TYPE_UNKNOWN");
    assertThat(
            api.get(
                    analystToken,
                    "/api/v1/memory/entities/" + UUID.randomUUID() + "/facts?mode=WORLD_AT")
                .map())
        .as("a mode that needs validAt rejects a request without it before anything else")
        .containsEntry("code", "PARAMETER_REQUIRED");
    assertThat(
            api.get(
                    analystToken,
                    "/api/v1/memory/entities/"
                        + UUID.randomUUID()
                        + "/facts?mode=WORLD_AT&validAt=2026-03-01T00:00:00Z")
                .map())
        .containsEntry("status", 404);
  }

  @Test
  void notFoundAndConflictAndDomainRejectionsMapToTheRightStatuses() {
    assertThat(api.get(analystToken, "/api/v1/memory/entities/" + UUID.randomUUID()).status())
        .isEqualTo(404);
    assertThat(api.get(adminToken, "/api/v1/memory/facts/" + UUID.randomUUID()).status())
        .isEqualTo(404);
    Response dup =
        api.post(
            adminToken,
            "/api/v1/actors",
            Map.of(
                "type",
                "HUMAN",
                "subject",
                tenant.adminSubject(),
                "displayName",
                "X",
                "roles",
                List.of("analyst")));
    assertThat(dup.status()).isEqualTo(409);
    assertThat(dup.map()).containsEntry("code", "ACTOR_EXISTS");
    Response badRole =
        api.post(
            adminToken,
            "/api/v1/actors",
            Map.of(
                "type",
                "HUMAN",
                "subject",
                "x",
                "displayName",
                "X",
                "roles",
                List.of("platform_system")));
    assertThat(badRole.status()).isEqualTo(400);
    assertThat(badRole.map()).containsEntry("code", "ROLE_NOT_ALLOWED");
  }

  @Test
  void unsupportedMethodsAndPathsAreRejectedCleanly() {
    assertThat(api.post(adminToken, "/api/v1/audit/records", Map.of()).status()).isEqualTo(405);
    assertThat(api.get(adminToken, "/api/v1/no/such/path").status()).isEqualTo(404);
  }

  // ------------------------------------------------------------------ safe logging

  @Test
  void tokensAndPersonalValuesNeverAppearInApplicationLogs(CapturedOutput output) {
    String secretName = "Zed-Secret-Name-4471";
    UUID person =
        UUID.fromString(
            (String)
                api.post(analystToken, "/api/v1/memory/entities", Map.of("type", "PERSON"))
                    .map()
                    .get("id"));
    api.post(
        analystToken,
        "/api/v1/memory/facts",
        Map.of(
            "entityId",
            person.toString(),
            "predicate",
            "display_name",
            "value",
            secretName,
            "validFrom",
            "2026-03-01T00:00:00Z",
            "basis",
            "ASSERTED"));
    // Provoke failures too: a bad token, a rejected request, a denied request.
    api.get("eyJhbGciOiJSUzI1NiJ9.bad.token", "/api/v1/actors");
    api.post(
        analystToken,
        "/api/v1/memory/facts",
        Map.of(
            "entityId",
            person.toString(),
            "predicate",
            "display_name",
            "value",
            secretName + "-x",
            "validFrom",
            "2026-03-01T00:00:00Z",
            "basis",
            "OBSERVED",
            "sourceSystemKey",
            "hris"));
    api.post(
        analystToken,
        "/api/v1/memory/facts",
        Map.of(
            "entityId",
            person.toString(),
            "predicate",
            "enabled",
            "value",
            secretName,
            "validFrom",
            "2026-03-01T00:00:00Z",
            "basis",
            "ASSERTED"));

    String logs = output.getAll();
    assertThat(logs)
        .doesNotContain(analystToken)
        .doesNotContain(adminToken)
        .doesNotContain(hrisToken);
    assertThat(logs).doesNotContain(secretName);
    assertThat(logs).doesNotContain("Bearer ");
    assertThat(logs).doesNotContain("eyJhbGciOi");
  }
}
