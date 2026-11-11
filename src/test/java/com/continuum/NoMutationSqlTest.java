package com.continuum;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Static evidence for P2-AC-01 on the application side: no application SQL anywhere updates,
 * deletes from or truncates the append-only tables. The only permitted mutating statement against
 * an application table is the worker's update of outbox delivery state. (Database privileges and
 * triggers enforce the same rule; this test stops the code from ever trying.)
 */
class NoMutationSqlTest {

  private static final Pattern MUTATION =
      Pattern.compile(
          "(?i)\\b(update\\s+(memory|platform)\\.\\w+|delete\\s+from\\s+(memory|platform)\\.\\w+|truncate\\s+(table\\s+)?(memory|platform)\\.\\w+)");

  @Test
  void noApplicationSqlMutatesAppendOnlyTables() throws IOException {
    List<String> violations = new ArrayList<>();
    try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
      for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
        String text = Files.readString(file);
        var m = MUTATION.matcher(text);
        while (m.find()) {
          boolean outboxDeliveryState =
              file.getFileName().toString().equals("OutboxWorkerRepository.java")
                  && m.group().toLowerCase().contains("platform.outbox");
          if (!outboxDeliveryState) {
            violations.add(file + ": " + m.group());
          }
        }
      }
    }
    assertThat(violations).isEmpty();
  }

  @Test
  void theOnlyUpdateOfApplicationTablesIsTheWorkersOutboxDeliveryState() throws IOException {
    int outboxUpdates = 0;
    try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
      for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
        var m = MUTATION.matcher(Files.readString(file));
        while (m.find()) {
          if (m.group().toLowerCase().contains("platform.outbox")) {
            outboxUpdates++;
          }
        }
      }
    }
    assertThat(outboxUpdates).as("claim, markDone, markFailed").isEqualTo(3);
  }
}
