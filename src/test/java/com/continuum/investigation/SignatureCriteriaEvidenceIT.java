package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.intelligence.app.FindingQueryService.FindingSummary;
import com.continuum.investigation.app.ActionService.ClaimCommand;
import com.continuum.investigation.app.ActionService.RequestActionCommand;
import com.continuum.investigation.app.InvestigationService.CreateCommand;
import com.continuum.investigation.app.InvestigationService.DetailsCommand;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.investigation.app.VerificationService.AttestCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.memory.domain.Basis;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.error.AuthorisationDeniedException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Stronger evidence for signature criteria the release-readiness audit found weakly tested
 * (PRODUCT_REQUIREMENTS section 7): AC-11 exercised while the rule can still fire, AC-12 across
 * every write a person can attempt, recurrence and the stale-pending finding state, and AC-02's
 * latency measured on the wall clock. The thresholds are the original ones.
 */
class SignatureCriteriaEvidenceIT extends InvestigationScenario {

  // ------------------------------------------------------------------ AC-11

  @Test
  void aSecondTerminationWhileTheAccountIsStillEnabledLinksToTheExistingFindingAndInvestigation() {
    World w = seed();
    InvestigationView inv = investigating(w);
    int versionsBefore = findings.get(w.admin(), w.findingId()).versions().size();
    // The account is still enabled, so the rule would fire again: the condition is genuinely met.
    assertThat(accountEnabledInMemory(w)).isTrue();

    clock.set(END.plus(Duration.ofHours(6)));
    w.hris().terminate("E1", clock.instant());
    assertThat(connectors.pollNow(w.tenant().id(), "hris").accepted()).isEqualTo(1);
    drain();

    List<FindingSummary> found = findings.list(w.admin(), w.person(), "R-ACCESS-001", 10);
    assertThat(found).as("no duplicate finding").hasSize(1);
    assertThat(found.get(0).findingId()).isEqualTo(w.findingId());
    assertThat(found.get(0).episode()).isEqualTo(1);
    // The second event was evaluated and linked (the rule ran again), not ignored.
    assertThat(
            auditRecords(w.admin()).stream()
                .filter(r -> r.details() != null && r.details().contains(w.findingId().toString()))
                .count())
        .isGreaterThan(1);
    assertThat(findings.get(w.admin(), w.findingId()).versions().size())
        .isGreaterThanOrEqualTo(versionsBefore);

    // No duplicate investigation: creating one again returns the existing investigation.
    InvestigationView again =
        investigations.create(
            w.analyst(),
            new CreateCommand(
                w.findingId(), null, w.analyst().actor().id(), null, "Second report", null));
    assertThat(again.alreadyExisted()).isTrue();
    assertThat(again.investigationId()).isEqualTo(inv.investigationId());
    assertThat(again.findingIds()).contains(w.findingId());
    assertThat(investigations.list(w.analyst(), null, 50)).hasSize(1);
  }

  // ------------------------------------------------------------------ AC-12

