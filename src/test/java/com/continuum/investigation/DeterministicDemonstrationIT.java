package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.EventView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.testsupport.TenantFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The deterministic end-to-end demonstration. The signature scenario is run on real PostgreSQL with
 * a fixed clock and the synthetic connectors, twice, in two different tenants, and the transcript
 * of each run (identifiers replaced by stable aliases) must be byte for byte identical, and equal
 * to the committed transcript {@code docs/demo/SIGNATURE_DEMONSTRATION.md}. Run with {@code
 * -Ddemo.update=true} to regenerate that file after an intended change.
 */
class DeterministicDemonstrationIT extends InvestigationScenario {

  private static final Path GOLDEN = Path.of("docs", "demo", "SIGNATURE_DEMONSTRATION.md");

  @Autowired AiPolicyService aiPolicies;
  @Autowired EnrichmentService enrichments;

  /**
   * Phase 5: the tenant switches AI on, routed to the deterministic stub model, before any finding.
   */
  @Override
  protected void beforeRules(TenantFixture tenant, CommandContext admin) {
    ObjectNode p = AiPolicy.defaults().toJson(JSON);
    p.put("enabled", true);
    p.putArray("allowedProviders").add("stub");
    ObjectNode routes = (ObjectNode) p.path("routes");
    for (String c :
        java.util.List.of(
            "CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION", "DRAFT_NARRATIVE")) {
      routes.putArray(c).add("stub-a");
    }
    aiPolicies.update(admin, aiPolicies.get(admin).version(), p);
  }

  private static final Pattern UUID_PATTERN =
      Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

  @Test
  void theSignatureScenarioProducesTheSameTranscriptEveryTimeAndItMatchesTheCommittedOne()
      throws Exception {
    String first = run();
    String second = run();
    assertThat(second).as("two runs in two tenants").isEqualTo(first);
    if (Boolean.getBoolean("demo.update")) {
      Files.createDirectories(GOLDEN.getParent());
      Files.writeString(GOLDEN, first, StandardCharsets.UTF_8);
    }
    assertThat(Files.readString(GOLDEN, StandardCharsets.UTF_8).replace("\r\n", "\n"))
        .as("the committed transcript (regenerate with -Ddemo.update=true)")
        .isEqualTo(first);
  }

