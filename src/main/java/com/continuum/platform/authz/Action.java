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
  POLICY_ROLLOUT_AUDIT("platform.policy.rollout.audit");

  private final String code;

  Action(String code) {
    this.code = code;
  }

  public String code() {
    return code;
  }
}
