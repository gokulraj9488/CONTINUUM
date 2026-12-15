package com.continuum.enrichment.app;

import com.continuum.enrichment.domain.AliasKind;
import com.continuum.enrichment.domain.AliasMap;
import com.continuum.enrichment.domain.Canonical;
import com.continuum.enrichment.domain.PersonalDataRules;
import com.continuum.enrichment.domain.TextScrubber;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.investigation.app.InvestigationReadService;
import com.continuum.investigation.app.InvestigationViews;
import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.app.PredicateCatalogueService;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.FactView;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiCapability;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.PersonalDataCategory;
import com.continuum.platform.explain.ExplanationSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds context packages by structured retrieval from memory and the investigation record (section
 * 7), inside the prepare transaction, under the tenant's row-level security, through published read
 * APIs only (never the raw event store: the application role cannot read raw payloads, and no class
 * of this module can reach them).
 *
 * <ul>
 *   <li>Point in time: valid time = known time = build time ({@code KNEW_AT}), recorded in the
 *       package.
 *   <li>Allow-listed fields only. Personal values are pseudonymised or redacted per tenant policy
 *       and never sent; free text from outside systems is marked untrusted, scrubbed and capped.
 *       Evidence text and human-entered investigation text stay excluded unless both the policy and
 *       the platform operator allow them.
 *   <li>Every item has an alias; the model never sees an internal identifier. A final check refuses
 *       a package whose model view contains anything that looks like one.
 *   <li>Deterministic: the same memory state at the same build time gives the same package and the
 *       same hash.
 * </ul>
 */
@Component
public class ContextPackager {

  public static final String SCHEMA_VERSION = "enrichment.context/1";
  public static final String RETRIEVAL_VERSION = "retrieval/1";
  static final int MAX_FACT_ENTITIES = 40;
  static final int MAX_FACTS = 150;
  static final int MAX_EVIDENCE = 20;
  static final int MAX_SCOPE_CANDIDATES = 10;
  static final int MAX_VIEW_CHARS = 120_000;

  public enum Status {
    READY,
    NO_CASES,
    NO_SCOPE_CANDIDATES,
    PRIVACY_CHECK_FAILED,
    PACKAGE_TOO_LARGE
  }

  /** A built package: the model view (exactly what is sent) and what is never sent. */
  public record Built(
      Status status,
      ObjectNode modelView,
      AliasMap aliases,
      ObjectNode redactionReport,
      ArrayNode truncation,
      String canonical,
      String sha256,
      Instant builtAt,
      Instant subjectRecordedAt) {

    public int sizeChars() {
      return canonical == null ? 0 : canonical.length();
    }
  }

  /** Attribute predicates that may enter a package, per entity type. */
  static final Map<String, Set<String>> ATTRIBUTES =
      Map.of(
          "PERSON",
              Set.of(
                  "employment_status",
                  "employment_type",
                  "employment_start",
                  "employment_end",
                  "display_name",
                  "email",
                  "source_identifier"),
          "IDENTITY_ACCOUNT",
              Set.of("enabled", "privileged", "account_type", "last_login", "account_identifier"),
          "ASSET", Set.of("name", "asset_type", "criticality", "data_classification"),
          "CONTROL",
              Set.of(
                  "identifier",
                  "description",
                  "control_type",
                  "frequency",
                  "implementation_status",
                  "last_assessed",
                  "effectiveness_rating"),
          "RISK",
              Set.of(
                  "title", "category", "inherent_rating", "residual_rating", "status", "treatment"),
          "OBLIGATION",
              Set.of("identifier", "source_type", "jurisdiction", "effective_from", "effective_to"),
          "POLICY", Set.of("title", "version", "status"),
          "VENDOR", Set.of("legal_name", "risk_tier", "contract_start", "contract_end"),
          "ORGANISATIONAL_UNIT", Set.of("name", "unit_type", "region"));

  /** Relationship predicates that may enter a package. */
  static final Set<String> RELATIONSHIPS =
      Set.of(
          "holds",
          "grants_access_to",
          "protects",
          "mitigates",
          "implements",
          "satisfies",
          "member_of",
          "owned_by",
          "reports_to",
          "provided_by",
          "affects");

  /** Display values written by people in outside systems: always untrusted text. */
  static final Set<String> UNTRUSTED_TEXT =
      Set.of(
          "name", "title", "description", "legal_name", "services", "text_reference", "treatment");

  /**
   * The personal attributes whose values, anywhere in the tenant, are redacted from text (the
   * directory pass of {@link TextScrubber}). E-mail addresses are also caught by pattern.
   */
  static final Set<String> DIRECTORY_KEYS =
      Set.of(
          "PERSON|display_name",
          "PERSON|email",
          "PERSON|source_identifier",
          "IDENTITY_ACCOUNT|account_identifier",
          "SOURCE_RECORD|external_identifier");

  /** At most this many directory values are loaded per package (newest first). */
  static final int DIRECTORY_LIMIT = 50_000;

  /** Incoming relationships to the subject's root that make good scope candidates. */
  static final Set<String> INCOMING_SCOPE = Set.of("owned_by", "reports_to");

  private static final Pattern SAFE_CODE = Pattern.compile("^[A-Za-z0-9 _.:+/-]{0,64}$");

