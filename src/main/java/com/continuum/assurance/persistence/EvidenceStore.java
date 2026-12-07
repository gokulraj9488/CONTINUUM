package com.continuum.assurance.persistence;

import java.util.Optional;
import java.util.UUID;

/**
 * Where sealed evidence bytes live. The only implementation today is PostgreSQL; the interface
 * exists so a later move to object storage changes one class. Implementations receive and return
 * <b>sealed</b> bytes only: sealing, opening and hash checks belong to the evidence service.
 */
public interface EvidenceStore {

  /** A sealed blob and the key reference that sealed it. */
  record Sealed(byte[] bytes, String keyRef) {}

  /** Stores a sealed blob inside the caller's current tenant transaction. */
  void put(UUID evidenceId, Sealed sealed);

  /** Reads a sealed blob of the current tenant on the restricted read connection. */
  Optional<Sealed> get(UUID evidenceId);
}
