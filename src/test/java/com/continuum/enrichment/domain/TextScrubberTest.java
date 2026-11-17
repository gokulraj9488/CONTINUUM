package com.continuum.enrichment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The scrubber's passes (post-audit privacy fix): known package values become pseudonyms, the
 * tenant's directory of people and accounts is redacted wherever a name part or identifier appears,
 * and patterns catch e-mail addresses, phone numbers and national identifiers. What it cannot do is
 * recognise a name it was never told about; the last test pins that limitation down so that it is
 * not mistaken for coverage.
 */
class TextScrubberTest {

  private TextScrubber scrubber() {
    TextScrubber s = new TextScrubber();
    s.know("Zebra Canary-7731", "PERSON(X1)");
    s.knowDirectoryName("Jordan Lee");
    s.knowDirectoryName("Mei-Ling O'Brien");
    s.knowDirectoryIdentifier("jlee42");
    s.knowDirectoryIdentifier("EMP-00917");
    return s;
  }

  @Test
  void aPackageValueBecomesItsPseudonym() {
    assertThat(scrubber().scrub("Laptop of Zebra Canary-7731")).isEqualTo("Laptop of PERSON(X1)");
  }

  @Test
  void aDirectoryNameIsRedactedInFullOrInPartsWhereverItAppears() {
    TextScrubber s = scrubber();
    assertThat(s.scrub("Jordan Lee's laptop"))
        .isEqualTo("[REDACTED:PERSON_NAME] [REDACTED:PERSON_NAME] laptop");
    assertThat(s.scrub("Risk: Jordan approves payments alone"))
        .isEqualTo("Risk: [REDACTED:PERSON_NAME] approves payments alone");
    assertThat(s.scrub("Shared drive of Mei-Ling"))
        .isEqualTo("Shared drive of [REDACTED:PERSON_NAME]");
    assertThat(s.scrub("O'Brien's export")).isEqualTo("[REDACTED:PERSON_NAME] export");
    assertThat(s.counts()).containsKey("DIRECTORY_PERSON_NAME");
  }

  @Test
  void anOrdinaryLowerCaseWordIsKeptEvenIfItIsAlsoAName() {
    TextScrubber s = new TextScrubber();
    s.knowDirectoryName("Grant Price");
    assertThat(s.scrub("grant access at a lower price")).isEqualTo("grant access at a lower price");
    assertThat(s.scrub("Approved by Grant")).isEqualTo("Approved by [REDACTED:PERSON_NAME]");
  }

  @Test
  void identifiersAreRedactedAsWholeWordsInAnyCase() {
    TextScrubber s = scrubber();
    assertThat(s.scrub("Account JLEE42 kept access; see emp-00917."))
        .isEqualTo("Account [REDACTED:IDENTIFIER] kept access; see [REDACTED:IDENTIFIER].");
    assertThat(s.scrub("jlee420 is someone else")).isEqualTo("jlee420 is someone else");
  }

  @Test
  void patternsCatchContactDetailsAndNationalIdentifiersInOrdinaryText() {
    String out =
        scrubber()
            .scrub(
                "Call +44 20 7946 0958 or mail a.b@example.org; NI AB 12 34 56 C; SSN 123-45-6789");
    assertThat(out)
        .contains("[REDACTED:PHONE]", "[REDACTED:EMAIL]", "[REDACTED:NATIONAL_ID]")
        .doesNotContain("7946", "a.b@example.org", "123-45-6789", "AB 12");
  }

  @Test
  void wouldChangeCountsNothing() {
    TextScrubber s = scrubber();
    assertThat(s.wouldChange("Jordan")).isTrue();
    assertThat(s.wouldChange("ERP")).isFalse();
    assertThat(s.counts()).isEmpty();
  }

  @Test
  void aNameTheTenantNeverRecordedIsNotRecognised() {
    // Documented residual risk: no name recognition beyond the tenant's own directory.
    assertThat(scrubber().scrub("Contractor Priyanka Venkataraman's laptop"))
        .contains("Priyanka Venkataraman");
  }
}