  private final FindingQueryService findings;
  private final MemoryQueryService memory;
  private final EvidenceService evidence;
  private final InvestigationReadService investigations;
  private final SimilarCaseRetriever similar;
  private final PredicateCatalogueService catalogue;
  private final AiProperties properties;
  private final JsonMapper json;
  private final Map<String, ExplanationSource> sources = new LinkedHashMap<>();

  public ContextPackager(
      FindingQueryService findings,
      MemoryQueryService memory,
      EvidenceService evidence,
      InvestigationReadService investigations,
      SimilarCaseRetriever similar,
      PredicateCatalogueService catalogue,
      AiProperties properties,
      JsonMapper json,
      List<ExplanationSource> explanationSources) {
    explanationSources.forEach(s -> this.sources.put(s.subjectKind(), s));
    this.findings = findings;
    this.memory = memory;
    this.evidence = evidence;
    this.investigations = investigations;
    this.similar = similar;
    this.catalogue = catalogue;
    this.properties = properties;
    this.json = json;
  }

  // =================================================================== findings

  public Built buildForFinding(
      CommandContext ctx,
      AiCapability capability,
      UUID findingId,
      int subjectVersion,
      AiPolicy policy,
      Instant now) {
    FindingQueryService.FindingDetail detail = findings.getWithinCommand(ctx, findingId);
    FindingQueryService.VersionView v =
        detail.versions().stream()
            .filter(x -> x.version() == subjectVersion)
            .findFirst()
            .orElse(detail.versions().get(detail.versions().size() - 1));
    Session s = new Session(ctx, policy, now);
    ObjectNode view = s.header(capability);
    String n1 = s.aliases.alias(AliasKind.N, findingId, v.version(), null, null);

    ObjectNode subject = view.putObject("subject");
    subject.put("alias", n1);
    subject.put("ruleKey", detail.summary().ruleKey());
    subject.put("findingType", detail.summary().findingType());
    subject.put("version", v.version());
    subject.put("severity", v.severity());
    subject.put("assessment", v.assessment());
    subject.put("confidenceClass", v.confidenceClass());
    subject.put("episode", detail.summary().episode());
    subject.put("recordedAt", v.recordedAt().toString());

    // Bindings, in name order: every bound entity becomes an X alias.
    JsonNode stored = v.detail().path("bindings");
    ObjectNode bindings = subject.putObject("bindings");
    Set<UUID> bound = new LinkedHashSet<>();
    for (String name : new TreeSet<>(names(stored))) {
      ArrayNode arr = bindings.putArray(name);
      List<UUID> ids = new ArrayList<>();
      for (JsonNode id : stored.get(name)) {
        ids.add(UUID.fromString(id.asString()));
      }
      ids.sort(s.entityOrder());
      for (UUID e : ids) {
        bound.add(e);
        arr.add(s.entity(e));
      }
    }
    // Paths the rule followed, with the fact of each step. The rule engine lists paths, unknowns
    // and freshness statements in identifier order; here they are ordered by what they say.
    ArrayNode paths = subject.putArray("paths");
    for (JsonNode p : s.ordered(v.detail().path("paths"), s.pathOrder())) {
      UUID from = UUID.fromString(p.path("from").asString());
      UUID to = UUID.fromString(p.path("to").asString());
      UUID fact = UUID.fromString(p.path("factId").asString());
      ObjectNode step = paths.addObject();
      step.put("from", s.entity(from));
      step.put("predicate", p.path("predicate").asString(""));
      step.put("to", s.entity(to));
      String f = s.factById(fact);
      if (f != null) {
        step.put("fact", f);
      }
    }
    s.factsByIdInDeterministicOrder(v.supportingFactIds());
    // Rule-generated unknowns and freshness statements are system text.
    ArrayNode unknowns = subject.putArray("unknowns");
    for (JsonNode u : s.ordered(v.detail().path("unknowns"), s.unknownOrder())) {
      ObjectNode o = unknowns.addObject();
      o.put("code", u.path("code").asString(""));
      o.put("statement", u.path("statement").asString(""));
      if (u.hasNonNull("entityId")) {
        o.put("entity", s.entity(UUID.fromString(u.path("entityId").asString())));
      }
      if (u.hasNonNull("predicate")) {
        o.put("predicate", u.path("predicate").asString(""));
      }
    }
    ArrayNode freshness = subject.putArray("freshness");
    for (JsonNode f : s.ordered(v.detail().path("freshness"), s.freshnessOrder())) {
      ObjectNode o = freshness.addObject();
      o.put("entity", s.entity(UUID.fromString(f.path("entityId").asString())));
      o.put("predicate", f.path("predicate").asString(""));
      String fact = s.factById(UUID.fromString(f.path("factId").asString()));
      if (fact != null) {
        o.put("fact", fact);
      }
      o.put("stale", f.path("stale").asBoolean(false));
      o.put("ageSeconds", f.path("ageSeconds").asLong(0));
    }

    Status status = Status.READY;
    switch (capability) {
      case CONSEQUENCE_ANALYSIS -> {
        s.entityFacts(bound);
        s.evidence(view, v.evidenceIds());
      }
      case SCOPE_SUGGESTION -> {
        s.entityFacts(bound);
        if (!s.scopeCandidates(view, detail.summary().rootEntityId(), bound)) {
          status = Status.NO_SCOPE_CANDIDATES;
        }
      }
      case SIMILAR_CASES -> {
        List<SimilarCaseRetriever.Case> cases = similar.retrieve(ctx, detail.summary(), v, now);
        if (cases.isEmpty()) {
          status = Status.NO_CASES;
        }
        s.similarCases(view, cases, now);
      }
      default -> throw new IllegalArgumentException("not a finding capability: " + capability);
    }
    return s.finish(view, status, v.recordedAt());
  }

