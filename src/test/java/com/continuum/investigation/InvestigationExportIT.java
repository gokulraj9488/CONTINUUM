package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.ActionService.ClaimCommand;
import com.continuum.investigation.app.InvestigationSupport;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.testsupport.SchemaCheck;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * P4-AC-10: the full investigation export validates against the published schema, lists every piece
 * of evidence the record cites with its hash, carries a hash of its own content, and is readable by
 * an auditor and by no one else.
 */
class InvestigationExportIT extends InvestigationScenario {

  private static final String SHA_CLAIM = "c".repeat(64);

  @Test
  void theExportValidatesAgainstThePublishedSchemaAndContainsEveryEvidenceHash() throws Exception {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    readbackRequirement(w, id, action.actionId());

    UUID evidenceId =
        evidence
            .register(
                w.iamAdmin(),
                new RegisterEvidence(
                    "DOCUMENT",
                    "Disable ticket",
                    "d",
                    "grc",
                    "ref-export",
                    SHA_CLAIM,
                    null,
                    "STANDARD",
                    "LOW",
                    null))
            .evidenceId();
    w.idp().disable("acct-1", clock.instant());
    actions.claim(
        w.iamAdmin(),
        action.actionId(),
        new ClaimCommand("I disabled the account", List.of(evidenceId)));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
    outcomes.close(
        w.analyst(),
        id,
        new CloseCommand("RESOLVED_VERIFIED", "Account disabled and verified", null));

    JsonNode export = exports.export(w.auditor(), id);
    String text = JSON.writeValueAsString(export);

    // 1. It validates against the schema that is published in docs/api.
    List<String> errors =
        SchemaCheck.validate(
            Files.readString(Path.of("docs", "api", "investigation-export.schema.json")), text);
    assertThat(errors).as("schema errors").isEmpty();

    // 2. Every evidence reference in the record has an entry with its hash.
    JsonNode record = export.get("record");
    Set<String> cited = new LinkedHashSet<>();
    record
        .get("actions")
        .forEach(
            a ->
                a.get("claims")
                    .forEach(c -> c.get("evidenceIds").forEach(e -> cited.add(e.asString()))));
    record
        .get("findings")
        .forEach(
            f ->
                f.get("versions")
                    .forEach(v -> v.get("evidenceIds").forEach(e -> cited.add(e.asString()))));
    record
        .get("requirements")
        .forEach(
            r ->
                r.get("results")
                    .forEach(
                        x ->
                            x.get("evidence")
                                .path("evidenceIds")
                                .forEach(e -> cited.add(e.asString()))));
    assertThat(cited).contains(evidenceId.toString());
    Set<String> listed = new LinkedHashSet<>();
    record.get("evidence").forEach(e -> listed.add(e.get("evidenceId").asString()));
    assertThat(listed).containsAll(cited);
    JsonNode entry = null;
    for (JsonNode e : record.get("evidence")) {
      if (e.get("evidenceId").asString().equals(evidenceId.toString())) {
        entry = e;
      }
    }
    assertThat(entry).isNotNull();
    assertThat(entry.get("contentHash").asString()).isEqualTo(SHA_CLAIM);

    // 3. The record is the whole history: both the failed and verified attempts are not needed
    // here, but the
    // states, the claim, the verification result and the outcome are.
    assertThat(record.get("states"))
        .extracting(s -> s.get("state").asString())
        .contains(
            "PROPOSED",
            "OPEN",
            "INVESTIGATING",
            "AWAITING_ACTION",
            "AWAITING_VERIFICATION",
            "VERIFIED",
            "CLOSED");
    assertThat(record.get("requirements").get(0).get("results").get(0).get("result").asString())
        .isEqualTo("VERIFIED");
    assertThat(record.get("outcomes").get(0).get("kind").asString()).isEqualTo("RESOLVED_VERIFIED");
    assertThat(record.get("investigation").get("state").asString()).isEqualTo("CLOSED");

    // 4. The content hash is the hash of the canonical record, so a change is detectable.
    String hash = HexFormat.of().formatHex(InvestigationSupport.canonicalHash(record));
    assertThat(export.get("contentHash").asString()).isEqualTo(hash);
    assertThat(exports.export(w.auditor(), id).get("contentHash").asString())
        .as("stable for an unchanged investigation")
        .isEqualTo(hash);
    String tampered = text.replace("RESOLVED_VERIFIED", "FALSE_POSITIVE");
    JsonNode tamperedNode = JSON.readTree(tampered);
    assertThat(
            HexFormat.of()
                .formatHex(InvestigationSupport.canonicalHash(tamperedNode.get("record"))))
        .isNotEqualTo(hash);

    // 5. A schema error is detected (the check is not vacuous).
    assertThat(
            SchemaCheck.validate(
                Files.readString(Path.of("docs", "api", "investigation-export.schema.json")),
                text.replace("\"schemaVersion\":\"1\"", "\"schemaVersion\":\"9\"")))
        .isNotEmpty();

    // 6. Only the auditor role (investigation.export) can export.
    assertThatThrownBy(() -> exports.export(w.analyst(), id))
        .isInstanceOf(com.continuum.platform.error.AuthorisationDeniedException.class);
    assertThatThrownBy(() -> exports.export(w.approver(), id))
        .isInstanceOf(com.continuum.platform.error.AuthorisationDeniedException.class);
  }
}
