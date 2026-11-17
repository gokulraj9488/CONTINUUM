package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.FakeIdentityProvider;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestTokens;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The packaged application run with the real production profile, which takes its issuer and
 * audience from the environment. Proves, in a separate process: a deployment without an audience
 * (or with a blank one) refuses to start, and a deployment with one accepts only tokens for that
 * audience. The identity provider is a local stand-in serving discovery and keys.
 */
class ProductionAudienceJarIT {

  private static final Path JAR = Path.of("target", "continuum-0.1.0-SNAPSHOT.jar");
  private static final String AUDIENCE = "continuum-api";

  /** A random 256-bit key for the production profile's mandatory payload encryption key. */
  private static String payloadKey() {
    byte[] key = new byte[32];
    new java.security.SecureRandom().nextBytes(key);
    return java.util.Base64.getEncoder().encodeToString(key);
  }

  private static int freePort() throws Exception {
    try (ServerSocket s = new ServerSocket(0)) {
      return s.getLocalPort();
    }
  }

  private static Process start(int port, String issuer, String audienceArg, List<String> output)
      throws Exception {
    assertThat(JAR).as("the jar is built before integration tests run").exists();
    String url = TestDatabase.jdbcUrl();
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-jar");
    command.add(JAR.toAbsolutePath().toString());
    command.addAll(
        List.of(
            "--spring.profiles.active=prod",
            "--server.port=" + port,
            "--spring.main.banner-mode=off",
            "--CONTINUUM_DB_URL=" + url,
            "--CONTINUUM_DB_OWNER_USER=continuum_owner",
            "--CONTINUUM_DB_OWNER_PASSWORD=" + TestDatabase.OWNER_PASSWORD,
            "--CONTINUUM_DB_APP_USER=continuum_app",
            "--CONTINUUM_DB_APP_PASSWORD=" + TestDatabase.APP_PASSWORD,
            "--CONTINUUM_DB_WORKER_USER=continuum_worker",
            "--CONTINUUM_DB_WORKER_PASSWORD=" + TestDatabase.WORKER_PASSWORD,
            "--CONTINUUM_DB_PAYLOAD_USER=continuum_payload",
            "--CONTINUUM_DB_PAYLOAD_PASSWORD=" + TestDatabase.PAYLOAD_PASSWORD,
            "--CONTINUUM_OIDC_ISSUER_URI=" + issuer,
            "--continuum.secrets.refs.payload-default[0].version=1",
            "--continuum.secrets.refs.payload-default[0].value=" + payloadKey(),
            "--continuum.outbox.worker-enabled=false",
            "--continuum.secrets.refs.trustsigning[0].version=1",
            "--continuum.secrets.refs.trustsigning[0].value="
                + java.util.Base64.getEncoder()
                    .encodeToString(
                        com.continuum.platform.secret.EcKeys.generate()
                            .getPrivate()
                            .getEncoded())));
    if (audienceArg != null) {
      command.add("--CONTINUUM_OIDC_AUDIENCE=" + audienceArg);
    }
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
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
    return process;
  }

  private static void assertRefusesToStart(String audienceArg) throws Exception {
    List<String> output = new CopyOnWriteArrayList<>();
    try (FakeIdentityProvider idp = new FakeIdentityProvider()) {
      Process process = start(freePort(), idp.issuer(), audienceArg, output);
      try {
        assertThat(process.waitFor(150, TimeUnit.SECONDS))
            .as("the application exited instead of starting:\n" + String.join("\n", output))
            .isTrue();
        assertThat(process.exitValue()).isNotZero();
        Thread.sleep(500);
        assertThat(String.join("\n", output)).contains("CONTINUUM_OIDC_AUDIENCE");
      } finally {
        process.destroyForcibly();
      }
    }
  }

  @Test
  void productionRefusesToStartWithoutAnAudience() throws Exception {
    assertRefusesToStart(null);
  }

  @Test
  void productionRefusesToStartWithABlankAudience() throws Exception {
    assertRefusesToStart("");
  }

  @Test
  void productionAcceptsTheConfiguredAudienceAndRejectsAnyOther() throws Exception {
    List<String> output = new CopyOnWriteArrayList<>();
    int port = freePort();
    try (FakeIdentityProvider idp = new FakeIdentityProvider()) {
      Process process = start(port, idp.issuer(), AUDIENCE, output);
      try {
        TestApi api = new TestApi(port);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(150);
        boolean ready = false;
        while (System.nanoTime() < deadline) {
          if (!process.isAlive()) {
            throw new AssertionError("exited early:\n" + String.join("\n", output));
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
        assertThat(ready).as("ready:\n" + String.join("\n", output)).isTrue();

        // A tenant whose registered issuer is the stand-in identity provider's address.
        TenantFixture tenant = TenantFixture.provision("aud", idp.issuer());
        String admin = tenant.adminSubject();
        String good = TestTokens.tokenWithAudience(idp.issuer(), tenant.claim(), admin, AUDIENCE);
        String otherAudience =
            TestTokens.tokenWithAudience(idp.issuer(), tenant.claim(), admin, "another-api");
        String noAudience = TestTokens.token(idp.issuer(), tenant.claim(), admin);
        String wrongIssuer =
            TestTokens.tokenWithAudience("https://other.example", tenant.claim(), admin, AUDIENCE);

        assertThat(api.get(good, "/api/v1/actors").status()).isEqualTo(200);
        assertThat(api.get(otherAudience, "/api/v1/actors").status()).isEqualTo(401);
        assertThat(api.get(noAudience, "/api/v1/actors").status()).isEqualTo(401);
        assertThat(api.get(wrongIssuer, "/api/v1/actors").status()).isEqualTo(401);
      } finally {
        process.destroyForcibly();
      }
    }
  }
}