  private String run() {
    World w = seed();
    StringBuilder t = new StringBuilder();
    Map<UUID, String> who = new LinkedHashMap<>();
    who.put(w.analyst().actor().id(), "analyst");
    who.put(w.iamAdmin().actor().id(), "iam-admin");
    who.put(w.admin().actor().id(), "tenant-admin");
    who.put(
        actorDirectory.findBySubject(w.tenant().id(), "system:continuum").orElseThrow().id(),
        "system-process");
    who.put(
        actorDirectory.findBySubject(w.tenant().id(), "system:continuum-ai").orElseThrow().id(),
        "ai-system");

    t.append("# CONTINUUM: signature demonstration\n\n");
    t.append(
        "A deterministic transcript of the signature use case, produced by `DeterministicDemonstrationIT` on real PostgreSQL with a fixed clock and the synthetic HRIS and identity provider. ");
    t.append(
        "AI enrichment runs on the deterministic in-process stub model (no provider is called, so the transcript is reproducible; a live-provider run is recorded separately and is not deterministic). ");
    t.append(
        "Identifiers are replaced by stable aliases (`id-1`, `id-2`, ...); the same scenario run twice, in two tenants, gives this exact text.\n\n");
    t.append("## The scenario\n\n");
    t.append(
        "1. The HR system reports that a person left (2026-03-10 17:00 UTC). Their identity-provider account is still enabled, so the rule `R-ACCESS-001` produces a finding.\n");
    t.append(
        "2. An analyst opens an investigation from the finding, with an owner, a scope and a verification requirement: *the provider must report the account disabled* (read-back, not by the claimant).\n");
    t.append(
        "3. The IAM administrator is asked to disable the account and **claims** to have done it. The provider still reports it enabled, so verification fails, the action reopens and the administrator is told.\n");
    t.append(
        "4. The account is really disabled. The administrator claims again; verification now succeeds with an evidence snapshot, and only then can the investigation be closed as resolved.\n");
    t.append(
        "5. After the finding was recorded, and without delaying it, the AI actor produced a consequence analysis: advisory, cited statements that a person reads and rates. It changed nothing.\n\n");

    enrichment(t, w);

    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    readbackRequirement(w, id, action.actionId());
    t.append("## What memory said at each step\n\n");
    memory(
        t,
        "Memory after the investigation is opened (account enabled in the identity provider)",
        w);

    at(END.plus(Duration.ofHours(2)));
    claim(w, action.actionId());
    memory(t, "Memory right after the first claim: the claim changed nothing", w);
    drain();
    memory(t, "Memory after verification read the provider back (still enabled)", w);
    try {
      outcomes.close(
          w.analyst(),
          id,
          new CloseCommand("RESOLVED_VERIFIED", "Closing before it is verified", null));
      throw new AssertionError("closing before verification must be refused");
    } catch (com.continuum.platform.error.ConflictException refused) {
      assertThat(refused.code()).isEqualTo("CLOSURE_REQUIRES_VERIFIED_STATE");
    }

    at(END.plus(Duration.ofHours(4)));
    w.idp().disable("acct-1", clock.instant());
    at(END.plus(Duration.ofHours(4)).plus(Duration.ofMinutes(5)));
    claim(w, action.actionId());
    drain();
    memory(t, "Memory after the provider reports the account disabled", w);
    t.append("\n");
    at(END.plus(Duration.ofHours(5)));
    InvestigationView closed =
        outcomes.close(
            w.analyst(),
            id,
            new CloseCommand("RESOLVED_VERIFIED", "Account disabled and verified", null));

    t.append(
        "## Timeline of the investigation\n\n| Time (UTC) | Who | Event | Detail |\n|---|---|---|---|\n");
    for (EventView e : investigations.timeline(w.analyst(), id, null)) {
      t.append("| ")
          .append(e.at())
          .append(" | ")
          .append(who.getOrDefault(e.actorId(), "other"))
          .append(" | ")
          .append(e.kind());
      t.append(" | ").append(detail(e.payload().toString())).append(" |\n");
    }

    t.append(
        "\n## Verification attempts\n\n| Attempt | Time (UTC) | Source | Result | Observed | Reason |\n|---|---|---|---|---|---|\n");
    RequirementView req = investigations.get(w.analyst(), id, null).requirements().get(0);
    req.results()
        .forEach(
            r ->
                t.append("| ")
                    .append(r.attemptNo())
                    .append(" | ")
                    .append(r.attemptedAt())
                    .append(" | ")
                    .append(r.source())
                    .append(" | ")
                    .append(r.result())
                    .append(" | enabled=")
                    .append(r.evidence().get("observed"))
                    .append(" | ")
                    .append(r.failureReason() == null ? "" : r.failureReason())
                    .append(" |\n"));

    t.append("\n## The closure\n\n");
    t.append("State: **")
        .append(closed.state())
        .append("**, outcome **")
        .append(closed.outcome())
        .append("**.\n\n");
    t.append(
        "Closing as resolved before the second attempt was refused by the system and audited as `REJECTED` (see the audit trail).\n\n");

    t.append(
        "## The audit trail of the investigation and enrichment commands\n\n| Command | Outcome | Actor |\n|---|---|---|\n");
    for (AuditRecordView r : auditRecords(w.admin())) {
      if (r.commandType().startsWith("investigation.")
          || r.commandType().startsWith("enrichment.")) {
        t.append("| ")
            .append(r.commandType())
            .append(" | ")
            .append(r.outcome())
            .append(" | ")
            .append(who.getOrDefault(r.actorId(), "other"))
            .append(" |\n");
      }
    }
    t.append("\nThe audit hash chain validates: **")
        .append(audit.verify(w.admin()).valid())
        .append("**.\n");
    return alias(t.toString());
  }

