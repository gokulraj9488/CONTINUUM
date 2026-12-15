package com.continuum.memory.persistence;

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
 * Sealed memory evidence bytes in {@code memory.evidence_content} (V038).
 *
 * <p>Writes use the application connection, inside the registering command's transaction (the
 * application role may INSERT but not SELECT the table). Reads use the restricted payload
 * connection, under the same tenant setting and row-level security as every other read. This class
 * only moves sealed bytes: sealing, opening and hash checks belong to the evidence service.
 */
@Component
public class EvidenceContentStore {

  /** A sealed blob and the key reference that sealed it. */
  public record Sealed(byte[] bytes, String keyRef) {}

  private final JdbcClient app;
  private final JdbcClient payload;
  private final TransactionTemplate readOnly;

  public EvidenceContentStore(
      JdbcClient app,
      @Qualifier("payloadDataSource") DataSource payloadDataSource,
      @Qualifier("payloadJdbcClient") JdbcClient payloadJdbc) {
    this.app = app;
    this.payload = payloadJdbc;
    this.readOnly = new TransactionTemplate(new DataSourceTransactionManager(payloadDataSource));
    this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readOnly.setReadOnly(true);
  }

  public void put(UUID evidenceId, Sealed sealed) {
    app.sql(
            """
            INSERT INTO memory.evidence_content (tenant_id, evidence_id, sealed, key_ref)
            VALUES (:tenant, :id, :sealed, :keyRef)
            """)
        .param("tenant", TenantContext.require())
        .param("id", evidenceId)
        .param("sealed", sealed.bytes())
        .param("keyRef", sealed.keyRef())
        .update();
  }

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
                  SELECT sealed, key_ref FROM memory.evidence_content
                   WHERE tenant_id = :tenant AND evidence_id = :id
                  """)
              .param("tenant", tenant)
              .param("id", evidenceId)
              .query((rs, i) -> new Sealed(rs.getBytes("sealed"), rs.getString("key_ref")))
              .optional();
        });
  }
}
