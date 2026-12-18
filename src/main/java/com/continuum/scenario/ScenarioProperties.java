package com.continuum.scenario;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The end-to-end scenario (docs/UNIFIED_DEMONSTRATION.md).
 *
 * <p>Off by default: the scenario API exists only with {@code continuum.scenario.enabled=true}
 * (like the organisation API, which needs {@code continuum.identity.enabled}). Reading runs is then
 * an ordinary permission. Starting one is not: a run creates synthetic sources, people and actors
 * in the tenant and acts as those actors through the product's own services. It is therefore
 * refused in every tenant the operator has not listed here by slug, so no organisation is ever
 * affected unless the operator named it.
 *
 * @param enabled whether the scenario API is served
 * @param showcaseTenants slugs of tenants that hold synthetic data only and may run the scenario
 * @param maxRunsPerDay runs a showcase tenant may start in 24 hours (the showcase run included)
 */
@ConfigurationProperties("continuum.scenario")
public record ScenarioProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue List<String> showcaseTenants,
    @DefaultValue("20") int maxRunsPerDay) {

  public ScenarioProperties {
    showcaseTenants = showcaseTenants == null ? List.of() : List.copyOf(showcaseTenants);
  }

  public boolean isShowcase(String slug) {
    return slug != null && showcaseTenants.contains(slug);
  }
}
