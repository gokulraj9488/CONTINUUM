package com.continuum.assurance;

import com.continuum.assurance.domain.TestRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the closed, compiled-in set of control tests. There is no dynamic loading. */
@Configuration(proxyBeanMethods = false)
public class AssuranceConfig {

  @Bean
  public TestRegistry testRegistry() {
    return TestRegistry.standard();
  }
}
