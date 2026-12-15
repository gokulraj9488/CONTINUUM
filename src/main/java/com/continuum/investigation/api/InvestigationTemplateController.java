package com.continuum.investigation.api;

import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.TemplateService;
import com.continuum.investigation.app.TemplateService.ApplyCommand;
import com.continuum.investigation.app.TemplateService.TemplateCommand;
import com.continuum.investigation.app.TemplateService.TemplateView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Investigation templates (FR-I-14): a tenant's standard hypothesis, actions and verification
 * requirements for a recurring finding type. Applying a template creates ordinary actions and
 * requirements under the same rules as defining them by hand; it verifies and closes nothing.
 */
@RestController
@Tag(name = "Investigation templates")
public class InvestigationTemplateController {

  private final TemplateService templates;

  public InvestigationTemplateController(TemplateService templates) {
    this.templates = templates;
  }

  @PostMapping(
      path = "/api/v1/investigation-templates",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "createInvestigationTemplate",
      summary =
          "Define a template: standard hypothesis, actions and verification requirements for a recurring finding type")
  public TemplateView create(CommandContext ctx, @RequestBody TemplateCommand body) {
    return templates.create(ctx, body);
  }

  @PostMapping(
      path = "/api/v1/investigation-templates/{templateId}/versions",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "reviseInvestigationTemplate",
      summary =
          "A new version of a template, or its retirement; expectedVersion must be the latest version")
  public TemplateView revise(
      CommandContext ctx, @PathVariable UUID templateId, @RequestBody TemplateCommand body) {
    return templates.revise(ctx, templateId, body);
  }

  @GetMapping(path = "/api/v1/investigation-templates", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "listInvestigationTemplates",
      summary = "The latest version of each template, optionally for one finding rule")
  public List<TemplateView> list(
      CommandContext ctx,
      @RequestParam(required = false) String ruleKey,
      @RequestParam(defaultValue = "false") boolean includeRetired,
      @RequestParam(defaultValue = "100") int limit) {
    return templates.list(ctx, ruleKey, includeRetired, limit);
  }

  @GetMapping(
      path = "/api/v1/investigation-templates/{templateId}",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "getInvestigationTemplate",
      summary = "A template, at its latest version or at a stated version")
  public TemplateView get(
      CommandContext ctx,
      @PathVariable UUID templateId,
      @RequestParam(required = false) Integer version) {
    return templates.get(ctx, templateId, version);
  }

  @PostMapping(
      path = "/api/v1/investigations/{id}/template-applications",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "applyInvestigationTemplate",
      summary =
          "Apply a template: its actions and requirements are created as if requested by hand, in one audited command")
  public InvestigationView apply(
      CommandContext ctx, @PathVariable UUID id, @RequestBody ApplyCommand body) {
    return templates.apply(ctx, id, body);
  }
}
