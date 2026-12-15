package com.continuum.investigation.app;

import com.continuum.investigation.app.ActionService.RequestActionCommand;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.investigation.domain.Lifecycle.Impact;
import com.continuum.investigation.domain.Lifecycle.IndependenceRule;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.VersionRow;
import com.continuum.investigation.persistence.TemplateRepository;
import com.continuum.investigation.persistence.TemplateRepository.TemplateRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Investigation templates (FR-I-14): a tenant's standard hypothesis, remediation actions and
 * verification requirements for a recurring finding type.
 *
 * <p>A template is guidance, not authority. Applying one is a single audited command that creates
 * ordinary actions and requirements through exactly the paths a person uses by hand: the applier
 * needs {@code action.request} and {@code verification.define}, a high-impact action still needs an
 * approver, the independence rules are unchanged, and nothing is verified or closed by applying a
 * template. A template holds no account identifiers: the account and its reference at the source
 * are supplied when the template is applied, and the account must be in the investigation's scope.
 */
@Service
public class TemplateService {

  static final int MAX_ACTIONS = 20;
  static final int MAX_REQUIREMENTS = 20;
  private static final Pattern KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");

  /** Stands in for the assignee while a template is validated; never stored. */
  private static final UUID PLACEHOLDER = new UUID(0L, 0L);

  public record TemplateAction(
      String key,
      String description,
      String acceptanceCriteria,
      String impactClass,
      Integer dueInDays) {}

  public record TemplateRequirement(
      String actionKey,
      String method,
      String independenceRule,
      JsonNode predicate,
      JsonNode timing,
      JsonNode retryPolicy,
      Boolean required) {}

  public record TemplateCommand(
      String name,
      String description,
      String ruleKey,
      String hypothesis,
      List<TemplateAction> actions,
      List<TemplateRequirement> requirements,
      Boolean retired,
      Integer expectedVersion) {}

  public record TemplateView(
      UUID templateId,
      int version,
      String name,
      String description,
      String ruleKey,
      String hypothesis,
      List<TemplateAction> actions,
      List<TemplateRequirement> requirements,
      boolean retired,
      UUID recordedBy,
      Instant recordedAt) {}

  public record ApplyCommand(
      UUID templateId, Integer version, UUID assigneeId, UUID entityId, String sourceRef) {}

  private final TemplateRepository templates;
  private final InvestigationRepository investigations;
  private final InvestigationSupport support;
  private final ActionService actions;
  private final VerificationService verification;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;

  public TemplateService(
      TemplateRepository templates,
      InvestigationRepository investigations,
      InvestigationSupport support,
      ActionService actions,
      VerificationService verification,
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation) {
    this.templates = templates;
    this.investigations = investigations;
    this.support = support;
    this.actions = actions;
    this.verification = verification;
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
  }

  // ------------------------------------------------------------------ write

