package com.continuum.enrichment.app;

import com.continuum.enrichment.persistence.EnrichmentRepository;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.investigation.app.InvestigationReadService;
import com.continuum.investigation.app.InvestigationViews;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.FactView;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Whether an enrichment is potentially outdated (section 17), computed when it is read:
 *
 * <ul>
 *   <li>{@code FINDING_NEWER_VERSION}: its finding has a newer version (this also covers a flagged
 *       conclusion, because a flagged conclusion makes the finding record a new version);
 *   <li>{@code CITED_FACT_SUPERSEDED}: a fact it cites is no longer the effective fact for its
 *       entity and predicate;
 *   <li>{@code INVESTIGATION_CHANGED}: for a narrative, the investigation moved on since.
 * </ul>
 *
 * The cost is bounded by the number of cited facts (at most 12 statements times 8 citations).
 */
@Service
public class StalenessService {

  public record Staleness(boolean stale, List<String> reasons) {}

  private final FindingQueryService findings;
  private final InvestigationReadService investigations;
  private final MemoryQueryService memory;
  private final JsonMapper json;
  private final Clock clock;

  public StalenessService(
      FindingQueryService findings,
      InvestigationReadService investigations,
      MemoryQueryService memory,
      JsonMapper json,
      Clock clock) {
    this.findings = findings;
    this.investigations = investigations;
    this.memory = memory;
    this.json = json;
    this.clock = clock;
  }

  /** Inside a tenant transaction, as the reader. */
  public Staleness compute(
      CommandContext ctx, EnrichmentRepository.EnrichmentRow e, JsonNode packagedView) {
    List<String> reasons = new ArrayList<>();
    if ("FINDING".equals(e.subjectKind())) {
      int latest = findings.getWithinCommand(ctx, e.subjectId()).summary().version();
      if (latest > e.subjectVersion()) {
        reasons.add("FINDING_NEWER_VERSION");
      }
    } else if ("INVESTIGATION".equals(e.subjectKind())
        && investigationChanged(ctx, e.subjectId(), packagedView)) {
      reasons.add("INVESTIGATION_CHANGED");
    }
    // An assurance run never changes; whether it is still current is the run's own, separate
    // currency (assurance staleness), shown beside the explanation, not folded into it.
    if (citedFactsSuperseded(ctx, e)) {
      reasons.add("CITED_FACT_SUPERSEDED");
    }
    return new Staleness(!reasons.isEmpty(), List.copyOf(reasons));
  }

  /** True when a fact the enrichment cites is no longer effective for its entity and predicate. */
  public boolean citedFactsSuperseded(CommandContext ctx, EnrichmentRepository.EnrichmentRow e) {
    JsonNode content = json.readTree(e.contentJson());
    JsonNode resolved = content.path("resolved");
    Instant now = TimeSupport.now(clock);
    for (JsonNode s : content.path("statements")) {
      for (JsonNode c : s.path("citations")) {
        JsonNode r = resolved.path(c.asString(""));
        if (!"FACT".equals(r.path("type").asString("")) || !r.hasNonNull("entityId")) {
          continue;
        }
        UUID factId = UUID.fromString(r.path("id").asString());
        UUID entityId = UUID.fromString(r.path("entityId").asString());
        String predicate = r.path("predicate").asString("");
        java.util.Optional<FactView> cited = memory.factWithinCommand(ctx, factId);
        if (cited.isEmpty()) {
          return true;
        }
        PointInTimeView pit = memory.queryWithinCommand(ctx, entityId, now, now, false, predicate);
        if (!stillCurrent(pit, cited.get())) {
          PointInTimeView incoming =
              memory.queryWithinCommand(ctx, entityId, now, now, true, predicate);
          if (!stillCurrent(incoming, cited.get())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /**
   * A cited fact is still current when it is effective, corroborating or competing for its slot, or
   * when the effective fact of its slot says the same thing (a re-observation of the same value
   * supersedes the fact without changing what it meant: not a reason to call the enrichment
   * outdated). It is superseded when the effective fact of its slot says something else, or when
   * the slot has no effective fact any more.
   */
  private static boolean stillCurrent(PointInTimeView pit, FactView cited) {
    for (ResolvedEntry r : pit.entries()) {
      List<FactView> all = new ArrayList<>();
      if (r.effective() != null) {
        all.add(r.effective());
      }
      all.addAll(r.corroborating());
      all.addAll(r.competing());
      for (FactView f : all) {
        if (f.factId().equals(cited.factId())) {
          return true;
        }
      }
    }
    for (ResolvedEntry r : pit.entries()) {
      if (!r.predicate().equals(cited.predicate())) {
        continue;
      }
      boolean sameSlot =
          cited.objectEntityId() == null
              ? r.objectEntityId() == null
              : cited.objectEntityId().equals(r.objectEntityId());
      if (sameSlot
          && r.effective() != null
          && r.effective().signature().equals(cited.signature())) {
        return true;
      }
    }
    return false;
  }

  private boolean investigationChanged(CommandContext ctx, UUID investigationId, JsonNode view) {
    InvestigationViews.InvestigationView now =
        investigations.viewWithinCommand(ctx, investigationId);
    JsonNode packaged = view.path("investigation");
    if (!now.state().equals(packaged.path("state").asString(""))) {
      return true;
    }
    if (now.actions().size() != packaged.path("actions").size()
        || now.outcomes().size() != packaged.path("outcomes").size()
        || now.requirements().size() != packaged.path("requirements").size()) {
      return true;
    }
    int results = now.requirements().stream().mapToInt(r -> r.results().size()).sum();
    return results != packaged.path("results").size();
  }
}
