package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.NotificationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.error.ConflictException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The signature use case, AC-04 to AC-12 of the product requirements, end to end on real
 * PostgreSQL, through the real services, outbox and the synthetic HRIS and identity provider, with
 * no AI. A person is terminated and their account stays enabled, so a finding exists; an analyst
 * investigates; the IAM administrator claims to have disabled the account while the provider still
 * reports it enabled; verification fails and the action reopens; the provider then reports it
 * disabled and verification succeeds; closing before that was refused; the history can be read as
 * it was at any moment; and the audit log holds every step.
 */
class SignatureInvestigationE2EIT extends InvestigationScenario {

  @Test
  void aTerminationIsInvestigatedClaimedVerifiedAndClosedOnlyWhenTheProviderReportsItDisabled() {
    World w = seed();

    // AC-04: an analyst creates an investigation from the finding, with owner, scope and a
    // verification requirement.
    at(END.plus(Duration.ofHours(1)));
    InvestigationView created = open(w);
    UUID id = created.investigationId();
    assertThat(created.state()).isEqualTo("OPEN");
    assertThat(created.ownerId()).isEqualTo(w.analyst().actor().id());
    assertThat(created.scopeEntityIds()).contains(w.person(), w.account());
    assertThat(created.findingIds()).containsExactly(w.findingId());
    investigations.start(w.analyst(), id);
    ActionView action = requestAction(w, id, "MEDIUM");
    RequirementView requirement = readbackRequirement(w, id, action.actionId());
    assertThat(requirement.independenceRule()).isEqualTo("SOURCE_NOT_CLAIMANT");
    assertThat(requirement.required()).isTrue();
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_ACTION");

    // AC-05: the assignee claims completion; memory still shows the account enabled (a claim is not
    // an observation).
    long factsBefore = factCount(w);
    at(END.plus(Duration.ofHours(2)));
    actions.start(w.iamAdmin(), action.actionId());
    ActionView claimed = claim(w, action.actionId());
    assertThat(claimed.state()).isEqualTo("COMPLETED_CLAIMED");
    assertThat(claimed.claimIds()).hasSize(1);
    assertThat(accountEnabledInMemory(w)).isTrue();
    assertThat(factCount(w)).as("a claim writes no fact").isEqualTo(factsBefore);
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");

    // AC-06: verification runs; the provider still reports the account enabled, so it fails, the
    // action reopens
    // and its assignee is told.
    drain();
    InvestigationView afterFailure = investigations.get(w.analyst(), id, null);
    assertThat(afterFailure.state()).isEqualTo("AWAITING_ACTION");
    assertThat(afterFailure.actions().get(0).state()).isEqualTo("REQUESTED");
    RequirementView failed = afterFailure.requirements().get(0);
    assertThat(failed.latestResult()).isEqualTo("FAILED");
    assertThat(failed.results().get(0).evidence().get("observed").asBoolean()).isTrue();
    assertThat(failed.results().get(0).source()).isEqualTo("connector:idp");
    List<NotificationView> told = investigations.myNotifications(w.iamAdmin(), 10);
    assertThat(told).extracting(NotificationView::kind).containsExactly("ACTION_REOPENED");
    assertThat(Duration.between(failed.results().get(0).attemptedAt(), told.get(0).createdAt()))
        .isLessThanOrEqualTo(Duration.ofMinutes(1));
    assertThat(accountEnabledInMemory(w)).as("the read-back observed it enabled").isTrue();

    // AC-08 (the first half): closing as resolved is refused while verification has not succeeded,
    // and audited.
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.analyst(),
                    id,
                    new OutcomeService.CloseCommand("RESOLVED_VERIFIED", "Closing early", null)))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("CLOSURE_REQUIRES_VERIFIED_STATE");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_ACTION");
    assertThat(
            auditRecords(w.admin()).stream()
                .anyMatch(
                    r ->
                        r.commandType().equals("investigation.close")
                            && r.outcome() == AuditOutcome.REJECTED))
        .isTrue();

    // The IAM administrator really disables the account (outside CONTINUUM), then claims again.
    Instant midpoint = END.plus(Duration.ofHours(3));
    at(END.plus(Duration.ofHours(4)));
    w.idp().disable("acct-1", clock.instant());
    at(END.plus(Duration.ofHours(4)).plus(Duration.ofMinutes(5)));
    claim(w, action.actionId());

    // AC-07: the provider now reports disabled: verification succeeds with an evidence snapshot.
    drain();
    InvestigationView verified = investigations.get(w.analyst(), id, null);
    assertThat(verified.state()).isEqualTo("VERIFIED");
    assertThat(verified.actions().get(0).state()).isEqualTo("VERIFIED");
    RequirementView ok = verified.requirements().get(0);
    assertThat(ok.latestResult()).isEqualTo("VERIFIED");
    assertThat(ok.attempts()).isEqualTo(2);
    assertThat(ok.results().get(1).evidence().get("observed").asBoolean()).isFalse();
    assertThat(ok.results().get(1).evidence().get("factId").asString()).isNotBlank();
    assertThat(accountEnabledInMemory(w)).as("now observed disabled").isFalse();

    // AC-08 (the second half): closure succeeds.
    at(END.plus(Duration.ofHours(5)));
    InvestigationView closed =
        outcomes.close(
            w.analyst(),
            id,
            new OutcomeService.CloseCommand(
                "RESOLVED_VERIFIED", "Account disabled and verified", null));
    assertThat(closed.state()).isEqualTo("CLOSED");
    assertThat(closed.outcome()).isEqualTo("RESOLVED_VERIFIED");
    assertThat(closed.outcomes()).hasSize(1);

    // AC-09: as of a moment between the first claim and the verified result the investigation was
    // open and the
    // account enabled; now it is closed and the account disabled.
    InvestigationView then = investigations.get(w.analyst(), id, midpoint);
    assertThat(then.state()).isEqualTo("AWAITING_ACTION");
    assertThat(then.outcomes()).isEmpty();
    assertThat(then.requirements().get(0).attempts()).isEqualTo(1);
    var memoryThen = asOf(w.admin(), w.account(), midpoint, midpoint);
    assertThat(JSON.readTree(entry(memoryThen, "enabled").effective().valueJson()).asBoolean())
        .isTrue();
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("CLOSED");
    assertThat(accountEnabledInMemory(w)).isFalse();
    // The timeline at that moment is a prefix of the timeline now.
    assertThat(investigations.timeline(w.analyst(), id, midpoint).size())
        .isLessThan(investigations.timeline(w.analyst(), id, null).size());

    // AC-10: the audit log holds every step, each attributable, and the hash chain validates.
    List<AuditRecordView> log = auditRecords(w.admin());
    List<String> types = log.stream().map(AuditRecordView::commandType).toList();
    assertThat(types)
        .contains(
            "investigation.create",
            "investigation.start",
            "investigation.action.request",
            "investigation.verification.define",
            "investigation.action.claim",
            "investigation.verification.run.system",
            "investigation.close");
    assertThat(types.stream().filter(t -> t.equals("investigation.action.claim")).count())
        .isEqualTo(2);
    assertThat(
            types.stream().filter(t -> t.equals("investigation.verification.run.system")).count())
        .isEqualTo(2);
    assertThat(log).allSatisfy(r -> assertThat(r.actorId()).isNotNull());
    assertThat(
            log.stream()
                .filter(r -> r.commandType().startsWith("investigation.verification.run.system"))
                .map(AuditRecordView::actorType))
        .containsOnly(com.continuum.platform.actor.ActorType.SYSTEM);
    assertThat(audit.verify(w.admin()).valid()).isTrue();

    // AC-11: a second report of the same condition does not create a second investigation.
    InvestigationView again = open(w);
    assertThat(again.alreadyExisted()).isTrue();
    assertThat(again.investigationId()).isEqualTo(id);
    assertThat(investigations.list(w.analyst(), null, 50)).hasSize(1);

    // AC-12: the auditor can read everything and write nothing; another tenant sees none of it.
    assertThat(investigations.get(w.auditor(), id, null).state()).isEqualTo("CLOSED");
    assertThat(exports.export(w.auditor(), id).has("contentHash")).isTrue();
    assertThatThrownBy(() -> investigations.start(w.auditor(), id))
        .isInstanceOf(com.continuum.platform.error.AuthorisationDeniedException.class);
    World other = seed();
    assertThatThrownBy(() -> investigations.get(other.analyst(), id, null))
        .isInstanceOf(com.continuum.platform.error.NotFoundException.class);
    assertThat(investigations.list(other.analyst(), null, 50)).isEmpty();
  }

  private long factCount(World w) {
    return superuser()
        .sql("select count(*) from memory.fact where tenant_id = :t")
        .param("t", w.tenant().id())
        .query(Long.class)
        .single();
  }
}
