package com.continuum.testsupport;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.UUID;

/** A tenant provisioned through the real provisioning function, as an operator would. */
public record TenantFixture(
    UUID id, String slug, String issuer, String claim, String adminSubject) {

  public static final String ISSUER = "https://idp.test.continuum";

  public String tokenFor(String subject) {
    return TestTokens.token(issuer, claim, subject);
  }

  public static TenantFixture provision(String prefix) {
    return provision(prefix, ISSUER);
  }

  /** Provisions a tenant registered against the given token issuer. */
  public static TenantFixture provision(String prefix, String issuer) {
    byte[] r = new byte[4];
    new SecureRandom().nextBytes(r);
    return provisionExact(prefix + "-" + HexFormat.of().formatHex(r), issuer);
  }

  /** Provisions a tenant with exactly this slug (a test that must name it in configuration). */
  public static TenantFixture provisionExact(String slug, String issuer) {
    String admin = "admin@" + slug;
    try (Connection c = TestDatabase.provisionerConnection();
        PreparedStatement ps =
            c.prepareStatement("select platform.provision_tenant(?,?,?,?,?,?)")) {
      ps.setString(1, slug);
      ps.setString(2, "Tenant " + slug);
      ps.setString(3, issuer);
      ps.setString(4, slug);
      ps.setString(5, admin);
      ps.setString(6, "Administrator");
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return new TenantFixture(rs.getObject(1, UUID.class), slug, issuer, slug, admin);
      }
    } catch (Exception e) {
      throw new IllegalStateException("Could not provision test tenant", e);
    }
  }
}
