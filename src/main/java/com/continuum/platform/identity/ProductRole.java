package com.continuum.platform.identity;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The product roles. Platform Administrator is an account flag (it creates organisations and
 * approves AI models; it reads no tenant data). The six below are BUNDLES of the existing policy
 * roles: granting a product role grants exactly its bundle, so policy-as-data and separation of
 * duties are unchanged (an approver still cannot approve their own request).
 */
public enum ProductRole {
  ORGANISATION_OWNER(
      "Organisation owner",
      List.of("tenant_admin", "integration_admin", "privacy_admin", "approver", "risk_acceptor")),
  ORGANISATION_ADMIN("Organisation administrator", List.of("tenant_admin", "integration_admin")),
  GRC_MANAGER("GRC manager", List.of("analyst", "approver", "risk_acceptor", "verifier")),
  RISK_ANALYST("Risk analyst", List.of("analyst")),
  INVESTIGATOR("Investigator", List.of("analyst", "action_owner", "verifier")),
  AUDITOR("Auditor (read-only reviewer)", List.of("auditor_readonly"));

  private final String label;
  private final List<String> policyRoles;

  ProductRole(String label, List<String> policyRoles) {
    this.label = label;
    this.policyRoles = policyRoles;
  }

  public String label() {
    return label;
  }

  public Set<String> policyRoles() {
    return new TreeSet<>(policyRoles);
  }
}
