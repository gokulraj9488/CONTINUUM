package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.audit.AuditVerificationResult;
import com.continuum.platform.audit.internal.AuditHasher;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.time.TimeSupport;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * WP9 and P2-AC-07: one audit record per command, tenant scoped, hash chained, deterministic, with
 * tamper detection. The tests also demonstrate, explicitly, what a hash chain does NOT detect on
 * its own.
 */
class AuditIT extends MemoryIntegrationTest {

  private TenantFixture tenant;
  private CommandContext admin;
  private CommandContext analyst;

  @BeforeEach
  void setUp() {
    tenant = newTenant();
    admin = admin(tenant);
    analyst = analyst(tenant, "analyst-1"); // audit record 1: platform.actor.create
  }

  /** Disables triggers for the transaction (a privileged operator's ability) and runs raw SQL. */
  private void tamper(String... statements) throws Exception {
    try (Connection c = TestDatabase.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("set local session_replication_role = replica");
        for (String sql : statements) {
          s.execute(sql);
        }
        c.commit();
      }
    }
  }

  private AuditVerificationResult verify() {
    return audit.verify(admin);
  }

  private void someCommands(int n) {
    for (int i = 0; i < n; i++) {
      entity(analyst, "PERSON");
    }
  }

  // ------------------------------------------------------------------ one record per command

  @Test
  void everyCommandWritesExactlyOneRecordWithConsecutiveSequenceNumbers() {
    UUID person = entity(analyst, "PERSON"); // 2
    asserted(analyst, person, "display_name", "Alice Example", T0, null); // 3
    assertThatThrownBy(
            () -> asserted(analyst, person, "no_such_predicate", 1, T0, null)) // 4 REJECTED
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                facts.record(
                    analyst,
                    attribute(
                        person,
                        "employment_status",
                        "X",
                        T0,
                        null,
                        com.continuum.memory.domain.Basis.OBSERVED,
                        "hris"))) // 5 DENIED
        .isInstanceOf(AuthorisationDeniedException.class);

    List<AuditRecordView> records = auditRecords(admin);
    assertThat(records).extracting(AuditRecordView::sequence).containsExactly(1L, 2L, 3L, 4L, 5L);
    assertThat(records)
        .extracting(AuditRecordView::commandType)
        .containsExactly(
            "platform.actor.create",
            "memory.entity.create",
            "memory.fact.record",
            "memory.fact.record",
            "memory.fact.record");
    assertThat(records)
        .extracting(AuditRecordView::outcome)
        .containsExactly(
            AuditOutcome.SUCCESS,
            AuditOutcome.SUCCESS,
            AuditOutcome.SUCCESS,
            AuditOutcome.REJECTED,
            AuditOutcome.DENIED);
    assertThat(records.get(2).actorId()).isEqualTo(analyst.actor().id());
    assertThat(records.get(2).actorType()).isEqualTo(ActorType.HUMAN);
  }

  @Test
  void auditRecordsNeverContainPersonalContent() {
    UUID person = entity(analyst, "PERSON");
    asserted(analyst, person, "display_name", "Alice Example", T0, null);
    var evidenceRow =
        evidence.register(
            analyst,
            new com.continuum.memory.app.EvidenceService.RegisterEvidence(
                "DOCUMENT",
                "Personnel file of Alice Example",
                "Alice Example",
                "hr-upload",
                "ref-alice",
                null,
                null,
                "STANDARD",
                "HIGH",
                person));
    assertThat(evidenceRow.title()).contains("Alice");
    for (AuditRecordView r : auditRecords(admin)) {
      assertThat(r.details()).as(r.commandType()).doesNotContain("Alice").doesNotContain("Example");
    }
  }

  @Test
  void auditDetailsAreCanonicalAsciiJson() {
    entity(analyst, "PERSON");
    for (AuditRecordView r : auditRecords(admin)) {
      assertThat(r.details().chars().allMatch(c -> c < 0x80)).isTrue();
      assertThat(r.details()).startsWith("{").endsWith("}").doesNotContain(" ");
    }
  }

  @Test
  void aFailedCommandLeavesNoEffectsButIsStillAudited() {
    UUID person = entity(analyst, "PERSON");
    long facts =
        superuser()
            .sql("select count(*) from memory.fact where tenant_id = :t")
            .param("t", tenant.id())
            .query(Long.class)
            .single();
    assertThatThrownBy(() -> asserted(analyst, person, "enabled", true, T0, null))
        .isInstanceOf(ValidationException.class);
    assertThat(
            superuser()
                .sql("select count(*) from memory.fact where tenant_id = :t")
                .param("t", tenant.id())
                .query(Long.class)
                .single())
        .isEqualTo(facts);
    assertThat(auditRecords(admin))
        .last()
        .extracting(AuditRecordView::outcome)
        .isEqualTo(AuditOutcome.REJECTED);
  }

  @Test
  void auditAccessIsTenantScopedAndAuthorised() {
    TenantFixture other = newTenant();
    CommandContext otherAdmin = admin(other);
    entity(analyst, "PERSON");
    assertThat(audit.list(otherAdmin, 0, 100))
        .as("the other tenant has no records of this tenant")
        .isEmpty();
    assertThatThrownBy(() -> audit.list(analyst, 0, 100))
        .as("an analyst may not read the audit log")
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(() -> audit.verify(analyst))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  // ------------------------------------------------------------------ chain integrity

  @Test
  void anUntouchedChainVerifiesAndEachRecordLinksToItsPredecessor() {
    someCommands(10);
    List<AuditRecordView> records = auditRecords(admin);
    assertThat(records.get(0).previousHash()).isNull();
    for (int i = 1; i < records.size(); i++) {
      assertThat(records.get(i).previousHash()).isEqualTo(records.get(i - 1).recordHash());
    }
    AuditVerificationResult v = verify();
    assertThat(v.valid()).isTrue();
    assertThat(v.recordsChecked()).isEqualTo(records.size());
    assertThat(v.headHash()).isEqualTo(records.get(records.size() - 1).recordHash());
    assertThat(v.limitations()).isNotEmpty();
  }

  @Test
  void anEmptyChainVerifies() {
    TenantFixture empty = newTenant();
    AuditVerificationResult v = audit.verify(admin(empty));
    assertThat(v.valid()).isTrue();
    assertThat(v.recordsChecked()).isZero();
  }

  @Test
  void concurrentCommandsProduceAGapFreeLinearChain() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 60; i++) {
        futures.add(pool.submit(() -> entity(analyst, "PERSON")));
      }
      for (Future<?> f : futures) {
        f.get();
      }
    } finally {
      pool.shutdownNow();
    }
    List<AuditRecordView> records = auditRecords(admin);
    assertThat(records).hasSize(61);
    for (int i = 0; i < records.size(); i++) {
      assertThat(records.get(i).sequence()).isEqualTo(i + 1L);
    }
    assertThat(verify().valid()).isTrue();
  }

  // ------------------------------------------------------------------ tamper detection

  @Test
  void modifyingARecordsDetailsIsDetected() throws Exception {
    someCommands(6);
    tamper(
        "update platform.audit_record set details = replace(details, 'PERSON', 'ASSET') where tenant_id = '"
            + tenant.id()
            + "' and sequence = 4");
    AuditVerificationResult v = verify();
    assertThat(v.valid()).isFalse();
    assertThat(v.firstFailure().sequence()).isEqualTo(4);
    assertThat(v.firstFailure().reason()).isEqualTo("RECORD_HASH_MISMATCH");
    assertThat(v.recordsChecked()).isEqualTo(3);
  }

  @Test
  void changingTheActorTheCommandTheOutcomeOrTheTimeIsDetected() throws Exception {
    someCommands(4);
    for (String set :
        List.of(
            "actor_id = gen_random_uuid()",
            "command_type = 'memory.fact.record'",
            "outcome = 'DENIED'",
            "occurred_at = occurred_at + interval '1 microsecond'",
            "actor_type = 'SYSTEM'",
            "correlation_id = 'forged'")) {
      String original =
          superuser()
              .sql(
                  "select row_to_json(a)::text from platform.audit_record a where tenant_id = :t and sequence = 3")
              .param("t", tenant.id())
              .query(String.class)
              .single();
      tamper(
          "update platform.audit_record set "
              + set
              + " where tenant_id = '"
              + tenant.id()
              + "' and sequence = 3");
      AuditVerificationResult v = verify();
      assertThat(v.valid()).as(set).isFalse();
      assertThat(v.firstFailure().sequence()).as(set).isEqualTo(3);
      // restore from the saved row so the next case starts clean
      tamper(
          "update platform.audit_record a set actor_id = r.actor_id, command_type = r.command_type, outcome = r.outcome, occurred_at = r.occurred_at, actor_type = r.actor_type, correlation_id = r.correlation_id "
              + "from json_populate_record(null::platform.audit_record, '"
              + original.replace("'", "''")
              + "'::json) r where a.tenant_id = '"
              + tenant.id()
              + "' and a.sequence = 3");
      assertThat(verify().valid()).as("restored after " + set).isTrue();
    }
  }

  @Test
  void flippingOneByteOfAStoredHashIsDetected() throws Exception {
    someCommands(5);
    tamper(
        "update platform.audit_record set record_hash = set_byte(record_hash, 7, get_byte(record_hash, 7) # 1) where tenant_id = '"
            + tenant.id()
            + "' and sequence = 3");
    AuditVerificationResult v = verify();
    assertThat(v.valid()).isFalse();
    assertThat(v.firstFailure().sequence()).isEqualTo(3);
  }

  @Test
  void flippingOneByteOfAPreviousHashLinkIsDetected() throws Exception {
    someCommands(5);
    tamper(
        "update platform.audit_record set previous_hash = set_byte(previous_hash, 0, get_byte(previous_hash, 0) # 128) where tenant_id = '"
            + tenant.id()
            + "' and sequence = 4");
    AuditVerificationResult v = verify();
    assertThat(v.valid()).isFalse();
    assertThat(v.firstFailure().sequence()).isEqualTo(4);
    assertThat(v.firstFailure().reason()).isEqualTo("PREVIOUS_HASH_MISMATCH");
  }

  @Test
  void deletingARecordFromTheMiddleOrTheStartIsDetected() throws Exception {
    someCommands(6);
    tamper(
        "delete from platform.audit_record where tenant_id = '"
            + tenant.id()
            + "' and sequence = 4");
    AuditVerificationResult middle = verify();
    assertThat(middle.valid()).isFalse();
    assertThat(middle.firstFailure().reason()).startsWith("MISSING_RECORD");
    assertThat(middle.firstFailure().sequence()).isEqualTo(4);

    TenantFixture other = newTenant();
    CommandContext otherAdmin = admin(other);
    CommandContext otherAnalyst = analyst(other, "a2");
    entity(otherAnalyst, "PERSON");
    tamper(
        "delete from platform.audit_record where tenant_id = '"
            + other.id()
            + "' and sequence = 1");
    AuditVerificationResult start = audit.verify(otherAdmin);
    assertThat(start.valid()).isFalse();
    assertThat(start.firstFailure().reason()).startsWith("MISSING_RECORD");
  }

  @Test
  void reorderingRecordsIsDetected() throws Exception {
    someCommands(5);
    tamper(
        "update platform.audit_record set sequence = 1000 where tenant_id = '"
            + tenant.id()
            + "' and sequence = 3",
        "update platform.audit_record set sequence = 3 where tenant_id = '"
            + tenant.id()
            + "' and sequence = 4",
        "update platform.audit_record set sequence = 4 where tenant_id = '"
            + tenant.id()
            + "' and sequence = 1000");
    AuditVerificationResult v = verify();
    assertThat(v.valid()).isFalse();
    assertThat(v.firstFailure().sequence()).isLessThanOrEqualTo(4);
  }

  @Test
  void insertingAForgedRecordWithoutTheCorrectHashIsDetected() throws Exception {
    someCommands(3);
    tamper(
        "insert into platform.audit_record (tenant_id, sequence, id, occurred_at, actor_id, actor_type, command_type, outcome, details, previous_hash, record_hash) "
            + "select tenant_id, sequence + 1, gen_random_uuid(), now(), actor_id, actor_type, 'forged', 'SUCCESS', '{}', record_hash, decode(repeat('ab', 32), 'hex') "
            + "from platform.audit_record where tenant_id = '"
            + tenant.id()
            + "' order by sequence desc limit 1");
    AuditVerificationResult v = verify();
    assertThat(v.valid()).isFalse();
    assertThat(v.firstFailure().reason()).isEqualTo("RECORD_HASH_MISMATCH");
  }

  // ------------------------------------------------------------------ documented limits of a hash
  // chain alone

  @Test
  void knownLimitation_truncatingTheTailIsNotDetectedWithoutExternalAnchoring() throws Exception {
    someCommands(6);
    long before = verify().recordsChecked();
    tamper(
        "delete from platform.audit_record where tenant_id = '"
            + tenant.id()
            + "' and sequence > 4");
    AuditVerificationResult v = verify();
    assertThat(v.valid()).as("a truncated tail leaves a valid-looking shorter chain").isTrue();
    assertThat(v.recordsChecked()).isLessThan(before);
    assertThat(v.limitations()).anyMatch(l -> l.contains("truncation"));
  }

  @Test
  void
      knownLimitation_aCompleteRewriteByAPartyWhoKnowsTheAlgorithmIsNotDetectedWithoutExternalAnchoring()
          throws Exception {
    someCommands(5);
    List<AuditRecordView> original = auditRecords(admin);
    // An attacker with database write access alters record 3 and recomputes every hash from there
    // on.
    byte[] previous = HexFormat.of().parseHex(original.get(1).recordHash());
    try (Connection c = TestDatabase.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement();
          PreparedStatement ps =
              c.prepareStatement(
                  "update platform.audit_record set details = ?, previous_hash = ?, record_hash = ? where tenant_id = ? and sequence = ?")) {
        s.execute("set local session_replication_role = replica");
        for (int i = 2; i < original.size(); i++) {
          AuditRecordView r = original.get(i);
          String details =
              i == 2
                  ? "{\"commandId\":\"00000000-0000-0000-0000-000000000000\",\"rewritten\":true}"
                  : r.details();
          byte[] hash =
              AuditHasher.hash(
                  tenant.id(),
                  r.sequence(),
                  r.id(),
                  r.occurredAt(),
                  r.actorId(),
                  r.actorType(),
                  r.commandType(),
                  r.outcome(),
                  r.correlationId(),
                  details,
                  previous);
          ps.setString(1, details);
          ps.setBytes(2, previous);
          ps.setBytes(3, hash);
          ps.setObject(4, tenant.id());
          ps.setLong(5, r.sequence());
          ps.executeUpdate();
          previous = hash;
        }
        c.commit();
      }
    }
    AuditVerificationResult v = verify();
    assertThat(v.valid())
        .as(
            "a consistent rewrite verifies: only an external anchor of the head hash would expose it")
        .isTrue();
    assertThat(v.headHash())
        .as("the head hash changed, which an external anchor would reveal")
        .isNotEqualTo(original.get(original.size() - 1).recordHash());
  }

  // ------------------------------------------------------------------ P2-AC-07: 100,000 records

  @Test
  void aSingleByteModificationAnywhereInA100000RecordChainIsDetected() throws Exception {
    TenantFixture big = newTenant();
    CommandContext bigAdmin = admin(big);
    final int total = 100_000;
    UUID actor = bigAdmin.actor().id();
    Instant start = Instant.parse("2026-01-01T00:00:00Z");

    long generateStart = System.nanoTime();
    try (Connection c = TestDatabase.superuserConnection()) {
      c.setAutoCommit(false);
      try (PreparedStatement ps =
          c.prepareStatement(
              "insert into platform.audit_record (tenant_id, sequence, id, occurred_at, actor_id, actor_type, command_type, outcome, correlation_id, details, previous_hash, record_hash) values (?,?,?,?,?,?,?,?,?,?,?,?)")) {
        byte[] previous = null;
        for (int i = 1; i <= total; i++) {
          UUID id = new UUID(0, i);
          Instant at = start.plusSeconds(i);
          String details = "{\"commandId\":\"" + new UUID(1, i) + "\",\"n\":" + i + "}";
          byte[] hash =
              AuditHasher.hash(
                  big.id(),
                  i,
                  id,
                  at,
                  actor,
                  ActorType.HUMAN,
                  "memory.entity.create",
                  AuditOutcome.SUCCESS,
                  "c" + i,
                  details,
                  previous);
          ps.setObject(1, big.id());
          ps.setLong(2, i);
          ps.setObject(3, id);
          ps.setObject(4, TimeSupport.toDb(at));
          ps.setObject(5, actor);
          ps.setString(6, "HUMAN");
          ps.setString(7, "memory.entity.create");
          ps.setString(8, "SUCCESS");
          ps.setString(9, "c" + i);
          ps.setString(10, details);
          ps.setBytes(11, previous);
          ps.setBytes(12, hash);
          ps.addBatch();
          previous = hash;
          if (i % 5_000 == 0) {
            ps.executeBatch();
          }
        }
        c.commit();
      }
    }
    System.out.printf(
        "P2-AC-07 evidence: generated %d records in %d ms%n",
        total, (System.nanoTime() - generateStart) / 1_000_000);

    long verifyStart = System.nanoTime();
    AuditVerificationResult clean = audit.verify(bigAdmin);
    System.out.printf(
        "P2-AC-07 evidence: verified %d records in %d ms%n",
        clean.recordsChecked(), (System.nanoTime() - verifyStart) / 1_000_000);
    assertThat(clean.valid()).isTrue();
    assertThat(clean.recordsChecked()).isEqualTo(total);

    // Flip exactly one byte (one hex digit's worth of input, or one stored byte) at the start,
    // middle and end.
    for (long seq : new long[] {1, 73_421, 100_000}) {
      String where = "tenant_id = '" + big.id() + "' and sequence = " + seq;
      tamper(
          "update platform.audit_record set details = overlay(details placing 'x' from 5 for 1) where "
              + where);
      AuditVerificationResult v = audit.verify(bigAdmin);
      assertThat(v.valid()).as("one character of details changed at %d", seq).isFalse();
      assertThat(v.firstFailure().sequence()).isEqualTo(seq);
      assertThat(v.recordsChecked()).isEqualTo(seq - 1);
      tamper(
          "update platform.audit_record set details = overlay(details placing 'm' from 5 for 1) where "
              + where);
      assertThat(audit.verify(bigAdmin).valid()).as("restored at %d", seq).isTrue();
    }
    tamper(
        "update platform.audit_record set record_hash = set_byte(record_hash, 31, get_byte(record_hash, 31) # 1) where tenant_id = '"
            + big.id()
            + "' and sequence = 50000");
    AuditVerificationResult hashFlip = audit.verify(bigAdmin);
    assertThat(hashFlip.valid()).isFalse();
    assertThat(hashFlip.firstFailure().sequence()).isEqualTo(50_000);
  }
}
