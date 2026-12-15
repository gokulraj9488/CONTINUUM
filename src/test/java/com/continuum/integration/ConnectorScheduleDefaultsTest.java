package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.integration.app.ConnectorPollScheduler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * FR-C-08: the shipped configuration runs scheduled connector cycles; a zero interval is refused.
 */
class ConnectorScheduleDefaultsTest {

  @Test
  void theShippedConfigurationSchedulesConnectorCycles() {
    YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yml"));
    Properties p = yaml.getObject();
    assertThat(p).isNotNull();
    assertThat(p.getProperty("continuum.connectors.scheduled-polling")).isEqualTo("true");
    assertThat(p.getProperty("continuum.connectors.poll-interval")).isEqualTo("5m");
  }

  @Test
  void anEnabledSchedulerStartsWithTheApplicationAndANonPositiveIntervalIsRefused() {
    var meters = new SimpleMeterRegistry();
    assertThat(
            new ConnectorPollScheduler(null, meters, true, Duration.ofMinutes(5)).isAutoStartup())
        .isTrue();
    assertThat(
            new ConnectorPollScheduler(null, meters, false, Duration.ofMinutes(5)).isAutoStartup())
        .isFalse();
    assertThatThrownBy(() -> new ConnectorPollScheduler(null, meters, true, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
