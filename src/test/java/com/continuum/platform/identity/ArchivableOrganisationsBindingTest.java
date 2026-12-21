package com.continuum.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * Proves, with the same binder the application uses, which operating-system environment variable
 * sets the list of organisations that may be archived, and that it is empty when nothing is set.
 */
class ArchivableOrganisationsBindingTest {

  private static IdentityProperties bind(Map<String, Object> environment) {
    MutablePropertySources sources = new MutablePropertySources();
    sources.addFirst(new SystemEnvironmentPropertySource("systemEnvironment", environment));
    return new Binder(ConfigurationPropertySources.from(sources))
        .bindOrCreate("continuum.identity", IdentityProperties.class);
  }

  @Test
  void theListIsEmptyWhenNothingIsConfigured() {
    assertThat(bind(Map.of()).archivableOrganisations()).isEmpty();
  }

  @Test
  void theIndexedEnvironmentVariableNamesOneOrganisation() {
    assertThat(
            bind(Map.of("CONTINUUM_IDENTITY_ARCHIVABLEORGANISATIONS_0", "accidental-test"))
                .archivableOrganisations())
        .containsExactly("accidental-test");
  }

  @Test
  void theUnindexedEnvironmentVariableIsACommaSeparatedList() {
    assertThat(
            bind(Map.of("CONTINUUM_IDENTITY_ARCHIVABLEORGANISATIONS", "a-one,b-two"))
                .archivableOrganisations())
        .containsExactly("a-one", "b-two");
  }

  @Test
  void aMisspeltVariableDoesNotBindAndLeavesTheListEmpty() {
    assertThat(
            bind(Map.of("CONTINUUM_IDENTITY_ARCHIVABLE_ORGANISATION_0", "x-one"))
                .archivableOrganisations())
        .isEmpty();
  }

  @Test
  void theDottedPropertyFormBindsToo() {
    MutablePropertySources sources = new MutablePropertySources();
    sources.addFirst(
        new MapPropertySource(
            "p", Map.of("continuum.identity.archivable-organisations[0]", "accidental-test")));
    assertThat(
            new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("continuum.identity", IdentityProperties.class)
                .archivableOrganisations())
        .containsExactly("accidental-test");
  }
}
