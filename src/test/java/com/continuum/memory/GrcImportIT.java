package com.continuum.memory;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.GrcImportService;
import com.continuum.memory.app.GrcImportService.ImportCommand;
import com.continuum.memory.app.GrcImportService.ImportResult;
import com.continuum.memory.app.GrcImportService.ImportedRecord;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.memory.domain.FactView;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * FR-M-12: obligations, policies, controls and risks imported from a structured file become
 * ASSERTED facts by the importer, each citing the file (registered once as evidence with its
 * SHA-256) and naming its row. The import is one audited command, re-importing the same file
 * changes nothing, a changed file supersedes through the normal rules, and a file with any invalid
 * row writes nothing.
 */
class GrcImportIT extends MemoryIntegrationTest {

  @Autowired GrcImportService imports;

  private static final String CSV =
      """
      ref,type,identifier,title,description,source_type,effective_from,satisfies,implements,mitigates,inherent_rating
      OBL-1,OBLIGATION,GDPR-32,,,Regulation,2018-05-25,,,,
      POL-1,POLICY,,Access control policy,,,,OBL-1,,,
      CTL-1,CONTROL,AC-02,,"Leavers' accounts are disabled within 1 day, ""no exceptions\""",,,,POL-1,RSK-1,
      RSK-1,RISK,,Unauthorised access by former staff,,,,,,,High
      """;