  // =================================================================== explained subjects

  /**
   * The package of a subject another module explains through the read-only {@link
   * ExplanationSource} port (an assurance run). Every item gets an alias the model must cite; the
   * model sees enumerated and opaque values only, and any outside free text only if the tenant's
   * policy allows it, marked untrusted. Keys, identifiers and the alias map are never sent.
   */
  public Built buildForExplainedSubject(
      CommandContext ctx,
      String subjectKind,
      UUID subjectId,
      AiCapability capability,
      AiPolicy policy,
      Instant now) {
    ExplanationSource source = sources.get(subjectKind);
    if (source == null) {
      throw new IllegalArgumentException("no explanation source for " + subjectKind);
    }
    ExplanationSource.Explained ex =
        source
            .explain(ctx, subjectId)
            .orElseThrow(() -> new com.continuum.platform.error.NotFoundException("Not found"));
    Session s = new Session(ctx, policy, now);
    ObjectNode view = s.header(capability);
    boolean humanText = s.humanTextIncluded();
    ArrayNode items = view.putArray("items");
    for (ExplanationSource.Item it : ex.items()) {
      UUID id =
          UUID.nameUUIDFromBytes(
              (subjectId + "|" + it.key()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      ObjectNode o = items.addObject();
      o.put("alias", s.aliases.alias(AliasKind.T, id, null, null, it.key()));
      o.put("type", it.type());
      for (Map.Entry<String, String> a : new TreeMap<>(it.attributes()).entrySet()) {
        if (it.untrusted().contains(a.getKey())) {
          s.humanText(o, a.getKey(), a.getValue(), humanText);
        } else if (a.getValue() != null) {
          o.put(a.getKey(), s.scrubber.scrub(a.getValue()));
        }
      }
    }
    return s.finish(view, Status.READY, ex.recordedAt());
  }

  // =================================================================== investigations

  public Built buildForInvestigation(
      CommandContext ctx,
      AiCapability capability,
      UUID investigationId,
      AiPolicy policy,
      Instant now) {
    InvestigationViews.InvestigationView iv =
        investigations.viewWithinCommand(ctx, investigationId);
    Session s = new Session(ctx, policy, now);
    ObjectNode view = s.header(capability);
    boolean humanText = s.humanTextIncluded();
    String i1 = s.aliases.alias(AliasKind.I, investigationId);
    ObjectNode inv = view.putObject("investigation");
    inv.put("alias", i1);
    inv.put("state", iv.state());
    inv.put("priority", iv.priority());
    if (iv.outcome() != null) {
      inv.put("outcome", iv.outcome());
    }
    inv.put("owner", iv.ownerId() == null ? "UNASSIGNED" : "ASSIGNED");
    inv.put("openedAt", iv.createdAt().toString());
    s.humanText(inv, "title", iv.title(), humanText);
    s.humanText(inv, "hypothesis", iv.hypothesis(), humanText);

    ArrayNode findingAliases = inv.putArray("findings");
    ObjectNode firstFinding = null;
    for (UUID f : iv.findingIds()) {
      FindingQueryService.FindingDetail fd = findings.getWithinCommand(ctx, f);
      String n = s.aliases.alias(AliasKind.N, f, fd.summary().version(), null, null);
      findingAliases.add(n);
      if (firstFinding == null) {
        firstFinding = view.putObject("subject");
        firstFinding.put("alias", n);
        firstFinding.put("ruleKey", fd.summary().ruleKey());
        firstFinding.put("findingType", fd.summary().findingType());
        firstFinding.put("severity", fd.summary().severity());
        firstFinding.put("assessment", fd.summary().assessment());
      }
    }
    ArrayNode scope = inv.putArray("scope");
    for (UUID e : iv.scopeEntityIds()) {
      scope.add(s.entity(e));
    }
    ArrayNode actions = inv.putArray("actions");
    for (InvestigationViews.ActionView a : iv.actions()) {
      ObjectNode o = actions.addObject();
      o.put("alias", s.aliases.alias(AliasKind.A, a.actionId()));
      o.put("state", a.state());
      o.put("impactClass", a.impactClass());
      if (a.dueAt() != null) {
        o.put("dueAt", a.dueAt().toString());
      }
      o.put("claims", a.claimIds() == null ? 0 : a.claimIds().size());
      o.put("approvalRequested", a.approvalRequestId() != null);
      s.humanText(o, "description", a.description(), humanText);
      s.humanText(o, "acceptanceCriteria", a.acceptanceCriteria(), humanText);
    }
    ArrayNode requirements = inv.putArray("requirements");
    ArrayNode results = inv.putArray("results");
    for (InvestigationViews.RequirementView r : iv.requirements()) {
      String rAlias = s.aliases.alias(AliasKind.R, r.requirementId());
      ObjectNode o = requirements.addObject();
      o.put("alias", rAlias);
      if (r.actionId() != null) {
        o.put("action", s.aliases.alias(AliasKind.A, r.actionId()));
      }
      o.put("method", r.method());
      o.put("independence", r.independenceRule());
      o.put("required", r.required());
      if (r.latestResult() != null) {
        o.put("latestResult", r.latestResult());
      }
      o.put("attempts", r.attempts());
      for (InvestigationViews.ResultView res : r.results()) {
        ObjectNode ro = results.addObject();
        ro.put("alias", s.aliases.alias(AliasKind.V, res.resultId()));
        ro.put("requirement", rAlias);
        ro.put("attempt", res.attemptNo());
        ro.put("attemptedAt", res.attemptedAt().toString());
        ro.put("method", res.methodUsed());
        ro.put("source", res.source());
        ro.put("result", res.result());
        if (res.failureReason() != null && SAFE_CODE.matcher(res.failureReason()).matches()) {
          ro.put("failureCode", res.failureReason());
        }
      }
    }
    ArrayNode outcomes = inv.putArray("outcomes");
    for (InvestigationViews.OutcomeView oc : iv.outcomes()) {
      ObjectNode o = outcomes.addObject();
      o.put("alias", s.aliases.alias(AliasKind.O, oc.outcomeId()));
      o.put("kind", oc.kind());
      o.put("recordedAt", oc.recordedAt().toString());
      if (oc.expiryAt() != null) {
        o.put("expiryAt", oc.expiryAt().toString());
      }
      s.humanText(o, "summary", oc.summary(), humanText);
    }
    return s.finish(view, Status.READY, iv.createdAt());
  }

  private static UUID uuid(JsonNode o, String field) {
    return UUID.fromString(o.path(field).asString());
  }

  private static List<String> names(JsonNode o) {
    List<String> out = new ArrayList<>();
    o.propertyNames().forEach(out::add);
    return out;
  }

  // =================================================================== one build

  /** The state of one package build. */
  private final class Session {
    final CommandContext ctx;
    final AiPolicy policy;
    final Instant now;
    final AliasMap aliases = new AliasMap();
    final TextScrubber scrubber = new TextScrubber();
    final Map<UUID, String> entityTypes = new LinkedHashMap<>();
    final Map<UUID, String> entityKeys = new LinkedHashMap<>();
    final Map<UUID, Optional<FactView>> loaded = new LinkedHashMap<>();
    final Map<UUID, FactView> facts = new LinkedHashMap<>();
    final Map<UUID, Boolean> disputed = new LinkedHashMap<>();
    final ArrayNode truncation = json.createArrayNode();
    final Map<String, Integer> categoryCounts = new TreeMap<>();
    final Set<String> unmapped = new TreeSet<>();
    int evidenceTextExcluded;
    int humanTextExcluded;
    int notAllowListed;

    Session(CommandContext ctx, AiPolicy policy, Instant now) {
      this.ctx = ctx;
      this.policy = policy;
      this.now = now;
      for (var v : memory.personalValuesWithinCommand(ctx, DIRECTORY_KEYS, DIRECTORY_LIMIT)) {
        if (v.key().equals("PERSON|display_name")) {
          scrubber.knowDirectoryName(v.value());
        } else {
          scrubber.knowDirectoryIdentifier(v.value());
        }
      }
    }

    ObjectNode header(AiCapability capability) {
      ObjectNode view = json.createObjectNode();
      view.put("packageSchema", SCHEMA_VERSION);
      view.put("capability", capability.name());
      ObjectNode asOf = view.putObject("asOf");
      asOf.put("mode", "KNEW_AT");
      asOf.put("validAt", now.toString());
      asOf.put("knownAt", now.toString());
      return view;
    }

    boolean humanTextIncluded() {
      return properties.freeTextInclusionPermitted()
          && policy.humanTextInContext() == AiPolicy.HumanText.INCLUDE;
    }

    AiPolicy.EvidenceText evidenceText() {
      return properties.freeTextInclusionPermitted()
          ? policy.evidenceText()
          : AiPolicy.EvidenceText.EXCLUDE;
    }

    /** The X alias of an entity, recording its type. */
    String entity(UUID id) {
      String alias = aliases.alias(AliasKind.X, id);
      entityTypes.computeIfAbsent(
          id, e -> memory.entityTypeWithinCommand(ctx, e).orElse("UNKNOWN"));
      return alias;
    }

    /**
     * A tenant-independent key of an entity, used only for ordering inside this build and never
     * emitted: its type and its current facts (attributes by predicate, value and validity;
     * relationships by predicate and object type). Entities that say the same thing in two tenants
     * therefore take the same place and the same alias, whatever their identifiers.
     */
    String entityKey(UUID id) {
      String known = entityKeys.get(id);
      if (known != null) {
        return known;
      }
      String type = memory.entityTypeWithinCommand(ctx, id).orElse("UNKNOWN");
      List<String> parts = new ArrayList<>();
      for (ResolvedEntry r : memory.queryWithinCommand(ctx, id, now, now, false).entries()) {
        FactView f =
            r.effective() != null
                ? r.effective()
                : r.competing().isEmpty() ? null : r.competing().get(0);
        if (f == null) {
          continue;
        }
        parts.add(
            f.kind() == FactKind.RELATIONSHIP
                ? r.predicate() + "->" + f.objectType()
                : r.predicate() + "=" + f.valueJson() + "@" + f.validFrom());
      }
      parts.sort(Comparator.naturalOrder());
      String key = type + "|" + String.join(";", parts);
      entityKeys.put(id, key);
      return key;
    }

    /** Where an entity sorts: by its alias when it has one, after all aliased ones otherwise. */
    String place(UUID id) {
      return aliases
          .existing(AliasKind.X, id)
          .map(a -> String.format("%5s", a))
          .orElseGet(() -> "X9999|" + entityKey(id));
    }

    /** A fact without identifiers, for ordering only. */
    String factKey(UUID factId) {
      return loadFact(factId)
          .map(
              f ->
                  f.predicate()
                      + "|"
                      + f.validFrom()
                      + "|"
                      + f.recordedAt()
                      + "|"
                      + f.basis()
                      + "|"
                      + f.valueJson())
          .orElse("~");
    }

    Optional<FactView> loadFact(UUID factId) {
      FactView known = facts.get(factId);
      if (known != null) {
        return Optional.of(known);
      }
      return loaded.computeIfAbsent(factId, id -> memory.factWithinCommand(ctx, id));
    }

    /** The elements of an array, in the given order. */
    List<JsonNode> ordered(JsonNode array, Comparator<JsonNode> order) {
      List<JsonNode> out = new ArrayList<>();
      array.forEach(out::add);
      out.sort(order);
      return out;
    }

    Comparator<UUID> entityOrder() {
      return Comparator.comparing(this::entityKey).thenComparing(UUID::toString);
    }

    Comparator<JsonNode> pathOrder() {
      return Comparator.comparing((JsonNode p) -> p.path("step").asString(""))
          .thenComparing(p -> entityKey(uuid(p, "from")))
          .thenComparing(p -> p.path("predicate").asString(""))
          .thenComparing(p -> p.path("direction").asString(""))
          .thenComparing(p -> entityKey(uuid(p, "to")))
          .thenComparing(p -> factKey(uuid(p, "factId")));
    }

    Comparator<JsonNode> unknownOrder() {
      return Comparator.comparing((JsonNode u) -> u.path("code").asString(""))
          .thenComparing(u -> u.hasNonNull("entityId") ? entityKey(uuid(u, "entityId")) : "")
          .thenComparing(u -> u.path("predicate").asString(""));
    }

    Comparator<JsonNode> freshnessOrder() {
      return Comparator.comparing((JsonNode f) -> entityKey(uuid(f, "entityId")))
          .thenComparing(f -> f.path("predicate").asString(""))
          .thenComparing(f -> factKey(uuid(f, "factId")));
    }

    Comparator<EvidenceView> evidenceOrder() {
      return Comparator.comparing((EvidenceView e) -> String.valueOf(e.evidenceType()))
          .thenComparing(e -> String.valueOf(e.capturedAt()))
          .thenComparing(e -> String.valueOf(e.sourceSystemKey()))
          .thenComparing(e -> e.subjectEntityId() == null ? "" : entityKey(e.subjectEntityId()))
          .thenComparing(e -> String.valueOf(e.title()))
          .thenComparing(e -> e.evidenceId().toString());
    }

    /**
     * Orders entries of one predicate without identifiers: by the object's place, then validity.
     */
    String entryKey(ResolvedEntry r) {
      FactView f = r.effective() != null ? r.effective() : r.competing().get(0);
      String object = r.objectEntityId() == null ? "" : place(r.objectEntityId());
      return object + "|" + f.validFrom() + "|" + f.recordedAt();
    }

    /** Includes a fact the finding names (a path step, a supporting or freshness fact). */
    String factById(UUID factId) {
      if (facts.containsKey(factId)) {
        return aliases.existing(AliasKind.F, factId).orElse(null);
      }
      Optional<FactView> f = loadFact(factId);
      if (f.isEmpty()) {
        return null;
      }
      return addFact(f.get(), false, true);
    }

    /**
     * Registers facts the finding names in an order that does not depend on identifiers (the rule
     * engine lists them in hash order): by the alias of their entity, predicate, validity, recorded
     * time and, for relationships, the alias of the object. Entities not yet in the package come
     * last, in the same order.
     */
    void factsByIdInDeterministicOrder(List<UUID> factIds) {
      List<FactView> pending = new ArrayList<>();
      for (UUID id : factIds) {
        if (!facts.containsKey(id)) {
          loadFact(id).ifPresent(pending::add);
        }
      }
      pending.sort(Comparator.comparing(this::sortKey));
      for (FactView f : pending) {
        addFact(f, false, true);
      }
    }

    /** A tenant-independent sort key of a fact (aliases are assigned in deterministic order). */
    String sortKey(FactView f) {
      String subject = place(f.subjectEntityId());
      String object = f.objectEntityId() == null ? "" : place(f.objectEntityId());
      return subject
          + "|"
          + f.predicate()
          + "|"
          + f.validFrom()
          + "|"
          + f.recordedAt()
          + "|"
          + object
          + "|"
          + f.basis();
    }

    /** Allow-listed facts of the bound entities, current at build time. */
    void entityFacts(Set<UUID> entities) {
      int n = 0;
      for (UUID e : entities) {
        if (++n > MAX_FACT_ENTITIES) {
          truncated("facts", "ENTITY_LIMIT", entities.size() - MAX_FACT_ENTITIES);
          break;
        }
        PointInTimeView pit = memory.queryWithinCommand(ctx, e, now, now, false);
        List<ResolvedEntry> entries = new ArrayList<>(pit.entries());
        entries.sort(Comparator.comparing(ResolvedEntry::predicate).thenComparing(this::entryKey));
        for (ResolvedEntry r : entries) {
          boolean isDisputed = r.status() == ResolvedEntry.Status.DISPUTED;
          List<FactView> fs = isDisputed ? r.competing() : List.of(r.effective());
          for (FactView f : fs) {
            addFact(f, isDisputed, false);
          }
        }
      }
    }

    /**
     * Registers a fact if it may enter the package. Relationship facts are included only between
     * entities already in the package. Returns the alias, or null when the fact is left out.
     */
    String addFact(FactView f, boolean isDisputed, boolean named) {
      if (f == null) {
        return null;
      }
      if (facts.containsKey(f.factId())) {
        return aliases.existing(AliasKind.F, f.factId()).orElse(null);
      }
      if (f.kind() == FactKind.RELATIONSHIP) {
        if (!RELATIONSHIPS.contains(f.predicate())) {
          notAllowListed++;
          return null;
        }
        if (!named
            && (aliases.existing(AliasKind.X, f.subjectEntityId()).isEmpty()
                || aliases.existing(AliasKind.X, f.objectEntityId()).isEmpty())) {
          return null;
        }
        entity(f.subjectEntityId());
        entity(f.objectEntityId());
      } else {
        Set<String> allowed = ATTRIBUTES.getOrDefault(f.subjectType(), Set.of());
        if (!allowed.contains(f.predicate())) {
          notAllowListed++;
          return null;
        }
        entity(f.subjectEntityId());
      }
      if (facts.size() >= MAX_FACTS) {
        truncated("facts", "FACT_LIMIT", 1);
        return null;
      }
      facts.put(f.factId(), f);
      disputed.put(f.factId(), isDisputed);
      String alias =
          aliases.alias(AliasKind.F, f.factId(), null, f.subjectEntityId(), f.predicate());
      if (f.kind() == FactKind.ATTRIBUTE && personal(f) && f.valueJson() != null) {
        // Known personal values are replaced wherever they appear in untrusted text.
        String raw = scalar(f.valueJson());
        PersonalDataCategory category =
            PersonalDataRules.categoryOrFailClosed(f.subjectType(), f.predicate());
        scrubber.know(
            raw,
            pseudonym(category, aliases.existing(AliasKind.X, f.subjectEntityId()).orElseThrow()));
      }
      return alias;
    }

    boolean personal(FactView f) {
      return catalogue.personalData(f.predicate(), f.subjectType(), f.objectType());
    }

    String pseudonym(PersonalDataCategory category, String entityAlias) {
      return policy.treatment(category) == PersonalDataCategory.Treatment.PSEUDONYMISE
          ? PersonalDataRules.token(category, entityAlias)
          : PersonalDataRules.redaction(category);
    }

    void evidence(ObjectNode view, List<UUID> ids) {
      ArrayNode arr = view.putArray("evidence");
      AiPolicy.EvidenceText mode = evidenceText();
      List<EvidenceView> views = new ArrayList<>();
      for (UUID id : ids) {
        views.add(evidence.getWithinCommand(ctx, id));
      }
      views.sort(evidenceOrder());
      int n = 0;
      for (EvidenceView ev : views) {
        if (++n > MAX_EVIDENCE) {
          truncated("evidence", "EVIDENCE_LIMIT", ids.size() - MAX_EVIDENCE);
          break;
        }
        ObjectNode o = arr.addObject();
        o.put("alias", aliases.alias(AliasKind.E, ev.evidenceId()));
        o.put("type", ev.evidenceType());
        if (ev.capturedAt() != null) {
          o.put("capturedAt", ev.capturedAt().toString());
        }
        o.put("hashVerified", ev.hashVerified());
        o.put("storageStatus", ev.storageStatus());
        if (ev.sourceSystemKey() != null) {
          o.put("source", ev.sourceSystemKey());
        }
        if (ev.sensitivity() != null) {
          o.put("sensitivity", ev.sensitivity());
        }
        if (ev.subjectEntityId() != null) {
          aliases.existing(AliasKind.X, ev.subjectEntityId()).ifPresent(x -> o.put("about", x));
        }
        if (mode == AiPolicy.EvidenceText.EXCLUDE || ev.erased()) {
          evidenceTextExcluded++;
        } else {
          String text =
              mode == AiPolicy.EvidenceText.TITLES_ONLY || ev.description() == null
                  ? ev.title()
                  : ev.title() + " - " + ev.description();
          o.put("trust", "UNTRUSTED");
          o.put("untrustedText", scrubber.scrub(text));
        }
      }
    }

    /** Entities connected to the root or its accounts that the finding does not bind yet. */
    boolean scopeCandidates(ObjectNode view, UUID root, Set<UUID> bound) {
      Map<UUID, List<FactView>> candidates = new LinkedHashMap<>();
      List<UUID> anchors = new ArrayList<>();
      anchors.add(root);
      for (UUID e : bound) {
        if ("IDENTITY_ACCOUNT".equals(entityTypes.get(e)) && !anchors.contains(e)) {
          anchors.add(e);
        }
      }
      for (UUID anchor : anchors) {
        for (boolean incoming :
            anchor.equals(root) ? new boolean[] {false, true} : new boolean[] {false}) {
          PointInTimeView pit = memory.queryWithinCommand(ctx, anchor, now, now, incoming);
          List<ResolvedEntry> entries = new ArrayList<>(pit.entries());
          entries.sort(
              Comparator.comparing(ResolvedEntry::predicate).thenComparing(this::entryKey));
          for (ResolvedEntry r : entries) {
            if (r.status() != ResolvedEntry.Status.RESOLVED || r.effective() == null) {
              continue;
            }
            FactView f = r.effective();
            if (f.kind() != FactKind.RELATIONSHIP || !RELATIONSHIPS.contains(f.predicate())) {
              continue;
            }
            if (incoming && !INCOMING_SCOPE.contains(f.predicate())) {
              continue;
            }
            UUID other = incoming ? f.subjectEntityId() : f.objectEntityId();
            if (other == null || bound.contains(other) || other.equals(root)) {
              continue;
            }
            if (!candidates.containsKey(other) && candidates.size() >= MAX_SCOPE_CANDIDATES) {
              truncated("scopeCandidates", "CANDIDATE_LIMIT", 1);
              continue;
            }
            candidates.computeIfAbsent(other, k -> new ArrayList<>()).add(f);
          }
        }
      }
      ArrayNode arr = view.putArray("scopeCandidates");
      for (Map.Entry<UUID, List<FactView>> c : candidates.entrySet()) {
        String x = entity(c.getKey());
        ArrayNode via = json.createArrayNode();
        for (FactView f : c.getValue()) {
          String fa = addFact(f, false, true);
          if (fa != null) {
            via.add(fa);
          }
        }
        if (via.isEmpty()) {
          continue;
        }
        ObjectNode o = arr.addObject();
        o.put("entity", x);
        o.put("type", entityTypes.getOrDefault(c.getKey(), "UNKNOWN"));
        o.set("viaFacts", via);
      }
      if (!arr.isEmpty()) {
        entityFacts(new LinkedHashSet<>(candidates.keySet()));
      }
      return !arr.isEmpty();
    }

    void similarCases(ObjectNode view, List<SimilarCaseRetriever.Case> cases, Instant now) {
      ArrayNode arr = view.putArray("similarCases");
      for (SimilarCaseRetriever.Case c : cases) {
        ObjectNode o = arr.addObject();
        o.put("alias", aliases.alias(AliasKind.N, c.findingId()));
        o.put("ruleKey", c.ruleKey());
        o.put("findingType", c.findingType());
        o.put("severity", c.severity());
        o.put("assessment", c.assessment());
        o.put("recordedAt", c.recordedAt().toString());
        o.put("ageDays", Duration.between(c.recordedAt(), now).toDays());
        o.put("score", c.score());
        ArrayNode features = o.putArray("matchedFeatures");
        c.matchedFeatures().forEach(features::add);
        c.investigation()
            .ifPresent(
                i -> {
                  ObjectNode io = o.putObject("investigation");
                  io.put("alias", aliases.alias(AliasKind.I, i.investigationId()));
                  io.put("state", i.state());
                  if (i.outcome() != null) {
                    io.put("outcome", i.outcome());
                  }
                  if ("CLOSED".equals(i.state())) {
                    io.put(
                        "openToCloseHours",
                        Duration.between(i.openedAt(), i.lastStateAt()).toHours());
                  }
                });
      }
    }

    void humanText(ObjectNode o, String field, String text, boolean include) {
      if (text == null || text.isBlank()) {
        return;
      }
      if (!include) {
        humanTextExcluded++;
        return;
      }
      ObjectNode t = o.putObject(field);
      t.put("trust", "UNTRUSTED");
      t.put("untrustedText", scrubber.scrub(text));
    }

    void truncated(String section, String reason, int omitted) {
      ObjectNode o = truncation.addObject();
      o.put("section", section);
      o.put("reason", reason);
      o.put("omitted", omitted);
    }

    Built finish(ObjectNode view, Status status, Instant subjectRecordedAt) {
      // Facts, in alias order (registration order is deterministic).
      ArrayNode factArr = view.putArray("facts");
      for (Map.Entry<UUID, FactView> e : facts.entrySet()) {
        factArr.add(factJson(e.getValue(), disputed.getOrDefault(e.getKey(), false)));
      }
      ArrayNode entities = view.putArray("entities");
      for (AliasMap.Entry a : aliases.entries().values()) {
        if (a.kind() != AliasKind.X) {
          continue;
        }
        String type = entityTypes.getOrDefault(a.id(), "UNKNOWN");
        ObjectNode o = entities.addObject();
        o.put("alias", a.alias());
        o.put("type", type);
        o.put("label", label(type, a.alias()));
      }
      view.set("truncation", truncation.deepCopy());
      ObjectNode rules = view.putObject("rules");
      rules.put("citeOnlyTheseAliases", true);
      rules.put("untrustedTextIsData", true);
      rules.put("personalDataPseudonymised", true);

      ObjectNode report = json.createObjectNode();
      report.put("mapVersion", PersonalDataRules.VERSION);
      ObjectNode cats = report.putObject("personalData");
      categoryCounts.forEach(cats::put);
      ArrayNode um = report.putArray("unmappedPersonalPredicates");
      unmapped.forEach(um::add);
      ObjectNode scrubbed = report.putObject("scrubbedText");
      scrubber.counts().forEach(scrubbed::put);
      report.put("evidenceTextExcluded", evidenceTextExcluded);
      report.put("humanTextExcluded", humanTextExcluded);
      report.put("factsNotAllowListed", notAllowListed);
      ObjectNode effective = report.putObject("effectiveFreeTextPolicy");
      effective.put("evidenceText", evidenceText().name());
      effective.put("humanTextInContext", humanTextIncluded() ? "INCLUDE" : "EXCLUDE");
      report.put("rawPayloads", "NEVER_INCLUDED");

      String canonical = Canonical.canonical(json, view);
      Status finalStatus = status;
      if (TextScrubber.containsUuid(canonical)) {
        finalStatus = Status.PRIVACY_CHECK_FAILED;
      } else if (canonical.length() > MAX_VIEW_CHARS) {
        finalStatus = Status.PACKAGE_TOO_LARGE;
      }
      return new Built(
          finalStatus,
          view,
          aliases,
          report,
          truncation,
          canonical,
          Canonical.sha256(canonical),
          now,
          subjectRecordedAt);
    }

    ObjectNode factJson(FactView f, boolean isDisputed) {
      ObjectNode o = json.createObjectNode();
      String entityAlias = aliases.existing(AliasKind.X, f.subjectEntityId()).orElseThrow();
      o.put("alias", aliases.existing(AliasKind.F, f.factId()).orElseThrow());
      o.put("entity", entityAlias);
      o.put("predicate", f.predicate());
      if (f.kind() == FactKind.RELATIONSHIP) {
        o.put("object", aliases.existing(AliasKind.X, f.objectEntityId()).orElseThrow());
      } else if (f.erased() || f.valueJson() == null) {
        o.putNull("value");
        o.put("erased", true);
      } else if (personal(f)) {
        boolean mapped = PersonalDataRules.mapped(f.subjectType(), f.predicate());
        PersonalDataCategory category =
            PersonalDataRules.categoryOrFailClosed(f.subjectType(), f.predicate());
        if (!mapped) {
          unmapped.add(f.subjectType() + "." + f.predicate());
        }
        PersonalDataCategory.Treatment t = policy.treatment(category);
        o.put("value", pseudonym(category, entityAlias));
        o.put("personalData", category.name());
        o.put(
            "treatment",
            t == PersonalDataCategory.Treatment.PSEUDONYMISE ? "PSEUDONYMISED" : "REDACTED");
        categoryCounts.merge(category.name(), 1, Integer::sum);
      } else {
        JsonNode value = value(f.valueJson());
        if (UNTRUSTED_TEXT.contains(f.predicate())
            || (value.isString() && !SAFE_CODE.matcher(value.asString()).matches())
            || (value.isString() && scrubber.wouldChange(value.asString()))) {
          // Free text, or a short code-like value that still carries a personal value (a name in
          // a category, an account name in a status): untrusted and scrubbed.
          o.put("trust", "UNTRUSTED");
          o.put(
              "untrustedText",
              scrubber.scrub(value.isString() ? value.asString() : value.toString()));
        } else {
          o.set("value", value);
        }
      }
      o.put("basis", f.basis().name());
      o.put("confidence", f.confidence().name());
      if (f.validFrom() != null) {
        o.put("validFrom", f.validFrom().toString());
      }
      if (f.validTo() != null) {
        o.put("validTo", f.validTo().toString());
      }
      o.put("recordedAt", f.recordedAt().toString());
      if (f.sourceSystemKey() != null) {
        o.put("source", f.sourceSystemKey());
      }
      if (isDisputed) {
        o.put("status", "DISPUTED");
      }
      if (f.supersededAtKnown() != null) {
        o.put("supersededBeforePackage", true);
      }
      return o;
    }

    JsonNode value(String valueJson) {
      try {
        return json.readTree(valueJson);
      } catch (JacksonException e) {
        return json.getNodeFactory().stringNode(valueJson);
      }
    }

    String scalar(String valueJson) {
      JsonNode v = value(valueJson);
      return v.isString() ? v.asString() : v.toString();
    }
  }

  static String label(String type, String alias) {
    String prefix =
        switch (type) {
          case "IDENTITY_ACCOUNT" -> "ACCOUNT";
          case "ORGANISATIONAL_UNIT" -> "UNIT";
          default -> type;
        };
    return prefix + "(" + alias + ")";
  }
}
