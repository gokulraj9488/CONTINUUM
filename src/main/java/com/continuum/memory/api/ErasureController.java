package com.continuum.memory.api;

import com.continuum.memory.app.ErasureService;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/memory/entities", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Memory")
public class ErasureController {

  public record ErasureRequest(
      @NotBlank @Size(max = 1000) String reason,
      @NotBlank @Size(max = 500) String legalBasisReference) {}

  private final ErasureService erasure;

  public ErasureController(ErasureService erasure) {
    this.erasure = erasure;
  }

  @PostMapping("/{id}/erasure")
  @Operation(
      operationId = "eraseDataSubject",
      summary =
          "Controlled erasure of a person's personal content in live storage. Backups, logs and external"
              + " copies are not reached.")
  public ErasureService.ErasureOutcome erase(
      CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody ErasureRequest request) {
    return erasure.erase(ctx, id, request.reason(), request.legalBasisReference());
  }
}
