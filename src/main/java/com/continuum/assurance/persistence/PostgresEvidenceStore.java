package com.continuum.assurance.persistence;

import com.continuum.platform.tenancy.TenantContext;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sealed evidence in {@code assurance.evidence_content}.
 *
 * <p>Writes use the application connection (inside the command's transaction; the application role
 * may INSERT but not SELECT the table). Reads use the restricted payload connection, a database
 * role that can read sealed evidence and encrypted raw events and nothing else, under the same
 * tenant setting and row-level security as every other read.
 */
@Component
public final class PostgresEvidenceStore implements EvidenceStore {

  private final JdbcClient app;
  private final JdbcClient payload;
  private final TransactionTemplate readOnly;

  public PostgresEvidenceStore(
      JdbcClient app,
      @Qualifier("payloadDataSource") DataSource payloadDataSource,
      @Qualifier("payloadJdbcClient") JdbcClient payloadJdbc) {
    this.app = app;
    this.payload = payloadJdbc;
    this.readOnly = new TransactionTemplate(new DataSourceTransactionManager(payloadDataSource));
    this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readOnly.setReadOnly(true);
  }

  @Override
  public void put(UUID evidenceId, Sealed sealed) {
    app.sql(
            """
            INSERT INTO assurance.evidence_content (tenant_id, evidence_id, sealed, key_ref)
            VALUES (:tenant, :id, :sealed, :keyRef)
            """)
        .param("tenant", TenantContext.require())
        .param("id", evidenceId)
        .param("sealed", sealed.bytes())
        .param("keyRef", sealed.keyRef())
        .update();
  }

  @Override
  public Optional<Sealed> get(UUID evidenceId) {
    UUID tenant = TenantContext.require();
    return readOnly.execute(
        status -> {
          payload
              .sql("SELECT set_config('app.tenant_id', :tenant, true)")
              .param("tenant", tenant.toString())
              .query((rs, i) -> rs.getString(1))
              .single();
          return payload
              .sql(
                  """
                  SELECT sealed, key_ref FROM assurance.evidence_content
                   WHERE tenant_id = :tenant AND evidence_id = :id
                  """)
              .param("tenant", tenant)
              .param("id", evidenceId)
              .query((rs, i) -> new Sealed(rs.getBytes("sealed"), rs.getString("key_ref")))
              .optional();
        });
  }
}
