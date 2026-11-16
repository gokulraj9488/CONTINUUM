package com.continuum.enrichment.domain;

import com.continuum.platform.ai.policy.PersonalDataCategory;
import java.util.Map;
import java.util.Optional;

/**
 * The versioned map from personal-data predicates of the memory catalogue to Phase 5 categories
 * (section 7.5). A personal predicate without a category is redacted as OTHER_PERSONAL (fail
 * closed), and a startup check refuses to start while one is unmapped.
 */
public final class PersonalDataRules {

  public static final String VERSION = "pd-map/1";

  /** Keyed by "subjectType|predicate". Relationship predicates carry no value and need no entry. */
  private static final Map<String, PersonalDataCategory> CATEGORIES =
      Map.of(
          "PERSON|display_name", PersonalDataCategory.PERSON_NAME,
          "PERSON|email", PersonalDataCategory.EMAIL,
          "PERSON|source_identifier", PersonalDataCategory.EMPLOYEE_ID,
          "IDENTITY_ACCOUNT|account_identifier", PersonalDataCategory.ACCOUNT_IDENTIFIER,
          "SOURCE_RECORD|external_identifier", PersonalDataCategory.OTHER_PERSONAL);

  private PersonalDataRules() {}

  /** The category of a personal attribute, if it is mapped. */
  public static Optional<PersonalDataCategory> category(String subjectType, String predicate) {
    return Optional.ofNullable(CATEGORIES.get(subjectType + "|" + predicate));
  }

  /**
   * The category to apply: the mapped one, or OTHER_PERSONAL for an unmapped personal predicate.
   */
  public static PersonalDataCategory categoryOrFailClosed(String subjectType, String predicate) {
    return category(subjectType, predicate).orElse(PersonalDataCategory.OTHER_PERSONAL);
  }

  public static boolean mapped(String subjectType, String predicate) {
    return CATEGORIES.containsKey(subjectType + "|" + predicate);
  }

  /** The stable pseudonym of a personal value of the entity with this alias. */
  public static String token(PersonalDataCategory category, String entityAlias) {
    return switch (category) {
      case PERSON_NAME -> "PERSON(" + entityAlias + ")";
      case EMAIL -> "EMAIL(" + entityAlias + ")";
      case ACCOUNT_IDENTIFIER -> "ACCOUNT(" + entityAlias + ")";
      case EMPLOYEE_ID -> "EMPLOYEE_ID(" + entityAlias + ")";
      default -> redaction(category);
    };
  }

  public static String redaction(PersonalDataCategory category) {
    return "[REDACTED:" + category.name() + "]";
  }
}
