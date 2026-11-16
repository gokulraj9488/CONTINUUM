package com.continuum.platform.ai.gateway;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.policy.ModelCatalogue;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.tenancy.TenantTransactions;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Service;

/** The model catalogue as a tenant administrator or auditor sees it: no secrets, no keys. */
@Service
public class AiCatalogueQuery {

  public record Model(
      String key,
      String provider,
      String modelId,
      String status,
      String region,
      boolean nativeJsonSchema,
      BigDecimal priceInputPerMtokUsd,
      BigDecimal priceOutputPerMtokUsd,
      boolean providerConfigured,
      String circuit,
      boolean routable) {}

  public record Catalogue(
      boolean globallyEnabled, boolean candidateModelsRoutable, List<Model> models) {}

  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final ModelCatalogue catalogue;
  private final ModelGateway gateway;
  private final AiProperties properties;

  public AiCatalogueQuery(
      TenantTransactions transactions,
      AuthorisationService authorisation,
      ModelCatalogue catalogue,
      ModelGateway gateway,
      AiProperties properties) {
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.catalogue = catalogue;
    this.gateway = gateway;
    this.properties = properties;
  }

  public Catalogue get(CommandContext ctx) {
    transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AI_POLICY_READ);
          return null;
        });
    List<Model> models =
        catalogue.all().stream()
            .map(
                e -> {
                  boolean configured = gateway.configuredProviders().contains(e.providerId());
                  boolean routable =
                      configured
                          && (e.status() == ModelCatalogue.Status.APPROVED
                              || (e.status() == ModelCatalogue.Status.CANDIDATE
                                  && properties.allowCandidateModels()));
                  return new Model(
                      e.key(),
                      e.providerId(),
                      e.modelId(),
                      e.status().name(),
                      e.region(),
                      e.nativeJsonSchema(),
                      e.priceInputPerMtokUsd(),
                      e.priceOutputPerMtokUsd(),
                      configured,
                      gateway.circuitState(e.providerId()),
                      routable);
                })
            .toList();
    return new Catalogue(properties.enabled(), properties.allowCandidateModels(), models);
  }
}
