package com.continuum.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ScenarioDatasetTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void theSameRunNumberGivesTheSameDatasetAndHash() {
    assertThat(ScenarioDataset.of(3)).isEqualTo(ScenarioDataset.of(3));
    assertThat(ScenarioDataset.hash(JSON, ScenarioDataset.of(3)))
        .isEqualTo(ScenarioDataset.hash(JSON, ScenarioDataset.of(3)))
        .matches("[0-9a-f]{64}");
  }

  @Test
  void twoRunsNeverShareAPersonAnAccountOrASource() {
    Map<String, Object> a = ScenarioDataset.of(1);
    Map<String, Object> b = ScenarioDataset.of(6);
    for (String key : List.of("hrisSourceKey", "idpSourceKey")) {
      assertThat(a.get(key)).isNotEqualTo(b.get(key));
    }
    assertThat(ScenarioDataset.section(a, "employee").get("employeeId"))
        .isNotEqualTo(ScenarioDataset.section(b, "employee").get("employeeId"));
    assertThat(ScenarioDataset.section(a, "identityAccount").get("accountRef"))
        .isNotEqualTo(ScenarioDataset.section(b, "identityAccount").get("accountRef"));
    assertThat(ScenarioDataset.hash(JSON, a)).isNotEqualTo(ScenarioDataset.hash(JSON, b));
  }

  @Test
  void everyAddressIsInTheReservedExampleDomain() {
    for (int run = 1; run <= 7; run++) {
      Map<String, Object> d = ScenarioDataset.of(run);
      for (String person : List.of("employee", "manager")) {
        assertThat((String) ScenarioDataset.section(d, person).get("email"))
            .endsWith("@northwind.example");
      }
      assertThat(JSON.writeValueAsString(d)).doesNotContain("@gmail").doesNotContain("@facilio");
    }
  }

  @Test
  void onlyDesignatedTenantsAreShowcases() {
    ScenarioProperties none = new ScenarioProperties(true, null, 20);
    assertThat(none.isShowcase("northwind")).isFalse();
    ScenarioProperties one = new ScenarioProperties(true, List.of("northwind"), 20);
    assertThat(one.isShowcase("northwind")).isTrue();
    assertThat(one.isShowcase("acme")).isFalse();
    assertThat(one.isShowcase(null)).isFalse();
  }

  @Test
  void everyStageHasAUniqueNumberAndKey() {
    assertThat(ScenarioEvaluator.STAGES).hasSize(12);
    assertThat(ScenarioEvaluator.STAGES.stream().map(ScenarioEvaluator.Stage::no).distinct())
        .hasSize(12);
    assertThat(ScenarioEvaluator.STAGES.stream().map(ScenarioEvaluator.Stage::key).distinct())
        .hasSize(12);
  }
}
