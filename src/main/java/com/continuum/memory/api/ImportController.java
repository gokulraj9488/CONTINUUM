package com.continuum.memory.api;

import com.continuum.memory.app.GrcImportService;
import com.continuum.memory.app.GrcImportService.ImportCommand;
import com.continuum.memory.app.GrcImportService.ImportResult;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * FR-M-12: import of the customer's obligations, policies, controls and risks from a structured
 * file. Every value becomes an ASSERTED fact by the importer, citing the file (registered as
 * evidence with its SHA-256) and its row.
 */
@RestController
@RequestMapping(path = "/api/v1/memory/imports", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Memory")
public class ImportController {

  private final GrcImportService imports;

  public ImportController(GrcImportService imports) {
    this.imports = imports;
  }

  @PostMapping
  @Operation(
      operationId = "importGrcRecords",
      summary =
          "Import obligations, policies, controls and risks from a CSV or JSON file as asserted facts with the file as provenance; dryRun validates without writing")
  public ImportResult importFile(CommandContext ctx, @RequestBody ImportCommand body) {
    return imports.importFile(ctx, body);
  }
}
