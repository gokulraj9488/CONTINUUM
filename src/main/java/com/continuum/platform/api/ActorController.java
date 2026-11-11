package com.continuum.platform.api;

import com.continuum.platform.actor.ActorAdminService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.ActorView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/actors", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Platform")
public class ActorController {

  public record CreateActorRequest(
      @NotNull ActorType type,
      @NotBlank @Size(max = 255) String subject,
      @NotBlank @Size(max = 200) String displayName,
      @NotNull List<@NotBlank String> roles,
      List<@NotBlank String> sourceSystemGrants) {}

  private final ActorAdminService actors;

  public ActorController(ActorAdminService actors) {
    this.actors = actors;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "createActor",
      summary = "Register an actor with roles and source-system grants")
  public ActorView create(CommandContext ctx, @Valid @RequestBody CreateActorRequest request) {
    return actors.create(
        ctx,
        new ActorAdminService.CreateActor(
            request.type(),
            request.subject(),
            request.displayName(),
            request.roles(),
            request.sourceSystemGrants() == null ? List.of() : request.sourceSystemGrants()));
  }

  @GetMapping
  @Operation(operationId = "listActors", summary = "List the tenant's actors")
  public List<ActorView> list(CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return actors.list(ctx, limit);
  }
}
