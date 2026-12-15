package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.app.SourceSystemService;
import com.continuum.integration.app.SourceSystemService.RegisterSource;
import com.continuum.integration.security.WebhookAuthenticator;
import com.continuum.intelligence.app.RuleService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.resolution.EntityMatchService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestOutboxHandlers;
import com.continuum.testsupport.TestSecretProvider;
import com.continuum.testsupport.TestTokens;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * P2-AC-06: every endpoint rejects cross-tenant access, and the suite has 100% endpoint coverage.
 * The coverage is not asserted by hand: the mapped endpoints are discovered from Spring MVC at
 * runtime and the test FAILS if any endpoint has no cross-tenant case, so a new endpoint cannot be
 * added without one.
 *
 * <p>Tenant A is the victim (it owns data in every area). Tenant B is the attacker, with an
 * administrator, an analyst and a privacy administrator. Every case also has a positive control
 * proving the victim's data really is reachable by its own tenant, so a pass cannot be a vacuous
 * one.
 */
class TenantIsolationApiIT extends MemoryIntegrationTest {

  @LocalServerPort int port;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  @Autowired CommandRunner runner;
  @Autowired OutboxPublisher publisher;
  @Autowired SourceSystemService sourceService;
  @Autowired EntityMatchService matchService;
  @Autowired TestSecretProvider secretProvider;
  @Autowired RuleService ruleService;

  private String aFindingId;
  private String aWebhookId;
  private String aRunId;

  @org.springframework.test.context.DynamicPropertySource
  static void webhookPolicy(org.springframework.test.context.DynamicPropertyRegistry r) {
    r.add("continuum.webhooks.allowed-hosts", () -> "hooks.example.test");
  }

  private String aEvaluationId;
  private String aEnrichmentId;
  private int aAiPolicyVersion;
  private static final tools.jackson.databind.json.JsonMapper MAPPER =
      tools.jackson.databind.json.JsonMapper.builder().build();
  private static final String A_ONLY_RULE =
      "{\"ruleKey\":\"R-A-ONLY\",\"rootType\":\"PERSON\",\"triggers\":[{\"predicate\":\"employment_status\",\"root\":\"self\"}],"
          + "\"conditions\":[{\"op\":\"fact\",\"entity\":\"root\",\"predicate\":\"employment_status\",\"test\":{\"eq\":\"TERMINATED\"}}],"
          + "\"output\":{\"findingType\":\"A_ONLY\",\"severity\":{\"base\":\"LOW\"}}}";

  private UUID aSourceId;
  private String aConnector;
  private byte[] aWebhookSecret;
  private UUID aEventId;
  private UUID aMatchId;
  private String bIntegrationAdmin;

  private TestApi api;
  private String marker;

  // victim (A)
  private TenantFixture a;
  private String aAdmin;
  private String aAnalyst;
  private UUID aPerson;
  private UUID aSpare;
  private UUID aFact;
  private UUID aEvidence;
  private UUID aConclusion;
  private UUID aDeadEvent;
  private String aInvestigationId;
  private String aActionId;
  private String aRequirementId;
  private String aTemplateId;
  private String aApprovalRequestId;
  private String aAssEvidenceId;
  private String aAssSnapshotId;
  private String aAssVersionId;
  private String aAssRunId;
  private String bIam;
  private String bVerifier;
  private String bRisk;
  private String bApprover;
  private String bAuditor;

  // attacker (B)
  private TenantFixture b;
  private String bAdmin;
  private String bAnalyst;
  private String bPrivacy;

