package com.continuum.intelligence.app;

import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import org.springframework.stereotype.Component;

/** Change detection entry point for new facts (replaced by the real trigger logic in WP5). */
@Component
public class FactRecordedHandler implements OutboxHandler {
  @Override
  public String consumer() {
    return "intelligence.fact-recorded";
  }

  @Override
  public String eventType() {
    return "memory.fact.recorded";
  }

  @Override
  public String commandType() {
    return "intelligence.fact.recorded";
  }

  @Override
  public Action requiredAction() {
    return Action.RULE_EVALUATE;
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope) {
    scope.detail("factId", event.aggregateId());
  }
}
