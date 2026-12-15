package com.continuum.platform.security;

import com.continuum.platform.config.ContinuumProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Verifies, at startup and on every readiness probe, that the database privilege model the whole
 * tenant isolation design depends on is actually in place for THIS application's connection:
 *
 * <ul>
 *   <li>the role is neither a superuser nor BYPASSRLS, and owns no tables (owners are exempt from
 *       RLS unless forced, and a misconfigured deployment using the owner or a superuser would
 *       silently disable isolation);
 *   <li>every table carrying {@code tenant_id}, and the tenant registry, has row-level security
 *       enabled AND forced;
 *   <li>the role holds no UPDATE, DELETE or TRUNCATE privilege on any table in the application
 *       schemas (append-only enforcement). Erasure and outbox delivery go through other roles;
 *   <li>the role cannot read raw event payloads (SEC-24, P3-AC-08): that privilege belongs to the
 *       payload role alone, which is verified in turn to be unprivileged apart from reading them.
 * </ul>
 *
 * With {@code continuum.startup.verify-database-roles=true} (the default) a violation stops the
 * application.
 */
@Component
@DependsOnDatabaseInitialization
public class DatabaseSecurityVerifier implements ApplicationRunner {

  private final JdbcClient jdbc;
  private final JdbcClient payloadJdbc;
  private final boolean enforce;

  public DatabaseSecurityVerifier(
      JdbcClient jdbc,
      @Qualifier("payloadJdbcClient") JdbcClient payloadJdbc,
      ContinuumProperties properties) {
    this.jdbc = jdbc;
    this.payloadJdbc = payloadJdbc;
    this.enforce = properties.startup().verifyDatabaseRoles();
  }

  /** Returns human-readable violations; an empty list means the privilege model holds. */
  public List<String> verify() {
    List<String> violations = new ArrayList<>();

    var role =
        jdbc.sql(
                "SELECT rolsuper, rolbypassrls, current_user AS name FROM pg_roles WHERE rolname = current_user")
            .query(
                (rs, i) -> new boolean[] {rs.getBoolean("rolsuper"), rs.getBoolean("rolbypassrls")})
            .single();
    if (role[0]) {
      violations.add("application database role is a superuser");
    }
    if (role[1]) {
      violations.add("application database role has BYPASSRLS");
    }

    long owned =
        jdbc.sql(
                """
                SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE n.nspname IN ('platform', 'memory', 'integration', 'intelligence', 'investigation', 'enrichment', 'trust', 'assurance') AND c.relkind IN ('r', 'p')
                   AND pg_get_userbyid(c.relowner) = current_user
                """)
            .query(Long.class)
            .single();
    if (owned > 0) {
      violations.add("application database role owns " + owned + " table(s)");
    }

    List<String> weak =
        jdbc.sql(
                """
                SELECT n.nspname || '.' || c.relname
                  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE n.nspname IN ('platform', 'memory', 'integration', 'intelligence', 'investigation', 'enrichment', 'trust', 'assurance') AND c.relkind IN ('r', 'p')
                   AND (c.relname = 'tenant'
                        OR EXISTS (SELECT 1 FROM pg_attribute a
                                    WHERE a.attrelid = c.oid AND a.attname = 'tenant_id' AND NOT a.attisdropped))
                   AND NOT (c.relrowsecurity AND c.relforcerowsecurity)
                 ORDER BY 1
                """)
            .query(String.class)
            .list();
    for (String table : weak) {
      violations.add("row-level security is not enabled and forced on " + table);
    }

    List<String> mutable =
        jdbc.sql(
                """
                SELECT n.nspname || '.' || c.relname
                  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE n.nspname IN ('platform', 'memory', 'integration', 'intelligence', 'investigation', 'enrichment', 'trust', 'assurance') AND c.relkind IN ('r', 'p')
                   AND (has_table_privilege(c.oid, 'UPDATE') OR has_table_privilege(c.oid, 'DELETE')
                        OR has_table_privilege(c.oid, 'TRUNCATE') OR has_any_column_privilege(c.oid, 'UPDATE'))
                 ORDER BY 1
                """)
            .query(String.class)
            .list();
    for (String table : mutable) {
      violations.add("application role can UPDATE, DELETE or TRUNCATE " + table);
    }

    Boolean readsPayloads =
        jdbc.sql(
                """
                SELECT to_regclass('integration.raw_payload') IS NOT NULL
                   AND (has_table_privilege(to_regclass('integration.raw_payload'), 'SELECT')
                        OR has_any_column_privilege(to_regclass('integration.raw_payload'), 'SELECT'))
                """)
            .query(Boolean.class)
            .single();
    if (Boolean.TRUE.equals(readsPayloads)) {
      violations.add("application role can read integration.raw_payload (raw payloads)");
    }
    // Sealed evidence bytes (V029, V038) are read on the payload connection only.
    for (String sealed : List.of("assurance.evidence_content", "memory.evidence_content")) {
      Boolean readsSealed =
          jdbc.sql(
                  """
                  SELECT CASE
                    WHEN NOT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = :s)
                      OR NOT has_schema_privilege(:s, 'USAGE') THEN false
                    ELSE to_regclass(:t) IS NOT NULL
                      AND (has_table_privilege(to_regclass(:t), 'SELECT')
                           OR has_any_column_privilege(to_regclass(:t), 'SELECT'))
                  END
                  """)
              .param("t", sealed)
              .param("s", sealed.substring(0, sealed.indexOf('.')))
              .query(Boolean.class)
              .single();
      if (Boolean.TRUE.equals(readsSealed)) {
        violations.add("application role can read " + sealed + " (sealed evidence)");
      }
    }
    // Product identity (V025): accounts and sessions are reachable by continuum_identity only.
    Boolean reachesIdentity =
        jdbc.sql(
                """
                SELECT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'identity')
                   AND has_schema_privilege('identity', 'USAGE')
                """)
            .query(Boolean.class)
            .single();
    if (Boolean.TRUE.equals(reachesIdentity)) {
      violations.add("application role can use the identity schema (accounts and sessions)");
    }
    violations.addAll(verifyPayloadRole());
    return violations;
  }

