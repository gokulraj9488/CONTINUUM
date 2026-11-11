package com.continuum.platform.api;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.outbox.OutboxQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/outbox", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Platform")
public class OutboxController {

  private final OutboxQueryService outbox;

  public OutboxController(OutboxQueryService outbox) {
    this.outbox = outbox;
  }

  @GetMapping("/dead")
  @Operation(
      operationId = "listDeadOutboxEvents",
      summary = "List events that exhausted their retries (failure visibility)")
  public List<OutboxQueryService.DeadEvent> dead(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return outbox.listDead(ctx, limit);
  }
}
