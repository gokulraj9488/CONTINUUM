package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestTokens;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The packaged artefact, run as a separate process, exactly as it would be deployed: it applies its
 * own migrations, passes its own readiness checks (including the database privilege self-check),
 * authenticates a signed token through the property-configured key (no test-only beans), serves a
 * request, and writes one JSON object per log line carrying the correlation id, tenant and actor.
 * This also covers structured logging, which cannot be verified inside a JVM whose logging is
 * already initialised.
 */
class ProductionJarIT {

  private static final Path JAR = Path.of("target", "continuum-0.1.0-SNAPSHOT.jar");

  private static int freePort() throws Exception {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  @Test
  void thePackagedApplicationBootsServesRequestsAndLogsStructuredJson() throws Exception {
    assertThat(JAR).as("the jar is built before integration tests run").exists();
    Path pem = Files.createTempFile("continuum-test-key", ".pem");
    Files.writeString(pem, TestTokens.publicKeyPem(), StandardCharsets.US_ASCII);
    int port = freePort();
    String url = TestDatabase.jdbcUrl();

    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-jar");
    command.add(JAR.toAbsolutePath().toString());
    command.addAll(
        List.of(
            "--server.port=" + port,
            "--spring.main.banner-mode=off",
            "--logging.structured.format.console=logstash",
            "--spring.flyway.url=" + url,
            "--spring.flyway.user=continuum_owner",
            "--spring.flyway.password=" + TestDatabase.OWNER_PASSWORD,
            "--continuum.database.app.url=" + url,
            "--continuum.database.app.username=continuum_app",
            "--continuum.database.app.password=" + TestDatabase.APP_PASSWORD,
            "--continuum.database.worker.url=" + url,
            "--continuum.database.worker.username=continuum_worker",
            "--continuum.database.worker.password=" + TestDatabase.WORKER_PASSWORD,
            "--continuum.database.payload.url=" + url,
            "--continuum.database.payload.username=continuum_payload",
            "--continuum.database.payload.password=" + TestDatabase.PAYLOAD_PASSWORD,
            "--spring.security.oauth2.resourceserver.jwt.public-key-location=file:"
                + pem.toAbsolutePath().toString().replace('\\', '/'),
            "--continuum.outbox.worker-enabled=true",
            // Record signing (V027) needs a key; a fresh one per run.
            "--continuum.secrets.refs.trustsigning[0].version=1",
            "--continuum.secrets.refs.trustsigning[0].value="
                + java.util.Base64.getEncoder()
                    .encodeToString(
                        com.continuum.platform.secret.EcKeys.generate()
                            .getPrivate()
                            .getEncoded())));

    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    List<String> output = new CopyOnWriteArrayList<>();
    Thread reader =
        new Thread(
            () -> {
              try (BufferedReader r =
                  new BufferedReader(
                      new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                  output.add(line);
                }
              } catch (Exception ignored) {
                // the process ended
              }
            });
    reader.setDaemon(true);
    reader.start();

    String adminToken;
    String correlation = "jar-corr-1";
    TenantFixture tenant;
    try {
      TestApi api = new TestApi(port);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(150);
      boolean ready = false;
      while (System.nanoTime() < deadline) {
        if (!process.isAlive()) {
          throw new AssertionError("the application exited early:\n" + String.join("\n", output));
        }
        try {
          Response r = api.get(null, "/actuator/health/readiness");
          if (r.status() == 200 && r.body().contains("UP")) {
            ready = true;
            break;
          }
        } catch (RuntimeException notYet) {
          // not listening yet
        }
        Thread.sleep(500);
      }
      assertThat(ready).as("readiness became UP:\n" + String.join("\n", output)).isTrue();

      // The application migrated its own schema; now provision a tenant as an operator would.
      tenant = TenantFixture.provision("jar");
      adminToken = tenant.tokenFor(tenant.adminSubject());

      assertThat(api.get(null, "/api/v1/actors").status()).isEqualTo(401);
      Response ok =
          api.getWithHeaders(adminToken, "/api/v1/actors", "X-Correlation-Id", correlation);
      assertThat(ok.status()).isEqualTo(200);
      assertThat(ok.header("X-Correlation-Id")).isEqualTo(correlation);
      assertThat(ok.body()).contains(tenant.adminSubject());
      assertThat(api.get(null, "/v3/api-docs").status())
          .as("API docs are private unless explicitly enabled")
          .isEqualTo(401);
      Thread.sleep(500);
    } finally {
      process.destroy();
      process.waitFor(30, TimeUnit.SECONDS);
      reader.join(5_000);
      Files.deleteIfExists(pem);
    }

    List<String> lines = output.stream().filter(l -> !l.isBlank()).toList();
    assertThat(lines).as("the application wrote logs").isNotEmpty();
    List<String> notJson =
        lines.stream().filter(l -> !(l.startsWith("{") && l.endsWith("}"))).toList();
    assertThat(notJson).as("every log line is one JSON object").isEmpty();

    assertThat(lines).anyMatch(l -> l.contains("\"message\":\"Started ContinuumApplication"));
    String completed =
        lines.stream()
            .filter(l -> l.contains("request completed method=GET path=/api/v1/actors status=200"))
            .findFirst()
            .orElseThrow(
                () ->
                    new AssertionError(
                        "no request-completed line in:\n" + String.join("\n", lines)));
    assertThat(completed).contains("\"correlationId\":\"" + correlation + "\"");
    assertThat(completed).contains("\"tenantId\":\"" + tenant.id() + "\"");
    assertThat(completed).contains("\"actorId\":\"");
    assertThat(completed).contains("\"level\":\"INFO\"");
    assertThat(lines)
        .anyMatch(
            l -> l.contains("request rejected status=401") && l.contains("\"level\":\"WARN\""));

    assertThat(String.join("\n", lines))
        .as("no token or password in the process output")
        .doesNotContain(adminToken)
        .doesNotContain("Bearer ")
        .doesNotContain(TestDatabase.APP_PASSWORD)
        .doesNotContain(TestDatabase.OWNER_PASSWORD)
        .doesNotContain(TestDatabase.WORKER_PASSWORD)
        .doesNotContain(TestDatabase.PAYLOAD_PASSWORD);
  }
}
