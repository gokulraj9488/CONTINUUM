package com.continuum.intelligence.app;

import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import org.springframework.stereotype.Component;

/**
 * Change detection entry point for normalised events (replaced by the real trigger logic in WP5).
 */
@Component
public class EventNormalisedHandler implements OutboxHandler {
  @Override
  public String consumer() {
    return "intelligence.event-normalised";
  }

  @Override
  public String eventType() {
    return "integration.event.normalised";
  }

  @Override
  public String commandType() {
    return "intelligence.event.normalised";
  }

  @Override
  public Action requiredAction() {
    return Action.RULE_EVALUATE;
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope) {
    scope.detail("eventId", event.aggregateId());
  }
}
