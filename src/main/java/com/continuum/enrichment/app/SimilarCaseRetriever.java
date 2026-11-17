package com.continuum.enrichment.app;

import com.continuum.enrichment.domain.SimilarityScorer;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.investigation.app.InvestigationReadService;
import com.continuum.platform.actor.CommandContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Structured similar-case retrieval (section 7.3): earlier findings of the same rule in the same
 * tenant, scored deterministically, with how their investigations went. No model, no embedding, no
 * free text.
 */
@Component
public class SimilarCaseRetriever {

  /** Bindings whose entities are governance objects (controls, obligations, risks). */
  static final Set<String> GRC_BINDINGS = Set.of("controls", "obligations", "risks");

  static final int CANDIDATE_LIMIT = 200;

  public record Case(
      UUID findingId,
      String ruleKey,
      String findingType,
      String severity,
      String assessment,
      Instant recordedAt,
      int score,
      List<String> matchedFeatures,
      Optional<InvestigationReadService.CaseOutcome> investigation) {}

  private final FindingQueryService findings;
  private final InvestigationReadService investigations;

  public SimilarCaseRetriever(
      FindingQueryService findings, InvestigationReadService investigations) {
    this.findings = findings;
    this.investigations = investigations;
  }

  public List<Case> retrieve(
      CommandContext ctx,
      FindingQueryService.FindingSummary subject,
      FindingQueryService.VersionView version,
      Instant now) {
    SimilarityScorer.Features subjectFeatures =
        features(subject.findingId(), subject.findingType(), version, subject.createdAt());
    List<FindingQueryService.CaseCandidate> candidates =
        findings.recentOfRuleWithinCommand(ctx, subject.ruleKey(), CANDIDATE_LIMIT);
    List<SimilarityScorer.Features> pool = new ArrayList<>();
    Map<UUID, FindingQueryService.CaseCandidate> byId = new java.util.HashMap<>();
    for (FindingQueryService.CaseCandidate c : candidates) {
      // The subject's own episode chain (same rule, same root entity) is not a precedent, and
      // neither is a finding recorded after the subject (reviewer finding D11): a precedent is an
      // earlier case, even when the subject is enriched again later.
      if (c.findingId().equals(subject.findingId())
          || (c.rootEntityId() != null && c.rootEntityId().equals(subject.rootEntityId()))
          || !c.createdAt().isBefore(subject.createdAt())) {
        continue;
      }
      pool.add(features(c.findingId(), c.findingType(), c.latest(), c.createdAt()));
      byId.put(c.findingId(), c);
    }
    List<Case> out = new ArrayList<>();
    for (SimilarityScorer.Scored s : SimilarityScorer.top(subjectFeatures, pool, now)) {
      FindingQueryService.CaseCandidate c = byId.get(s.findingId());
      out.add(
          new Case(
              c.findingId(),
              c.ruleKey(),
              c.findingType(),
              c.latest().severity(),
              c.latest().assessment(),
              c.createdAt(),
              s.score(),
              s.matchedFeatures(),
              investigations.caseOfFindingWithinCommand(ctx, c.findingId())));
    }
    return out;
  }

  static SimilarityScorer.Features features(
      UUID findingId,
      String findingType,
      FindingQueryService.VersionView version,
      Instant recordedAt) {
    JsonNode bindings = version.detail().path("bindings");
    Set<String> kinds = new LinkedHashSet<>();
    Set<UUID> grc = new HashSet<>();
    for (String name : bindings.propertyNames()) {
      JsonNode ids = bindings.get(name);
      if (ids.isArray() && !ids.isEmpty()) {
        kinds.add(name);
        if (GRC_BINDINGS.contains(name)) {
          ids.forEach(i -> grc.add(UUID.fromString(i.asString())));
        }
      }
    }
    return new SimilarityScorer.Features(
        findingId,
        findingType,
        kinds.stream().collect(Collectors.toUnmodifiableSet()),
        Set.copyOf(grc),
        version.severity(),
        recordedAt);
  }
}
