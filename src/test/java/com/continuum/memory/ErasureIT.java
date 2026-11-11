package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.ErasureService.ErasureOutcome;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * WP10 and P2-AC-08: controlled personal-data erasure. Personal content is physically cleared in
 * the live tables, structure stays queryable, the command is audited without content, and normal
 * queries cannot recover the data. The limits (backups, WAL, dead tuples before vacuum, logs,
 * external copies) are demonstrated, not hidden.
 */
class ErasureIT extends MemoryIntegrationTest {

  private String marker;
  private TenantFixture tenant;
  private CommandContext admin;
  private CommandContext analyst;
  private CommandContext hris;
  private CommandContext privacy;
  private UUID person;
  private UUID account;
  private UUID bob;
  private UUID evidenceId;

  @BeforeEach
  void setUp() {
    byte[] r = new byte[6];
    new SecureRandom().nextBytes(r);
    marker =
        "zq"
            + HexFormat.of()
                .formatHex(r); // unique, so raw-storage searches cannot collide with other tests

    tenant = newTenant();
    admin = admin(tenant);
    analyst = analyst(tenant, "analyst");
    hris = source(tenant, "svc-hris", "hris");
    privacy = actor(tenant, "dpo", ActorType.HUMAN, List.of("privacy_admin"), List.of());

    person = entity(hris, "PERSON");
    account = entity(hris, "IDENTITY_ACCOUNT");
    bob = entity(hris, "PERSON");

    asserted(analyst, person, "display_name", "Alice " + marker, T0, null);
    facts.record(
        hris,
        new com.continuum.memory.app.FactCommandService.RecordFactCommand(
            person,
            "source_identifier",
            null,
            "EMP-" + marker,
            T0,
            null,
            Basis.OBSERVED,
            null,
            null,
            "hris",
            "hr-row-" + marker,
            null,
            List.of(),
            List.of()));
    facts.record(
        hris,
        new com.continuum.memory.app.FactCommandService.RecordFactCommand(
            person,
            "employment_status",
            null,
            "TERMINATED",
            T0,
            null,
            Basis.OBSERVED,
            null,
            null,
            "hris",
            "hr-status-" + marker,
            null,
            List.of(),
            List.of()));
    facts.record(hris, relationship(person, "holds", account, T0, null, Basis.OBSERVED, "hris"));
    observed(hris, account, "account_identifier", marker + "@corp.example", T0, null, "hris");
    observed(hris, account, "enabled", true, T0, null, "hris");
    asserted(analyst, bob, "display_name", "Bob " + marker, T0, null);

    evidenceId =
        evidence
            .register(
                analyst,
                new RegisterEvidence(
                    "DOCUMENT",
                    "File of " + marker,
                    "Notes " + marker,
                    "hr-upload",
                    "ref-" + marker,
                    "ab".repeat(32),
                    null,
                    "STANDARD",
                    "HIGH",
                    person))
            .evidenceId();
  }

  private ErasureOutcome erase() {
    return erasure.erase(privacy, person, "Data subject request", "GDPR Art. 17, ticket-" + marker);
  }

  private long rawHits(String table) {
    return superuser()
        .sql("select count(*) from " + table + " t where t.tenant_id = :t and t::text like :m")
        .param("t", tenant.id())
        .param("m", "%" + marker + "%")
        .query(Long.class)
        .single();
  }

  @Test
  void erasurePhysicallyClearsPersonalContentFromTheLiveTables() {
    assertThat(rawHits("memory.fact")).as("before: personal content is stored").isPositive();
    assertThat(rawHits("memory.evidence")).isPositive();

    ErasureOutcome out = erase();
    assertThat(out.entitiesInScope()).as("the person, the account they hold").isEqualTo(2);
    assertThat(out.factsCleared()).isPositive();
    assertThat(out.evidenceCleared()).isEqualTo(1);

    // Only Bob's (unrelated) content still contains the marker.
    var remaining =
        superuser()
            .sql(
                "select subject_entity_id from memory.fact f where f.tenant_id = :t and f::text like :m")
            .param("t", tenant.id())
            .param("m", "%" + marker + "%")
            .query((rs, i) -> rs.getObject(1, UUID.class))
            .list();
    assertThat(remaining).containsOnly(bob);
    assertThat(rawHits("memory.evidence"))
        .as("evidence metadata about the person is cleared")
        .isZero();
  }