  /**
   * The payload connection's role may read encrypted payloads and do nothing else: not a superuser,
   * no BYPASSRLS, no owned tables, SELECT on integration.raw_payload and no privilege of any kind
   * on any other table of the application schemas.
   */
  private List<String> verifyPayloadRole() {
    List<String> violations = new ArrayList<>();
    var role =
        payloadJdbc
            .sql("SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = current_user")
            .query(
                (rs, i) -> new boolean[] {rs.getBoolean("rolsuper"), rs.getBoolean("rolbypassrls")})
            .single();
    if (role[0]) {
      violations.add("payload database role is a superuser");
    }
    if (role[1]) {
      violations.add("payload database role has BYPASSRLS");
    }
    List<String> extra =
        payloadJdbc
            .sql(
                """
                SELECT n.nspname || '.' || c.relname
                  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE n.nspname IN ('platform', 'memory', 'integration', 'intelligence', 'investigation', 'enrichment', 'trust', 'assurance')
                   AND c.relkind IN ('r', 'p')
                   AND (pg_get_userbyid(c.relowner) = current_user
                        OR (n.nspname || '.' || c.relname NOT IN ('integration.raw_payload', 'assurance.evidence_content', 'memory.evidence_content')
                            AND (has_any_column_privilege(c.oid, 'SELECT') OR has_any_column_privilege(c.oid, 'INSERT')
                                 OR has_any_column_privilege(c.oid, 'UPDATE') OR has_table_privilege(c.oid, 'DELETE')
                                 OR has_table_privilege(c.oid, 'TRUNCATE')))
                        OR (n.nspname || '.' || c.relname IN ('integration.raw_payload', 'assurance.evidence_content', 'memory.evidence_content')
                            AND (has_any_column_privilege(c.oid, 'INSERT') OR has_any_column_privilege(c.oid, 'UPDATE')
                                 OR has_table_privilege(c.oid, 'DELETE') OR has_table_privilege(c.oid, 'TRUNCATE'))))
                 ORDER BY 1
                """)
            .query(String.class)
            .list();
    for (String table : extra) {
      violations.add("payload role has more than read access to encrypted payloads: " + table);
    }
    return violations;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!enforce) {
      return;
    }
    List<String> violations = verify();
    if (!violations.isEmpty()) {
      throw new IllegalStateException(
          "Database security model violated; refusing to start: " + String.join("; ", violations));
    }
  }
}
