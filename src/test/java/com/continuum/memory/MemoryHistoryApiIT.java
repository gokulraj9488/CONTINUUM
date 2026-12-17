package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.memory.app.GrcImportService;
import com.continuum.memory.app.GrcImportService.ImportCommand;
import com.continuum.memory.app.GrcImportService.ImportResult;
import com.continuum.memory.app.GrcImportService.ImportedRecord;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * MEM-06: historical reconstruction over HTTP, with the manual acceptance files. A control is
 * imported, then corrected by a second import, and is read as it was (WORLD_AT) and as it was known
 * (KNEW_AT), with exactly the parameters the console sends.
 */
class MemoryHistoryApiIT extends MemoryIntegrationTest {

  private static final String ONE_DAY = "Leavers' accounts are disabled within one day";
  private static final String FOUR_HOURS = "Leavers' accounts are disabled within four hours";

  @LocalServerPort int port;
  @Autowired GrcImportService imports;

  private TestApi api;
  private String token;
  private CommandContext analyst;
  private Map<String, UUID> ids;
  private Instant firstImport;
  private Instant between;

  @BeforeEach
  void importThenCorrect() throws IOException {
    api = new TestApi(port);
    TenantFixture tenant = newTenant();
    analyst = analyst(tenant, "history-analyst");
    token = tenant.tokenFor("history-analyst");
    firstImport = Instant.now().minus(Duration.ofMinutes(30)).truncatedTo(ChronoUnit.SECONDS);
    between = firstImport.plus(Duration.ofMinutes(5));

    clock.set(firstImport);
    ImportResult first = importSample("memory-v1.csv");
    assertThat(first.factsRecorded()).isEqualTo(8);
    ImportResult again = importSample("memory-v1.csv");
    assertThat(again.factsRecorded()).isZero();
    assertThat(again.factsUnchanged()).isEqualTo(8);
    clock.set(firstImport.plus(Duration.ofMinutes(10)));
    importSample("memory-v2.csv");
    clock.useSystemTime();
    ids =
        first.items().stream()
            .collect(Collectors.toMap(ImportedRecord::ref, ImportedRecord::entityId));
  }

  private ImportResult importSample(String file) throws IOException {
    String content = Files.readString(Path.of("docs", "acceptance-samples", file));
    return imports.importFile(analyst, new ImportCommand(file, "CSV", content, false));
  }

  private Response facts(String ref, String mode, String at, String direction) {
    String time = at == null ? "" : "&validAt=" + at + "&knownAt=" + at;
    return api.get(
        token,
        "/api/v1/memory/entities/"
            + ids.get(ref)
            + "/facts?mode="
            + mode
            + "&direction="
            + direction
            + time);
  }

  private Map<String, Object> view(String ref, String mode, String at, String direction) {
    Response r = facts(ref, mode, at, direction);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat(r.map()).containsEntry("mode", mode);
    return r.map();
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> list(Map<String, Object> view, String name) {
    return (List<Map<String, Object>>) view.get(name);
  }

  /** The effective fact of each predicate: its value, or the entity it names. */
  @SuppressWarnings("unchecked")
  private static Map<String, String> effective(Map<String, Object> view) {
    return list(view, "entries").stream()
        .map(e -> (Map<String, Object>) e.get("effective"))
        .collect(
            Collectors.toMap(f -> (String) f.get("predicate"), MemoryHistoryApiIT::valueOrObject));
  }

  private static String valueOrObject(Map<String, Object> fact) {
    Object object = fact.get("objectEntityId");
    return object != null
        ? object.toString()
        : ((String) fact.get("valueJson")).replaceAll("^\"|\"$", "");
  }

  private Map<String, String> control(String description) {
    return Map.of(
        "identifier",
        "AC-02",
        "description",
        description,
        "implements",
        ids.get("POL-1").toString(),
        "mitigates",
        ids.get("RSK-1").toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"WORLD_AT", "KNEW_AT"})
  void betweenTheImportsTheControlReadsAsItFirstDidWithItsRelationships(String mode) {
    String utc = between.toString();
    // The same instant written with the offset of a person in India.
    String india =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME
            .format(between.atOffset(ZoneOffset.ofHoursMinutes(5, 30)))
            .replace("+", "%2B");
    for (String at : List.of(utc, india)) {
      Map<String, Object> v = view("CTL-1", mode, at, "OUTGOING");
      assertThat(v).containsEntry("validAt", utc);
      assertThat(effective(v)).isEqualTo(control(ONE_DAY));
      assertThat(list(v, "supersededFacts")).isEmpty();
      assertThat(list(v, "learnedLaterFacts")).isEmpty();
    }
    // From the risk's side, the same control pointed at it then.
    List<Map<String, Object>> incoming =
        list(view("RSK-1", mode, between.toString(), "INCOMING"), "entries");
    assertThat(incoming).hasSize(1);
    assertThat(incoming.get(0).get("effective").toString())
        .contains("mitigates")
        .contains(ids.get("CTL-1").toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"WORLD_AT", "KNEW_AT"})
  void beforeTheFirstImportThereIsNothing(String mode) {
    Map<String, Object> v =
        view("CTL-1", mode, firstImport.minusSeconds(60).toString(), "OUTGOING");
    assertThat(list(v, "entries")).isEmpty();
    assertThat(list(v, "supersededFacts")).isEmpty();
    assertThat(list(v, "learnedLaterFacts")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"WORLD_AT", "KNEW_AT", "CURRENT"})
  void afterTheCorrectionTheNewTextHoldsAndTheOldOneIsSuperseded(String mode) {
    String at = mode.equals("CURRENT") ? null : firstImport.plus(Duration.ofMinutes(15)).toString();
    Map<String, Object> v = view("CTL-1", mode, at, "OUTGOING");
    assertThat(effective(v)).isEqualTo(control(FOUR_HOURS));
    // The second file restates every value of the control, so all four earlier facts are
    // superseded.
    assertThat(list(v, "supersededFacts"))
        .extracting(MemoryHistoryApiIT::valueOrObject)
        .containsExactlyInAnyOrderElementsOf(control(ONE_DAY).values());
  }

  @Test
  void aCorrectionOfThePastSeparatesWhatWasTrueFromWhatWasKnown() {
    String corrected = "Leavers' accounts are disabled within two days";
    clock.set(firstImport.plus(Duration.ofMinutes(20)));
    asserted(analyst, ids.get("CTL-1"), "description", corrected, firstImport, null);
    clock.useSystemTime();

    Map<String, Object> world = view("CTL-1", "WORLD_AT", between.toString(), "OUTGOING");
    assertThat(effective(world)).isEqualTo(control(corrected));
    assertThat(list(world, "supersededFacts"))
        .extracting(MemoryHistoryApiIT::valueOrObject)
        .containsExactly(ONE_DAY);

    Map<String, Object> knew = view("CTL-1", "KNEW_AT", between.toString(), "OUTGOING");
    assertThat(effective(knew)).isEqualTo(control(ONE_DAY));
    assertThat(list(knew, "learnedLaterFacts"))
        .extracting(MemoryHistoryApiIT::valueOrObject)
        .containsExactly(corrected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"WORLD_AT", "KNEW_AT"})
  void aMissingOrUnreadableTimeIsAClientErrorWithACode(String mode) {
    for (String at : new String[] {null, "17-12-2026"}) {
      Response r = facts("CTL-1", mode, at, "OUTGOING");
      assertThat(r.status()).as(r.body()).isBetween(400, 422);
      assertThat(r.map().get("code")).isNotNull();
      assertThat(r.body()).doesNotContain("Exception").doesNotContain("SELECT");
    }
  }
}
