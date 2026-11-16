package com.continuum.memory.app;

import com.continuum.memory.domain.PredicateDef;
import com.continuum.memory.persistence.PredicateRepository;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Read-only view of the global predicate catalogue (platform data seeded by migrations, not tenant
 * data). Used by consumers that must treat personal data correctly, such as the context packager of
 * AI enrichment, which refuses to start while a personal predicate has no data category.
 */
@Service
public class PredicateCatalogueService {

  private final PredicateRepository predicates;

  public PredicateCatalogueService(PredicateRepository predicates) {
    this.predicates = predicates;
  }

  public List<PredicateDef> personalDataPredicates() {
    return predicates.personalData();
  }

  /**
   * Whether a predicate holds personal data, for the (subject type, predicate, object type) key.
   */
  public boolean personalData(String predicate, String subjectType, String objectType) {
    return predicates
        .find(predicate, subjectType, objectType)
        .map(PredicateDef::personalData)
        .orElse(true);
  }
}
