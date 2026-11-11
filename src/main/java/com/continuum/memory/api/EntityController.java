package com.continuum.memory.api;

import com.continuum.memory.app.EntityService;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/memory/entities", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Memory")
public class EntityController {

  public record CreateEntityRequest(@NotBlank String type, UUID id) {}

  private final EntityService entities;

  public EntityController(EntityService entities) {
    this.entities = entities;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "createEntity",
      summary = "Create an identity-only entity. A caller-supplied id makes creation idempotent.")
  public EntityService.EntityView create(
      CommandContext ctx, @Valid @RequestBody CreateEntityRequest request) {
    return entities.create(ctx, request.type(), request.id());
  }

  @GetMapping("/{id}")
  @Operation(operationId = "getEntity", summary = "Read an entity")
  public EntityService.EntityView get(CommandContext ctx, @PathVariable UUID id) {
    return entities.get(ctx, id);
  }
}
