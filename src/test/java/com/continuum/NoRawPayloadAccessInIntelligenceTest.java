package com.continuum;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * P3-AC-08, static half: no source file of the intelligence package may mention the raw event
 * store, the payload column, the cipher or the integration schema in any string, comment or
 * identifier. (The architecture test covers class dependencies; this covers SQL text, which no
 * class dependency would reveal.) The runtime half is the Snapshot interface test in
 * RuleEvaluatorTest and the audited raw-read endpoint test in EventIngestionIT.
 */
class NoRawPayloadAccessInIntelligenceTest {

  private static final List<String> FORBIDDEN =
      List.of(
          "raw_event",
          "raw_payload",
          "RawPayloadStore",
          "payloadDataSource",
          "payloadJdbcClient",
          "continuum_payload",
          "payload_ciphertext",
          "payload_nonce",
          "PayloadCipher",
          "integration.event_",
          "integration.source_",
          "integration.connector_",
          "FROM integration",
          "JOIN integration");

  @Test
  void intelligenceSourcesNeverNameTheRawEventStoreOrItsCipher() throws IOException {
    Path root = Path.of("src", "main", "java", "com", "continuum", "intelligence");
    assertThat(root).exists();
    try (Stream<Path> files = Files.walk(root)) {
      List<Path> sources = files.filter(p -> p.toString().endsWith(".java")).toList();
      assertThat(sources).as("intelligence sources found").hasSizeGreaterThan(10);
      for (Path source : sources) {
        String text = Files.readString(source, StandardCharsets.UTF_8);
        for (String word : FORBIDDEN) {
          assertThat(text).as(source + " must not contain '" + word + "'").doesNotContain(word);
        }
      }
    }
  }

  @Test
  void thePayloadConnectionIsNamedOnlyWhereItIsDefinedUsedAndVerified() throws IOException {
    // The qualifiers of the payload pool may appear only in the configuration that defines it, the
    // integration module that uses it and the startup verifier that checks its role.
    Path root = Path.of("src", "main", "java", "com", "continuum");
    List<String> allowed =
        List.of(
            "integration" + java.io.File.separator,
            "platform" + java.io.File.separator + "config" + java.io.File.separator,
            "platform" + java.io.File.separator + "security" + java.io.File.separator,
            // AP-2: the one class that reads sealed assurance evidence through the payload role
            // (ArchitectureTest keeps every other assurance class away from any DataSource).
            "assurance"
                + java.io.File.separator
                + "persistence"
                + java.io.File.separator
                + "PostgresEvidenceStore.java",
            // FR-M-11 (V038): its memory counterpart, the one class that reads sealed memory
            // evidence bytes; memory.evidence_content mirrors assurance.evidence_content (the
            // application role may insert but not read them).
            "memory"
                + java.io.File.separator
                + "persistence"
                + java.io.File.separator
                + "EvidenceContentStore.java");
    try (Stream<Path> files = Files.walk(root)) {
      for (Path source : files.filter(p -> p.toString().endsWith(".java")).toList()) {
        String rel = root.relativize(source).toString();
        if (allowed.stream().anyMatch(rel::startsWith)) {
          continue;
        }
        String text = Files.readString(source, StandardCharsets.UTF_8);
        for (String word : List.of("payloadDataSource", "payloadJdbcClient", "raw_payload")) {
          assertThat(text).as(rel + " must not contain '" + word + "'").doesNotContain(word);
        }
      }
    }
  }

  @Test
  void theOnlyIntegrationTypeIntelligenceImportsIsTheEventProvenanceService() throws IOException {
    Path root = Path.of("src", "main", "java", "com", "continuum", "intelligence");
    try (Stream<Path> files = Files.walk(root)) {
      for (Path source : files.filter(p -> p.toString().endsWith(".java")).toList()) {
        for (String line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
          if (line.startsWith("import com.continuum.integration.")) {
            assertThat(line)
                .as(source.toString())
                .startsWith("import com.continuum.integration.app.EventProvenanceService");
          }
        }
      }
    }
  }
}
