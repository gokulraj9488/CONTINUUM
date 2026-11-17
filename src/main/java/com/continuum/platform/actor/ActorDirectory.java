package com.continuum.platform.actor;

import com.continuum.platform.actor.internal.ActorRepository;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Looks up the actor behind a validated token subject within a tenant (used by authentication). */
@Service
public class ActorDirectory {

  private final TenantTransactions transactions;
  private final ActorRepository repository;

  public ActorDirectory(TenantTransactions transactions, ActorRepository repository) {
    this.transactions = transactions;
    this.repository = repository;
  }

  public Optional<Actor> findBySubject(UUID tenantId, String subject) {
    return transactions.executeReadOnly(tenantId, () -> repository.findBySubject(subject));
  }

  /**
   * The actor behind a token subject, unless it is suspended (V026: the latest status event is
   * SUSPENDED). Authentication uses this, so a suspension takes effect on the next request.
   */
  public Optional<Actor> findActiveBySubject(UUID tenantId, String subject) {
    return transactions.executeReadOnly(
        tenantId,
        () -> repository.findBySubject(subject).filter(a -> !repository.isSuspended(a.id())));
  }
}
