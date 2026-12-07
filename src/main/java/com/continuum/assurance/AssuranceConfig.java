package com.continuum.assurance;

import com.continuum.assurance.domain.ControlFamilies;
import com.continuum.assurance.domain.TestRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the closed, compiled-in set of control families and their tests. There is no dynamic
 * loading.
 */
@Configuration(proxyBeanMethods = false)
public class AssuranceConfig {

  @Bean
  public ControlFamilies controlFamilies() {
    return ControlFamilies.standard();
  }

  @Bean
  public TestRegistry testRegistry(ControlFamilies families) {
    return families.registry();
  }
}
