package com.continuum.platform.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Three pools with three different database roles (SEC-10, SEC-24, ADR-012):
 *
 * <ul>
 *   <li>the application pool connects as {@code continuum_app}: not the owner, not a superuser, no
 *       BYPASSRLS;
 *   <li>the worker pool connects as {@code continuum_worker} and can only claim outbox rows;
 *   <li>the payload pool connects as {@code continuum_payload} and can only read encrypted raw
 *       payloads. The application role can insert a payload and cannot read one, so code running on
 *       the application connection (rule evaluation included) is refused by the database.
 * </ul>
 *
 * Schema migrations run through Flyway with a third (owner) credential configured under {@code
 * spring.flyway}; that credential is never used for queries.
 */
@Configuration
public class DataSourceConfig {

  @Bean
  @Primary
  public DataSource appDataSource(ContinuumProperties properties) {
    return pool("continuum-app", properties.database().app());
  }

  @Bean
  @Qualifier("workerDataSource")
  public DataSource workerDataSource(ContinuumProperties properties) {
    return pool("continuum-worker", properties.database().worker());
  }

  @Bean
  @Qualifier("payloadDataSource")
  public DataSource payloadDataSource(ContinuumProperties properties) {
    return pool("continuum-payload", properties.database().payload());
  }

  @Bean
  @Qualifier("payloadJdbcClient")
  public JdbcClient payloadJdbcClient(
      @Qualifier("payloadDataSource") DataSource payloadDataSource) {
    return JdbcClient.create(payloadDataSource);
  }

  @Bean
  @Primary
  public PlatformTransactionManager transactionManager(DataSource appDataSource) {
    return new DataSourceTransactionManager(appDataSource);
  }

  @Bean
  @Primary
  public JdbcClient jdbcClient(DataSource appDataSource) {
    return JdbcClient.create(appDataSource);
  }

  @Bean
  @Qualifier("workerJdbcClient")
  public JdbcClient workerJdbcClient(@Qualifier("workerDataSource") DataSource workerDataSource) {
    return JdbcClient.create(workerDataSource);
  }

  @Bean
  @ConditionalOnMissingBean
  public Clock clock() {
    return Clock.systemUTC();
  }

  private static HikariDataSource pool(String name, ContinuumProperties.Connection c) {
    HikariConfig config = new HikariConfig();
    config.setPoolName(name);
    config.setJdbcUrl(c.url());
    config.setUsername(c.username());
    config.setPassword(c.password());
    config.setMaximumPoolSize(c.maximumPoolSize());
    // Open connections on demand: a pool sized for parallel work does not hold them all idle.
    config.setMinimumIdle(Math.min(2, c.maximumPoolSize()));
    config.setIdleTimeout(60_000);
    config.setAutoCommit(true);
    // Fail fast at startup when the database is unreachable or the credentials are wrong.
    config.setInitializationFailTimeout(10_000);
    config.setConnectionTimeout(10_000);
    return new HikariDataSource(config);
  }
}
