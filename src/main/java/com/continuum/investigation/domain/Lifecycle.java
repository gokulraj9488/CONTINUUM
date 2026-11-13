package com.continuum.investigation.domain;

/** The closed vocabularies of the investigation module (DOMAIN_MODEL sections 3.3, 6 and 7). */
public final class Lifecycle {

  private Lifecycle() {}

  /** DOMAIN_MODEL 6: the investigation lifecycle. */
  public enum InvestigationState {
    PROPOSED,
    OPEN,
    INVESTIGATING,
    AWAITING_APPROVAL,
    AWAITING_ACTION,
    ACTION_CLAIMED,
    AWAITING_VERIFICATION,
    VERIFIED,
    CLOSED
  }

  /** The terminal classification of an investigation. */
  public enum OutcomeKind {
    RESOLVED_VERIFIED,
    RISK_ACCEPTED,
    FALSE_POSITIVE,
    DUPLICATE,
    SUPERSEDED,
    NOT_APPLICABLE
  }

  /** DOMAIN_MODEL 6.2: remediation action states. */
  public enum ActionState {
    REQUESTED,
    IN_PROGRESS,
    COMPLETED_CLAIMED,
    VERIFIED,
    VERIFICATION_FAILED,
    WITHDRAWN
  }

  /** How much an action matters; high and critical actions need an approval before work starts. */
  public enum Impact {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL;

    public boolean needsApproval() {
      return this == HIGH || this == CRITICAL;
    }
  }

  /** DOMAIN_MODEL 7: how a requirement is verified. */
  public enum VerificationMethod {
    CONNECTOR_READBACK,
    INDEPENDENT_ATTESTATION,
    DOCUMENT_EVIDENCE,
    EXTERNAL_ATTESTATION
  }

  /** DOMAIN_MODEL 7: who may supply verification evidence relative to the one who acted. */
  public enum IndependenceRule {
    SOURCE_NOT_CLAIMANT,
    SOURCE_IS_SYSTEM_OF_RECORD,
    TWO_PERSON,
    NONE
  }

  public enum ResultKind {
    VERIFIED,
    FAILED,
    INCONCLUSIVE
  }

  public enum ApprovalSubject {
    ACTION,
    OUTCOME,
    EXCEPTION
  }

  public enum Decision {
    APPROVED,
    REJECTED
  }
}
