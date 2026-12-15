package com.continuum.memory.persistence;

import com.continuum.memory.domain.ErasureParticipant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Deletes the retained bytes of memory evidence that a personal-data erasure cleared (V038). Runs
 * inside the erasure command, after {@code memory.erase_subject}, through a function owned by the
 * narrowly privileged erasure role.
 */
@Component
public class EvidenceContentErasure implements ErasureParticipant {

  private final JdbcClient jdbc;

  public EvidenceContentErasure(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public String name() {
    return "evidenceContent";
  }

  @Override
  public int erase(UUID erasureRequestId) {
    return jdbc.sql("SELECT memory.erase_evidence_content(:id)")
        .param("id", erasureRequestId)
        .query(Integer.class)
        .single();
  }
}
