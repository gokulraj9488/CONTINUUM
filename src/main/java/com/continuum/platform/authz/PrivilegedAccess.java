package com.continuum.platform.authz;

import com.continuum.platform.authz.internal.PolicyRepository;
import com.continuum.platform.authz.internal.PolicyRule;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * Whether an actor holds a privileged permission, which is what makes a second factor mandatory
 * (BUG-06). It reads the tenant's own active policy, so it follows custom roles and policy edits;
 * it is not a list of product roles.
 *
 * <p>The privileged set is the permissions that decide or administer: they approve or accept risk,
 * record an assurance review, change policy, members, integrations, credentials, AI settings,
 * retention or holds, or erase or purge data, attest that a fix worked, or read raw events or raw
 * enrichment payloads. Permissions that only read, author or investigate are not in it.
 * Investigators (attest) and auditors (raw reads) are therefore forced to enrol (see
 * docs/MFA_POLICY.md for the reasoning and what was deliberately left out).
 *
 * <p>Only ALLOW rules count and DENY rules are ignored: an ambiguous case over-requires a second
 * factor instead of under-requiring it.
 */
@Service
public class PrivilegedAccess {

  /** The one definition of "privileged permission". */
  public static final Set<String> PRIVILEGED_ACTIONS =
      Stream.of(
              Action.APPROVAL_DECIDE,
              Action.OUTCOME_RISK_ACCEPT,
              Action.ASSURANCE_REVIEW_RECORD,
              Action.TRUST_SIGN,
              Action.POLICY_MANAGE,
              Action.ORGANISATION_MANAGE,
              Action.MEMBER_MANAGE,
              Action.ACTOR_CREATE,
              Action.RULE_ACTIVATE,
              Action.WEBHOOK_MANAGE,
              Action.AI_POLICY_MANAGE,
              Action.AI_PROVIDER_MANAGE,
              Action.INTEGRATION_SOURCE_MANAGE,
              Action.CONNECTOR_CREDENTIAL_MANAGE,
              Action.ASSURANCE_SOURCE_MANAGE,
              Action.ASSURANCE_RETENTION_MANAGE,
              Action.ASSURANCE_EVIDENCE_HOLD,
              Action.ERASURE_EXECUTE,
              Action.ASSURANCE_SUBJECT_ERASE,
              Action.ASSURANCE_EVIDENCE_PURGE,
              Action.VERIFICATION_ATTEST,
              Action.INTEGRATION_RAWEVENT_READ,
              Action.ENRICHMENT_RAW_READ)
          .map(Action::code)
          .collect(Collectors.toUnmodifiableSet());

  private final TenantTransactions transactions;
  private final PolicyRepository policies;

  public PrivilegedAccess(TenantTransactions transactions, PolicyRepository policies) {
    this.transactions = transactions;
    this.policies = policies;
  }

  /** True when the actor holds any privileged permission in the tenant's active policy. */
  public boolean holds(UUID tenantId, UUID actorId) {
    return transactions.executeReadOnly(
        tenantId,
        () -> {
          Set<String> roles = policies.roles(actorId);
          if (roles.isEmpty()) {
            return false;
          }
          return policies.activePolicy().rules().stream()
              .filter(r -> r.effect() == PolicyRule.Effect.ALLOW)
              .filter(r -> PRIVILEGED_ACTIONS.contains(r.action()))
              .anyMatch(r -> "*".equals(r.role()) || roles.contains(r.role()));
        });
  }
}
