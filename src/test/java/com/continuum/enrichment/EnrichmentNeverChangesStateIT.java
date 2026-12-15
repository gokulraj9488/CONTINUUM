package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.platform.ai.provider.StubModelProvider.Fault;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * P5-AC-03, behaviour half: enrichment never alters severity or state. The model is made to return
 * every kind of output, including hostile ones (an injected instruction, schema-invalid output,
 * foreign and uncited citations), for every capability (consequence analysis, similar cases and
 * scope suggestions of a finding; the draft narrative of an investigation in progress). Afterwards
 * the finding versions and severities, the investigation, its actions, approvals, verification
 * results and outcomes, and every memory fact and entity are exactly as before, and no row outside
 * the enrichment schema names the AI actor as its author.
 */
class EnrichmentNeverChangesStateIT extends EnrichmentScenario {

  @Autowired InvestigationService investigations;
  @Autowired ActionService actions;

  private record Snapshot(List<String> findingVersions, String investigation, List<Long> counts) {}

  private Snapshot snapshot(World w, UUID investigationId) {
    List<String> versions =
        findings.get(w.admin(), w.findingId()).versions().stream()
            .map(v -> v.version() + ":" + v.assessment() + ":" + v.severity())
            .toList();
    InvestigationView iv = investigations.get(w.analyst(), investigationId, null);
    String inv =
        iv.state()
            + "|"
            + iv.priority()
            + "|"
            + iv.outcome()
            + "|"
            + iv.scopeEntityIds()
            + "|"
            + iv.actions().stream().map(a -> a.actionId() + ":" + a.state()).toList()
            + "|"
            + iv.requirements().stream()
                .map(r -> r.requirementId() + ":" + r.latestResult())
                .toList()
            + "|"
            + iv.outcomes().size();
    List<Long> counts = new ArrayList<>();
    for (String table :
        List.of(
            "memory.fact",
            "memory.entity",
            "memory.evidence",
            "intelligence.finding",
            "intelligence.finding_version",
            "investigation.investigation_state",
            "investigation.action_state",
            "investigation.approval",
            "investigation.verification_result",
            "investigation.outcome")) {
      counts.add(
          transactions.executeReadOnly(
              w.tenant().id(),
              () -> jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single()));
    }
    return new Snapshot(versions, inv, counts);
  }

  /** Rows outside the enrichment schema and the audit log whose author column names the actor. */
  private List<String> rowsAuthoredBy(World w, UUID actor) {
    List<String[]> columns =
        transactions.executeReadOnly(
            w.tenant().id(),
            () ->
                jdbc.sql(
                        """
                        SELECT table_schema, table_name, column_name FROM information_schema.columns
                         WHERE data_type = 'uuid'
                           AND table_schema IN ('platform', 'memory', 'integration', 'intelligence', 'investigation')
                           AND table_name NOT LIKE '%audit%'
                           AND table_name NOT IN ('actor', 'actor_role')
                           AND (column_name LIKE '%\\_by' ESCAPE '\\' OR column_name LIKE '%actor\\_id' ESCAPE '\\'
                                OR column_name IN ('rater_id', 'approver_id', 'recipient_id'))
                        """)
                    .query(
                        (rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)})
                    .list());
    List<String> hits = new ArrayList<>();
    for (String[] c : columns) {
      long n =
          transactions.executeReadOnly(
              w.tenant().id(),
              () ->
                  jdbc.sql("SELECT count(*) FROM " + c[0] + "." + c[1] + " WHERE " + c[2] + " = :a")
                      .param("a", actor)
                      .query(Long.class)
                      .single());
      if (n > 0) {
        hits.add(c[0] + "." + c[1] + "." + c[2] + "=" + n);
      }
    }
    return hits;
  }

  @Test
  void enrichmentWithEveryKindOfModelOutputChangesNoFindingWorkflowApprovalVerificationOrFact() {
    World w = seed(true);
    InvestigationView inv =
        investigations.create(
            w.analyst(),
            new InvestigationService.CreateCommand(
                w.findingId(), null, w.analyst().actor().id(), null, "Leaver access", null));
    investigations.start(w.analyst(), inv.investigationId());
    var owner = humanWithRole(w.tenant(), "iam-owner-1", "action_owner");
    actions.request(
        w.analyst(),
        inv.investigationId(),
        new ActionService.RequestActionCommand(
            "Disable the account", owner.actor().id(), "The account is disabled", null, "MEDIUM"));
    drainAll();
    Snapshot before = snapshot(w, inv.investigationId());
    int callsBefore = stubA().callCount() + stubB.callCount();

    for (Fault f :
        List.of(
            Fault.INSTRUCTION_ECHO,
            Fault.SCHEMA_INVALID,
            Fault.FOREIGN_CITATION,
            Fault.UNCITED_CLAIM,
            Fault.WRONG_CITATION_TYPE,
            Fault.UNDECLARED_ALIAS_IN_TEXT,
            Fault.MALFORMED_JSON,
            Fault.ONLY_INVALID_CLAIMS,
            Fault.NONE)) {
      // All four capabilities (post-audit: the test covered two).
      for (String capability :
          List.of("CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION")) {
        stubA().script(f);
        stubB.script(f);
        enrichments.request(
            w.analyst(),
            new EnrichmentService.RequestCommand("FINDING", w.findingId(), capability));
        drainAll();
      }
      stubA().script(f);
      stubB.script(f);
      enrichments.request(
          w.analyst(),
          new EnrichmentService.RequestCommand(
              "INVESTIGATION", inv.investigationId(), "DRAFT_NARRATIVE"));
      drainAll();
      // FR-I-12: drafted action descriptions, under every fault, change nothing either.
      stubA().script(f);
      stubB.script(f);
      enrichments.request(
          w.analyst(),
          new EnrichmentService.RequestCommand(
              "INVESTIGATION", inv.investigationId(), "DRAFT_ACTIONS"));
      drainAll();
    }

    // Similar cases without a precedent completes without a model call, so four capabilities call.
    assertThat(stubA().callCount() + stubB.callCount()).isGreaterThan(callsBefore + 4 * 9 - 1);
    assertThat(snapshot(w, inv.investigationId())).isEqualTo(before);
    assertThat(rowsAuthoredBy(w, aiActor(w.tenant()))).isEmpty();
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }
}
