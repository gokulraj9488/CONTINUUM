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
  ERASURE_EXECUTE("memory.erasure.execute");

  private final String code;

  Action(String code) {
    this.code = code;
  }

  public String code() {
    return code;
  }
}
