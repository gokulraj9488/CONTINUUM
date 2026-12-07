package com.continuum.assurance.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.assurance.domain.AssuranceModel.ClaimOutcome;
import com.continuum.assurance.domain.AssuranceModel.ClaimResult;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import com.continuum.assurance.domain.ControlFamilies;
import com.continuum.assurance.domain.ControlFamily;
import com.continuum.assurance.domain.ControlTest;
import com.continuum.assurance.domain.PrivilegedAccessReview;
import com.continuum.platform.error.ValidationException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * M1 (ADR-031): intake is family-aware. Which fields and claim types are accepted depends on the
 * assessment's declared family; the shared envelope rules apply to all families.
 */
class AssessmentFamiliesTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  static final class Other implements ControlFamily {
    public String key() {
      return "OTHER_FAMILY";
    }

    public String displayName() {
      return "Other";
    }

    public List<String> claimTypes() {
      return List.of("OTHER_CLAIM");
    }

    public List<String> requiredSnapshotKinds() {
      return List.of("HR");
    }

    public List<ControlTest> tests() {
      return List.of();
    }

    public List<ClaimResult> evaluateClaims(
        Inputs in, Map<String, TestOutcome> o, Map<String, Map<String, Object>> s) {
      return List.of(new ClaimResult("c", "OTHER_CLAIM", ClaimOutcome.NOT_TESTABLE, List.of()));
    }
  }

  /** A family whose section has one field of its own and no reviewed accounts. */
  static final class OtherCodec implements AssessmentCodec {
    public String family() {
      return "OTHER_FAMILY";
    }

    public Set<String> fields() {
      return Set.of("campaign");
    }

    public Section parse(JsonNode root) {
      AssessmentParser.require(root, "campaign");
      return new Section(0, List.of());
    }

    public void writeCanonical(Map<String, Object> m, AssessmentParser.Parsed p) {
      m.put("campaign", "present");
    }
  }

  private static AssessmentCodecs codecs() {
    return new AssessmentCodecs(
        new ControlFamilies(List.of(new PrivilegedAccessReview(), new Other())),
        List.of(new PrivilegedAccessCodec(), new OtherCodec()));
  }

  private static String envelope(String family, String claimType, String extra) {
    return "{\"schemaVersion\":\"1\",\"controlFamily\":\""
        + family
        + "\",\"sourceSystem\":\"grc\",\"sourceRef\":\"R1\",\"controlRef\":\"C1\","
        + "\"asOf\":\"2026-09-30T00:00:00Z\",\"conclusion\":\"PASSED\","
        + "\"producedBy\":{\"kind\":\"AI\",\"name\":\"tool\"},"
        + "\"claims\":[{\"key\":\"c1\",\"type\":\""
        + claimType
        + "\",\"statement\":\"s\"}],\"evidenceRefs\":[\"e1\"]"
        + extra
        + "}";
  }

  private static final String PA_EXTRA =
      ",\"declaredPrivilegedAccountCount\":1,"
          + "\"reviewedAccounts\":[{\"provider\":\"aws\",\"accountId\":\"a1\"}]";

  @Test
  void eachFamilyIsParsedByItsOwnCodecAndRecordsItsFamily() {
    AssessmentParser.Parsed pa =
        AssessmentParser.parse(
            JSON,
            envelope("PRIVILEGED_ACCESS_REVIEW", "NO_TERMINATED_HOLDERS", PA_EXTRA),
            codecs());
    assertThat(pa.family()).isEqualTo("PRIVILEGED_ACCESS_REVIEW");
    assertThat(pa.declaredCount()).isEqualTo(1);
    assertThat(pa.accounts()).hasSize(1);

    AssessmentParser.Parsed other =
        AssessmentParser.parse(
            JSON, envelope("OTHER_FAMILY", "OTHER_CLAIM", ",\"campaign\":\"Q4\""), codecs());
    assertThat(other.family()).isEqualTo("OTHER_FAMILY");
    assertThat(AssessmentParser.canonicalContent(other, List.of(), codecs()))
        .containsEntry("controlFamily", "OTHER_FAMILY")
        .containsEntry("campaign", "present")
        .doesNotContainKey("reviewedAccounts");
    assertThat(AssessmentParser.canonicalContent(pa, List.of(), codecs()))
        .containsEntry("controlFamily", "PRIVILEGED_ACCESS_REVIEW")
        .containsKey("reviewedAccounts")
        .containsEntry("declaredPrivilegedAccountCount", 1);
  }

  @Test
  void aFamilyAcceptsOnlyItsOwnFieldsAndClaimTypes() {
    // Another family's field is unknown here.
    assertThatThrownBy(
            () ->
                AssessmentParser.parse(
                    JSON,
                    envelope("OTHER_FAMILY", "OTHER_CLAIM", ",\"campaign\":\"Q4\"" + PA_EXTRA),
                    codecs()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Unknown field");
    // Another family's claim type is refused.
    assertThatThrownBy(
            () ->
                AssessmentParser.parse(
                    JSON,
                    envelope("OTHER_FAMILY", "NO_TERMINATED_HOLDERS", ",\"campaign\":\"Q4\""),
                    codecs()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Unknown claim type");
    assertThatThrownBy(
            () ->
                AssessmentParser.parse(
                    JSON, envelope("PRIVILEGED_ACCESS_REVIEW", "OTHER_CLAIM", PA_EXTRA), codecs()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Unknown claim type");
  }

  @Test
  void anUnknownFamilyIsRefusedAndTheSupportedOnesAreListed() {
    assertThatThrownBy(
            () -> AssessmentParser.parse(JSON, envelope("MADE_UP", "OTHER_CLAIM", ""), codecs()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("PRIVILEGED_ACCESS_REVIEW")
        .hasMessageContaining("OTHER_FAMILY");
  }

  @Test
  void aFamilyWithoutACodecOrACodecWithoutAFamilyDoesNotStart() {
    ControlFamilies both = new ControlFamilies(List.of(new PrivilegedAccessReview(), new Other()));
    assertThatThrownBy(() -> new AssessmentCodecs(both, List.of(new PrivilegedAccessCodec())))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("No assessment codec");
    assertThatThrownBy(
            () ->
                new AssessmentCodecs(
                    ControlFamilies.standard(),
                    List.of(new PrivilegedAccessCodec(), new OtherCodec())))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