  @Test
  void anAuditorIsRefusedEveryWriteAndNothingChanges() {
    World w = seed();
    InvestigationView inv = investigating(w);
    ActionView a = requestAction(w, inv.investigationId(), "MEDIUM");
    RequirementView req = readbackRequirement(w, inv.investigationId(), a.actionId());
    UUID evidenceId =
        evidence
            .register(
                w.analyst(),
                new RegisterEvidence(
                    "DOCUMENT",
                    "t",
                    "d",
                    "grc",
                    "r",
                    "e".repeat(64),
                    null,
                    "STANDARD",
                    "LOW",
                    null))
            .evidenceId();
    var auditor = w.auditor();
    UUID id = inv.investigationId();
    long deniedBefore =
        auditRecords(w.admin()).stream().filter(r -> r.outcome() == AuditOutcome.DENIED).count();
    InvestigationView before = investigations.get(w.analyst(), id, null);

    List<ThrowingCallable> writes =
        List.of(
            () ->
                investigations.create(
                    auditor,
                    new CreateCommand(w.findingId(), null, auditor.actor().id(), null, "x", null)),
            () -> investigations.start(auditor, id),
            () -> investigations.updateDetails(auditor, id, new DetailsCommand(null, null, "x")),
            () -> investigations.reopen(auditor, id, "x"),
            () ->
                actions.request(
                    auditor,
                    id,
                    new RequestActionCommand("x", w.iamAdmin().actor().id(), "x", null, "LOW")),
            () -> actions.claim(auditor, a.actionId(), new ClaimCommand("x", List.of())),
            () ->
                verification.define(
                    auditor,
                    id,
                    new DefineCommand(
                        null,
                        JSON.valueToTree(Map.of("description", "x")),
                        "INDEPENDENT_ATTESTATION",
                        null,
                        null,
                        null,
                        true)),
            () -> verification.runNow(auditor, req.requirementId()),
            () ->
                verification.attest(
                    auditor,
                    req.requirementId(),
                    new AttestCommand("VERIFIED", "x", List.of(evidenceId))),
            () -> outcomes.close(auditor, id, new CloseCommand("RESOLVED_VERIFIED", "x", null)),
            () ->
                evidence.register(
                    auditor,
                    new RegisterEvidence(
                        "DOCUMENT",
                        "t",
                        "d",
                        "grc",
                        "r2",
                        "f".repeat(64),
                        null,
                        "STANDARD",
                        "LOW",
                        null)),
            () ->
                facts.record(
                    auditor,
                    relationship(
                        w.person(), "member_of", w.account(), END, null, Basis.ASSERTED, null)),
            () -> rules.deactivate(auditor, "R-ACCESS-001"),
            () -> erasure.erase(auditor, w.person(), "x", "x"));
    for (ThrowingCallable write : writes) {
      assertThatThrownBy(write).isInstanceOf(AuthorisationDeniedException.class);
    }

    long deniedAfter =
        auditRecords(w.admin()).stream().filter(r -> r.outcome() == AuditOutcome.DENIED).count();
    assertThat(deniedAfter - deniedBefore)
        .as("every refusal is audited")
        .isGreaterThanOrEqualTo(writes.size());
    InvestigationView after = investigations.get(w.analyst(), id, null);
    assertThat(after.state()).isEqualTo(before.state());
    assertThat(after.actions()).hasSameSizeAs(before.actions());
    assertThat(after.requirements()).hasSameSizeAs(before.requirements());
    assertThat(after.requirements().get(0).attempts()).isZero();
    assertThat(investigations.list(w.analyst(), null, 50)).hasSize(1);
    // ...and can still read all of it, including the evidentiary export.
    assertThat(investigations.get(auditor, id, null).investigationId()).isEqualTo(id);
    assertThat(exports.export(auditor, id).has("contentHash")).isTrue();
  }

  // ------------------------------------------------------------------ recurrence

  @Test
  void aRecurrenceIsANewEpisodeThatReopensTheVerifiedInvestigationByRuleKeepingItsClosure() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView a = requestAction(w, id, "MEDIUM");
    readbackRequirement(w, id, a.actionId());
    w.idp().disable("acct-1", clock.instant());
    connectors.pollNow(w.tenant().id(), "idp");
    drain();
    claim(w, a.actionId());
    drain();
    outcomes.close(w.analyst(), id, new CloseCommand("RESOLVED_VERIFIED", "Disabled", null));
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("CLOSED");
    drain();

    // The account is enabled again at the identity provider.
    clock.set(END.plus(Duration.ofDays(2)));
    w.idp().enable("acct-1", clock.instant());
    connectors.pollNow(w.tenant().id(), "idp");
    drain();

