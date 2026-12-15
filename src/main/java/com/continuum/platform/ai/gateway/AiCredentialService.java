package com.continuum.platform.ai.gateway;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.provider.ModelProvider;
import com.continuum.platform.ai.provider.ModelProviders;
import com.continuum.platform.ai.provider.ProviderCallContext;
import com.continuum.platform.ai.provider.ProviderFailure;
import com.continuum.platform.ai.provider.ProviderRequest;
import com.continuum.platform.ai.provider.ProviderResponse;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretBox;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Organisation-held AI provider credentials: set, rotate (set again), revoke, test, and the
 * decryption of the current key for exactly one model call (V028). A key is never returned; the
 * console sees the fingerprint and last four characters only. Tenant credentials are refused unless
 * {@code continuum.ai.tenant-credentials} is on (it is off in the public demonstration).
 */
@Service
public class AiCredentialService {

  public static final String KEY_REF = "aicredential";

  public record CredentialView(
      String providerId,
      boolean hosted,
      boolean tenantCredential,
      String fingerprint,
      String lastFour,
      Instant setAt,
      UUID setBy,
      List<String> approvedModels) {}

  public record TestResult(
      String providerId,
      String modelId,
      boolean ok,
      String code,
      long latencyMs,
      boolean deterministicTestModel,
      String note) {}

  private final JdbcClient jdbc;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final SecretBox box;
  private final ModelProviders providers;
  private final AiProperties properties;
  private final Clock clock;
  private final JsonMapper json;

