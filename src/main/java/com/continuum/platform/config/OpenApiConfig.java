package com.continuum.platform.config;

import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI metadata (ADR-016). The spec is generated from code and checked against a committed snapshot. */
@Configuration
public class OpenApiConfig {

  static {
    // The command context is derived from the token, never from the request, so it is not an API parameter.
    SpringDocUtils.getConfig().addRequestWrapperToIgnore(CommandContext.class);
  }

  @Bean
  OpenAPI continuumOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("CONTINUUM API")
                .version("v1")
                .description(
                    "Persistent organisational memory and platform APIs (Phase 2). Every call is scoped to the"
                        + " tenant resolved from the bearer token."))
        .components(
            new Components()
                .addSecuritySchemes(
                    "bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
        .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
  }
}
