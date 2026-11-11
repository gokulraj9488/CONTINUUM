package com.continuum.testsupport;

import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.platform.tenancy.TenantContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test-only outbox handlers used to observe delivery and to inject failures. */
public final class TestOutboxHandlers {

  private TestOutboxHandlers() {}

  /**
   * Records every event it handles and the tenant context it ran under. Can fail once per aggregate
   * id.
   */
  public static final class Recording implements OutboxHandler {
    public static final String TYPE = "test.recording";
    public final List<OutboxEvent> handled = new CopyOnWriteArrayList<>();
    public final List<UUID> tenantSeenDuringHandling = new CopyOnWriteArrayList<>();
    public final Set<String> failOnceFor = ConcurrentHashMap.newKeySet();

    public void reset() {
      handled.clear();
      tenantSeenDuringHandling.clear();
      failOnceFor.clear();
    }

    @Override
    public String consumer() {
      return "test.recording";
    }

    @Override
    public String eventType() {
      return TYPE;
    }

    @Override
    public String commandType() {
      return "test.recording.handle";
    }

    @Override
    public Action requiredAction() {
      return Action.CONCLUSION_FLAG;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      if (failOnceFor.remove(event.aggregateId())) {
        throw new IllegalStateException("injected one-time failure");
      }
      handled.add(event);
      tenantSeenDuringHandling.add(TenantContext.require());
      scope.detail("handledCount", handled.size());
    }
  }

  /**
   * Always fails, with a message that contains a would-be secret, to prove error messages are never
   * stored.
   */
  public static final class Failing implements OutboxHandler {
    public static final String TYPE = "test.failing";
    public static final String SECRET = "ROW-VALUE-alice@example.com";

    @Override
    public String consumer() {
      return "test.failing";
    }

    @Override
    public String eventType() {
      return TYPE;
    }

    @Override
    public String commandType() {
      return "test.failing.handle";
    }

    @Override
    public Action requiredAction() {
      return Action.CONCLUSION_FLAG;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new IllegalStateException("could not process " + SECRET);
    }
  }
}
