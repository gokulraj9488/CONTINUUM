package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.domain.EntityResolutionReviewFunction;
import com.continuum.intelligence.domain.EvaluationResult;
import com.continuum.intelligence.domain.EvaluationResult.Outcome;
import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.domain.RuleEvaluator;
import com.continuum.intelligence.domain.RuleFunction;
import com.continuum.intelligence.domain.RuleParser;
import com.continuum.intelligence.domain.Snapshot;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Cardinality;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.FactView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.ActorType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The evaluator is a pure function. These tests give it hand-built facts and check what it
 * concludes, what it cites, what it says it does not know, and that the answer never depends on the
 * order in which facts are listed.
 */
class RuleEvaluatorTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-03-10T12:00:00Z");
  private static final Instant RECORDED = Instant.parse("2026-03-10T11:00:00Z");

  private final RuleFunction review = new EntityResolutionReviewFunction();
  private final Map<String, RuleFunction> functions =
      Map.of("entity_resolution_review_required:1", review);
  private final RuleParser parser = new RuleParser(Set.of("entity_resolution_review_required:1"));

  private final UUID person = id(1);
  private final UUID acct1 = id(2);
  private final UUID acct2 = id(3);
  private final UUID asset = id(4);
  private final UUID control = id(5);
  private final UUID risk = id(6);
  private final UUID policy = id(7);
  private final UUID obligation = id(8);

  private static UUID id(int n) {
    return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
  }

  /** A fact store that answers like memory would, without supersession. */
  private static final class World implements Snapshot {
    final List<FactView> facts = new ArrayList<>();
    final Set<UUID> reviewing = new HashSet<>();
    private int counter = 100;

    FactView attr(UUID subject, String type, String predicate, String valueJson, Instant recorded) {
      FactView f =
          new FactView(
              id(counter++),
              FactKind.ATTRIBUTE,
              subject,
              type,
              predicate,
              null,
              null,
              valueJson,
              RECORDED.minus(Duration.ofDays(1)),
              null,
              recorded,
              Basis.OBSERVED,
              Confidence.CERTAIN,
              TimePrecision.INSTANT,
              "src",
              null,
              UUID.randomUUID(),
              ActorType.SYSTEM,
              "v1:r1",
              UUID.randomUUID(),
              false,
              Cardinality.ONE,
              null,
              null);
      facts.add(f);
      return f;
    }

    FactView rel(
        UUID subject, String subjectType, String predicate, UUID object, String objectType) {
      FactView f =
          new FactView(
              id(counter++),
              FactKind.RELATIONSHIP,
              subject,
              subjectType,
              predicate,
              object,
              objectType,
              null,
              RECORDED.minus(Duration.ofDays(1)),
              null,
              RECORDED,
              Basis.OBSERVED,
              Confidence.CERTAIN,
              TimePrecision.INSTANT,
              "src",
              null,
              UUID.randomUUID(),
              ActorType.SYSTEM,
              "v1:r1",
              UUID.randomUUID(),
              false,
              Cardinality.MANY,
              null,
              null);
      facts.add(f);
      return f;
    }

    @Override
    public List<ResolvedEntry> entries(UUID entityId, boolean incoming) {
      List<ResolvedEntry> out = new ArrayList<>();
      for (FactView f : facts) {
        boolean hit =
            incoming ? entityId.equals(f.objectEntityId()) : entityId.equals(f.subjectEntityId());
        if (hit) {
          out.add(
              new ResolvedEntry(
                  f.predicate(),
                  f.objectEntityId(),
                  ResolvedEntry.Status.RESOLVED,
                  f,
                  List.of(),
                  List.of(),
                  List.of()));
        }
      }
      return out;
    }

    @Override
    public int pendingReviews(UUID entityId) {
      return reviewing.contains(entityId) ? 1 : 0;
    }
  }

  /** The signature scenario: a terminated person who still holds an enabled, privileged account. */
  private World scenario() {
    World w = new World();
    w.attr(person, "PERSON", "employment_status", "\"TERMINATED\"", RECORDED);
    w.rel(person, "PERSON", "holds", acct1, "IDENTITY_ACCOUNT");
    w.rel(person, "PERSON", "holds", acct2, "IDENTITY_ACCOUNT");
    w.attr(acct1, "IDENTITY_ACCOUNT", "enabled", "true", RECORDED);
    w.attr(acct1, "IDENTITY_ACCOUNT", "privileged", "true", RECORDED);
    w.attr(acct2, "IDENTITY_ACCOUNT", "enabled", "false", RECORDED);
    w.rel(acct1, "IDENTITY_ACCOUNT", "grants_access_to", asset, "ASSET");
    w.rel(control, "CONTROL", "protects", asset, "ASSET");
    w.rel(control, "CONTROL", "mitigates", risk, "RISK");
    w.rel(control, "CONTROL", "implements", policy, "POLICY");
    w.rel(policy, "POLICY", "satisfies", obligation, "OBLIGATION");
    return w;
  }

  private Rule rule(String key) {
    return parser.parse(JSON.readTree(RuleParserTest.builtIn(key)));
  }

  private EvaluationResult run(Rule rule, UUID root, Snapshot snap) {
    return RuleEvaluator.evaluate(rule, root, snap, NOW, functions);
  }

  @Test
  void aTerminatedPersonWithAnEnabledAccountMatchesAndExplainsItself() {
    World w = scenario();
    EvaluationResult r = run(rule("R-ACCESS-001"), person, w);
    assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
    assertThat(r.severity())
        .as("a privileged account escalates the severity")
        .isEqualTo("CRITICAL");
    assertThat(r.affected()).containsExactlyInAnyOrder(person, acct1);
    assertThat(r.affected()).as("the disabled account is not affected").doesNotContain(acct2);
    assertThat(r.bindings().get("controls")).containsExactly(control);
    assertThat(r.bindings().get("risks")).containsExactly(risk);
    assertThat(r.bindings().get("obligations")).containsExactly(obligation);
    assertThat(r.paths())
        .extracting(p -> p.predicate())
        .contains("holds", "grants_access_to", "protects", "mitigates", "implements", "satisfies");
    assertThat(r.unknowns()).isEmpty();
    assertThat(r.citedFactIds()).isNotEmpty();
    assertThat(r.trace()).isNotEmpty();
    assertThat(r.resultHash()).hasSize(64);
    assertThat(r.confidenceClass()).isEqualTo("HIGH");
  }

  @Test
  void noMatchWhenThePersonIsActiveOrEveryAccountIsDisabled() {
    World active = scenario();
    active.facts.removeIf(f -> f.predicate().equals("employment_status"));
    active.attr(person, "PERSON", "employment_status", "\"ACTIVE\"", RECORDED);
    assertThat(run(rule("R-ACCESS-001"), person, active).outcome()).isEqualTo(Outcome.NO_MATCH);

    World disabled = scenario();
    disabled.facts.removeIf(
        f -> f.subjectEntityId().equals(acct1) && f.predicate().equals("enabled"));
    disabled.attr(acct1, "IDENTITY_ACCOUNT", "enabled", "false", RECORDED);
    assertThat(run(rule("R-ACCESS-001"), person, disabled).outcome()).isEqualTo(Outcome.NO_MATCH);
  }

  @Test
  void aMissingStateIsUnknownNotFalse() {
    World w = scenario();
    w.facts.removeIf(f -> f.predicate().equals("enabled"));
    EvaluationResult r = run(rule("R-ACCESS-001"), person, w);
    assertThat(r.outcome()).isEqualTo(Outcome.INDETERMINATE);
    assertThat(r.unknowns()).extracting(u -> u.code()).contains("NO_FACT");
  }

  @Test
  void aDisputedFactIsUnknownNotResolvedByGuessing() {
    World w = scenario();
    List<ResolvedEntry> original = w.entries(acct1, false);
    Snapshot disputing =
        new Snapshot() {
          @Override
          public List<ResolvedEntry> entries(UUID entityId, boolean incoming) {
            List<ResolvedEntry> es = w.entries(entityId, incoming);
            if (entityId.equals(acct1) && !incoming) {
              return es.stream()
                  .map(
                      e ->
                          e.predicate().equals("enabled")
                              ? new ResolvedEntry(
                                  e.predicate(),
                                  null,
                                  ResolvedEntry.Status.DISPUTED,
                                  e.effective(),
                                  List.of(),
                                  List.of(),
                                  List.of())
                              : e)
                  .toList();
            }
            return es;
          }

          @Override
          public int pendingReviews(UUID entityId) {
            return 0;
          }
        };
    assertThat(original).isNotEmpty();
    EvaluationResult r = run(rule("R-ACCESS-001"), person, disputing);
    assertThat(r.unknowns()).extracting(u -> u.code()).contains("DISPUTED_FACT");
  }

  @Test
  void missingGrcLinkageBecomesExplicitUnknownsAndLowersConfidence() {
    World full = scenario();
    World bare = scenario();
    bare.facts.removeIf(
        f -> f.predicate().equals("protects") || f.predicate().equals("grants_access_to"));
    EvaluationResult r = run(rule("R-ACCESS-001"), person, bare);
    assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
    assertThat(r.unknowns()).extracting(u -> u.code()).contains("NO_ASSET_LINKED");
    assertThat(r.confidence()).isLessThan(run(rule("R-ACCESS-001"), person, full).confidence());
  }

  @Test
  void anObservationOlderThanThePolicyCarriesAStaleFreshnessStatement() {
    World w = new World();
    w.attr(person, "PERSON", "employment_status", "\"TERMINATED\"", RECORDED);
    w.rel(person, "PERSON", "holds", acct1, "IDENTITY_ACCOUNT");
    w.attr(acct1, "IDENTITY_ACCOUNT", "enabled", "true", NOW.minus(Duration.ofDays(3)));
    EvaluationResult r = run(rule("R-ACCESS-001"), person, w);
    assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
    var stale =
        r.freshness().stream()
            .filter(f -> f.predicate().equals("enabled"))
            .findFirst()
            .orElseThrow();
    assertThat(stale.stale()).isTrue();
    assertThat(stale.ageSeconds()).isGreaterThan(stale.maxAgeSeconds());
    EvaluationResult fresh = run(rule("R-ACCESS-001"), person, scenario());
    assertThat(
            fresh.freshness().stream()
                .filter(f -> f.predicate().equals("enabled"))
                .allMatch(f -> !f.stale()))
        .isTrue();
    assertThat(r.confidence()).isLessThan(fresh.confidence());
  }

  @Test
  void theResultNeverDependsOnTheOrderOfFacts() {
    World w = scenario();
    String expected = run(rule("R-ACCESS-001"), person, w).resultHash();
    for (int i = 0; i < 25; i++) {
      Collections.shuffle(w.facts, new Random(i));
      assertThat(run(rule("R-ACCESS-001"), person, w).resultHash()).isEqualTo(expected);
    }
  }

  @Test
  void theEvaluationTimeIsAnExplicitInput() {
    World w = scenario();
    EvaluationResult a = RuleEvaluator.evaluate(rule("R-ACCESS-001"), person, w, NOW, functions);
    EvaluationResult again =
        RuleEvaluator.evaluate(rule("R-ACCESS-001"), person, w, NOW, functions);
    EvaluationResult later =
        RuleEvaluator.evaluate(
            rule("R-ACCESS-001"), person, w, NOW.plus(Duration.ofDays(2)), functions);
    assertThat(again.resultHash()).isEqualTo(a.resultHash());
    assertThat(later.outcome()).isEqualTo(Outcome.MATCH);
    assertThat(later.resultHash())
        .as("ages are part of the content, so the time matters")
        .isNotEqualTo(a.resultHash());
  }

  @Test
  void aPrivilegedAccountWithNoHolderMatchesAndAHolderClearsIt() {
    World w = new World();
    w.attr(acct1, "IDENTITY_ACCOUNT", "privileged", "true", RECORDED);
    w.attr(acct1, "IDENTITY_ACCOUNT", "enabled", "true", RECORDED);
    assertThat(run(rule("R-ACCESS-002"), acct1, w).outcome()).isEqualTo(Outcome.MATCH);
    w.rel(person, "PERSON", "holds", acct1, "IDENTITY_ACCOUNT");
    assertThat(run(rule("R-ACCESS-002"), acct1, w).outcome()).isEqualTo(Outcome.NO_MATCH);
  }

  @Test
  void aControlWhoseOwnerLeftMatches() {
    World w = scenario();
    w.rel(control, "CONTROL", "control_owner", person, "PERSON");
    EvaluationResult r = run(rule("R-CONTROL-001"), control, w);
    assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
    assertThat(r.affected()).contains(control, person);
    World active = scenario();
    active.facts.removeIf(f -> f.predicate().equals("employment_status"));
    active.attr(person, "PERSON", "employment_status", "\"ACTIVE\"", RECORDED);
    active.rel(control, "CONTROL", "control_owner", person, "PERSON");
    assertThat(run(rule("R-CONTROL-001"), control, active).outcome()).isEqualTo(Outcome.NO_MATCH);
  }

  @Test
  void anExpiredContractWithAnActiveIntegrationMatchesAndAFutureOneSchedulesItself() {
    UUID vendor = id(50);
    World w = new World();
    w.attr(vendor, "VENDOR", "contract_end", "\"2026-03-01\"", RECORDED);
    w.rel(asset, "ASSET", "provided_by", vendor, "VENDOR");
    w.rel(acct1, "IDENTITY_ACCOUNT", "grants_access_to", asset, "ASSET");
    w.attr(acct1, "IDENTITY_ACCOUNT", "enabled", "true", RECORDED);
    assertThat(run(rule("R-VENDOR-001"), vendor, w).outcome()).isEqualTo(Outcome.MATCH);

    World future = new World();
    future.attr(vendor, "VENDOR", "contract_end", "\"2026-04-01\"", RECORDED);
    future.rel(asset, "ASSET", "provided_by", vendor, "VENDOR");
    future.rel(acct1, "IDENTITY_ACCOUNT", "grants_access_to", asset, "ASSET");
    future.attr(acct1, "IDENTITY_ACCOUNT", "enabled", "true", RECORDED);
    EvaluationResult r = run(rule("R-VENDOR-001"), vendor, future);
    assertThat(r.outcome()).isEqualTo(Outcome.NO_MATCH);
    assertThat(r.dueAt())
        .as("evaluate again when the contract ends")
        .isEqualTo(Instant.parse("2026-04-01T00:00:00Z"));
  }

  @Test
  void identityReviewIsReportedAsAnUnknownAboutTheIdentityNeverAsAConclusionAboutAPerson() {
    World w = new World();
    assertThat(run(rule("R-IDENTITY-001"), acct1, w).outcome()).isEqualTo(Outcome.NO_MATCH);
    w.reviewing.add(acct1);
    EvaluationResult r = run(rule("R-IDENTITY-001"), acct1, w);
    assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
    assertThat(r.unknowns()).extracting(u -> u.code()).contains("IDENTITY_UNCONFIRMED");
    assertThat(r.severity()).isEqualTo("LOW");
  }

  @Test
  void aTimeConditionReportsWhenItWillBeTrue() {
    String doc =
        """
        {"ruleKey":"R-TIME-1","rootType":"PERSON",
         "triggers":[{"predicate":"employment_status","root":"self"}],
         "conditions":[
           {"op":"fact","entity":"root","predicate":"employment_status","test":{"eq":"TERMINATED"}},
           {"op":"time","entity":"root","predicate":"employment_status","field":"validFrom","elapsedAtLeast":"PT48H"}],
         "output":{"findingType":"GRACE_PERIOD_EXCEEDED","severity":{"base":"MEDIUM"}}}
        """;
    Rule grace = parser.parse(JSON.readTree(doc));
    World w = new World();
    FactView f = w.attr(person, "PERSON", "employment_status", "\"TERMINATED\"", RECORDED);
    EvaluationResult early = run(grace, person, w);
    assertThat(early.outcome()).isEqualTo(Outcome.NO_MATCH);
    assertThat(early.dueAt()).isEqualTo(f.validFrom().plus(Duration.ofHours(48)));
    EvaluationResult late =
        RuleEvaluator.evaluate(
            grace, person, w, f.validFrom().plus(Duration.ofHours(49)), functions);
    assertThat(late.outcome()).isEqualTo(Outcome.MATCH);
  }

  @Test
  void aRuleOnlyEverReadsTheSnapshotItIsGiven() {
    // The Snapshot interface exposes resolved facts and a review count and nothing else: there is
    // no
    // method through which a raw event payload could be reached from rule evaluation.
    // (`entries` has two overloads: all entries of an entity, and those of one predicate.)
    assertThat(Snapshot.class.getMethods())
        .extracting(m -> m.getName())
        .containsOnly("entries", "pendingReviews", "sourceHealth");
    assertThat(Snapshot.class.getMethods()).hasSize(4);
  }
}