  public AiCredentialService(
      JdbcClient jdbc,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      CommandRunner runner,
      SecretBox box,
      ModelProviders providers,
      AiProperties properties,
      Clock clock,
      JsonMapper json) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.runner = runner;
    this.box = box;
    this.providers = providers;
    this.properties = properties;
    this.clock = clock;
    this.json = json;
  }

  public List<CredentialView> list(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AI_PROVIDER_READ);
          List<CredentialView> out = new ArrayList<>();
          for (String id : providers.ids().stream().sorted().toList()) {
            ModelProvider p = providers.get(id).orElseThrow();
            Optional<Map<String, Object>> current = current(id);
            out.add(
                new CredentialView(
                    id,
                    p.hosted(),
                    current.isPresent(),
                    current.map(m -> (String) m.get("fingerprint")).orElse(null),
                    current.map(m -> (String) m.get("last_four")).orElse(null),
                    current.map(m -> ((Timestamp) m.get("recorded_at")).toInstant()).orElse(null),
                    current.map(m -> (UUID) m.get("recorded_by")).orElse(null),
                    properties.catalogue().stream()
                        .filter(c -> c.provider().equals(id) && "APPROVED".equals(c.status()))
                        .map(AiProperties.Model::modelId)
                        .toList()));
          }
          return out;
        });
  }

  public CredentialView set(CommandContext ctx, String providerId, String apiKey) {
    requireTenantCredentials();
    ModelProvider p = hostedProvider(providerId);
    String key = apiKey == null ? "" : apiKey.strip();
    if (key.length() < 16 || key.length() > 500 || key.chars().anyMatch(Character::isWhitespace)) {
      throw new ValidationException("CREDENTIAL_INVALID", "Enter the provider's API key");
    }
    byte[] sealed =
        box.seal(
            KEY_REF,
            ctx.tenantId(),
            key.getBytes(StandardCharsets.UTF_8),
            aad(ctx.tenantId(), p.id()));
    String fingerprint = fingerprint(key);
    String lastFour = key.substring(key.length() - 4);
    runner.execute(
        ctx,
        "ai.provider.credential.set",
        scope -> {
          authorisation.require(ctx, Action.AI_PROVIDER_MANAGE);
          scope.detail("providerId", p.id());
          scope.detail("fingerprint", fingerprint);
          jdbc.sql(
                  """
                  INSERT INTO platform.ai_credential_event (tenant_id, provider_id, action, ciphertext, fingerprint,
                                                            last_four, recorded_by)
                  VALUES (:t, :p, 'SET', :c, :f, :l, :by)
                  """)
              .param("t", ctx.tenantId())
              .param("p", p.id())
              .param("c", sealed)
              .param("f", fingerprint)
              .param("l", lastFour)
              .param("by", ctx.actor().id())
              .update();
          return null;
        });
    return list(ctx).stream().filter(v -> v.providerId().equals(p.id())).findFirst().orElseThrow();
  }

  public void revoke(CommandContext ctx, String providerId) {
    requireTenantCredentials();
    ModelProvider p = hostedProvider(providerId);
    runner.execute(
        ctx,
        "ai.provider.credential.revoke",
        scope -> {
          authorisation.require(ctx, Action.AI_PROVIDER_MANAGE);
          scope.detail("providerId", p.id());
          jdbc.sql(
                  """
                  INSERT INTO platform.ai_credential_event (tenant_id, provider_id, action, recorded_by)
                  VALUES (:t, :p, 'REVOKE', :by)
                  """)
              .param("t", ctx.tenantId())
              .param("p", p.id())
              .param("by", ctx.actor().id())
              .update();
          return null;
        });
  }

  /**
   * Tests a provider with a minimal request (at most 16 output tokens) through the tenant's key, or
   * the platform key. The model must be in the platform catalogue. Audited; the key never leaves.
   */
  public TestResult test(CommandContext ctx, String providerId, String modelId) {
    ModelProvider p =
        providers
            .get(providerId)
            .orElseThrow(
                () ->
                    new ValidationException(
                        "PROVIDER_NOT_AVAILABLE", "This provider is not configured"));
    AiProperties.Model model =
        properties.catalogue().stream()
            .filter(c -> c.provider().equals(p.id()))
            .filter(c -> modelId == null || c.modelId().equals(modelId))
            .findFirst()
            .orElseThrow(
                () ->
                    new ValidationException(
                        "MODEL_NOT_IN_CATALOGUE", "Choose a model from the catalogue"));
    Optional<ProviderCallContext.Credential> credential =
        transactions.executeReadOnly(
            ctx.tenantId(),
            () -> {
              authorisation.require(ctx, Action.AI_PROVIDER_MANAGE);
              return credentialInTransaction(p.id());
            });
    ProviderRequest request =
        new ProviderRequest(
            "connectivity-" + UUID.randomUUID(),
            model.modelId(),
            "Answer with the JSON object {\"ok\": true} and nothing else.",
            "Connectivity check.",
            json.readTree(
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"ok\"],\"properties\":{\"ok\":{\"type\":\"boolean\"}}}"),
            model.nativeJsonSchema(),
            16,
            null,
            null,
            Duration.ofSeconds(20));
    Instant started = clock.instant();
    String code = "OK";
    boolean ok;
    if (!p.hosted()) {
      // The deterministic test model or a local server: nothing to authenticate, nothing billed.
      ok = true;
    } else
      try {
        ProviderResponse r =
            ProviderCallContext.with(
                credential.orElse(null),
                () -> {
                  try {
                    return p.generate(request);
                  } catch (ProviderFailure f) {
                    throw new FailureCarrier(f);
                  }
                });
        ok = r.rawText() != null && !r.rawText().isBlank();
      } catch (FailureCarrier f) {
        ok = false;
        code = f.failure.code();
      }
    long ms = Duration.between(started, clock.instant()).toMillis();
    boolean ok2 = ok;
    String code2 = code;
    runner.execute(
        ctx,
        "ai.provider.test",
        scope -> {
          scope.detail("providerId", p.id());
          scope.detail("modelId", model.modelId());
          scope.detail("ok", ok2);
          scope.detail("code", code2);
          scope.detail("tenantCredential", credential.isPresent());
          return null;
        });
    boolean stub = !p.hosted() && p.id().startsWith("stub");
    return new TestResult(
        p.id(),
        model.modelId(),
        ok,
        code,
        ms,
        stub,
        stub
            ? "The deterministic test model answers locally; no provider was contacted."
            : credential.isPresent()
                ? "Tested with the organisation's own key."
                : "Tested with the platform key.");
  }

  /** Recent model calls of the organisation by provider, model and outcome (the last 30 days). */
  public List<Map<String, Object>> usage(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AI_PROVIDER_READ);
          return jdbc.sql(
                  """
                  SELECT i.provider_id, i.model_id, count(*) AS calls,
                         min(i.started_at) AS first_call, max(i.started_at) AS last_call
                    FROM enrichment.invocation i
                   WHERE i.tenant_id = :t AND i.started_at > now() - interval '30 days'
                   GROUP BY i.provider_id, i.model_id ORDER BY calls DESC
                  """)
              .param("t", ctx.tenantId())
              .query(
                  (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("providerId", rs.getString("provider_id"));
                    m.put("modelId", rs.getString("model_id"));
                    m.put("calls", rs.getLong("calls"));
                    m.put("firstCall", rs.getTimestamp("first_call").toInstant());
                    m.put("lastCall", rs.getTimestamp("last_call").toInstant());
                    return m;
                  })
              .list();
        });
  }

  /**
   * The tenant's current key for a provider, decrypted, for one call (gateway, outside any
   * transaction: it opens its own short read-only one).
   */
  public Optional<ProviderCallContext.Credential> credentialFor(UUID tenantId, String providerId) {
    if (!properties.tenantCredentials() || tenantId == null) {
      return Optional.empty();
    }
    return transactions.executeReadOnly(tenantId, () -> credentialInTransaction(providerId));
  }

  private Optional<ProviderCallContext.Credential> credentialInTransaction(String providerId) {
    if (!properties.tenantCredentials()) {
      return Optional.empty();
    }
    UUID tenant = TenantContext.require();
    return current(providerId)
        .map(
            m ->
                new ProviderCallContext.Credential(
                    providerId,
                    new String(
                        box.open(
                            KEY_REF, tenant, (byte[]) m.get("ciphertext"), aad(tenant, providerId)),
                        StandardCharsets.UTF_8)));
  }

  private Optional<Map<String, Object>> current(String providerId) {
    return jdbc.sql(
            """
            SELECT action, ciphertext, fingerprint, last_four, recorded_at, recorded_by
              FROM platform.ai_credential_event
             WHERE tenant_id = :t AND provider_id = :p ORDER BY id DESC LIMIT 1
            """)
        .param("t", TenantContext.require())
        .param("p", providerId)
        .query(
            (rs, i) -> {
              Map<String, Object> m = new LinkedHashMap<>();
              m.put("action", rs.getString("action"));
              m.put("ciphertext", rs.getBytes("ciphertext"));
              m.put("fingerprint", rs.getString("fingerprint"));
              m.put("last_four", rs.getString("last_four"));
              m.put("recorded_at", rs.getTimestamp("recorded_at"));
              m.put("recorded_by", rs.getObject("recorded_by", UUID.class));
              return m;
            })
        .optional()
        .filter(m -> "SET".equals(m.get("action")));
  }

  private ModelProvider hostedProvider(String providerId) {
    ModelProvider p =
        providers
            .get(providerId)
            .orElseThrow(
                () ->
                    new ValidationException(
                        "PROVIDER_NOT_AVAILABLE", "This provider is not configured"));
    if (!p.hosted()) {
      throw new ValidationException("PROVIDER_NOT_HOSTED", "This provider takes no API key");
    }
    return p;
  }

  private void requireTenantCredentials() {
    if (!properties.tenantCredentials()) {
      throw new ValidationException(
          "TENANT_CREDENTIALS_DISABLED",
          "Organisation-held AI keys are not enabled in this environment");
    }
    if (!box.available(KEY_REF)) {
      throw new IllegalStateException(
          "No key-encryption key under the secret reference " + KEY_REF);
    }
  }

  static String aad(UUID tenantId, String providerId) {
    return "ai-credential|" + tenantId + "|" + providerId;
  }

  static String fingerprint(String key) {
    try {
      byte[] h =
          MessageDigest.getInstance("SHA-256")
              .digest(("fp|" + key).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(h).substring(0, 16);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final class FailureCarrier extends RuntimeException {
    private final ProviderFailure failure;

    FailureCarrier(ProviderFailure failure) {
      super(null, null, false, false);
      this.failure = failure;
    }
  }
}