  public TemplateView create(CommandContext ctx, TemplateCommand cmd) {
    Normalised n = normalise(cmd);
    return runner.execute(
        ctx,
        "investigation.template.create",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_TEMPLATE_MANAGE);
          UUID id = UUID.randomUUID();
          TemplateRow row = n.row(id, 1, false, ctx.actor().id(), support.now());
          templates.insert(row, scope.commandId());
          scope.detail("templateId", id);
          scope.detail("version", 1);
          return view(row);
        });
  }

  /** A new version. The version the caller read must still be the latest. */
  public TemplateView revise(CommandContext ctx, UUID templateId, TemplateCommand cmd) {
    Normalised n = normalise(cmd);
    boolean retired = cmd.retired() != null && cmd.retired();
    return runner.execute(
        ctx,
        "investigation.template.revise",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_TEMPLATE_MANAGE);
          scope.detail("templateId", templateId);
          TemplateRow current =
              templates
                  .latest(templateId)
                  .orElseThrow(() -> new NotFoundException("Template not found"));
          if (cmd.expectedVersion() == null || cmd.expectedVersion() != current.version()) {
            throw new ConflictException(
                "TEMPLATE_VERSION_CONFLICT",
                "The template changed since you loaded it; reload and apply your change again");
          }
          TemplateRow row =
              n.row(templateId, current.version() + 1, retired, ctx.actor().id(), support.now());
          try {
            templates.insert(row, scope.commandId());
          } catch (org.springframework.dao.DuplicateKeyException raced) {
            throw new ConflictException(
                "TEMPLATE_VERSION_CONFLICT",
                "The template changed since you loaded it; reload and apply your change again");
          }
          scope.detail("version", row.version());
          scope.detail("retired", retired);
          return view(row);
        });
  }

  // ------------------------------------------------------------------ read

  public List<TemplateView> list(
      CommandContext ctx, String ruleKey, boolean includeRetired, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_TEMPLATE_READ);
          String key = ruleKey == null || ruleKey.isBlank() ? null : ruleKey;
          return templates
              .listLatest(key, includeRetired, Math.max(1, Math.min(limit, 200)))
              .stream()
              .map(this::view)
              .toList();
        });
  }

  public TemplateView get(CommandContext ctx, UUID templateId, Integer version) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_TEMPLATE_READ);
          return view(find(templateId, version));
        });
  }

  // ------------------------------------------------------------------ apply

  public InvestigationView apply(CommandContext ctx, UUID investigationId, ApplyCommand cmd) {
    if (cmd == null || cmd.templateId() == null || cmd.assigneeId() == null) {
      throw new ValidationException(
          "TEMPLATE_APPLY_FIELDS_REQUIRED", "templateId and assigneeId are required");
    }
    return runner.execute(
        ctx,
        "investigation.template.apply",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_TEMPLATE_READ);
          scope.detail("investigationId", investigationId);
          scope.detail("templateId", cmd.templateId());
          support.requireInvestigation(investigationId);
          TemplateRow t = find(cmd.templateId(), cmd.version());
          if (t.retired()) {
            throw new ConflictException(
                "TEMPLATE_RETIRED", "This template is retired and cannot be applied");
          }
          scope.detail("version", t.version());
          InvestigationState state = support.currentState(investigationId);
          if (state != InvestigationState.INVESTIGATING
              && state != InvestigationState.AWAITING_ACTION) {
            throw new ConflictException(
                "ACTION_NOT_ALLOWED_IN_STATE",
                "A template can be applied while the investigation is being investigated or awaiting action, not while it is "
                    + state);
          }
          List<TemplateAction> tActions = actionsOf(t);
          List<TemplateRequirement> tRequirements = requirementsOf(t);
          VersionRow version = support.currentVersion(investigationId);
          boolean needsAccount =
              tRequirements.stream().anyMatch(r -> "CONNECTOR_READBACK".equals(r.method()));
          if (needsAccount) {
            if (cmd.entityId() == null || cmd.sourceRef() == null || cmd.sourceRef().isBlank()) {
              throw new ValidationException(
                  "TEMPLATE_ACCOUNT_REQUIRED",
                  "This template reads the source back: entityId and sourceRef are required");
            }
            if (cmd.sourceRef().length() > 200) {
              throw new ValidationException(
                  "TEMPLATE_ACCOUNT_REQUIRED", "sourceRef is longer than 200 characters");
            }
            if (!version.scopeEntityIds().contains(cmd.entityId())) {
              throw new ValidationException(
                  "TEMPLATE_ENTITY_NOT_IN_SCOPE",
                  "The account must be in the investigation's scope");
            }
          }
          // The template's hypothesis is a starting point: it is used only if there is none yet.
          boolean hypothesisAdded = false;
          if (t.hypothesis() != null
              && (version.hypothesis() == null || version.hypothesis().isBlank())) {
            authorisation.require(ctx, Action.INVESTIGATION_UPDATE);
            investigations.insertVersion(
                investigationId,
                version.version() + 1,
                version.ownerId(),
                version.scopeEntityIds(),
                t.hypothesis(),
                ctx.actor().id(),
                support.now(),
                scope.commandId());
            hypothesisAdded = true;
          }
          // An action that needs approval moves the investigation to AWAITING_APPROVAL, where no
          // further action can be requested; a template holds at most one, and it goes last.
          List<TemplateAction> ordered = new ArrayList<>(tActions);
          ordered.sort(
              (a, b) ->
                  Boolean.compare(
                      Impact.valueOf(a.impactClass()).needsApproval(),
                      Impact.valueOf(b.impactClass()).needsApproval()));
          Instant now = support.now();
          Map<String, UUID> actionIds = new LinkedHashMap<>();
          List<String> requirementIds = new ArrayList<>();
          for (TemplateAction a : ordered) {
            Instant due =
                a.dueInDays() == null ? null : now.plus(Duration.ofDays(a.dueInDays().longValue()));
            UUID actionId =
                actions
                    .requestWithin(
                        ctx,
                        scope,
                        investigationId,
                        new RequestActionCommand(
                            a.description(),
                            cmd.assigneeId(),
                            a.acceptanceCriteria(),
                            due,
                            a.impactClass()))
                    .actionId();
            actionIds.put(a.key(), actionId);
          }
          int requirementCount = 0;
          for (TemplateRequirement r : tRequirements) {
            JsonNode predicate = r.predicate();
            if ("CONNECTOR_READBACK".equals(r.method())) {
              ObjectNode p = ((ObjectNode) predicate).deepCopy();
              p.put("entityId", cmd.entityId().toString());
              p.put("sourceRef", cmd.sourceRef());
              predicate = p;
            }
            DefineCommand define =
                new DefineCommand(
                    actionIds.get(r.actionKey()),
                    predicate,
                    r.method(),
                    r.independenceRule(),
                    r.timing(),
                    r.retryPolicy(),
                    r.required());
            requirementIds.add(
                verification
                    .defineWithin(ctx, scope, investigationId, define, verification.prepare(define))
                    .requirementId()
                    .toString());
            requirementCount++;
          }
          Map<String, Object> payload = new LinkedHashMap<>();
          payload.put("templateId", t.templateId().toString());
          payload.put("templateVersion", t.version());
          payload.put("actions", actionIds.size());
          payload.put("requirements", requirementCount);
          payload.put("hypothesisAdded", hypothesisAdded);
          support.event(ctx, scope, investigationId, "TEMPLATE_APPLIED", payload);
          scope.detail("actions", actionIds.size());
          scope.detail("requirements", requirementCount);
          // The audit record lists everything the template created.
          scope.detail("actionId", actionIds.values().stream().map(UUID::toString).toList());
          scope.detail("requirementId", requirementIds);
          return support.view(investigationId, null, false);
        });
  }

  // ------------------------------------------------------------------ validation

  private record Normalised(
      String name,
      String description,
      String ruleKey,
      String hypothesis,
      String actionsJson,
      String requirementsJson) {
    TemplateRow row(UUID id, int version, boolean retired, UUID by, Instant at) {
      return new TemplateRow(
          id,
          version,
          name,
          description,
          ruleKey,
          hypothesis,
          actionsJson,
          requirementsJson,
          retired,
          by,
          at);
    }
  }

  /**
   * Checks the whole template against the same rules a person meets when requesting actions and
   * defining requirements by hand, so that a template that is accepted can be applied.
   */
  private Normalised normalise(TemplateCommand cmd) {
    if (cmd == null) {
      throw new ValidationException("BODY_REQUIRED", "A request body is required");
    }
    String name = text(cmd.name(), 200, "name", true);
    String description = text(cmd.description(), 2000, "description", false);
    String ruleKey = text(cmd.ruleKey(), 200, "ruleKey", false);
    String hypothesis = text(cmd.hypothesis(), 2000, "hypothesis", false);
    List<TemplateAction> as = cmd.actions() == null ? List.of() : cmd.actions();
    List<TemplateRequirement> rs = cmd.requirements() == null ? List.of() : cmd.requirements();
    if (as.isEmpty() || as.size() > MAX_ACTIONS) {
      throw new ValidationException(
          "TEMPLATE_ACTIONS_INVALID", "A template has between 1 and " + MAX_ACTIONS + " actions");
    }
    if (rs.size() > MAX_REQUIREMENTS) {
      throw new ValidationException(
          "TEMPLATE_REQUIREMENTS_INVALID",
          "A template has at most " + MAX_REQUIREMENTS + " verification requirements");
    }
    Map<String, Impact> impacts = new HashMap<>();
    Set<String> keys = new HashSet<>();
    int needingApproval = 0;
    List<TemplateAction> actionsOut = new ArrayList<>();
    for (TemplateAction a : as) {
      if (a == null || a.key() == null || !KEY.matcher(a.key()).matches() || !keys.add(a.key())) {
        throw new ValidationException(
            "TEMPLATE_ACTION_KEY_INVALID",
            "Each action needs a unique key of lower-case letters, digits and hyphens");
      }
      if (a.dueInDays() != null && (a.dueInDays() < 1 || a.dueInDays() > 366)) {
        throw new ValidationException(
            "TEMPLATE_DUE_INVALID", "dueInDays is between 1 and 366 when given");
      }
      Impact impact =
          ActionService.validateRequest(
              new RequestActionCommand(
                  a.description(), PLACEHOLDER, a.acceptanceCriteria(), null, a.impactClass()));
      if (impact.needsApproval()) {
        needingApproval++;
      }
      impacts.put(a.key(), impact);
      actionsOut.add(
          new TemplateAction(
              a.key(), a.description(), a.acceptanceCriteria(), impact.name(), a.dueInDays()));
    }
    if (needingApproval > 1) {
      throw new ValidationException(
          "TEMPLATE_HIGH_IMPACT_LIMIT",
          "A template may contain at most one high- or critical-impact action: each needs its own approval");
    }
    List<Map<String, Object>> requirementsOut = new ArrayList<>();
    for (TemplateRequirement r : rs) {
      if (r == null || r.actionKey() == null || !impacts.containsKey(r.actionKey())) {
        throw new ValidationException(
            "TEMPLATE_REQUIREMENT_ACTION_INVALID",
            "Each verification requirement names the key of one of the template's actions");
      }
      if (r.predicate() == null || !r.predicate().isObject()) {
        throw new ValidationException(
            "REQUIREMENT_FIELDS_REQUIRED", "predicate and method are required");
      }
      if (r.predicate().has("entityId") || r.predicate().has("sourceRef")) {
        throw new ValidationException(
            "TEMPLATE_PREDICATE_HAS_IDENTIFIER",
            "A template names no account: entityId and sourceRef are given when it is applied");
      }
      if (r.timing() != null
          && VerificationService.SCHEDULED.equals(r.timing().path("kind").asString())) {
        throw new ValidationException(
            "TEMPLATE_TIMING_SCHEDULED",
            "A template cannot fix a date; use immediate or periodic timing, or set the time when"
                + " defining the requirement on the investigation");
      }
      JsonNode probe = r.predicate();
      if ("CONNECTOR_READBACK".equals(r.method())) {
        ObjectNode p = ((ObjectNode) r.predicate()).deepCopy();
        p.put("entityId", PLACEHOLDER.toString());
        p.put("sourceRef", "placeholder");
        probe = p;
      }
      VerificationService.Prepared prepared =
          verification.prepare(
              new DefineCommand(
                  null,
                  probe,
                  r.method(),
                  r.independenceRule(),
                  r.timing(),
                  r.retryPolicy(),
                  r.required()));
      if (prepared.rule() == IndependenceRule.NONE && impacts.get(r.actionKey()) != Impact.LOW) {
        throw new ValidationException(
            "INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT",
            "No independence is allowed only for low-impact actions");
      }
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("actionKey", r.actionKey());
      out.put("method", prepared.method().name());
      out.put("independenceRule", prepared.rule().name());
      out.put("predicate", r.predicate());
      out.put("timing", prepared.timing());
      out.put("retryPolicy", prepared.retry());
      out.put("required", prepared.required());
      requirementsOut.add(out);
    }
    return new Normalised(
        name,
        description,
        ruleKey,
        hypothesis,
        support.toJson(actionsOut),
        support.toJson(requirementsOut));
  }

  private static String text(String value, int max, String field, boolean required) {
    if (value == null || value.isBlank()) {
      if (required) {
        throw new ValidationException("FIELD_REQUIRED", field + " is required");
      }
      return null;
    }
    if (value.length() > max) {
      throw new ValidationException(
          "FIELD_TOO_LONG", field + " is longer than " + max + " characters");
    }
    return value;
  }

  private TemplateRow find(UUID templateId, Integer version) {
    return (version == null ? templates.latest(templateId) : templates.version(templateId, version))
        .orElseThrow(() -> new NotFoundException("Template not found"));
  }

  private TemplateView view(TemplateRow t) {
    return new TemplateView(
        t.templateId(),
        t.version(),
        t.name(),
        t.description(),
        t.ruleKey(),
        t.hypothesis(),
        actionsOf(t),
        requirementsOf(t),
        t.retired(),
        t.recordedBy(),
        t.recordedAt());
  }

  private List<TemplateAction> actionsOf(TemplateRow t) {
    List<TemplateAction> out = new ArrayList<>();
    for (JsonNode a : support.tree(t.actionsJson())) {
      out.add(
          new TemplateAction(
              a.path("key").asString(),
              a.path("description").asString(),
              a.path("acceptanceCriteria").asString(),
              a.path("impactClass").asString(),
              a.path("dueInDays").isNumber() ? a.path("dueInDays").asInt() : null));
    }
    return out;
  }

  private List<TemplateRequirement> requirementsOf(TemplateRow t) {
    List<TemplateRequirement> out = new ArrayList<>();
    for (JsonNode r : support.tree(t.requirementsJson())) {
      out.add(
          new TemplateRequirement(
              r.path("actionKey").asString(),
              r.path("method").asString(),
              r.path("independenceRule").asString(),
              r.get("predicate"),
              r.get("timing"),
              r.get("retryPolicy"),
              r.path("required").asBoolean(true)));
    }
    return out;
  }
}
