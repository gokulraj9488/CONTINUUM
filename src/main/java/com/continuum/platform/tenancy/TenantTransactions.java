package com.continuum.platform.tenancy;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The only place that opens tenant-scoped database transactions (SEC-12).
 *
 * <p>The first statement of every transaction sets {@code app.tenant_id} with {@code is_local =
 * true}, so PostgreSQL row-level security applies and the setting disappears when the transaction
 * ends. A pooled connection therefore cannot carry one tenant's context into the next transaction.
 * Nested tenant transactions are forbidden: a command runs in exactly one transaction for exactly
 * one tenant.
 */
@Component
public class TenantTransactions {

  private final JdbcClient jdbc;
  private final TransactionTemplate readWrite;
  private final TransactionTemplate readOnly;

  public TenantTransactions(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.readWrite = new TransactionTemplate(transactionManager);
    this.readWrite.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

    this.readOnly = new TransactionTemplate(transactionManager);
    this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readOnly.setReadOnly(true);
    // One consistent snapshot across all statements of a point-in-time read.
    this.readOnly.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  }

  public <T> T execute(UUID tenantId, Supplier<T> work) {
    return run(readWrite, tenantId, work);
  }

  public void executeVoid(UUID tenantId, Runnable work) {
    run(
        readWrite,
        tenantId,
        () -> {
          work.run();
          return null;
        });
  }

  public <T> T executeReadOnly(UUID tenantId, Supplier<T> work) {
    return run(readOnly, tenantId, work);
  }

  private <T> T run(TransactionTemplate template, UUID tenantId, Supplier<T> work) {
    if (tenantId == null) {
      throw new MissingTenantContextException();
    }
    if (TenantContext.isActive() || TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException(
          "Nested transactions are not allowed: a command runs in exactly one tenant transaction");
    }
    return template.execute(
        status -> {
          jdbc.sql("SELECT set_config('app.tenant_id', :tenant, true)")
              .param("tenant", tenantId.toString())
              .query((rs, i) -> rs.getString(1))
              .single();
          TenantContext.bind(tenantId);
          try {
            return work.get();
          } finally {
            TenantContext.clear();
          }
        });
  }
}
