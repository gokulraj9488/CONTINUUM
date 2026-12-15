package com.continuum.platform.command;

import com.continuum.platform.audit.AuditOutcome;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Handed to a command body so it can contribute to the command's single audit record. The command
 * id also labels every row the command writes (facts, supersessions, entities), tying data back to
 * the audit log.
 *
 * <p>Details must be identifiers, counts, hashes and codes. Never put personal content here.
 */
public final class CommandScope {

  private final UUID commandId = UUID.randomUUID();
  private final Map<String, Object> details = new LinkedHashMap<>();
  private AuditOutcome outcome = AuditOutcome.SUCCESS;

  public UUID commandId() {
    return commandId;
  }

  public CommandScope detail(String key, Object value) {
    details.put(key, value);
    return this;
  }

  /**
   * Removes a detail. A command that runs many sub-steps (a file import) replaces their per-item
   * details with its own summary, so the audit record describes the command as a whole.
   */
  public CommandScope removeDetail(String key) {
    details.remove(key);
    return this;
  }

  /**
   * Marks the command as an ignored duplicate (or another non-failure outcome) before it returns.
   */
  public void outcome(AuditOutcome outcome) {
    this.outcome = outcome;
  }

  AuditOutcome outcome() {
    return outcome;
  }

  Map<String, Object> details() {
    return details;
  }
}
