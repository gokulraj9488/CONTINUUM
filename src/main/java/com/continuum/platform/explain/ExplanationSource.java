package com.continuum.platform.explain;

import com.continuum.platform.actor.CommandContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A read-only port through which the AI enrichment module can ask a domain module for the stored,
 * deterministic facts about one subject, without depending on that module (AP-3, ADR-033). The
 * module decides what may be disclosed: items carry short, enumerated or opaque values; any free
 * text that originates outside CONTINUUM is named in {@code untrusted} and is only sent to a model
 * if the tenant's policy allows it, and then only as delimited data.
 *
 * <p>The port is read-only by construction: it has no method that changes anything.
 */
public interface ExplanationSource {

  /** The subject kind this source serves, for example {@code ASSURANCE_RUN}. */
  String subjectKind();

  /**
   * Fails (not found, or not permitted) unless the person may read the subject themselves. Called
   * when an explanation is requested and whenever one is read, so an explanation never reveals more
   * than the person could read directly.
   */
  void requireReadable(CommandContext ctx, UUID subjectId);

  /**
   * The facts of one subject, read inside the caller's tenant transaction. It runs as the AI step's
   * own actor, which is deliberately denied the domain's actions, so it performs no authorisation
   * of its own: the request was authorised by {@link #requireReadable}. Empty when the subject does
   * not exist for the caller's tenant.
   */
  Optional<Explained> explain(CommandContext ctx, UUID subjectId);

  /**
   * @param key stable within the subject, for example {@code test:AR-04}; the model never sees it
   * @param type what the item is (VERDICT, TEST, CLAIM, FINDING, EVIDENCE, POPULATION, DECISION,
   *     CURRENCY, REPLAY, LIMITATION)
   * @param attributes short values: enumerations, counts, ids, opaque tokens, hashes
   * @param untrusted attribute names whose values come from outside systems or people
   */
  record Item(String key, String type, Map<String, String> attributes, Set<String> untrusted) {}

  record Explained(Instant recordedAt, String summary, List<Item> items) {}
}
