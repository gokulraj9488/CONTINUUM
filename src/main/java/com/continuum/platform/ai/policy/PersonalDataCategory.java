package com.continuum.platform.ai.policy;

/**
 * The personal-data categories of Phase 5. Every predicate the memory catalogue marks as personal
 * data is mapped to one of them; an unmapped personal predicate is treated as OTHER_PERSONAL and
 * redacted (fail closed).
 */
public enum PersonalDataCategory {
  PERSON_NAME,
  EMAIL,
  ACCOUNT_IDENTIFIER,
  EMPLOYEE_ID,
  PHONE,
  NATIONAL_ID,
  ADDRESS,
  OTHER_PERSONAL;

  /** How a category is treated in a context package. Sending the real value is not an option. */
  public enum Treatment {
    PSEUDONYMISE,
    REDACT
  }
}
