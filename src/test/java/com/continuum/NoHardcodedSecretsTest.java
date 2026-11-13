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
 * Secret handling: no credential is hardcoded in configuration, source or the compose file, and no
 * key material is committed. Credentials must come from the environment. Test credentials are
 * generated at run time.
 */
class NoHardcodedSecretsTest {

  /** A "password"-like key whose value is not an environment placeholder. */
  private static final Pattern LITERAL_SECRET =
      Pattern.compile("(?im)^\\s*(password|secret|api[-_]?key|token)\\s*:\\s*(?!\\$\\{)([^\\s#]+)");

  private static final Pattern PRIVATE_KEY =
      Pattern.compile("-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----");

  private static List<Path> files(String root, String... suffixes) throws IOException {
    List<Path> out = new ArrayList<>();
    Path r = Path.of(root);
    if (!Files.exists(r)) {
      return out;
    }
    try (Stream<Path> walk = Files.walk(r)) {
      walk.filter(Files::isRegularFile)
          .filter(
              p -> {
                String n = p.toString();
                for (String s : suffixes) {
                  if (n.endsWith(s)) {
                    return true;
                  }
                }
                return false;
              })
          .forEach(out::add);
    }
    return out;
  }

  @Test
  void configurationFilesContainNoLiteralCredentials() throws IOException {
    List<String> violations = new ArrayList<>();
    List<Path> candidates =
        new ArrayList<>(files("src/main/resources", ".yml", ".yaml", ".properties"));
    candidates.add(Path.of("docker-compose.yml"));
    for (Path p : candidates) {
      var m = LITERAL_SECRET.matcher(Files.readString(p));
      while (m.find()) {
        violations.add(p + ": " + m.group(1) + " has a literal value");
      }
    }
    assertThat(violations).isEmpty();
  }

  @Test
  void theProductionAndLocalProfilesTakeEveryCredentialFromTheEnvironmentWithoutADefault()
      throws IOException {
    for (String profile :
        List.of(
            "src/main/resources/application-prod.yml",
            "src/main/resources/application-local.yml")) {
      String text = Files.readString(Path.of(profile));
      assertThat(text)
          .as(profile)
          .containsPattern("password: \\$\\{CONTINUUM_DB_[A-Z_]+PASSWORD\\}");
      assertThat(text)
          .as(profile + " must not give database passwords a default")
          .doesNotContainPattern("PASSWORD:[^}]");
    }
  }

  @Test
  void noKeyMaterialOrEnvironmentFilesAreInTheSourceTree() throws IOException {
    List<String> violations = new ArrayList<>();
    for (Path p :
        files("src", ".java", ".yml", ".xml", ".sql", ".properties", ".json", ".txt", ".pem")) {
      if (PRIVATE_KEY.matcher(Files.readString(p)).find()) {
        violations.add(p + " contains private key material");
      }
    }
    assertThat(violations).isEmpty();
    assertThat(Path.of(".env"))
        .as("a populated .env must never be committed")
        .satisfiesAnyOf(
            p -> assertThat(Files.exists(p)).isFalse(),
            p -> assertThat(Files.readString(Path.of(".gitignore"))).contains(".env"));
  }

  @Test
  void theGitignoreExcludesSecretsAndLocalConfiguration() throws IOException {
    String ignore = Files.readString(Path.of(".gitignore"));
    assertThat(ignore).contains(".env").contains("*.pem").contains("*.key").contains("secrets/");
    assertThat(ignore).contains("!.env.example");
  }

  @Test
  void theRolesScriptUsesPlaceholdersNotPasswords() throws IOException {
    String roles = Files.readString(Path.of("ops", "db", "00-roles.sql"));
    assertThat(roles)
        .contains("__OWNER_PASSWORD__")
        .contains("__APP_PASSWORD__")
        .contains("__WORKER_PASSWORD__")
        .contains("__PROVISIONER_PASSWORD__")
        .contains("__PAYLOAD_PASSWORD__");
    assertThat(roles).doesNotContainPattern("PASSWORD '[^_][^']*'");
  }
}
