package com.continuum.memory.persistence;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Records an erasure request (insert-only) and invokes the narrowly scoped database function that
 * physically clears personal content. The application role has no UPDATE or DELETE privilege; only
 * that function, owned by the dedicated erasure role, can clear the permitted columns.
 */
@Repository
public class ErasureRepository {

  public record ErasureCounts(int entitiesInScope, int factsCleared, int evidenceCleared) {}

  private final JdbcClient jdbc;

  public ErasureRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public UUID insertRequest(
      UUID subjectEntityId,
      UUID requestedBy,
      String reason,
      String legalBasisReference,
      Instant recordedAt,
      UUID commandId) {
    UUID requestId = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO memory.erasure_request
              (tenant_id, request_id, subject_entity_id, requested_by, reason, legal_basis_reference,
               recorded_at, command_id)
            VALUES (:tenant, :id, :subject, :requestedBy, :reason, :legalBasis, :recordedAt, :commandId)
            """)
        .param("tenant", TenantContext.require())
        .param("id", requestId)
        .param("subject", subjectEntityId)
        .param("requestedBy", requestedBy)
        .param("reason", reason)
        .param("legalBasis", legalBasisReference)
        .param("recordedAt", TimeSupport.toDb(recordedAt))
        .param("commandId", commandId)
        .update();
    return requestId;
  }

  public ErasureCounts execute(UUID requestId) {
    return jdbc.sql(
            "SELECT entities_in_scope, facts_cleared, evidence_cleared FROM memory.erase_subject(:id)")
        .param("id", requestId)
        .query(
            (rs, i) ->
                new ErasureCounts(
                    rs.getInt("entities_in_scope"),
                    rs.getInt("facts_cleared"),
                    rs.getInt("evidence_cleared")))
        .single();
  }
}
