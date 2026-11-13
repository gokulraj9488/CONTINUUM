package com.continuum.platform.authz;

import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records a policy rollout in the hash-chained audit log (P3-8, SR-19).
 *
 * <p>The rollout itself is a database function run by an operator ({@code
 * platform.roll_out_policy_template}); it publishes {@code platform.policy.rolled_out} in the same
 * transaction. This handler turns the event into an audited command by the tenant's internal system
 * actor, so the rollout is part of the tamper-evident chain: the rollout id, the versions, the
 * number of rules added, the operator and a hash of the reason (details hold identifiers, counts,
 * hashes and codes, never free text). The worker records the event as processed in the same
 * transaction, so redelivery adds nothing.
 */
@Component
public class PolicyRolloutAuditHandler implements OutboxHandler {

  public static final String EVENT_TYPE = "platform.policy.rolled_out";

  private final JsonMapper json;

  public PolicyRolloutAuditHandler(JsonMapper json) {
    this.json = json;
  }

  @Override
  public String consumer() {
    return "platform.policy-rollout-audit";
  }

  @Override
  public String eventType() {
    return EVENT_TYPE;
  }

  @Override
  public String commandType() {
    return "platform.policy.rollout.record";
  }

  @Override
  public Action requiredAction() {
    return Action.POLICY_ROLLOUT_AUDIT;
  }

  @Override
  @SuppressWarnings("unchecked")
  public void handle(OutboxEvent event, CommandScope scope) {
    Map<String, Object> p = json.readValue(event.payloadJson(), Map.class);
    scope
        .detail("rolloutId", p.get("rolloutId"))
        .detail("fromVersion", p.get("fromVersion"))
        .detail("toVersion", p.get("toVersion"))
        .detail("rulesAdded", p.get("rulesAdded"))
        .detail("performedBy", p.get("performedBy"))
        .detail("reasonSha256", p.get("reasonSha256"));
  }
}
