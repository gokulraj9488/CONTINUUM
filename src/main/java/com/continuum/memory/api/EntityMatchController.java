package com.continuum.memory.api;

import com.continuum.memory.resolution.EntityMatchService;
import com.continuum.memory.resolution.EntityMatchService.MatchView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Proposed identity matches awaiting a human decision (FR-M-07). */
@RestController
@RequestMapping(path = "/api/v1/memory/matches", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Memory")
public class EntityMatchController {

  public record DecisionRequest(@NotBlank String decision, String reason) {}

  private final EntityMatchService matches;

  public EntityMatchController(EntityMatchService matches) {
    this.matches = matches;
  }

  @GetMapping
  @Operation(
      operationId = "listPendingMatches",
      summary = "Proposed identity matches that still need a human decision")
  public List<MatchView> pending(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return matches.pending(ctx, limit);
  }

  @PostMapping("/{matchId}/decision")
  @Operation(
      operationId = "decideMatch",
      summary = "Confirm or reject a proposed match. A confirmation is recorded as an assertion.")
  public MatchView decide(
      CommandContext ctx, @PathVariable UUID matchId, @Valid @RequestBody DecisionRequest r) {
    return matches.decide(ctx, matchId, r.decision(), r.reason());
  }
}