    List<FindingSummary> all = findings.list(w.admin(), w.person(), "R-ACCESS-001", 10);
    FindingSummary second = all.stream().filter(f -> f.episode() == 2).findFirst().orElseThrow();
    assertThat(second.predecessorId()).isEqualTo(w.findingId());
    assertThat(second.findingId()).isNotEqualTo(w.findingId());
    // FR-I-10 (product-owner decision 2026-12-13, revising ADR-019): the re-enabled account
    // contradicts the "resolved, verified" closure, so the investigation is reopened by rule, the
    // new episode joins it, the closure stays in the record and the owner is told.
    InvestigationView reopened = investigations.get(w.analyst(), id, null);
    assertThat(reopened.state()).isEqualTo("OPEN");
    assertThat(reopened.findingIds()).contains(w.findingId(), second.findingId());
    assertThat(reopened.outcomes()).extracting(o -> o.kind()).containsExactly("RESOLVED_VERIFIED");
    var rule =
        investigations.timeline(w.analyst(), id, null).stream()
            .filter(e -> e.kind().equals("REOPENED_BY_RULE"))
            .toList();
    assertThat(rule).hasSize(1);
    assertThat(rule.get(0).payload().path("rule").asString()).isEqualTo("CONTRADICTING_EVENT");
    assertThat(rule.get(0).payload().path("findingId").asString())
        .isEqualTo(second.findingId().toString());
    assertThat(investigations.list(w.analyst(), null, 50)).hasSize(1);
    assertThat(
            superuser()
                .sql(
                    "select count(*) from investigation.notification where tenant_id = :t"
                        + " and kind = 'INVESTIGATION_REOPENED'")
                .param("t", w.tenant().id())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    assertThat(audit.verify(w.admin()).valid()).isTrue();

    // Handling the same event again changes nothing.
    drain();
    assertThat(investigations.get(w.analyst(), id, null).findingIds()).hasSize(2);
  }

