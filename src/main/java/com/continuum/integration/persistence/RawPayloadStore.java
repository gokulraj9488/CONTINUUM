package com.continuum.integration.persistence;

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
 * The only reader of {@code integration.raw_payload} (SEC-24, P3-AC-08).
 *
 * <p>It reads through its own connection pool, which connects as {@code continuum_payload}: a
 * database role that can read encrypted payloads and nothing else. The application role can insert
 * a payload (ingestion) but PostgreSQL refuses it a SELECT, so no other code, rule evaluation
 * included, can read one on the application connection. The read is a separate, short, read-only
 * transaction under the same tenant setting every other role uses, so row-level security limits it
 * to the caller's tenant.
 *
 * <p>Payloads are immutable once committed (insert-only table), so reading them on a second
 * connection cannot observe a different value than the caller's transaction would.
 *
 * <p>Residual limitation (documented in PHASE3_SECURITY_REVIEW): this is one JVM. An architecture
 * rule and a source scan forbid any class outside {@code integration} from using this class or the
 * payload pool, but a hostile change to that code would not be stopped by the database.
 */
@Component
public class RawPayloadStore {

  /** What is stored: ciphertext, its nonce and the key reference and version that sealed it. */
  public record Sealed(byte[] ciphertext, byte[] nonce, String keyRef, int keyVersion) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate readOnly;

  public RawPayloadStore(
      @Qualifier("payloadDataSource") DataSource payloadDataSource,
      @Qualifier("payloadJdbcClient") JdbcClient payloadJdbc) {
    this.jdbc = payloadJdbc;
    this.readOnly = new TransactionTemplate(new DataSourceTransactionManager(payloadDataSource));
    this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readOnly.setReadOnly(true);
  }

  /** The sealed payload of an event of the current tenant. */
  public Optional<Sealed> find(UUID eventId) {
    UUID tenant = TenantContext.require();
    return readOnly.execute(
        status -> {
          jdbc.sql("SELECT set_config('app.tenant_id', :tenant, true)")
              .param("tenant", tenant.toString())
              .query((rs, i) -> rs.getString(1))
              .single();
          return jdbc.sql(
                  """
                  SELECT payload_ciphertext, payload_nonce, key_ref, key_version
                    FROM integration.raw_payload
                   WHERE tenant_id = :tenant AND event_id = :event
                  """)
              .param("tenant", tenant)
              .param("event", eventId)
              .query(
                  (rs, i) ->
                      new Sealed(
                          rs.getBytes("payload_ciphertext"),
                          rs.getBytes("payload_nonce"),
                          rs.getString("key_ref"),
                          rs.getInt("key_version")))
              .optional();
        });
  }
}