  /** The exact model view of this tenant's run, kept under target/demo for diffing the two runs. */
  private void dumpModelView(World w, UUID enrichmentId) {
    try {
      Path dir = Path.of("target", "demo");
      Files.createDirectories(dir);
      Files.writeString(
          dir.resolve("model-view-" + w.tenant().slug() + ".json"),
          JSON.writerWithDefaultPrettyPrinter()
              .writeValueAsString(enrichments.trace(w.auditor(), enrichmentId).modelView()),
          StandardCharsets.UTF_8);
    } catch (java.io.IOException ex) {
      throw new java.io.UncheckedIOException(ex);
    }
  }

  /** The AI consequence analysis of the finding, as the analyst sees it, with its provenance. */
  private void enrichment(StringBuilder t, World w) {
    var list = enrichments.list(w.analyst(), "FINDING", w.findingId());
    var consequence =
        list.capabilities().stream()
            .filter(c -> c.capability().equals("CONSEQUENCE_ANALYSIS"))
            .findFirst()
            .orElseThrow();
    assertThat(consequence.latestRequest().state()).isEqualTo("COMPLETED");
    var e = consequence.latestEnrichment();
    dumpModelView(w, e.enrichmentId());
    t.append("## AI consequence analysis of the finding (").append(e.label()).append(")\n\n");
    t.append("Provenance: provider `")
        .append(e.provenance().provider())
        .append("`, model `")
        .append(e.provenance().model())
        .append("`, template `")
        .append(e.provenance().templateId())
        .append("` v")
        .append(e.provenance().templateVersion())
        .append(", context package `sha256:")
        .append(e.provenance().packageSha256().substring(0, 12))
        .append("...`. Statements in the raw output: ")
        .append(e.statementsTotal())
        .append("; kept after citation validation: ")
        .append(e.statementsValid())
        .append("; rejected: ")
        .append(e.statementsRejected())
        .append(
            ". Severity of the finding before and after: unchanged (the AI cannot change it).\n\n");
    t.append("| Id | Kind | Topic | Statement | Cites |\n|---|---|---|---|---|\n");
    for (JsonNode st : e.content().path("statements")) {
      StringBuilder cites = new StringBuilder();
      for (JsonNode c : st.path("citations")) {
        cites.append(cites.length() == 0 ? "" : ", ").append(c.asString());
      }
      t.append("| ")
          .append(st.path("id").asString())
          .append(" | ")
          .append(st.path("kind").asString())
          .append(" | ")
          .append(st.path("topic").asString())
          .append(" | ")
          .append(detail(st.path("text").asString()))
          .append(" | ")
          .append(cites)
          .append(" |\n");
    }
    t.append("\nUnknowns stated by the model:\n");
    ArrayNode unknowns = (ArrayNode) e.content().path("uncertainty").path("unknowns");
    if (unknowns.isEmpty()) {
      t.append("- (none)\n");
    }
    for (JsonNode u : unknowns) {
      t.append("- ").append(detail(u.asString())).append("\n");
    }
    t.append("\n");
  }

  private void memory(StringBuilder t, String label, World w) {
    t.append("- ")
        .append(label)
        .append(": `enabled=")
        .append(accountEnabledInMemory(w))
        .append("`\n");
  }

  private static String detail(String payloadJson) {
    return payloadJson.replace("|", "/");
  }

  /** Replaces every identifier by an alias numbered in order of first appearance. */
  private static String alias(String text) {
    Map<String, String> aliases = new LinkedHashMap<>();
    Matcher m = UUID_PATTERN.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String a = aliases.computeIfAbsent(m.group(), k -> "id-" + (aliases.size() + 1));
      m.appendReplacement(out, a);
    }
    m.appendTail(out);
    return out.toString();
  }
}
