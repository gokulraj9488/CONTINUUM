package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.security.DatabaseSecurityVerifier;
import com.continuum.testsupport.IntegrationTest;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Migrations (V001 to V010) apply on real PostgreSQL and establish the privilege model the design
 * relies on.
 */
class MigrationAndPrivilegeIT extends IntegrationTest {

  @Autowired DatabaseSecurityVerifier verifier;

  @Test
  void allMigrationsAppliedSuccessfullyInOrder() throws Exception {
    List<String> versions = new ArrayList<>();
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "select version, success from platform.flyway_schema_history where version is not null order by installed_rank")) {
      while (rs.next()) {
        assertThat(rs.getBoolean("success")).as("migration %s", rs.getString("version")).isTrue();
        versions.add(rs.getString("version"));
      }
    }
    assertThat(versions)
        .containsExactly(
            "001", "002", "003", "004", "005", "006", "007", "008", "009", "010", "011", "012",
            "013", "014", "015", "016", "017", "018", "019", "020", "021", "022", "023", "024",
            "025", "026", "027", "028", "029", "030", "031", "032", "033", "034", "035", "036",
            "037", "038", "039", "040", "041", "042", "043", "044");
  }

  @Test
  void applicationRoleIsNeitherSuperuserNorBypassRlsNorOwner() {
    assertThat(verifier.verify()).isEmpty();
  }

  @Test
  void testsConnectAsTheNonOwnerNonSuperuserRole() throws Exception {
    try (Connection c = TestDatabase.appConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "select current_user, r.rolsuper, r.rolbypassrls from pg_roles r where r.rolname = current_user")) {
      rs.next();
      assertThat(rs.getString(1)).isEqualTo("continuum_app");
      assertThat(rs.getBoolean(2)).isFalse();
      assertThat(rs.getBoolean(3)).isFalse();
    }
  }
}
