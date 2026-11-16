package com.continuum.memory.persistence;

import com.continuum.memory.domain.Cardinality;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.PredicateDef;
import com.continuum.memory.domain.ValueType;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads the predicate catalogue. The catalogue is global platform data seeded by migrations (not
 * tenant data), so results are cached for the life of the process; a catalogue change ships with a
 * deployment.
 */
@Repository
public class PredicateRepository {

  private final JdbcClient jdbc;
  private final ConcurrentHashMap<String, Optional<PredicateDef>> cache = new ConcurrentHashMap<>();

  public PredicateRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** {@code objectType} is null for attribute predicates. */
  public Optional<PredicateDef> find(String predicate, String subjectType, String objectType) {
    String key = predicate + "|" + subjectType + "|" + (objectType == null ? "" : objectType);
    Optional<PredicateDef> cached = cache.get(key);
    if (cached != null) {
      return cached;
    }
    Optional<PredicateDef> loaded =
        jdbc.sql(
                """
                SELECT predicate, subject_type, object_type, kind, value_type, cardinality, personal_data
                  FROM memory.predicate_def
                 WHERE predicate = :predicate AND subject_type = :subjectType
                   AND object_type_key = :objectTypeKey
                """)
            .param("predicate", predicate)
            .param("subjectType", subjectType)
            .param("objectTypeKey", objectType == null ? "" : objectType)
            .query(
                (rs, i) ->
                    new PredicateDef(
                        rs.getString("predicate"),
                        rs.getString("subject_type"),
                        rs.getString("object_type"),
                        FactKind.valueOf(rs.getString("kind")),
                        rs.getString("value_type") == null
                            ? null
                            : ValueType.valueOf(rs.getString("value_type")),
                        Cardinality.valueOf(rs.getString("cardinality")),
                        rs.getBoolean("personal_data")))
            .optional();
    if (loaded.isPresent()) {
      cache.put(key, loaded);
    }
    return loaded;
  }

  /** Every predicate the catalogue marks as personal data (global catalogue, no tenant data). */
  public java.util.List<PredicateDef> personalData() {
    return jdbc.sql(
            """
            SELECT predicate, subject_type, object_type, kind, value_type, cardinality, personal_data
              FROM memory.predicate_def
             WHERE personal_data
             ORDER BY subject_type, predicate, object_type_key
            """)
        .query(
            (rs, i) ->
                new PredicateDef(
                    rs.getString("predicate"),
                    rs.getString("subject_type"),
                    rs.getString("object_type"),
                    FactKind.valueOf(rs.getString("kind")),
                    rs.getString("value_type") == null
                        ? null
                        : ValueType.valueOf(rs.getString("value_type")),
                    Cardinality.valueOf(rs.getString("cardinality")),
                    rs.getBoolean("personal_data")))
        .list();
  }

  public boolean entityTypeExists(String code) {
    return jdbc.sql("SELECT count(*) FROM memory.entity_type WHERE code = :code")
            .param("code", code)
            .query(Long.class)
            .single()
        > 0;
  }
}
