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
 * Rule A7 (P5-AC-06, SEC-24, SEC-40): no source file of the AI enrichment module or of the AI
 * platform layer may name the raw event store, the payload connection, the cipher or the
 * integration schema in any string, comment or identifier. Class dependencies are covered by
 * ArchitectureTest; this covers SQL text, which no class dependency would reveal.
 */
class NoRawPayloadAccessInAiTest {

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
  void enrichmentAndAiPlatformSourcesNeverNameTheRawEventStore() throws IOException {
    for (Path root :
        List.of(
            Path.of("src", "main", "java", "com", "continuum", "enrichment"),
            Path.of("src", "main", "java", "com", "continuum", "platform", "ai"))) {
      assertThat(root).exists();
      try (Stream<Path> files = Files.walk(root)) {
        List<Path> sources = files.filter(p -> p.toString().endsWith(".java")).toList();
        assertThat(sources).as(root + " sources found").hasSizeGreaterThan(5);
        for (Path source : sources) {
          String text = Files.readString(source, StandardCharsets.UTF_8);
          for (String word : FORBIDDEN) {
            assertThat(text).as(source + " must not contain '" + word + "'").doesNotContain(word);
          }
        }
      }
    }
  }
}
