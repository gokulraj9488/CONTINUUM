package com.continuum.platform.authz;

/** Every authorisable action. The code is the value stored in policy rules. */
public enum Action {
  ACTOR_CREATE("platform.actor.create"),
  ACTOR_READ("platform.actor.read"),
  OUTBOX_READ("platform.outbox.read"),
  AUDIT_READ("audit.read"),
  AUDIT_VERIFY("audit.verify"),
  ENTITY_CREATE("memory.entity.create"),
  ENTITY_READ("memory.entity.read"),
  FACT_WRITE("memory.fact.write"),
  FACT_READ("memory.fact.read"),
  EVIDENCE_REGISTER("memory.evidence.register"),
  EVIDENCE_READ("memory.evidence.read"),
  EVIDENCE_CONTENT_READ("memory.evidence.content.read"),
  CONCLUSION_READ("memory.conclusion.read"),
  CONCLUSION_FLAG("memory.conclusion.flag"),
  ERASURE_EXECUTE("memory.erasure.execute"),
  INTEGRATION_SOURCE_MANAGE("integration.source.manage"),
  INTEGRATION_SOURCE_READ("integration.source.read"),
  INTEGRATION_EVENT_INGEST("integration.event.ingest"),
  INTEGRATION_EVENT_READ("integration.event.read"),
  INTEGRATION_RAWEVENT_READ("integration.rawevent.read"),
  INTEGRATION_EVENT_PROCESS("integration.event.process"),
  INTEGRATION_READBACK("integration.readback"),
  MATCH_READ("memory.match.read"),
  MATCH_DECIDE("memory.match.decide"),
  RULE_READ("rule.read"),
  RULE_AUTHOR("rule.author"),
  RULE_ACTIVATE("rule.activate"),
  RULE_EVALUATE("rule.evaluate"),
  FINDING_READ("finding.read"),
  FINDING_WRITE("finding.write"),
  REPLAY_RUN("replay.run"),
  WEBHOOK_MANAGE("webhook.manage"),
  WEBHOOK_DELIVER("webhook.deliver"),
  INVESTIGATION_READ("investigation.read"),
  INVESTIGATION_CREATE("investigation.create"),
  INVESTIGATION_UPDATE("investigation.update"),
  INVESTIGATION_CLOSE("investigation.close"),
  INVESTIGATION_REOPEN("investigation.reopen"),
  INVESTIGATION_EXPORT("investigation.export"),
  INVESTIGATION_SYSTEM("investigation.system"),
  ACTION_REQUEST("action.request"),
  ACTION_UPDATE("action.update"),
  ACTION_CLAIM("action.claim"),
  APPROVAL_REQUEST("approval.request"),
  APPROVAL_DECIDE("approval.decide"),
  OUTCOME_RISK_ACCEPT("outcome.risk_accept"),
  VERIFICATION_DEFINE("verification.define"),
  VERIFICATION_RUN("verification.run"),
  VERIFICATION_ATTEST("verification.attest"),
  POLICY_READ("platform.policy.read"),
  /** FR-A-02: change what the tenant's human and custom roles may do (V039). */
  POLICY_MANAGE("platform.policy.manage"),
  POLICY_ROLLOUT_AUDIT("platform.policy.rollout.audit"),
  // Phase 5: AI enrichment (advisory). Only ENRICHMENT_SYSTEM and five reads are allowed to the AI
  // actor.
  ENRICHMENT_READ("enrichment.read"),
  ENRICHMENT_TRACE_READ("enrichment.trace.read"),
  ENRICHMENT_RAW_READ("enrichment.raw.read"),
  ENRICHMENT_REQUEST("enrichment.request"),
  ENRICHMENT_FEEDBACK("enrichment.feedback"),
  ENRICHMENT_SYSTEM("enrichment.system"),
  AI_POLICY_READ("ai.policy.read"),
  AI_POLICY_MANAGE("ai.policy.manage"),
  AI_BUDGET_READ("ai.budget.read"),
  // Product evolution (V026): organisation administration, AI providers, connector credentials and
  // cryptographic trust.
  ORGANISATION_READ("organisation.read"),
  ORGANISATION_MANAGE("organisation.manage"),
  MEMBER_READ("organisation.member.read"),
  MEMBER_MANAGE("organisation.member.manage"),
  AI_PROVIDER_READ("ai.provider.read"),
  AI_PROVIDER_MANAGE("ai.provider.manage"),
  CONNECTOR_CREDENTIAL_MANAGE("integration.credential.manage"),
  SIGNATURE_READ("trust.signature.read"),
  SIGNATURE_VERIFY("trust.signature.verify"),
  DECISION_RECORD_READ("trust.decision.read"),
  DECISION_RECORD_REPLAY("trust.decision.replay"),
  TRUST_SIGN("trust.sign"),
  // AP-2: independent assurance of privileged access reviews (V029).
  ASSURANCE_EVIDENCE_WRITE("assurance.evidence.write"),
  ASSURANCE_EVIDENCE_READ("assurance.evidence.read"),
  ASSURANCE_EVIDENCE_CONTENT_READ("assurance.evidence.content.read"),
  ASSURANCE_EVIDENCE_HOLD("assurance.evidence.hold"),
  ASSURANCE_EVIDENCE_PURGE("assurance.evidence.purge"),
  ASSURANCE_RETENTION_MANAGE("assurance.retention.manage"),
  ASSURANCE_SUBJECT_ERASE("assurance.subject.erase"),
  ASSURANCE_ERASURE_READ("assurance.erasure.read"),
  ASSURANCE_ASSESSMENT_SUBMIT("assurance.assessment.submit"),
  ASSURANCE_ASSESSMENT_READ("assurance.assessment.read"),
  ASSURANCE_SNAPSHOT_IMPORT("assurance.snapshot.import"),
  ASSURANCE_RUN_EXECUTE("assurance.run.execute"),
  ASSURANCE_RUN_READ("assurance.run.read"),
  ASSURANCE_RUN_REPLAY("assurance.run.replay"),
  ASSURANCE_REVIEW_RECORD("assurance.review.record"),
  ASSURANCE_INVESTIGATION_LINK("assurance.investigation.link"),
  ASSURANCE_SOURCE_MANAGE("assurance.source.manage"),
  ASSURANCE_SOURCE_SYNC("assurance.source.sync"),
  ASSURANCE_SOURCE_READ("assurance.source.read"),
  // Final product completion (V037, FR-I-14): investigation templates.
  INVESTIGATION_TEMPLATE_READ("investigation.template.read"),
  INVESTIGATION_TEMPLATE_MANAGE("investigation.template.manage"),
  // Unified demonstration (V043): persisted end-to-end scenario runs. Starting a run is further
  // limited to tenants the operator designates as synthetic showcase tenants.
  SCENARIO_READ("scenario.read"),
  SCENARIO_RUN("scenario.run");

  private final String code;

  Action(String code) {
    this.code = code;
  }

  public String code() {
    return code;
  }
}
