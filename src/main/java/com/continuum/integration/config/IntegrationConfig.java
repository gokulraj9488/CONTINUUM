package com.continuum.integration.config;

import com.continuum.integration.domain.MappingCatalog;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class IntegrationConfig {

  @Bean
  MappingCatalog mappingCatalog(JsonMapper json) {
    return new MappingCatalog(json);
  }
}
