package com.continuum.memory.resolution;

import com.continuum.memory.resolution.MatchClassifier.Candidate;
import com.continuum.memory.resolution.MatchClassifier.Classification;
import com.continuum.memory.resolution.MatchClassifier.Match;
import com.continuum.memory.resolution.MatchClassifier.Rule;
import com.continuum.memory.resolution.ResolutionRepository.KeyKind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Resolves source references to entities inside a command that is already running. Resolution
 * links; it never merges. Only an EXACT match on a source-issued identifier creates a link without
 * a human; every other outcome is recorded as a proposal and waits for a decision.
 */
@Service
public class EntityResolutionService {

  /** The outcome of looking for the holder of an account. */
  public record HolderResolution(
      Classification classification, UUID holderEntityId, UUID resolutionId) {}

  private final ResolutionRepository repository;

  public EntityResolutionService(ResolutionRepository repository) {
    this.repository = repository;
  }

  private static String sourceRefKey(String sourceKey, String ref) {
    return sourceKey + "/" + ref;
  }

  /** The entity a source record is already bound to, if any (an exact, source-issued key). */
  public Optional<UUID> findBySourceRef(String sourceKey, String ref, String entityType) {
    List<UUID> ids =
        repository.entitiesForKey(KeyKind.SOURCE_REF, sourceRefKey(sourceKey, ref), entityType);
    return ids.size() == 1 ? Optional.of(ids.get(0)) : Optional.empty();
  }

  public void bindSourceRef(
      String sourceKey, String ref, UUID entityId, String entityType, Instant now, UUID commandId) {
    repository.registerKey(
        KeyKind.SOURCE_REF,
        sourceRefKey(sourceKey, ref),
        sourceKey,
        entityId,
        entityType,
        now,
        commandId);
  }

  /** Registers the keys other sources can later match a person on. */
  public void registerPersonKeys(
      UUID personId,
      String sourceKey,
      String employeeId,
      String email,
      String displayName,
      Instant now,
      UUID commandId) {
    if (employeeId != null) {
      repository.registerKey(
          KeyKind.EMPLOYEE_ID, employeeId, sourceKey, personId, "PERSON", now, commandId);
    }
    if (email != null) {
      repository.registerKey(KeyKind.EMAIL, email, sourceKey, personId, "PERSON", now, commandId);
    }
    if (displayName != null) {
      repository.registerKey(
          KeyKind.NAME, displayName, sourceKey, personId, "PERSON", now, commandId);
    }
  }

  /**
   * Finds the person who holds an account. Records every candidate considered. Returns the holder
   * only for an EXACT match; STRONG, WEAK and AMBIGUOUS outcomes become review items.
   */
  public Optional<HolderResolution> resolveHolder(
      UUID accountId,
      String sourceKey,
      UUID eventId,
      String employeeId,
      String email,
      String displayName,
      Instant now,
      UUID commandId) {
    List<String> attributes = new ArrayList<>();
    List<Candidate> candidates = new ArrayList<>();
    if (employeeId != null) {
      attributes.add("employeeId");
      repository
          .entitiesForKey(KeyKind.EMPLOYEE_ID, employeeId, "PERSON")
          .forEach(id -> candidates.add(new Candidate(id, Rule.EMPLOYEE_ID)));
    }
    if (email != null) {
      attributes.add("email");
      repository
          .entitiesForKey(KeyKind.EMAIL, email, "PERSON")
          .forEach(id -> candidates.add(new Candidate(id, Rule.EMAIL)));
    }
    if (displayName != null) {
      attributes.add("displayName");
      repository
          .entitiesForKey(KeyKind.NAME, displayName, "PERSON")
          .forEach(id -> candidates.add(new Candidate(id, Rule.NAME)));
    }
    if (attributes.isEmpty()) {
      return Optional.empty();
    }
    Match match = MatchClassifier.classify(candidates);
    UUID resolutionId = UUID.randomUUID();
    if (match.classification() == Classification.NONE) {
      repository.insertMatch(
          resolutionId,
          eventId,
          sourceKey,
          accountId,
          null,
          "PERSON",
          "holds",
          "R-RES-NONE",
          MatchClassifier.RULE_VERSION,
          0,
          "NONE",
          attributes,
          now,
          commandId);
      return Optional.of(new HolderResolution(Classification.NONE, null, resolutionId));
    }
    for (UUID candidate : match.candidates()) {
      repository.insertMatch(
          resolutionId,
          eventId,
          sourceKey,
          accountId,
          candidate,
          "PERSON",
          "holds",
          match.rule().key(),
          MatchClassifier.RULE_VERSION,
          match.score(),
          match.classification().name(),
          attributes,
          now,
          commandId);
    }
    return Optional.of(
        new HolderResolution(
            match.classification(),
            match.mayLinkAutomatically() ? match.entityId() : null,
            resolutionId));
  }

  /** How many proposals about this entity awaited a human decision at the given known time. */
  public int pendingReviewCount(UUID subjectEntityId, Instant knownAt) {
    return repository.pendingReviewCountFor(subjectEntityId, knownAt);
  }
}