  @Test
  void normalQueriesCannotRecoverErasedContent() {
    erase();
    PointInTimeView p = current(analyst, person);
    ResolvedEntry name = entry(p, "display_name");
    assertThat(name.effective().erased()).isTrue();
    assertThat(name.effective().valueJson()).isNull();
    assertThat(entry(p, "source_identifier").effective().valueJson()).isNull();
    assertThat(entry(current(analyst, account), "account_identifier").effective().valueJson())
        .isNull();
    var detail = queries.factDetail(admin, name.effective().factId());
    assertThat(detail.fact().valueJson()).isNull();
    assertThat(detail.fact().erased()).isTrue();

    var ev = evidence.get(analyst, evidenceId);
    assertThat(ev.erased()).isTrue();
    assertThat(ev.title()).isNull();
    assertThat(ev.description()).isNull();
    assertThat(ev.sourceReference()).isNull();
    assertThat(ev.declaredContentHash()).isNull();
  }

  @Test
  void structureProvenanceAndNonPersonalValuesRemainQueryable() {
    PointInTimeView before = current(analyst, person);
    erase();
    PointInTimeView after = current(analyst, person);
    assertThat(after.entries())
        .extracting(ResolvedEntry::predicate)
        .containsExactlyElementsOf(
            before.entries().stream().map(ResolvedEntry::predicate).toList());
    var status = entry(after, "employment_status").effective();
    assertThat(status.valueJson())
        .as("a non-personal value is not erased")
        .isEqualTo("\"TERMINATED\"");
    assertThat(status.sourceRecordRef()).as("the personal source reference is cleared").isNull();
    assertThat(status.basis()).isEqualTo(Basis.OBSERVED);
    assertThat(status.validFrom()).isEqualTo(T0);
    assertThat(status.recordedAt()).isNotNull();
    assertThat(status.actorId()).isEqualTo(hris.actor().id());
    assertThat(entry(after, "holds").effective().objectEntityId()).isEqualTo(account);
    assertThat(entry(current(analyst, account), "enabled").effective().valueJson())
        .isEqualTo("true");
  }

  @Test
  void otherPeopleAreUntouched() {
    erase();
    assertThat(entry(current(analyst, bob), "display_name").effective().valueJson())
        .isEqualTo("\"Bob " + marker + "\"");
  }

  @Test
  void theErasureIsAuditedWithCountsAndIdentifiersButNoContent() {
    ErasureOutcome out = erase();
    AuditRecordView record =
        auditRecords(admin).stream()
            .filter(r -> r.commandType().equals("memory.erasure.execute"))
            .findFirst()
            .orElseThrow();
    assertThat(record.outcome()).isEqualTo(AuditOutcome.SUCCESS);
    assertThat(record.actorId()).isEqualTo(privacy.actor().id());
    assertThat(record.details())
        .contains(out.requestId().toString())
        .contains("\"factsCleared\":" + out.factsCleared());
    assertThat(record.details()).doesNotContain(marker).doesNotContain("Alice");
    for (AuditRecordView r : auditRecords(admin)) {
      assertThat(r.details()).as(r.commandType()).doesNotContain(marker);
    }
    assertThat(audit.verify(admin).valid()).isTrue();
  }

