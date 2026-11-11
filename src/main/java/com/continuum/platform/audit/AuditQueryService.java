package com.continuum.platform.audit;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.List;
import org.springframework.stereotype.Service;

/** Authorised, tenant-scoped, read-only access to the audit log and to chain verification. */
@Service
public class AuditQueryService {

  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final AuditService audit;

  public AuditQueryService(
      TenantTransactions transactions, AuthorisationService authorisation, AuditService audit) {
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.audit = audit;
  }

  public List<AuditRecordView> list(CommandContext ctx, long afterSequence, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AUDIT_READ);
          return audit.list(afterSequence, limit);
        });
  }

  public AuditVerificationResult verify(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AUDIT_VERIFY);
          return audit.verify();
        });
  }
}
