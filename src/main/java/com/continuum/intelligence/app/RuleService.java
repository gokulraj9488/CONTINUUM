package com.continuum.intelligence.app;

import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.RuleVersionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rule versions are immutable. Editing a rule means creating a new version; activation is a
 * separate, audited act with an effective date, and deactivation is another. Nothing a rule author
 * writes is ever executed: the document is validated against the closed vocabulary and stored.
 */
@Service
public class RuleService {

  private static final List<String> BUILT_IN =
      List.of("R-ACCESS-001", "R-ACCESS-002", "R-CONTROL-001", "R-VENDOR-001", "R-IDENTITY-001");

  public record RuleView(
      String ruleKey,
      int version,
      String hash,
      Instant createdAt,
      String state,
      JsonNode document) {}

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final IntelligenceRepository repository;
  private final RuleCatalog catalog;
  private final JsonMapper json;
  private final Clock clock;

  public RuleService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      IntelligenceRepository repository,
      RuleCatalog catalog,
      JsonMapper json,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.catalog = catalog;
    this.json = json;
    this.clock = clock;
  }

  public RuleView createVersion(CommandContext ctx, JsonNode document) {
    return runner.execute(
        ctx,
        "intelligence.rule.create_version",
        scope -> {
          authorisation.require(ctx, Action.RULE_AUTHOR);
          return create(ctx, document, scope);
        });
  }

  private RuleView create(
      CommandContext ctx, JsonNode document, com.continuum.platform.command.CommandScope scope) {
    String text = json.writeValueAsString(document);
    Rule rule = catalog.parse(text);
    int version = repository.nextRuleVersion(rule.ruleKey());
    Instant now = TimeSupport.now(clock);
    repository.insertRuleVersion(
        rule.ruleKey(), version, text, sha256(text), ctx.actor().id(), now, scope.commandId());
    scope.detail("ruleKey", rule.ruleKey());
    scope.detail("version", version);
    return view(repository.findRuleVersion(rule.ruleKey(), version).orElseThrow());
  }

  public RuleView activate(CommandContext ctx, String ruleKey, int version, Instant effectiveFrom) {
    return runner.execute(
        ctx,
        "intelligence.rule.activate",
        scope -> {
          authorisation.require(ctx, Action.RULE_ACTIVATE);
          RuleVersionRow row =
              repository
                  .findRuleVersion(ruleKey, version)
                  .orElseThrow(() -> new NotFoundException("Rule version not found"));
          Instant now = TimeSupport.now(clock);
          repository.insertActivation(
              ruleKey,
              version,
              "ACTIVE",
              effectiveFrom != null ? effectiveFrom : now,
              now,
              ctx.actor().id(),
              scope.commandId());
          scope.detail("ruleKey", ruleKey);
          scope.detail("version", version);
          return view(row);
        });
  }

  public RuleView deactivate(CommandContext ctx, String ruleKey) {
    return runner.execute(
        ctx,
        "intelligence.rule.deactivate",
        scope -> {
          authorisation.require(ctx, Action.RULE_ACTIVATE);
          Optional<String> state = repository.latestActivationState(ruleKey);
          if (state.isEmpty()) {
            throw new NotFoundException("The rule was never activated");
          }
          if (state.get().equals("INACTIVE")) {
            scope.outcome(AuditOutcome.DUPLICATE);
          }
          List<RuleVersionRow> versions =
              repository.listRuleVersions().stream()
                  .filter(v -> v.ruleKey().equals(ruleKey))
                  .toList();
          RuleVersionRow last = versions.get(versions.size() - 1);
          Instant now = TimeSupport.now(clock);
          if (!state.get().equals("INACTIVE")) {
            // The version recorded is the latest activation's version, found through the active
            // list.
            int active =
                repository.activeRules(now.plusSeconds(1)).stream()
                    .filter(a -> a.ruleKey().equals(ruleKey))
                    .map(a -> a.version())
                    .findFirst()
                    .orElse(last.version());
            repository.insertActivation(
                ruleKey, active, "INACTIVE", now, now, ctx.actor().id(), scope.commandId());
          }
          scope.detail("ruleKey", ruleKey);
          return view(last);
        });
  }

  /** Installs the built-in rules for the tenant and activates them. Idempotent. */
  public List<RuleView> installBuiltIns(CommandContext ctx) {
    return runner.execute(
        ctx,
        "intelligence.rule.install_builtin",
        scope -> {
          authorisation.require(ctx, Action.RULE_AUTHOR);
          authorisation.require(ctx, Action.RULE_ACTIVATE);
          Instant now = TimeSupport.now(clock);
          List<RuleView> out = new ArrayList<>();
          for (String key : BUILT_IN) {
            String text = builtIn(key);
            Rule rule = catalog.parse(text);
            String canonical = json.writeValueAsString(json.readTree(text));
            String hash = HexFormat.of().formatHex(sha256(canonical));
            RuleVersionRow existing =
                repository.listRuleVersions().stream()
                    .filter(v -> v.ruleKey().equals(key) && v.hashHex().equals(hash))
                    .findFirst()
                    .orElse(null);
            if (existing == null) {
              int version = repository.nextRuleVersion(key);
              repository.insertRuleVersion(
                  key,
                  version,
                  canonical,
                  sha256(canonical),
                  ctx.actor().id(),
                  now,
                  scope.commandId());
              existing = repository.findRuleVersion(key, version).orElseThrow();
            }
            final RuleVersionRow current = existing;
            boolean activeSame =
                repository.activeRules(now.plusSeconds(1)).stream()
                    .anyMatch(a -> a.ruleKey().equals(key) && a.version() == current.version());
            if (!activeSame) {
              repository.insertActivation(
                  key, existing.version(), "ACTIVE", now, now, ctx.actor().id(), scope.commandId());
            }
            out.add(view(existing));
          }
          scope.detail("installed", out.size());
          return out;
        });
  }

  public List<RuleView> list(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.RULE_READ);
          return repository.listRuleVersions().stream().map(this::view).toList();
        });
  }

  public RuleView get(CommandContext ctx, String ruleKey, int version) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.RULE_READ);
          return view(
              repository
                  .findRuleVersion(ruleKey, version)
                  .orElseThrow(() -> new NotFoundException("Rule version not found")));
        });
  }

  private RuleView view(RuleVersionRow r) {
    Instant now = TimeSupport.now(clock);
    boolean active =
        repository.activeRules(now.plusSeconds(1)).stream()
            .anyMatch(a -> a.ruleKey().equals(r.ruleKey()) && a.version() == r.version());
    return new RuleView(
        r.ruleKey(),
        r.version(),
        r.hashHex(),
        r.createdAt(),
        active ? "ACTIVE" : "INACTIVE",
        json.readTree(r.documentJson()));
  }

  private static String builtIn(String key) {
    try (InputStream in =
        RuleService.class.getResourceAsStream("/intelligence/rules/" + key + ".json")) {
      if (in == null) {
        throw new ValidationException("RULE_BUILTIN_MISSING", "Built-in rule missing: " + key);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] sha256(String text) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