  @Test
  void aRecurrenceDoesNotReopenAClosureThatNeverClaimedTheConditionWasGone() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    outcomes.close(
        w.analyst(), id, new CloseCommand("FALSE_POSITIVE", "The person was rehired", null));
    drain();
    // The condition clears and then recurs.
    clock.set(END.plus(Duration.ofDays(1)));
    w.idp().disable("acct-1", clock.instant());
    connectors.pollNow(w.tenant().id(), "idp");
    drain();
    clock.set(END.plus(Duration.ofDays(2)));
    w.idp().enable("acct-1", clock.instant());
    connectors.pollNow(w.tenant().id(), "idp");
    drain();
    List<FindingSummary> all = findings.list(w.admin(), w.person(), "R-ACCESS-001", 10);
    assertThat(all).anyMatch(f -> f.episode() == 2);
    InvestigationView still = investigations.get(w.analyst(), id, null);
    assertThat(still.state()).isEqualTo("CLOSED");
    assertThat(still.outcome()).isEqualTo("FALSE_POSITIVE");
    assertThat(still.findingIds()).hasSize(1);
  }

  // ------------------------------------------------------------------ stale, pending reassessment

  @Test
  void aFindingBecomesStalePendingReassessmentWhenItsEvidenceChangesAndNoActiveRuleCanReassessIt() {
    World w = seed();
    var v1 = findings.get(w.admin(), w.findingId()).versions();
    assertThat(v1.get(v1.size() - 1).assessment()).isEqualTo("OPEN_ASSESSED");
    rules.deactivate(w.admin(), "R-ACCESS-001");

    // A supporting fact (the account is enabled) is superseded by a new observation.
    clock.set(END.plus(Duration.ofHours(3)));
    w.idp().disable("acct-1", clock.instant());
    connectors.pollNow(w.tenant().id(), "idp");
    drain();

    var versions = findings.get(w.admin(), w.findingId()).versions();
    var latest = versions.get(versions.size() - 1);
    assertThat(latest.assessment()).isEqualTo("STALE_PENDING_REASSESSMENT");
    assertThat(latest.severity()).isEqualTo(v1.get(v1.size() - 1).severity());
    JsonNode detail = latest.detail();
    assertThat(detail.path("staleCause").asString()).isNotBlank();
    UUID cause = UUID.fromString(detail.path("staleCause").asString());
    assertThat(queries.factDetail(w.admin(), cause).fact().predicate()).isEqualTo("enabled");
    assertThat(findings.list(w.admin(), w.person(), "R-ACCESS-001", 10).get(0).assessment())
        .isEqualTo("STALE_PENDING_REASSESSMENT");
  }

  // ------------------------------------------------------------------ AC-02 latency (NFR-04)

  @Test
  void eventToFindingLatencyIsMeasuredOnTheWallClock() throws IOException {
    World w = seed();
    int n = 30;
    for (int i = 0; i < n; i++) {
      w.hris().hire("L" + i, "Leaver L" + i, "l" + i + "@example.test", clock.instant());
      w.idp().createAccount("acct-l" + i, "l" + i, "L" + i, true, false, clock.instant());
    }
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drain();
    List<Long> ms = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      clock.advance(Duration.ofMinutes(1));
      long t0 = System.nanoTime();
      w.hris().terminate("L" + i, clock.instant());
      connectors.pollNow(w.tenant().id(), "hris");
      drain();
      ms.add((System.nanoTime() - t0) / 1_000_000);
    }
    assertThat(findings.list(w.admin(), null, "R-ACCESS-001", 100)).hasSize(n + 1);
    ms.sort(Long::compare);
    long p95 = ms.get((int) Math.ceil(n * 0.95) - 1);
    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put(
        "criterion",
        "AC-02 / NFR-04 event-to-finding, wall clock, single process, synthetic connectors");
    evidence.put("events", n);
    evidence.put("p50Ms", ms.get(n / 2));
    evidence.put("p95Ms", p95);
    evidence.put("maxMs", ms.get(n - 1));
    evidence.put("note", "not pilot scale; the outbox is driven by the test, not by its poller");
    Files.createDirectories(Path.of("target", "evidence"));
    Files.writeString(
        Path.of("target", "evidence", "ac-02-event-to-finding.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(evidence),
        StandardCharsets.UTF_8);
    assertThat(p95).isLessThan(Duration.ofMinutes(5).toMillis());
  }

  // ------------------------------------------------------------------ D12

  /**
   * Reviewer finding D12 (reproduced): two people changed the scope from the same loaded version
   * and the second silently replaced the first. With the version the change was based on, the
   * second is refused and nothing is lost.
   */
  @Test
  void aScopeChangeBasedOnAnOutdatedVersionIsRefusedInsteadOfLosingTheOtherChange() {
    World w = seed();
    InvestigationView loaded = investigating(w);
    int base = loaded.detailsVersion();
    List<UUID> scope = new ArrayList<>(loaded.scopeEntityIds());
    UUID extraA = entity(w.analyst(), "ASSET");
    UUID extraB = entity(w.analyst(), "ASSET");

    List<UUID> first = new ArrayList<>(scope);
    first.add(extraA);
    InvestigationView afterFirst =
        investigations.updateDetails(
            w.analyst(), loaded.investigationId(), new DetailsCommand(null, first, null, base));
    assertThat(afterFirst.detailsVersion()).isEqualTo(base + 1);

    List<UUID> second = new ArrayList<>(scope);
    second.add(extraB);
    assertThatThrownBy(
            () ->
                investigations.updateDetails(
                    w.owner(),
                    loaded.investigationId(),
                    new DetailsCommand(null, second, null, base)))
        .isInstanceOf(com.continuum.platform.error.ConflictException.class)
        .satisfies(
            e ->
                assertThat(((com.continuum.platform.error.ConflictException) e).code())
                    .isEqualTo("DETAILS_VERSION_CONFLICT"));
    assertThat(investigations.get(w.analyst(), loaded.investigationId(), null).scopeEntityIds())
        .contains(extraA)
        .doesNotContain(extraB);
  }
}