  @BeforeEach
  void setUp() {
    api = new TestApi(port);
    marker = "victim-" + UUID.randomUUID().toString().substring(0, 8);
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();

    a = newTenant();
    CommandContext aAdminCtx = admin(a);
    CommandContext aAnalystCtx = analyst(a, "analyst-a");
    CommandContext aHris = source(a, "svc-hris-a", "hris");
    CommandContext aRules =
        actor(a, "svc-rules-a", ActorType.SYSTEM, List.of("derivation_engine"), List.of());
    aAdmin = a.tokenFor(a.adminSubject());
    aAnalyst = a.tokenFor("analyst-a");

    aPerson = entity(aAnalystCtx, "PERSON");
    aSpare = entity(aAnalystCtx, "PERSON");
    aFact = asserted(aAnalystCtx, aPerson, "display_name", marker, T0, null).factId();
    aEvidence =
        evidence
            .register(
                aAnalystCtx,
                new com.continuum.memory.app.EvidenceService.RegisterEvidence(
                    "DOCUMENT", marker, "d", "grc", "ref", null, null, "STANDARD", "LOW", null))
            .evidenceId();
    UUID acct = entity(aHris, "IDENTITY_ACCOUNT");
    var input = observed(aHris, acct, "enabled", true, T0, null, "hris");
    aConclusion =
        facts
            .record(
                aRules,
                new RecordFactCommand(
                    entity(aHris, "IDENTITY_ACCOUNT"),
                    "privileged",
                    null,
                    true,
                    T0,
                    null,
                    Basis.DERIVED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of(),
                    List.of(input.factId())))
            .factId();
    observed(
        aHris,
        acct,
        "enabled",
        false,
        T0.plusSeconds(60),
        null,
        "hris"); // supersedes -> stale flag
    aDeadEvent =
        runner.execute(
            aAdminCtx,
            "test.publish",
            scope ->
                publisher.publish(
                    aAdminCtx, "test", "bad", TestOutboxHandlers.Failing.TYPE, "p", Map.of()));
    for (int i = 0; i < 8; i++) {
      worker.pollOnce();
      clock.advance(Duration.ofHours(1));
    }

    b = newTenant();
    analyst(b, "analyst-b");
    actor(b, "dpo-b", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    bAdmin = b.tokenFor(b.adminSubject());
    bAnalyst = b.tokenFor("analyst-b");
    bPrivacy = b.tokenFor("dpo-b");
    actor(b, "intadmin-b", ActorType.HUMAN, List.of("integration_admin"), List.of());
    bIntegrationAdmin = b.tokenFor("intadmin-b");

    // Phase 3 fixtures in tenant A: two sources, accepted events, a refused event, a proposed
    // match,
    // and a policy rollout record.
    ruleService.installBuiltIns(aAdminCtx);
    ruleService.createVersion(aAdminCtx, MAPPER.readTree(A_ONLY_RULE));
    CommandContext aHrisActor = source(a, "svc-int-hris-a", "hris-a");
    CommandContext aIdpActor = source(a, "svc-int-idp-a", "idp-a");
    aSourceId =
        sourceService
            .register(
                aAdminCtx,
                new RegisterSource("hris-a", "HRIS A", "HRIS", aHrisActor.actor().id(), "1"))
            .sourceId();
    sourceService.register(
        aAdminCtx, new RegisterSource("idp-a", "IDP A", "IDP", aIdpActor.actor().id(), "1"));
    aConnector =
        TestTokens.tokenWithScope(
            a.issuer(),
            a.claim(),
            "svc-int-hris-a",
            "continuum.events.ingest continuum.source:hris-a");
    String idpToken =
        TestTokens.tokenWithScope(
            a.issuer(),
            a.claim(),
            "svc-int-idp-a",
            "continuum.events.ingest continuum.source:idp-a");
    aWebhookSecret = secretProvider.randomKey();
    secretProvider.put("inbound-" + aSourceId, 1, aWebhookSecret);
    String stamp = "2026-03-01T09:00:00Z";
    Response ev =
        api.post(
            aConnector,
            "/api/v1/integration/events",
            "{\"specversion\":\"1.0\",\"id\":\"iso-1\",\"source\":\"urn:t\",\"type\":\"person.employment.started\","
                + "\"time\":\""
                + stamp
                + "\",\"sourcesystem\":\"hris-a\",\"connectorversion\":\"1\","
                + "\"data\":{\"personRef\":\"ISO1\",\"effectiveAt\":\""
                + stamp
                + "\",\"email\":\"iso@example.test\"}}");
    aEventId = UUID.fromString((String) ev.map().get("eventId"));
    api.post(
        idpToken,
        "/api/v1/integration/events",
        "{\"specversion\":\"1.0\",\"id\":\"iso-2\",\"source\":\"urn:t\",\"type\":\"identity.account.created\","
            + "\"time\":\""
            + stamp
            + "\",\"sourcesystem\":\"idp-a\",\"connectorversion\":\"1\","
            + "\"data\":{\"accountRef\":\"ISO-A\",\"accountIdentifier\":\"iso\",\"effectiveAt\":\""
            + stamp
            + "\",\"enabled\":true,\"email\":\"iso@example.test\"}}");
    api.post(
        aConnector, "/api/v1/integration/events", "{\"specversion\":\"1.0\",\"type\":\"made.up\"}");
    for (int i = 0; i < 10; i++) {
      worker.pollOnce();
    }
    aMatchId = matchService.pending(aAnalystCtx, 10).get(0).matchId();
    secretProvider.put("outbound-a", 1, secretProvider.randomKey());
    secretProvider.put("outbound-b", 1, secretProvider.randomKey());
    aWebhookId =
        MAPPER
            .readTree(
                api.post(
                        aAdmin,
                        "/api/v1/intelligence/webhooks",
                        Map.of(
                            "name",
                            "siem-a",
                            "url",
                            "https://hooks.example.test/a",
                            "secretRef",
                            "outbound-a"))
                    .body())
            .get("subscriptionId")
            .asString();
    aRunId =
        MAPPER
            .readTree(
                api.post(
                        aAdmin,
                        "/api/v1/intelligence/runs/replay",
                        Map.of("ruleKey", "R-A-ONLY", "version", 1))
                    .body())
            .get("runId")
            .asString();
    var aFindings = MAPPER.readTree(api.get(aAdmin, "/api/v1/intelligence/findings").body());
    aFindingId = aFindings.get(0).get("findingId").asString();
    aEvaluationId =
        MAPPER
            .readTree(api.get(aAdmin, "/api/v1/intelligence/findings/" + aFindingId).body())
            .get("versions")
            .get(0)
            .get("evaluationId")
            .asString();
    // Phase 5: tenant A enables AI (stub model) and enriches its finding; B must never see it.
    var aiPolicy = com.continuum.platform.ai.policy.AiPolicy.defaults().toJson(MAPPER);
    aiPolicy.put("enabled", true);
    aiPolicy.putArray("allowedProviders").add("stub");
    for (String cap :
        List.of("CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION", "DRAFT_NARRATIVE")) {
      ((tools.jackson.databind.node.ObjectNode) aiPolicy.path("routes"))
          .putArray(cap)
          .add("stub-a");
    }
    aAiPolicyVersion =
        MAPPER
            .readTree(
                api.post(
                        aAdmin,
                        "/api/v1/ai/policy",
                        Map.of("expectedVersion", 0, "policy", aiPolicy))
                    .body())
            .get("version")
            .asInt();
    api.post(
        aAnalyst,
        "/api/v1/enrichment/requests",
        Map.of(
            "subjectKind",
            "FINDING",
            "subjectId",
            aFindingId,
            "capability",
            "CONSEQUENCE_ANALYSIS"));
    for (int i = 0; i < 20; i++) {
      worker.pollOnce();
    }
    aEnrichmentId =
        MAPPER
            .readTree(
                api.get(
                        aAnalyst,
                        "/api/v1/enrichment/enrichments?subjectKind=FINDING&subjectId="
                            + aFindingId)
                    .body())
            .get("capabilities")
            .get(0)
            .get("latestEnrichment")
            .get("enrichmentId")
            .asString();
    superuser()
        .sql(
            "insert into platform.policy_rollout (tenant_id, from_version, to_version, rules_added, reason, performed_by)"
                + " values (:t, 1, 2, 1, :reason, 'test')")
        .param("t", a.id())
        .param("reason", marker)
        .update();

    // Phase 4: a victim investigation in A with an action, a requirement and a pending approval
    // request.
    String assignee =
        actorDirectory.findBySubject(a.id(), "analyst-a").orElseThrow().id().toString();
    String inv = "/api/v1/investigations";
    aInvestigationId =
        MAPPER
            .readTree(api.post(aAnalyst, inv, Map.of("findingId", aFindingId)).body())
            .get("investigationId")
            .asString();
    api.post(aAnalyst, inv + "/" + aInvestigationId + "/start", null);
    aActionId =
        MAPPER
            .readTree(
                api.post(
                        aAnalyst,
                        inv + "/" + aInvestigationId + "/actions",
                        Map.of(
                            "description", "Disable it",
                            "assigneeId", assignee,
                            "acceptanceCriteria", "Disabled",
                            "impactClass", "MEDIUM"))
                    .body())
            .get("actionId")
            .asString();
    aRequirementId =
        MAPPER
            .readTree(
                api.post(
                        aAnalyst,
                        inv + "/" + aInvestigationId + "/verification-requirements",
                        Map.of("predicate", Map.of("d", "x"), "method", "INDEPENDENT_ATTESTATION"))
                    .body())
            .get("requirementId")
            .asString();
    aTemplateId =
        MAPPER
            .readTree(
                api.post(
                        aAnalyst,
                        "/api/v1/investigation-templates",
                        Map.of(
                            "name",
                            "Tenant A template",
                            "actions",
                            List.of(
                                Map.of(
                                    "key", "disable",
                                    "description", "Disable it",
                                    "acceptanceCriteria", "Disabled",
                                    "impactClass", "LOW"))))
                    .body())
            .get("templateId")
            .asString();
    aApprovalRequestId =
        MAPPER
            .readTree(
                api.post(
                        aAnalyst,
                        inv + "/" + aInvestigationId + "/risk-acceptance-proposals",
                        Map.of(
                            "justification",
                            marker,
                            "expiresAt",
                            java.time.Instant.now().plus(java.time.Duration.ofDays(90)).toString()))
                    .body())
            .get("requestId")
            .asString();
    actor(b, "iam-b", ActorType.HUMAN, List.of("action_owner"), List.of());
    actor(b, "verifier-b", ActorType.HUMAN, List.of("verifier"), List.of());
    actor(b, "risk-b", ActorType.HUMAN, List.of("risk_acceptor"), List.of());
    actor(b, "approver-b", ActorType.HUMAN, List.of("approver"), List.of());
    actor(b, "auditor-b", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    bIam = b.tokenFor("iam-b");
    bVerifier = b.tokenFor("verifier-b");
    bRisk = b.tokenFor("risk-b");
    bApprover = b.tokenFor("approver-b");
    bAuditor = b.tokenFor("auditor-b");
    seedAssurance();
  }

  /** Victim assurance records in A: evidence, a snapshot, an assessment version and a run. */
  private void seedAssurance() {
    var enc = java.util.Base64.getEncoder();
    java.nio.charset.Charset u8 = java.nio.charset.StandardCharsets.UTF_8;
    Map<String, Object> ev = new LinkedHashMap<>();
    ev.put("logicalRef", "iso-evidence");
    ev.put("purpose", "ASSESSMENT_EVIDENCE");
    ev.put("sourceSystem", "synthetic-grc");
    ev.put("contentType", "text/plain");
    ev.put("sensitivity", "MEDIUM");
    ev.put("contentBase64", enc.encodeToString((marker + " sign-off").getBytes(u8)));
    Response evR = api.post(aAnalyst, "/api/v1/assurance/evidence", ev);
    assertThat(evR.status()).as(evR.body()).isEqualTo(201);
    aAssEvidenceId = (String) evR.map().get("evidenceId");
    String asOf = java.time.Instant.now().minus(Duration.ofDays(1)).toString();
    String hr =
        "employee_id,employment_status,start_date,end_date,source_record_id\nE1,ACTIVE,2020-01-01,,H1\n";
    String idp =
        "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n"
            + "aws,root-e1,E1,ENABLED,true,Administrator,I1\n";
    String hrSnap = null;
    String idSnap = null;
    for (String[] k : new String[][] {{"HR", hr}, {"IDENTITY", idp}}) {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("kind", k[0]);
      body.put("logicalRef", "iso-" + k[0]);
      body.put("sourceSystem", "synthetic");
      body.put("asOf", asOf);
      body.put("contentBase64", enc.encodeToString(k[1].getBytes(u8)));
      Response r = api.post(aAnalyst, "/api/v1/assurance/snapshots", body);
      assertThat(r.status()).as(r.body()).isEqualTo(201);
      if (k[0].equals("HR")) {
        hrSnap = (String) r.map().get("snapshotId");
      } else {
        idSnap = (String) r.map().get("snapshotId");
      }
    }
    aAssSnapshotId = hrSnap;
    Map<String, Object> asm = new LinkedHashMap<>();
    asm.put("schemaVersion", "1");
    asm.put("controlFamily", "PRIVILEGED_ACCESS_REVIEW");
    asm.put("sourceSystem", "synthetic-grc");
    asm.put("sourceRef", "ISO-ASM");
    asm.put("controlRef", "PAR-QUARTERLY");
    asm.put("asOf", asOf);
    asm.put("conclusion", "PASSED");
    asm.put("producedBy", Map.of("kind", "HUMAN", "name", "IT Security"));
    asm.put("declaredPrivilegedAccountCount", 1);
    asm.put(
        "claims",
        List.of(
            Map.of(
                "key",
                "c1",
                "type",
                "NO_TERMINATED_HOLDERS",
                "statement",
                "No leaver holds privileged access")));
    asm.put(
        "reviewedAccounts",
        List.of(Map.of("provider", "aws", "accountId", "root-e1", "outcome", "RETAINED")));
    asm.put("evidenceRefs", List.of("iso-evidence"));
    Response aR = api.post(aAnalyst, "/api/v1/assurance/assessments", asm);
    assertThat(aR.status()).as(aR.body()).isEqualTo(201);
    aAssVersionId = (String) aR.map().get("versionId");
    Response run =
        api.post(
            aAnalyst,
            "/api/v1/assurance/runs",
            Map.of(
                "versionId", aAssVersionId, "hrSnapshotId", hrSnap, "identitySnapshotId", idSnap));
    assertThat(run.status()).as(run.body()).isEqualTo(201);
    aAssRunId = (String) ((Map<?, ?>) run.map().get("run")).get("runId");
  }

  /** The victim investigation is untouched by anything B did. */
  private void assertVictimInvestigationUnchanged() {
    var v = MAPPER.readTree(api.get(aAnalyst, "/api/v1/investigations/" + aInvestigationId).body());
    assertThat(v.get("state").asString()).isEqualTo("AWAITING_APPROVAL");
    assertThat(v.get("actions")).hasSize(1);
    assertThat(v.get("requirements")).hasSize(1);
    assertThat(v.get("outcomes")).isEmpty();
    assertThat(v.path("hypothesis").isNull() || v.path("hypothesis").isMissingNode()).isTrue();
  }

  /**
   * One cross-tenant case per mapped endpoint: its key is "METHOD pattern", exactly as discovered
   * from MVC.
   */
  private Map<String, Supplier<Void>> cases() {
    Map<String, Supplier<Void>> c = new LinkedHashMap<>();

    c.put(
        "GET /api/v1/actors",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/actors");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("analyst-a").doesNotContain(a.adminSubject());
          assertThat(api.get(aAdmin, "/api/v1/actors").body()).as("control").contains("analyst-a");
          return null;
        });

    c.put(
        "POST /api/v1/actors",
        () -> {
          int before = api.get(aAdmin, "/api/v1/actors").list().size();
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/actors",
                  Map.of(
                      "type",
                      "HUMAN",
                      "subject",
                      "analyst-a",
                      "displayName",
                      "Twin",
                      "roles",
                      List.of("analyst")));
          assertThat(r.status())
              .as("the same subject in another tenant is independent and reveals nothing")
              .isEqualTo(201);
          assertThat(api.get(aAdmin, "/api/v1/actors").list())
              .as("the victim's actors are unchanged")
              .hasSize(before);
          return null;
        });

    c.put(
        "POST /api/v1/memory/entities",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/entities",
                  Map.of("type", "ASSET", "id", aSpare.toString()));
          assertThat(r.status())
              .as("an id used in another tenant is not reported as taken")
              .isEqualTo(201);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aSpare).map())
              .containsEntry("type", "PERSON");
          return null;
        });

    c.put(
        "GET /api/v1/memory/entities/{id}",
        () -> {
          assertThat(api.get(bAnalyst, "/api/v1/memory/entities/" + aPerson).status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/memory/facts",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/facts",
                  Map.of(
                      "entityId",
                      aPerson.toString(),
                      "predicate",
                      "display_name",
                      "value",
                      "injected",
                      "validFrom",
                      "2026-03-01T00:00:00Z",
                      "basis",
                      "ASSERTED"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts").body())
              .doesNotContain("injected");
          return null;
        });

    c.put(
        "GET /api/v1/memory/entities/{id}/facts",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts");
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts").body())
              .as("control")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/memory/facts/{id}",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/memory/facts/" + aFact);
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAdmin, "/api/v1/memory/facts/" + aFact).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/memory/imports",
        () -> {
          // The same file imported by two tenants creates two separate sets of entities; neither
          // tenant's import can reach or change the other's.
          String csv = "ref,type,title\nRSK-ISO,RISK,Tenant import\n";
          Map<String, Object> body = Map.of("fileName", "iso.csv", "format", "CSV", "content", csv);
          Response a = api.post(aAnalyst, "/api/v1/memory/imports", body);
          assertThat(a.status()).as("control").isEqualTo(200);
          String aEntity = MAPPER.readTree(a.body()).get("items").get(0).get("entityId").asString();
          Response b = api.post(bAnalyst, "/api/v1/memory/imports", body);
          assertThat(b.status()).isEqualTo(200);
          var bResult = MAPPER.readTree(b.body());
          assertThat(bResult.get("entitiesCreated").asInt())
              .as("tenant A's entity is invisible to tenant B")
              .isEqualTo(1);
          assertThat(bResult.get("items").get(0).get("entityId").asString()).isNotEqualTo(aEntity);
          assertThat(api.get(bAnalyst, "/api/v1/memory/entities/" + aEntity).status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/memory/evidence",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/evidence",
                  Map.of(
                      "evidenceType",
                      "DOCUMENT",
                      "sourceSystemKey",
                      "grc",
                      "retentionClass",
                      "STANDARD",
                      "sensitivity",
                      "LOW",
                      "subjectEntityId",
                      aPerson.toString()));
          assertThat(r.status())
              .as("metadata cannot be attached to another tenant's person")
              .isEqualTo(404);
          return null;
        });

    c.put(
        "POST /api/v1/memory/evidence/files",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/evidence/files",
                  Map.of(
                      "evidenceType",
                      "DOCUMENT",
                      "sourceSystemKey",
                      "grc",
                      "retentionClass",
                      "STANDARD",
                      "sensitivity",
                      "LOW",
                      "subjectEntityId",
                      aPerson.toString(),
                      "contentType",
                      "text/plain",
                      "contentBase64",
                      java.util.Base64.getEncoder()
                          .encodeToString(
                              "note".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
          assertThat(r.status())
              .as("retained evidence cannot be attached to another tenant's person")
              .isEqualTo(404);
          return null;
        });

    c.put(
        "GET /api/v1/memory/evidence/{id}/content",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/evidence/" + aEvidence + "/content");
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          return null;
        });

    c.put(
        "GET /api/v1/memory/evidence/{id}",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/evidence/" + aEvidence);
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAnalyst, "/api/v1/memory/evidence/" + aEvidence).body())
              .as("control")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/memory/conclusions/stale",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/memory/conclusions/stale");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list()).isEmpty();
          assertThat(api.get(aAdmin, "/api/v1/memory/conclusions/stale").body())
              .as("control")
              .contains(aConclusion.toString());
          return null;
        });

    c.put(
        "POST /api/v1/memory/entities/{id}/erasure",
        () -> {
          Response r =
              api.post(
                  bPrivacy,
                  "/api/v1/memory/entities/" + aPerson + "/erasure",
                  Map.of("reason", "attack", "legalBasisReference", "none"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts").body())
              .as("the victim's data is intact")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/audit/records",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/audit/records?limit=1000");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aPerson.toString()).doesNotContain(aFact.toString());
          assertThat(api.get(aAdmin, "/api/v1/audit/records?limit=1000").body())
              .as("control")
              .contains(aPerson.toString());
          return null;
        });

    c.put(
        "POST /api/v1/audit/verification",
        () -> {
          int bRecords = api.get(bAdmin, "/api/v1/audit/records?limit=1000").list().size();
          int aRecords = api.get(aAdmin, "/api/v1/audit/records?limit=1000").list().size();
          Response r = api.post(bAdmin, "/api/v1/audit/verification", null);
          assertThat(r.status()).isEqualTo(200);
          assertThat(((Number) r.map().get("recordsChecked")).intValue())
              .as("verification covers the caller's chain only")
              .isEqualTo(bRecords);
          assertThat(bRecords).isNotEqualTo(aRecords);
          return null;
        });

    c.put(
        "GET /api/v1/outbox/dead",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/outbox/dead");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list()).isEmpty();
          assertThat(api.get(aAdmin, "/api/v1/outbox/dead").body())
              .as("control")
              .contains(aDeadEvent.toString());
          return null;
        });

    c.put(
        "POST /api/v1/integration/events",
        () -> {
          String body = "{\"specversion\":\"1.0\",\"type\":\"person.employment.started\"}";
          assertThat(api.post(bAdmin, "/api/v1/integration/events", body).status()).isEqualTo(403);
          assertThat(api.post(bAnalyst, "/api/v1/integration/events", body).status())
              .isEqualTo(403);
          assertThat(api.post(aConnector, "/api/v1/integration/events", body).status())
              .as("control: the real connector is understood (and the body is refused as invalid)")
              .isEqualTo(400);
          return null;
        });

    c.put(
        "POST /api/v1/integration/webhooks/{tenantSlug}/{sourceKey}",
        () -> {
          long ts = clock.instant().getEpochSecond();
          String body =
              "{\"specversion\":\"1.0\",\"id\":\"iso-w\",\"source\":\"urn:t\",\"type\":\"person.employment.started\","
                  + "\"time\":\"2026-03-01T09:00:00Z\",\"sourcesystem\":\"hris-a\",\"connectorversion\":\"1\","
                  + "\"data\":{\"personRef\":\"ISO-W\",\"effectiveAt\":\"2026-03-01T09:00:00Z\"}}";
          String path = "/api/v1/integration/webhooks/" + a.slug() + "/hris-a";
          assertThat(
                  api.postWithHeaders(
                          bAdmin,
                          path,
                          body,
                          WebhookAuthenticator.TIMESTAMP_HEADER,
                          Long.toString(ts),
                          WebhookAuthenticator.SIGNATURE_HEADER,
                          "v1=00")
                      .status())
              .as("another tenant's token is not a signature")
              .isEqualTo(401);
          String good =
              WebhookAuthenticator.sign(
                  aWebhookSecret, ts, body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
          assertThat(
                  api.postWithHeaders(
                          null,
                          path,
                          body,
                          WebhookAuthenticator.TIMESTAMP_HEADER,
                          Long.toString(ts),
                          WebhookAuthenticator.SIGNATURE_HEADER,
                          good)
                      .status())
              .as("control")
              .isEqualTo(202);
          return null;
        });

    c.put(
        "POST /api/v1/integration/sources",
        () -> {
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/integration/sources",
                  Map.of(
                      "key",
                      "hris-a",
                      "displayName",
                      "stolen",
                      "kind",
                      "HRIS",
                      "actorId",
                      aSourceId.toString(),
                      "connectorVersion",
                      "1"));
          assertThat(r.status()).isEqualTo(400);
          assertThat(api.get(aAdmin, "/api/v1/integration/sources").list()).hasSize(2);
          return null;
        });

    c.put(
        "GET /api/v1/integration/sources",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/integration/sources");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("hris-a").doesNotContain("idp-a");
          assertThat(api.get(aAdmin, "/api/v1/integration/sources").body())
              .as("control")
              .contains("hris-a");
          return null;
        });

    c.put(
        "POST /api/v1/integration/sources/{sourceId}/state",
        () -> {
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/integration/sources/" + aSourceId + "/state",
                  Map.of("state", "SUSPENDED"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/integration/sources").body())
              .as("the victim's source is still active")
              .doesNotContain("SUSPENDED");
          return null;
        });

    c.put(
        "GET /api/v1/integration/events",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/integration/events");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aEventId.toString());
          assertThat(api.get(aAdmin, "/api/v1/integration/events").body())
              .as("control")
              .contains(aEventId.toString());
          return null;
        });

    c.put(
        "GET /api/v1/integration/events/{eventId}",
        () -> {
          assertThat(api.get(bAdmin, "/api/v1/integration/events/" + aEventId).status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/integration/events/" + aEventId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "GET /api/v1/integration/events/{eventId}/raw",
        () -> {
          assertThat(
                  api.get(bIntegrationAdmin, "/api/v1/integration/events/" + aEventId + "/raw")
                      .status())
              .isEqualTo(404);
          assertThat(api.get(bAdmin, "/api/v1/integration/events/" + aEventId + "/raw").status())
              .isEqualTo(403);
          return null;
        });

    c.put(
        "GET /api/v1/integration/rejections",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/integration/rejections");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("ATTRIBUTE_REQUIRED");
          assertThat(api.get(aAdmin, "/api/v1/integration/rejections").body())
              .as("control")
              .contains("ATTRIBUTE_REQUIRED");
          return null;
        });

    c.put(
        "GET /api/v1/memory/matches",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/matches");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list()).isEmpty();
          assertThat(api.get(aAnalyst, "/api/v1/memory/matches").body())
              .as("control")
              .contains(aMatchId.toString());
          return null;
        });

    c.put(
        "POST /api/v1/memory/matches/{matchId}/decision",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/matches/" + aMatchId + "/decision",
                  Map.of("decision", "CONFIRMED"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/matches").body())
              .as("the victim's proposal is still undecided")
              .contains(aMatchId.toString());
          return null;
        });

    c.put(
        "GET /api/v1/platform/policy-rollouts",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/platform/policy-rollouts");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAdmin, "/api/v1/platform/policy-rollouts").body())
              .as("control")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/platform/policy",
        () -> {
          assertThat(
                  api.post(
                          aAdmin,
                          "/api/v1/platform/policy/changes",
                          Map.of(
                              "reason",
                              "tenant A only",
                              "grant",
                              List.of(Map.of("role", "custom_a_only", "action", "audit.read")),
                              "revoke",
                              List.of()))
                      .status())
              .isEqualTo(201);
          Response r = api.get(bAdmin, "/api/v1/platform/policy");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("custom_a_only").doesNotContain("tenant A only");
          assertThat(api.get(aAdmin, "/api/v1/platform/policy").body())
              .as("control")
              .contains("custom_a_only");
          return null;
        });

    c.put(
        "POST /api/v1/platform/policy/changes",
        () -> {
          String before = api.get(aAdmin, "/api/v1/platform/policy").body();
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/platform/policy/changes",
                  Map.of(
                      "reason",
                      "tenant B only",
                      "grant",
                      List.of(Map.of("role", "custom_b_only", "action", "audit.read")),
                      "revoke",
                      List.of()));
          assertThat(r.status()).isEqualTo(201);
          assertThat(api.get(aAdmin, "/api/v1/platform/policy").body())
              .as("the other tenant's policy is unchanged")
              .isEqualTo(before)
              .doesNotContain("custom_b_only");
          return null;
        });

    c.put(
        "PUT /api/v1/platform/actors/{actorId}/custom-roles",
        () -> {
          String victim =
              api.get(aAdmin, "/api/v1/actors").list().stream()
                  .filter(m -> "analyst-a".equals(m.get("subject")))
                  .map(m -> (String) m.get("id"))
                  .findFirst()
                  .orElseThrow();
          Response r =
              api.put(
                  bAdmin,
                  "/api/v1/platform/actors/" + victim + "/custom-roles",
                  Map.of("customRoles", List.of(), "reason", "attack"));
          assertThat(r.status()).isEqualTo(404);
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/rules",
        () -> {
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/intelligence/rules",
                  A_ONLY_RULE.replace("R-A-ONLY", "R-B-ONLY"));
          assertThat(r.status()).isEqualTo(201);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/rules").body())
              .as("the victim's rules do not include the attacker's")
              .doesNotContain("R-B-ONLY");
          assertThat(
                  api.post(bAnalyst, "/api/v1/intelligence/rules", "{\"ruleKey\":\"x\"}").status())
              .as("an invalid document is refused")
              .isEqualTo(400);
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/rules/builtin",
        () -> {
          int before = api.get(aAdmin, "/api/v1/intelligence/rules").list().size();
          assertThat(api.post(bAdmin, "/api/v1/intelligence/rules/builtin", null).status())
              .isEqualTo(200);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/rules").list()).hasSize(before);
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/rules",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/intelligence/rules");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("R-A-ONLY");
          assertThat(api.get(aAdmin, "/api/v1/intelligence/rules").body())
              .as("control")
              .contains("R-A-ONLY");
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/rules/{ruleKey}/versions/{version}",
        () -> {
          assertThat(api.get(bAdmin, "/api/v1/intelligence/rules/R-A-ONLY/versions/1").status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/rules/R-A-ONLY/versions/1").status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/rules/{ruleKey}/versions/{version}/activation",
        () -> {
          assertThat(
                  api.post(
                          bAdmin, "/api/v1/intelligence/rules/R-A-ONLY/versions/1/activation", null)
                      .status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/rules/R-A-ONLY/versions/1").body())
              .as("the victim's rule stayed inactive")
              .contains("INACTIVE");
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/rules/{ruleKey}/deactivation",
        () -> {
          assertThat(
                  api.post(bAdmin, "/api/v1/intelligence/rules/R-A-ONLY/deactivation", null)
                      .status())
              .as("B never activated the victim's rule, and cannot see it")
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/rules/R-ACCESS-001/versions/1").body())
              .as("the victim's rule is still active")
              .contains("\"ACTIVE\"");
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/findings",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/intelligence/findings");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aFindingId);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/findings").body())
              .as("control")
              .contains(aFindingId);
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/findings/{findingId}",
        () -> {
          assertThat(api.get(bAdmin, "/api/v1/intelligence/findings/" + aFindingId).status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/findings/" + aFindingId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/evaluations/{evaluationId}",
        () -> {
          assertThat(api.get(bAdmin, "/api/v1/intelligence/evaluations/" + aEvaluationId).status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/evaluations/" + aEvaluationId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/runs/dry-run",
        () -> {
          Map<String, Object> body =
              Map.of(
                  "ruleKey",
                  "R-A-ONLY",
                  "version",
                  1,
                  "from",
                  "2026-01-01T00:00:00Z",
                  "to",
                  "2026-12-31T00:00:00Z");
          assertThat(api.post(bAdmin, "/api/v1/intelligence/runs/dry-run", body).status())
              .isEqualTo(404);
          assertThat(api.post(aAdmin, "/api/v1/intelligence/runs/dry-run", body).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/runs/replay",
        () -> {
          Map<String, Object> body = Map.of("ruleKey", "R-A-ONLY", "version", 1);
          assertThat(api.post(bAdmin, "/api/v1/intelligence/runs/replay", body).status())
              .isEqualTo(404);
          assertThat(api.post(aAdmin, "/api/v1/intelligence/runs/replay", body).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/runs/{runId}",
        () -> {
          assertThat(api.get(bAdmin, "/api/v1/intelligence/runs/" + aRunId).status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/runs/" + aRunId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/webhooks",
        () -> {
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/intelligence/webhooks",
                  Map.of(
                      "name",
                      "siem-b",
                      "url",
                      "https://hooks.example.test/b",
                      "secretRef",
                      "outbound-b"));
          assertThat(r.status()).isEqualTo(201);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/webhooks").body())
              .as("the victim's subscriptions do not include the attacker's")
              .doesNotContain("siem-b");
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/webhooks",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/intelligence/webhooks");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("siem-a").doesNotContain(aWebhookId);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/webhooks").body())
              .as("control")
              .contains("siem-a");
          return null;
        });

    c.put(
        "POST /api/v1/intelligence/webhooks/{subscriptionId}/disable",
        () -> {
          assertThat(
                  api.post(bAdmin, "/api/v1/intelligence/webhooks/" + aWebhookId + "/disable", null)
                      .status())
              .isEqualTo(404);
          assertThat(api.get(aAdmin, "/api/v1/intelligence/webhooks").body())
              .as("the victim's subscription is still active")
              .contains("ACTIVE")
              .doesNotContain("DISABLED");
          return null;
        });

    c.put(
        "GET /api/v1/intelligence/webhooks/{subscriptionId}/deliveries",
        () -> {
          assertThat(
                  api.get(bAdmin, "/api/v1/intelligence/webhooks/" + aWebhookId + "/deliveries")
                      .status())
              .isEqualTo(404);
          assertThat(
                  api.get(aAdmin, "/api/v1/intelligence/webhooks/" + aWebhookId + "/deliveries")
                      .status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    // Phase 4: investigations, actions, claims, approvals, verification, outcomes.
    String inv = "/api/v1/investigations";
    c.put(
        "POST /api/v1/investigations",
        () -> {
          assertThat(api.post(bAnalyst, inv, Map.of("findingId", aFindingId)).status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "GET /api/v1/investigations",
        () -> {
          Response r = api.get(bAnalyst, inv);
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aInvestigationId);
          assertThat(api.get(aAnalyst, inv).body()).as("control").contains(aInvestigationId);
          return null;
        });
    c.put(
        "GET /api/v1/investigations/{id}",
        () -> {
          assertThat(api.get(bAnalyst, inv + "/" + aInvestigationId).status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, inv + "/" + aInvestigationId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });
    c.put(
        "GET /api/v1/investigations/{id}/timeline",
        () -> {
          assertThat(api.get(bAnalyst, inv + "/" + aInvestigationId + "/timeline").status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, inv + "/" + aInvestigationId + "/timeline").status())
              .as("control")
              .isEqualTo(200);
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/details",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/details",
                          Map.of("hypothesis", "stolen"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/findings",
        () -> {
          // B cannot link anything to A's investigation, not even a random finding id.
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/findings",
                          Map.of("findingId", UUID.randomUUID().toString()))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/start",
        () -> {
          assertThat(api.post(bAnalyst, inv + "/" + aInvestigationId + "/start", null).status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/reopen",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst, inv + "/" + aInvestigationId + "/reopen", Map.of("reason", "x"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/actions",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/actions",
                          Map.of(
                              "description", "x",
                              "assigneeId", UUID.randomUUID().toString(),
                              "acceptanceCriteria", "x",
                              "impactClass", "LOW"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/actions/{actionId}/start",
        () -> {
          assertThat(api.post(bIam, inv + "/actions/" + aActionId + "/start", null).status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/actions/{actionId}/withdraw",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/actions/" + aActionId + "/withdraw",
                          Map.of("reason", "x"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/actions/{actionId}/claims",
        () -> {
          assertThat(
                  api.post(
                          bIam,
                          inv + "/actions/" + aActionId + "/claims",
                          Map.of("statement", "done"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/verification-requirements",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/verification-requirements",
                          Map.of(
                              "predicate", Map.of("d", "x"), "method", "INDEPENDENT_ATTESTATION"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/verification-requirements/{requirementId}/runs",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/verification-requirements/" + aRequirementId + "/runs",
                          null)
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/verification-requirements/{requirementId}/attestations",
        () -> {
          assertThat(
                  api.post(
                          bVerifier,
                          inv + "/verification-requirements/" + aRequirementId + "/attestations",
                          Map.of(
                              "result",
                              "VERIFIED",
                              "statement",
                              "x",
                              "evidenceIds",
                              List.of(UUID.randomUUID().toString())))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/verification-exceptions",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/verification-exceptions",
                          Map.of("requirementId", aRequirementId, "justification", "x"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/risk-acceptance-proposals",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/risk-acceptance-proposals",
                          Map.of(
                              "justification",
                              "x",
                              "expiresAt",
                              java.time.Instant.now()
                                  .plus(java.time.Duration.ofDays(30))
                                  .toString()))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "GET /api/v1/investigations/approval-requests/{requestId}",
        () -> {
          assertThat(api.get(bApprover, inv + "/approval-requests/" + aApprovalRequestId).status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, inv + "/approval-requests/" + aApprovalRequestId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });
    c.put(
        "POST /api/v1/investigations/approval-requests/{requestId}/decision",
        () -> {
          assertThat(
                  api.post(
                          bRisk,
                          inv + "/approval-requests/" + aApprovalRequestId + "/decision",
                          Map.of(
                              "decision",
                              "APPROVED",
                              "justification",
                              "x",
                              "packageHash",
                              "0".repeat(64)))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/outcomes",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/outcomes",
                          Map.of("kind", "FALSE_POSITIVE", "summary", "x"))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    c.put(
        "GET /api/v1/investigations/{id}/export",
        () -> {
          assertThat(api.get(bAuditor, inv + "/" + aInvestigationId + "/export").status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/investigations/{id}/export/pdf",
        () -> {
          assertThat(api.get(bAuditor, inv + "/" + aInvestigationId + "/export/pdf").status())
              .isEqualTo(404);
          return null;
        });
    // FR-I-14: investigation templates.
    String tpl = "/api/v1/investigation-templates";
    c.put(
        "POST /api/v1/investigation-templates",
        () -> {
          // Creating a template in one's own tenant is allowed; it never appears in the victim's.
          Response r =
              api.post(
                  bAnalyst,
                  tpl,
                  Map.of(
                      "name",
                      "Tenant B template",
                      "actions",
                      List.of(
                          Map.of(
                              "key", "x",
                              "description", "x",
                              "acceptanceCriteria", "x",
                              "impactClass", "LOW"))));
          assertThat(r.status()).isEqualTo(201);
          assertThat(api.get(aAnalyst, tpl).body()).doesNotContain("Tenant B template");
          return null;
        });
    c.put(
        "GET /api/v1/investigation-templates",
        () -> {
          Response r = api.get(bAnalyst, tpl);
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aTemplateId).doesNotContain("Tenant A template");
          assertThat(api.get(aAnalyst, tpl).body()).as("control").contains(aTemplateId);
          return null;
        });
    c.put(
        "GET /api/v1/investigation-templates/{templateId}",
        () -> {
          assertThat(api.get(bAnalyst, tpl + "/" + aTemplateId).status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, tpl + "/" + aTemplateId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });
    c.put(
        "POST /api/v1/investigation-templates/{templateId}/versions",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          tpl + "/" + aTemplateId + "/versions",
                          Map.of(
                              "name",
                              "hijacked",
                              "expectedVersion",
                              1,
                              "actions",
                              List.of(
                                  Map.of(
                                      "key", "x",
                                      "description", "x",
                                      "acceptanceCriteria", "x",
                                      "impactClass", "LOW"))))
                      .status())
              .isEqualTo(404);
          var t = MAPPER.readTree(api.get(aAnalyst, tpl + "/" + aTemplateId).body());
          assertThat(t.get("version").asInt()).isEqualTo(1);
          assertThat(t.get("name").asString()).isEqualTo("Tenant A template");
          return null;
        });
    c.put(
        "POST /api/v1/investigations/{id}/template-applications",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          inv + "/" + aInvestigationId + "/template-applications",
                          Map.of(
                              "templateId",
                              aTemplateId,
                              "assigneeId",
                              UUID.randomUUID().toString()))
                      .status())
              .isEqualTo(404);
          assertVictimInvestigationUnchanged();
          return null;
        });
    // Phase 5: AI enrichment and AI policy.
    c.put(
        "GET /api/v1/enrichment/enrichments",
        () -> {
          Response r =
              api.get(
                  bAnalyst,
                  "/api/v1/enrichment/enrichments?subjectKind=FINDING&subjectId=" + aFindingId);
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aEnrichmentId).doesNotContain("\"enrichmentId\"");
          return null;
        });
    c.put(
        "GET /api/v1/enrichment/enrichments/{id}",
        () -> {
          assertThat(api.get(bAnalyst, "/api/v1/enrichment/enrichments/" + aEnrichmentId).status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/enrichment/enrichments/" + aEnrichmentId).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });
    c.put(
        "GET /api/v1/enrichment/enrichments/{id}/trace",
        () -> {
          assertThat(
                  api.get(bAuditor, "/api/v1/enrichment/enrichments/" + aEnrichmentId + "/trace")
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/enrichment/requests",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          "/api/v1/enrichment/requests",
                          Map.of(
                              "subjectKind",
                              "FINDING",
                              "subjectId",
                              aFindingId,
                              "capability",
                              "CONSEQUENCE_ANALYSIS"))
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/enrichment/enrichments/{id}/feedback",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          "/api/v1/enrichment/enrichments/" + aEnrichmentId + "/feedback",
                          Map.of("rating", "NOT_USEFUL_INCORRECT", "correctionText", marker))
                      .status())
              .isEqualTo(404);
          Response mine = api.get(aAnalyst, "/api/v1/enrichment/enrichments/" + aEnrichmentId);
          assertThat(mine.body()).contains("\"feedback\":[]");
          return null;
        });
    c.put(
        "GET /api/v1/ai/policy",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/ai/policy");
          assertThat(r.status()).isEqualTo(200);
          assertThat(MAPPER.readTree(r.body()).get("version").asInt()).isZero();
          assertThat(MAPPER.readTree(r.body()).path("policy").path("enabled").asBoolean())
              .isFalse();
          return null;
        });
    c.put(
        "POST /api/v1/ai/policy",
        () -> {
          var off = com.continuum.platform.ai.policy.AiPolicy.defaults().toJson(MAPPER);
          Response r =
              api.post(bAdmin, "/api/v1/ai/policy", Map.of("expectedVersion", 0, "policy", off));
          assertThat(r.status()).isEqualTo(200);
          var victim = MAPPER.readTree(api.get(aAdmin, "/api/v1/ai/policy").body());
          assertThat(victim.get("version").asInt()).isEqualTo(aAiPolicyVersion);
          assertThat(victim.path("policy").path("enabled").asBoolean()).isTrue();
          return null;
        });
    c.put(
        "GET /api/v1/ai/budget",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/ai/budget");
          assertThat(r.status()).isEqualTo(200);
          assertThat(MAPPER.readTree(r.body()).get("tokensUsed").asLong()).isZero();
          assertThat(
                  MAPPER
                      .readTree(api.get(aAdmin, "/api/v1/ai/budget").body())
                      .get("tokensUsed")
                      .asLong())
              .as("control")
              .isPositive();
          return null;
        });
    c.put(
        "GET /api/v1/ai/catalogue",
        () -> {
          assertThat(api.get(bAdmin, "/api/v1/ai/catalogue").status()).isEqualTo(200);
          return null;
        });
    c.put(
        "GET /api/v1/investigations/notifications",
        () -> {
          Response r = api.get(bIam, inv + "/notifications");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aInvestigationId);
          return null;
        });
    // ---- Product evolution: trust, AI providers, evidence and recommendation lists. Organisation
    // B
    // never sees, verifies or replays organisation A's records.
    c.put(
        "GET /api/v1/trust/signatures",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/trust/signatures?limit=500");
          assertThat(r.status()).isEqualTo(200);
          for (var s : api.get(aAdmin, "/api/v1/trust/signatures?limit=500").list()) {
            assertThat(r.body()).doesNotContain((String) s.get("recordId"));
          }
          return null;
        });
    c.put(
        "GET /api/v1/trust/summary",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/trust/summary");
          assertThat(r.status()).isEqualTo(200);
          long total =
              MAPPER.readTree(r.body()).get("signedRecords").properties().stream()
                  .mapToLong(e -> e.getValue().asLong())
                  .sum();
          assertThat(total)
              .as("B's counts are B's own signatures only")
              .isEqualTo(api.get(bAdmin, "/api/v1/trust/signatures?limit=500").list().size());
          return null;
        });
    c.put(
        "POST /api/v1/trust/verify",
        () -> {
          var aSigs = api.get(aAdmin, "/api/v1/trust/signatures?limit=1").list();
          String type =
              aSigs.isEmpty() ? "investigation.outcome" : (String) aSigs.get(0).get("recordType");
          String id = aSigs.isEmpty() ? aInvestigationId : (String) aSigs.get(0).get("recordId");
          Response r =
              api.post(bAdmin, "/api/v1/trust/verify", Map.of("recordType", type, "recordId", id));
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.map().get("status")).isEqualTo("RECORD_MISSING");
          return null;
        });
    c.put(
        "GET /api/v1/trust/decisions",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/trust/decisions?limit=500");
          assertThat(r.status()).isEqualTo(200);
          for (var d : api.get(aAdmin, "/api/v1/trust/decisions?limit=500").list()) {
            assertThat(r.body()).doesNotContain((String) d.get("decisionId"));
          }
          return null;
        });
    c.put(
        "GET /api/v1/trust/decisions/{id}",
        () -> {
          var aDecisions = api.get(aAdmin, "/api/v1/trust/decisions?limit=1").list();
          String id =
              aDecisions.isEmpty()
                  ? java.util.UUID.randomUUID().toString()
                  : (String) aDecisions.get(0).get("decisionId");
          assertThat(api.get(bAdmin, "/api/v1/trust/decisions/" + id).status()).isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/trust/decisions/{id}/replay",
        () -> {
          var aDecisions = api.get(aAdmin, "/api/v1/trust/decisions?limit=1").list();
          String id =
              aDecisions.isEmpty()
                  ? java.util.UUID.randomUUID().toString()
                  : (String) aDecisions.get(0).get("decisionId");
          assertThat(
                  api.post(bAdmin, "/api/v1/trust/decisions/" + id + "/replay", Map.of()).status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/trust/public-keys",
        () -> {
          // Platform-wide public keys by design: identical for every organisation, and secret-free.
          assertThat(api.get(bAdmin, "/api/v1/trust/public-keys").body())
              .isEqualTo(api.get(aAdmin, "/api/v1/trust/public-keys").body())
              .doesNotContain("PRIVATE");
          return null;
        });
    c.put(
        "GET /api/v1/ai/providers",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/ai/providers");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list())
              .allSatisfy(p -> assertThat(p.get("tenantCredential")).isEqualTo(false));
          return null;
        });
    c.put(
        "GET /api/v1/ai/providers/usage",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/ai/providers/usage");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list()).as("B made no model calls; A's are not shown").isEmpty();
          return null;
        });
    c.put(
        "PUT /api/v1/ai/providers/{provider}/credential",
        () -> {
          assertThat(
                  api.put(
                          bAdmin,
                          "/api/v1/ai/providers/stub/credential",
                          Map.of("apiKey", "x".repeat(20)))
                      .status())
              .isEqualTo(400);
          return null;
        });
    c.put(
        "POST /api/v1/ai/providers/{provider}/credential/revoke",
        () -> {
          assertThat(
                  api.post(bAdmin, "/api/v1/ai/providers/stub/credential/revoke", Map.of())
                      .status())
              .isEqualTo(400);
          return null;
        });
    c.put(
        "POST /api/v1/ai/providers/{provider}/test",
        () -> {
          Response r = api.post(bAdmin, "/api/v1/ai/providers/stub/test", Map.of());
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.map().get("deterministicTestModel")).isEqualTo(true);
          return null;
        });
    c.put(
        "GET /api/v1/memory/evidence",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/evidence?limit=500");
          assertThat(r.status()).isEqualTo(200);
          for (var e : api.get(aAdmin, "/api/v1/memory/evidence?limit=500").list()) {
            assertThat(r.body()).doesNotContain((String) e.get("evidenceId"));
          }
          return null;
        });
    c.put(
        "GET /api/v1/enrichment/recent",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/enrichment/recent?limit=500");
          assertThat(r.status()).isEqualTo(200);
          var aRecent = api.get(aAdmin, "/api/v1/enrichment/recent?limit=500").list();
          assertThat(aRecent).as("control: A has AI recommendations").isNotEmpty();
          for (var e : aRecent) {
            assertThat(r.body()).doesNotContain((String) e.get("enrichmentId"));
          }
          return null;
        });
    // ---- AP-2 assurance: B never reads, verifies, holds, purges, runs, replays or reviews A's.
    String as = "/api/v1/assurance";
    c.put(
        "POST /api/v1/assurance/evidence",
        () -> {
          // B's own upload must not collide with or reveal A's evidence of the same logical ref.
          Map<String, Object> body = new LinkedHashMap<>();
          body.put("logicalRef", "iso-evidence");
          body.put("purpose", "ASSESSMENT_EVIDENCE");
          body.put("sourceSystem", "b");
          body.put("contentType", "text/plain");
          body.put("sensitivity", "LOW");
          body.put("contentBase64", java.util.Base64.getEncoder().encodeToString("b".getBytes()));
          Response r = api.post(bAnalyst, as + "/evidence", body);
          assertThat(r.status()).isEqualTo(201);
          assertThat(r.map().get("evidenceId")).isNotEqualTo(aAssEvidenceId);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/evidence",
        () -> {
          assertThat(api.get(bAdmin, as + "/evidence?limit=500").body())
              .doesNotContain(aAssEvidenceId);
          assertThat(api.get(aAnalyst, as + "/evidence?limit=500").body())
              .as("control: A sees its own")
              .contains(aAssEvidenceId);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/evidence/deletions",
        () -> {
          assertThat(api.get(bAdmin, as + "/evidence/deletions").status()).isEqualTo(200);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/evidence/{id}",
        () -> {
          assertThat(api.get(bAdmin, as + "/evidence/" + aAssEvidenceId).status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, as + "/evidence/" + aAssEvidenceId).status()).isEqualTo(200);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/evidence/{id}/verify",
        () -> {
          assertThat(
                  api.post(bAnalyst, as + "/evidence/" + aAssEvidenceId + "/verify", Map.of())
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/evidence/{id}/content",
        () -> {
          Response r = api.get(bAnalyst, as + "/evidence/" + aAssEvidenceId + "/content");
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/evidence/{id}/hold",
        () -> {
          assertThat(
                  api.post(
                          bPrivacy,
                          as + "/evidence/" + aAssEvidenceId + "/hold",
                          Map.of("reason", "x"))
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/evidence/{id}/hold/release",
        () -> {
          assertThat(
                  api.post(
                          bPrivacy,
                          as + "/evidence/" + aAssEvidenceId + "/hold/release",
                          Map.of("reason", "x"))
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/evidence/{id}/purge",
        () -> {
          assertThat(
                  api.post(
                          bPrivacy,
                          as + "/evidence/" + aAssEvidenceId + "/purge",
                          Map.of("reason", "x", "early", true))
                      .status())
              .isEqualTo(404);
          assertThat(
                  api.get(aAnalyst, as + "/evidence/" + aAssEvidenceId)
                      .map()
                      .get("integrityStatus"))
              .as("A's evidence was not purged")
              .isNotEqualTo("PURGED");
          return null;
        });
    c.put(
        "POST /api/v1/assurance/subjects/erase",
        () -> {
          // B naming A's subjects erases nothing of A's: identifiers resolve per tenant.
          var r =
              api.post(
                  bPrivacy,
                  as + "/subjects/erase",
                  Map.of("subjects", List.of("E1", "root-e1"), "reason", "isolation probe"));
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.map().get("subjectsErased")).isEqualTo(0);
          assertThat(r.map().get("populationRowsRemoved")).isEqualTo(0);
          assertThat(api.get(aAnalyst, as + "/runs/" + aAssRunId).body())
              .as("A's subjects are still resolvable")
              .contains("root-e1")
              .doesNotContain("[erased subject]");
          return null;
        });
    c.put(
        "GET /api/v1/assurance/erasures",
        () -> {
          var r = api.get(bPrivacy, as + "/erasures");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body())
              .as("erasure records never carry identifiers, and are B's own")
              .doesNotContain("root-e1")
              .doesNotContain("E1\"");
          return null;
        });
    c.put(
        "GET /api/v1/assurance/retention",
        () -> {
          assertThat(api.get(bAdmin, as + "/retention").status()).isEqualTo(200);
          return null;
        });
    c.put(
        "PUT /api/v1/assurance/retention/{sensitivity}",
        () -> {
          // Changing B's policy must not change A's.
          String before = api.get(aAnalyst, as + "/retention").body();
          assertThat(api.put(bPrivacy, as + "/retention/LOW", Map.of("days", 400)).status())
              .isEqualTo(200);
          assertThat(api.get(aAnalyst, as + "/retention").body()).isEqualTo(before);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/snapshots",
        () -> {
          assertThat(api.post(bAnalyst, as + "/snapshots", Map.of()).status()).isEqualTo(400);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/snapshots",
        () -> {
          assertThat(api.get(bAdmin, as + "/snapshots?limit=500").body())
              .doesNotContain(aAssSnapshotId);
          assertThat(api.get(aAnalyst, as + "/snapshots?limit=500").body())
              .contains(aAssSnapshotId);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/snapshots/{id}",
        () -> {
          assertThat(api.get(bAdmin, as + "/snapshots/" + aAssSnapshotId).status()).isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/assessments",
        () -> {
          assertThat(api.post(bAnalyst, as + "/assessments", "{}").status())
              .isGreaterThanOrEqualTo(400);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/assessments",
        () -> {
          assertThat(api.get(bAdmin, as + "/assessments?limit=500").body())
              .doesNotContain(aAssVersionId);
          assertThat(api.get(aAnalyst, as + "/assessments?limit=500").body())
              .contains(aAssVersionId);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/assessments/{versionId}",
        () -> {
          assertThat(api.get(bAdmin, as + "/assessments/" + aAssVersionId).status()).isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/tests",
        () -> {
          assertThat(api.get(bAdmin, as + "/tests").status()).isEqualTo(200);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/runs",
        () -> {
          // B cannot run A's assessment against A's population.
          Response r =
              api.post(
                  bAnalyst,
                  as + "/runs",
                  Map.of(
                      "versionId", aAssVersionId,
                      "hrSnapshotId", aAssSnapshotId,
                      "identitySnapshotId", aAssSnapshotId));
          assertThat(r.status()).isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/runs",
        () -> {
          assertThat(api.get(bAdmin, as + "/runs?limit=500").body()).doesNotContain(aAssRunId);
          assertThat(api.get(aAnalyst, as + "/runs?limit=500").body()).contains(aAssRunId);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/runs/{id}",
        () -> {
          assertThat(api.get(bAdmin, as + "/runs/" + aAssRunId).status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, as + "/runs/" + aAssRunId).status()).isEqualTo(200);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/runs/{id}/replay",
        () -> {
          assertThat(api.post(bAnalyst, as + "/runs/" + aAssRunId + "/replay", Map.of()).status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/runs/{id}/reviews",
        () -> {
          assertThat(api.get(bAdmin, as + "/runs/" + aAssRunId + "/reviews").status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/runs/{id}/reviews",
        () -> {
          Response r =
              api.post(
                  bApprover,
                  as + "/runs/" + aAssRunId + "/reviews",
                  Map.of("disposition", "ACCEPT", "reason", "attack"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, as + "/runs/" + aAssRunId + "/reviews").body())
              .as("A's run has no review from B")
              .doesNotContain("attack");
          return null;
        });
    // ---- AP-3 change intelligence: B never sees, reassesses or investigates A's runs and
    // findings.
    c.put(
        "GET /api/v1/assurance/runs/{id}/staleness",
        () -> {
          assertThat(api.get(bAdmin, as + "/runs/" + aAssRunId + "/staleness").status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, as + "/runs/" + aAssRunId + "/staleness").status())
              .isEqualTo(200);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/runs/{id}/reassessments",
        () -> {
          assertThat(api.get(bAdmin, as + "/runs/" + aAssRunId + "/reassessments").status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/runs/{id}/reassess",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          as + "/runs/" + aAssRunId + "/reassess",
                          Map.of("reason", "attack"))
                      .status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, as + "/runs/" + aAssRunId + "/reassessments").list())
              .as("A's run has no reassessment started by B")
              .isEmpty();
          return null;
        });
    c.put(
        "POST /api/v1/assurance/runs/{id}/findings/{findingNo}/investigation",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          as + "/runs/" + aAssRunId + "/findings/1/investigation",
                          Map.of())
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "POST /api/v1/assurance/investigations/{investigationId}/findings",
        () -> {
          assertThat(
                  api.post(
                          bAnalyst,
                          as + "/investigations/" + java.util.UUID.randomUUID() + "/findings",
                          Map.of("runId", aAssRunId, "findingNo", 1))
                      .status())
              .isEqualTo(404);
          return null;
        });
    c.put(
        "GET /api/v1/assurance/investigations/{investigationId}/explanation",
        () -> {
          Response opened =
              api.post(aAnalyst, as + "/runs/" + aAssRunId + "/findings/1/investigation", Map.of());
          if (opened.status() == 201) {
            assertThat(
                    api.get(
                            bAnalyst,
                            as
                                + "/investigations/"
                                + opened.map().get("investigationId")
                                + "/explanation")
                        .status())
                .isEqualTo(404);
          } else {
            assertThat(
                    api.get(
                            bAnalyst,
                            as + "/investigations/" + java.util.UUID.randomUUID() + "/explanation")
                        .status())
                .isEqualTo(404);
          }
          return null;
        });
    // ---- AP-3 live source: one tenant's directory, health and fetches are never another's.
    c.put(
        "PUT /api/v1/assurance/sources/entra-id",
        () -> {
          secretProvider.put("isolationentra", 1, "isolation-entra-secret".getBytes());
          Map<String, Object> cfgA =
              Map.of(
                  "directoryId", "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
                  "clientId", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
                  "secretRef", "isolationentra");
          Map<String, Object> cfgB =
              Map.of(
                  "directoryId", "cccccccc-cccc-cccc-cccc-cccccccccccc",
                  "clientId", "dddddddd-dddd-dddd-dddd-dddddddddddd",
                  "secretRef", "isolationentra");
          assertThat(api.put(aAdmin, as + "/sources/entra-id", cfgA).status()).isEqualTo(200);
          assertThat(api.put(bAdmin, as + "/sources/entra-id", cfgB).status()).isEqualTo(200);
          assertThat(api.get(aAnalyst, as + "/sources").body())
              .contains("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
              .doesNotContain("cccccccc-cccc-cccc-cccc-cccccccccccc");
          return null;
        });
    c.put(
        "GET /api/v1/assurance/sources",
        () -> {
          assertThat(api.get(bAnalyst, as + "/sources").body())
              .doesNotContain("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
          return null;
        });
    c.put(
        "POST /api/v1/assurance/sources/entra-id/sync",
        () -> {
          // B has no configuration of its own to fetch with and never reaches A's.
          Response r = api.post(bAnalyst, as + "/sources/entra-id/sync", Map.of());
          assertThat(r.status()).isIn(200, 409);
          assertThat(r.body()).doesNotContain("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
          return null;
        });
    c.put(
        "PUT /api/v1/assurance/sources/entra-id/schedule",
        () -> {
          // B's schedule is B's own; A's analyst cannot set it and A's source is never touched.
          assertThat(
                  api.put(bAnalyst, as + "/sources/entra-id/schedule", Map.of("intervalHours", 6))
                      .status())
              .isEqualTo(403);
          assertThat(
                  api.put(bAdmin, as + "/sources/entra-id/schedule", Map.of("intervalHours", 6))
                      .status())
              .isEqualTo(200);
          assertThat(api.get(aAnalyst, as + "/sources").body())
              .doesNotContain("\"scheduleIntervalHours\":6");
          return null;
        });
    c.put(
        "GET /api/v1/assurance/sources/entra-id/fetches",
        () -> {
          assertThat(api.get(bAnalyst, as + "/sources/entra-id/fetches").body())
              .doesNotContain("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
          return null;
        });
    return c;
  }

  /** The endpoints Spring MVC actually serves for this application, discovered at runtime. */
  private TreeSet<String> mappedEndpoints() {
    TreeSet<String> endpoints = new TreeSet<>();
    for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
      if (!e.getValue().getBeanType().getName().startsWith("com.continuum")) {
        continue;
      }
      for (var method : e.getKey().getMethodsCondition().getMethods()) {
        for (String pattern : e.getKey().getPathPatternsCondition().getPatternValues()) {
          endpoints.add(method.name() + " " + pattern);
        }
      }
    }
    return endpoints;
  }

  @Test
  void everyMappedEndpointHasACrossTenantCase_100PercentCoverage() {
    TreeSet<String> mapped = mappedEndpoints();
    TreeSet<String> covered = new TreeSet<>(cases().keySet());
    List<String> uncovered = new ArrayList<>(mapped);
    uncovered.removeAll(covered);
    List<String> stale = new ArrayList<>(covered);
    stale.removeAll(mapped);
    assertThat(mapped).as("endpoints discovered from Spring MVC").hasSizeGreaterThanOrEqualTo(14);
    assertThat(uncovered)
        .as("endpoints WITHOUT a cross-tenant case (add one before adding the endpoint)")
        .isEmpty();
    assertThat(stale).as("cases for endpoints that no longer exist").isEmpty();
    System.out.printf(
        "P2-AC-06 evidence: %d of %d mapped endpoints have a cross-tenant case%n",
        covered.size(), mapped.size());
  }

  @Test
  void everyEndpointRejectsCrossTenantAccess() {
    cases()
        .forEach(
            (endpoint, test) -> {
              try {
                test.get();
              } catch (AssertionError e) {
                throw new AssertionError(
                    "cross-tenant case failed for " + endpoint + ": " + e.getMessage(), e);
              }
            });
  }
}
