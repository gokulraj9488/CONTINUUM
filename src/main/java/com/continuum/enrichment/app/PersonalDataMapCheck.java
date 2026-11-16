package com.continuum.enrichment.app;

import com.continuum.enrichment.domain.PersonalDataRules;
import com.continuum.memory.app.PredicateCatalogueService;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.PredicateDef;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Refuses to start while a personal-data attribute of the memory catalogue has no Phase 5
 * personal-data category (section 7.5). Packaging would still redact it (fail closed), but an
 * unmapped personal predicate is a configuration error to fix, not to run with.
 */
@Component
public class PersonalDataMapCheck implements ApplicationRunner {

  private final PredicateCatalogueService catalogue;

  public PersonalDataMapCheck(PredicateCatalogueService catalogue) {
    this.catalogue = catalogue;
  }

  @Override
  public void run(ApplicationArguments args) {
    List<String> unmapped =
        catalogue.personalDataPredicates().stream()
            .filter(p -> p.kind() == FactKind.ATTRIBUTE)
            .filter(p -> !PersonalDataRules.mapped(p.subjectType(), p.predicate()))
            .map(PredicateDef::predicate)
            .toList();
    if (!unmapped.isEmpty()) {
      throw new IllegalStateException(
          "personal-data predicates without an AI personal-data category: " + unmapped);
    }
  }
}
