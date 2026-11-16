package com.continuum.integration.connector.synthetic;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A scripted synthetic identity provider. Its own account table is the authoritative state that
 * read-back answers from, which is what lets a scenario create the situation read-back exists for:
 * the provider's state changes without an event ever reaching CONTINUUM.
 */
public final class SyntheticIdp extends SyntheticSource {

  private record Account(boolean enabled, boolean privileged) {}

  private final Map<String, Account> accounts = new HashMap<>();
  private final List<String> refs = new ArrayList<>();

  public SyntheticIdp(String sourceKey) {
    super(sourceKey);
  }

  public synchronized String createAccount(
      String accountRef,
      String login,
      String employeeId,
      boolean enabled,
      boolean privileged,
      Instant at) {
    accounts.put(accountRef, new Account(enabled, privileged));
    refs.add(accountRef);
    return emit(
        "identity.account.created",
        at,
        data(
            "accountRef",
            accountRef,
            "accountIdentifier",
            login,
            "effectiveAt",
            at.toString(),
            "enabled",
            enabled,
            "privileged",
            privileged,
            "employeeId",
            employeeId));
  }

  public synchronized String grant(String accountRef, String assetRef, Instant at) {
    return emit(
        "identity.account.entitlement_changed",
        at,
        data(
            "accountRef",
            accountRef,
            "assetRef",
            assetRef,
            "granted",
            true,
            "effectiveAt",
            at.toString()));
  }

  /** Disables the account and tells CONTINUUM, as a real provider's webhook would. */
  public synchronized String disable(String accountRef, Instant at) {
    accounts.computeIfPresent(accountRef, (k, a) -> new Account(false, a.privileged()));
    return emit(
        "identity.account.state_changed",
        at,
        data("accountRef", accountRef, "enabled", false, "effectiveAt", at.toString()));
  }

  /** Enables the account again and tells CONTINUUM, as a real provider's webhook would. */
  public synchronized String enable(String accountRef, Instant at) {
    accounts.computeIfPresent(accountRef, (k, a) -> new Account(true, a.privileged()));
    return emit(
        "identity.account.state_changed",
        at,
        data("accountRef", accountRef, "enabled", true, "effectiveAt", at.toString()));
  }

  /** Changes state at the provider without emitting any event: the case read-back exists for. */
  public synchronized void changeSilently(String accountRef, boolean enabled) {
    accounts.computeIfPresent(accountRef, (k, a) -> new Account(enabled, a.privileged()));
  }

  @Override
  public synchronized Optional<ReadbackResult> readBack(String entityType, String externalRef) {
    Account a = accounts.get(externalRef);
    if (a == null) {
      return Optional.empty();
    }
    return Optional.of(
        new ReadbackResult(
            clock().instant(), Map.of("enabled", a.enabled(), "privileged", a.privileged())));
  }

  @Override
  public synchronized List<String> readbackRefs() {
    return List.copyOf(refs);
  }
}
