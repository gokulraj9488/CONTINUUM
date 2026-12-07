package com.continuum.assurance.source;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the Entra source. The HTTP client never follows redirects, so a token goes nowhere else.
 */
@Configuration
class SnapshotSourceConfig {

  @Bean
  Sleeper snapshotSourceSleeper() {
    return Thread::sleep;
  }

  @Bean
  SnapshotSource entraIdSnapshotSource(EntraProperties props, Sleeper sleeper, JsonMapper json) {
    HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(Math.max(1, props.requestTimeoutSeconds())))
            .build();
    return new EntraIdSnapshotSource(props, client, sleeper, json);
  }
}
