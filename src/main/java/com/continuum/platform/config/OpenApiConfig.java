package com.continuum.platform.config;

import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI metadata (ADR-016). The spec is generated from code and checked against a committed
 * snapshot.
 */
@Configuration
public class OpenApiConfig {

  static {
    // Free-form JSON documents (rules, finding detail, run reports) are described as objects.
    org.springdoc.core.utils.SpringDocUtils.getConfig()
        .replaceWithClass(tools.jackson.databind.JsonNode.class, java.util.Map.class);
  }

  private static final Map<String, String> ERROR_RESPONSES =
      Map.of(
          "400", "Invalid request",
          "401", "Missing, invalid or unacceptable bearer token",
          "403", "Not authorised for this action under the tenant's policy",
          "404", "Resource not found in the caller's tenant",
          "409", "Conflict with existing state",
          "500", "Unexpected server error");

  static {
    // The command context is derived from the token, never from the request, so it is not an API
    // parameter.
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

  /**
   * Every operation can fail with the same RFC 9457 problem shape; document it once, for all
   * operations.
   */
  @Bean
  OpenApiCustomizer problemResponses() {
    return openApi -> {
      Schema<?> problem =
          new ObjectSchema()
              .description(
                  "RFC 9457 problem details with a stable code and the request correlation id")
              .addProperty("type", new StringSchema())
              .addProperty("title", new StringSchema())
              .addProperty("status", new IntegerSchema())
              .addProperty("detail", new StringSchema())
              .addProperty("code", new StringSchema())
              .addProperty("correlationId", new StringSchema())
              .addProperty("violations", new ArraySchema().items(new StringSchema()));
      problem.setAdditionalProperties(true);
      openApi.getComponents().addSchemas("Problem", problem);
      if (openApi.getPaths() == null) {
        return;
      }
      openApi
          .getPaths()
          .values()
          .forEach(
              item ->
                  item.readOperations()
                      .forEach(
                          op ->
                              ERROR_RESPONSES.forEach(
                                  (code, description) -> {
                                    if (op.getResponses().get(code) == null) {
                                      op.getResponses()
                                          .addApiResponse(
                                              code,
                                              new ApiResponse()
                                                  .description(description)
                                                  .content(
                                                      new Content()
                                                          .addMediaType(
                                                              "application/problem+json",
                                                              new MediaType()
                                                                  .schema(
                                                                      new Schema<>()
                                                                          .$ref(
                                                                              "#/components/schemas/Problem")))));
                                    }
                                  })));
    };
  }
}
