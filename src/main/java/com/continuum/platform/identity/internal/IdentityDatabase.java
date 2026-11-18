package com.continuum.platform.identity.internal;

import com.continuum.platform.identity.IdentityProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The identity schema's own connection pool, as the continuum_identity login. It is deliberately
 * not a DataSource bean: nothing else in the application can pick it up by type, and it can reach
 * nothing but the identity schema.
 */
@Component
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class IdentityDatabase implements AutoCloseable {

  private final HikariDataSource pool;
  private final JdbcClient jdbc;
  private final TransactionTemplate tx;

  public IdentityDatabase(IdentityProperties properties) {
    IdentityProperties.Database d = properties.database();
    if (d.url() == null || d.username() == null || d.password() == null) {
      throw new IllegalStateException(
          "continuum.identity.database url, username and password are required");
    }
    HikariConfig c = new HikariConfig();
    c.setPoolName("continuum-identity");
    c.setJdbcUrl(d.url());
    c.setUsername(d.username());
    c.setPassword(d.password());
    c.setMaximumPoolSize(d.maximumPoolSize());
    c.setMinimumIdle(1);
    c.setIdleTimeout(60_000);
    c.setConnectionTimeout(10_000);
    c.setInitializationFailTimeout(10_000);
    this.pool = new HikariDataSource(c);
    this.jdbc = JdbcClient.create(pool);
    this.tx = new TransactionTemplate(new DataSourceTransactionManager(pool));
    this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  public JdbcClient jdbc() {
    return jdbc;
  }

  public <T> T inTransaction(Supplier<T> work) {
    return tx.execute(status -> work.get());
  }

  @Override
  public void close() {
    pool.close();
  }
}
