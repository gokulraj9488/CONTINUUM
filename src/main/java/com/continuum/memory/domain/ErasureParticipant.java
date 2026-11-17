package com.continuum.memory.domain;

import java.util.UUID;

/**
 * Another module's share of a personal-data erasure (SEC-72). {@link ErasureService} calls every
 * participant inside the erasure command's transaction, after the memory tables were cleared, so an
 * erasure is complete or not at all. A participant clears personal content it stores that the
 * erasure scope reaches, and returns how many records it cleared. The dependency points from the
 * participant's module to memory, never the other way.
 */
public interface ErasureParticipant {

  /** A short stable name, recorded in the audit details with the count. */
  String name();

  /** Clears what this module holds for the erasure request; returns the number of records. */
  int erase(UUID erasureRequestId);
}
