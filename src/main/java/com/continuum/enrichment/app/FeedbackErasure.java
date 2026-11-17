package com.continuum.enrichment.app;

import com.continuum.memory.domain.ErasureParticipant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The enrichment module's share of a personal-data erasure (Phase 5 specification 7.9, reviewer
 * finding D5): the correction text of AI feedback on any enrichment whose context package referred
 * to an entity in the erasure scope is cleared by the database function {@code
 * enrichment.erase_feedback_corrections} (V024), which runs as the narrowly privileged erasure
 * role. Ratings, raters and times stay (they are not free text); packages and outputs hold
 * pseudonyms and aliases only and are not touched.
 */
@Component
public class FeedbackErasure implements ErasureParticipant {

  private final JdbcClient jdbc;

  public FeedbackErasure(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public String name() {
    return "aiFeedbackCorrections";
  }

  @Override
  public int erase(UUID erasureRequestId) {
    return jdbc.sql("SELECT enrichment.erase_feedback_corrections(:id)")
        .param("id", erasureRequestId)
        .query(Integer.class)
        .single();
  }
}