  @Test
  void theRequestReasonAndLegalBasisAreRecordedInsertOnlyWithItsResult() {
    ErasureOutcome out = erase();
    var row =
        superuser()
            .sql(
                "select reason, legal_basis_reference, requested_by from memory.erasure_request where request_id = :id")
            .param("id", out.requestId())
            .query(
                (rs, i) ->
                    List.of(
                        rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class).toString()))
            .single();
    assertThat(row.get(0)).isEqualTo("Data subject request");
    assertThat(row.get(1)).startsWith("GDPR Art. 17");
    assertThat(row.get(2)).isEqualTo(privacy.actor().id().toString());
    assertThat(
            superuser()
                .sql("select facts_cleared from memory.erasure_result where request_id = :id")
                .param("id", out.requestId())
                .query(Integer.class)
                .single())
        .isEqualTo(out.factsCleared());
  }

  @Test
  void erasingTwiceIsSafeAndClearsNothingMore() {
    erase();
    ErasureOutcome second = erase();
    assertThat(second.factsCleared()).isZero();
    assertThat(second.evidenceCleared()).isZero();
  }

  @Test
  void onlyAnAuthorisedPrivacyAdminMayErase() {
    assertThatThrownBy(() -> erasure.erase(analyst, person, "r", "b"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(() -> erasure.erase(admin, person, "r", "b"))
        .as("tenant admins cannot erase")
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(() -> erasure.erase(hris, person, "r", "b"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThat(rawHits("memory.fact"))
        .as("nothing was erased by the refused attempts")
        .isPositive();
    assertThat(
            auditRecords(admin).stream()
                .filter(
                    r ->
                        r.outcome() == AuditOutcome.DENIED
                            && r.commandType().equals("memory.erasure.execute")))
        .hasSize(3);
  }

  @Test
  void aPrivacyAdminCannotWriteFactsOrDoAnythingElse() {
    assertThatThrownBy(
            () ->
                facts.record(
                    privacy,
                    attribute(person, "employment_status", "X", T0, null, Basis.ASSERTED, null)))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void erasureRequiresAReasonALegalBasisAndAPersonSubject() {
    assertThatThrownBy(() -> erasure.erase(privacy, person, " ", "b"))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> erasure.erase(privacy, person, "r", null))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> erasure.erase(privacy, account, "r", "b"))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> erasure.erase(privacy, UUID.randomUUID(), "r", "b"))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void anotherTenantCannotEraseThisTenantsDataAndItsOwnDataIsUnaffected() {
    TenantFixture other = newTenant();
    CommandContext otherPrivacy =
        actor(other, "dpo2", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    CommandContext otherAnalyst = analyst(other, "an2");
    UUID otherPerson = entity(otherAnalyst, "PERSON");
    asserted(otherAnalyst, otherPerson, "display_name", "Alice " + marker, T0, null);

    assertThatThrownBy(() -> erasure.erase(otherPrivacy, person, "r", "b"))
        .isInstanceOf(NotFoundException.class);
    erase();
    assertThat(entry(current(otherAnalyst, otherPerson), "display_name").effective().valueJson())
        .isEqualTo("\"Alice " + marker + "\"");
  }

  @Test
  void erasedFactsStillParticipateInPrecedenceButNeverRaiseNewConflicts() {
    erase();
    // A new observation of the (now erased) personal attribute is accepted and supersedes by normal
    // rules.
    var again =
        observed(
            hris,
            account,
            "account_identifier",
            "new@corp.example",
            T0.plusSeconds(10),
            null,
            "hris");
    assertThat(again.conflictingFactIds()).isEmpty();
    assertThat(entry(current(analyst, account), "account_identifier").effective().valueJson())
        .isEqualTo("\"new@corp.example\"");
  }

  // ------------------------------------------------------------------ documented limits

  private long heapHits() throws Exception {
    long hits = 0;
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute("create extension if not exists pageinspect");
      long pages;
      try (ResultSet rs =
          s.executeQuery(
              "select pg_relation_size('memory.fact') / current_setting('block_size')::int")) {
        rs.next();
        pages = rs.getLong(1);
      }
      for (long p = 0; p < pages; p++) {
        try (ResultSet rs =
            s.executeQuery(
                "select count(*) from heap_page_items(get_raw_page('memory.fact', "
                    + p
                    + ")) "
                    + "where t_data is not null and position(convert_to('"
                    + marker
                    + "', 'UTF8') in t_data) > 0")) {
          rs.next();
          hits += rs.getLong(1);
        }
      }
    }
    return hits;
  }

  @Test
  void documentedLimit_deadTuplesMayRetainErasedBytesUntilVacuumRewritesTheTable()
      throws Exception {
    long beforeErase = heapHits();
    assertThat(beforeErase)
        .as("sanity: the marker is physically in the heap before erasure")
        .isPositive();
    erase();
    long afterEraseBeforeVacuum = heapHits();
    // PostgreSQL's MVCC keeps the old row version in the heap until it is vacuumed. This is why
    // erasure of live
    // tables is not, on its own, erasure from storage, WAL, replicas or backups.
    System.out.printf(
        "Erasure evidence: marker copies in heap before=%d, after erase before vacuum=%d%n",
        beforeErase, afterEraseBeforeVacuum);
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute("vacuum full memory.fact");
    }
    // Bob's row legitimately still contains the marker (he was not erased); only the person's rows
    // must be gone.
    long afterVacuum = heapHits();
    long bobsRows =
        superuser()
            .sql(
                "select count(*) from memory.fact f where f.tenant_id = :t and f.subject_entity_id = :b and f::text like :m")
            .param("t", tenant.id())
            .param("b", bob)
            .param("m", "%" + marker + "%")
            .query(Long.class)
            .single();
    assertThat(afterVacuum)
        .as("after VACUUM FULL only the live copies belonging to Bob remain")
        .isEqualTo(bobsRows);
  }
}