  private static String sha256(String s) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
  }

  private static Map<String, UUID> idsOf(ImportResult r) {
    return r.items().stream()
        .collect(Collectors.toMap(ImportedRecord::ref, ImportedRecord::entityId));
  }

  private static String value(FactView f) {
    return f.valueJson().replaceAll("^\"|\"$", "").replace("\\\"", "\"");
  }

  @Test
  void aCsvFileBecomesAssertedFactsThatCiteTheFileAndTheirRow() throws Exception {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "importer");

    ImportResult first =
        imports.importFile(analyst, new ImportCommand("grc-register.csv", "CSV", CSV, false));
    assertThat(first.records()).isEqualTo(4);
    assertThat(first.entitiesCreated()).isEqualTo(4);
    assertThat(first.sha256()).isEqualTo(sha256(CSV));
    // 3 + 1 + 2 + 2 attributes, and satisfies, implements, mitigates.
    assertThat(first.factsRecorded()).isEqualTo(11);
    Map<String, UUID> ids = idsOf(first);

    // The control's values are ASSERTED by the importer and name the file and row.
    var control = current(analyst, ids.get("CTL-1"));
    FactView identifier = entry(control, "identifier").effective();
    assertThat(value(identifier)).isEqualTo("AC-02");
    assertThat(identifier.basis()).isEqualTo(Basis.ASSERTED);
    assertThat(identifier.actorType()).isEqualTo(ActorType.HUMAN);
    assertThat(identifier.actorId()).isEqualTo(analyst.actor().id());
    assertThat(identifier.sourceRecordRef()).isEqualTo("grc-register.csv#CTL-1");
    assertThat(value(entry(control, "description").effective()))
        .isEqualTo("Leavers' accounts are disabled within 1 day, \"no exceptions\"");
    assertThat(entry(control, "implements").effective().objectEntityId())
        .isEqualTo(ids.get("POL-1"));
    assertThat(entry(control, "mitigates").effective().objectEntityId())
        .isEqualTo(ids.get("RSK-1"));
    assertThat(entry(current(analyst, ids.get("POL-1")), "satisfies").effective().objectEntityId())
        .isEqualTo(ids.get("OBL-1"));

    // The file is evidence with its hash, and every imported fact cites it.
    EvidenceView file = evidence.get(analyst, first.evidenceId());
    assertThat(file.sourceSystemKey()).isEqualTo(GrcImportService.SOURCE_KEY);
    assertThat(file.sourceReference()).isEqualTo("grc-register.csv");
    assertThat(file.declaredContentHash()).isEqualTo(sha256(CSV));
    // FR-M-11: the file is retained, its digest computed by CONTINUUM, and it reads back intact.
    assertThat(file.storageStatus()).isEqualTo("RETAINED");
    assertThat(file.hashVerified()).isTrue();
    assertThat(file.contentType()).isEqualTo("text/csv");
    assertThat(new String(evidence.content(analyst, file.evidenceId()).bytes(), UTF_8))
        .isEqualTo(CSV);
    long uncited =
        superuser()
            .sql(
                """
                SELECT count(*) FROM memory.fact f
                 WHERE f.tenant_id = :t AND f.subject_entity_id IN (:ids)
                   AND NOT EXISTS (SELECT 1 FROM memory.fact_evidence e
                                    WHERE e.tenant_id = f.tenant_id AND e.fact_id = f.fact_id
                                      AND e.evidence_id = :ev)
                """)
            .param("t", t.id())
            .param("ids", List.copyOf(ids.values()))
            .param("ev", first.evidenceId())
            .query(Long.class)
            .single();
    assertThat(uncited).isZero();

    // Importing the same file again changes nothing and refers to the same evidence.
    ImportResult again =
        imports.importFile(analyst, new ImportCommand("grc-register.csv", "CSV", CSV, false));
    assertThat(again.entitiesCreated()).isZero();
    assertThat(again.entitiesExisting()).isEqualTo(4);
    assertThat(again.factsRecorded()).isZero();
    assertThat(again.factsUnchanged()).isEqualTo(11);
    assertThat(again.evidenceId()).isEqualTo(first.evidenceId());

    // A changed file supersedes the importer's earlier value; the earlier value stays in history.
    String changed = CSV.replace("AC-02", "AC-02a");
    ImportResult third =
        imports.importFile(analyst, new ImportCommand("grc-register.csv", "CSV", changed, false));
    assertThat(third.evidenceId()).isNotEqualTo(first.evidenceId());
    var after = current(analyst, ids.get("CTL-1"));
    assertThat(value(entry(after, "identifier").effective())).isEqualTo("AC-02a");
    assertThat(after.supersededFacts()).extracting(FactView::factId).contains(identifier.factId());

    // One audit record per import, each a success, attributed to the importer.
    var log =
        auditRecords(admin(t)).stream()
            .filter(r -> r.commandType().equals("memory.import.grc"))
            .toList();
    assertThat(log).hasSize(3);
    assertThat(log).allSatisfy(r -> assertThat(r.outcome()).isEqualTo(AuditOutcome.SUCCESS));
    assertThat(log).allSatisfy(r -> assertThat(r.actorId()).isEqualTo(analyst.actor().id()));
    assertThat(log.get(0).details()).contains("\"factsRecorded\"").doesNotContain("\"factId\"");
    assertThat(audit.verify(admin(t)).valid()).isTrue();
  }

  @Test
  void aJsonFileIsAcceptedAndADryRunWritesNothing() {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "importer");
    String json =
        """
        {"records": [
          {"ref": "RSK-9", "type": "risk", "attributes": {"title": "Vendor outage", "category": "Operational"}},
          {"ref": "CTL-9", "type": "CONTROL", "attributes": {"identifier": "BCP-1"},
           "relationships": {"mitigates": ["RSK-9"]}}
        ]}
        """;
    ImportResult dry =
        imports.importFile(analyst, new ImportCommand("grc.json", "json", json, true));
    assertThat(dry.dryRun()).isTrue();
    assertThat(dry.records()).isEqualTo(2);
    assertThat(dry.evidenceId()).isNull();
    UUID risk = idsOf(dry).get("RSK-9");
    assertThatThrownBy(() -> entities.get(analyst, risk))
        .isInstanceOf(com.continuum.platform.error.NotFoundException.class);
    assertThat(evidence.list(analyst, 100)).isEmpty();

    ImportResult real =
        imports.importFile(analyst, new ImportCommand("grc.json", "JSON", json, false));
    assertThat(real.entitiesCreated()).isEqualTo(2);
    assertThat(real.factsRecorded()).isEqualTo(4);
    assertThat(idsOf(real).get("RSK-9")).as("the dry run predicted the entity").isEqualTo(risk);
    assertThat(entities.get(analyst, risk).type()).isEqualTo("RISK");
  }

  @Test
  void anInvalidRowIsNamedAndTheWholeFileIsRefused() {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "importer");
    Map<String, String> bad =
        Map.of(
            "ref,type,title\nX-1,ASSET,Laptop\n", "type is one of",
            "ref,type,colour\nR-1,RISK,red\n", "'colour' is not an attribute of RISK",
            "ref,type,implements\nC-1,CONTROL,P-404\n", "which is not in the file",
            "ref,type,implements\nC-1,CONTROL,R-1\nR-1,RISK,\n", "must name a POLICY",
            "ref,type,mitigates\nP-1,POLICY,R-1\nR-1,RISK,\n",
                "'mitigates' is not a relationship of POLICY",
            "ref,type,title\nR-1,RISK,a\nR-1,RISK,b\n", "appears more than once",
            "ref,type,title\nbad ref,RISK,a\n", "ref is 1 to 64");
    bad.forEach(
        (csv, message) ->
            assertThatThrownBy(
                    () ->
                        imports.importFile(
                            analyst, new ImportCommand("bad.csv", "CSV", csv, false)))
                .as(message)
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining(message));
    // A valid row before an invalid one is not written either.
    String mixed = "ref,type,title\nR-1,RISK,Fine\nR-2,RISK,\nC-1,CONTROL,Bad\n";
    assertThatThrownBy(
            () -> imports.importFile(analyst, new ImportCommand("mixed.csv", "CSV", mixed, false)))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Row C-1");
    assertThat(evidence.list(analyst, 100)).isEmpty();
    assertThatThrownBy(
            () ->
                imports.importFile(
                    analyst, new ImportCommand("bad.csv", "CSV", "ref,type\n\"open,RISK\n", false)))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("not closed");
    assertThatThrownBy(
            () -> imports.importFile(analyst, new ImportCommand("x.xml", "XML", "<a/>", false)))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                imports.importFile(
                    analyst,
                    new ImportCommand("../etc/passwd", "CSV", "ref,type\nR,RISK\n", false)))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void onlyPeopleWhoMayAssertFactsCanImport() {
    TenantFixture t = newTenant();
    CommandContext auditor =
        actor(t, "auditor", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    CommandContext source = source(t, "hris-system", "hris");
    String csv = "ref,type,title\nR-1,RISK,Risk\n";
    assertThatThrownBy(
            () -> imports.importFile(auditor, new ImportCommand("r.csv", "CSV", csv, false)))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () -> imports.importFile(auditor, new ImportCommand("r.csv", "CSV", csv, true)))
        .isInstanceOf(AuthorisationDeniedException.class);
    // A system actor cannot assert facts, so it cannot import a file either.
    assertThatThrownBy(
            () -> imports.importFile(source, new ImportCommand("r.csv", "CSV", csv, false)))
        .isInstanceOf(AuthorisationDeniedException.class);
  }
}
