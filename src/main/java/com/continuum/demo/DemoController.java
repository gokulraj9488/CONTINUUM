package com.continuum.demo;

import com.continuum.platform.actor.CommandContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The demonstration API (docs/DEMO_GUIDE.md). Exists only when {@code continuum.demo.enabled=true}.
 * Two operations are anonymous (starting a sandbox and obtaining a persona token with the sandbox
 * secret); the identity-provider controls need a token of the sandbox they act on.
 */
@RestController
@RequestMapping(path = "/api/v1/demo", produces = MediaType.APPLICATION_JSON_VALUE)
@ConditionalOnProperty(name = "continuum.demo.enabled", havingValue = "true")
public class DemoController {

  @io.swagger.v3.oas.annotations.media.Schema(name = "DemoTokenRequest")
  public record TokenRequest(String secret, String persona) {}

  private final DemoSandboxService sandboxes;

  public DemoController(DemoSandboxService sandboxes) {
    this.sandboxes = sandboxes;
  }

  @PostMapping("/sandboxes")
  @ResponseStatus(HttpStatus.CREATED)
  public DemoSandboxService.Created create() {
    return sandboxes.create();
  }

  @PostMapping("/sandboxes/{id}/token")
  public DemoSandboxService.Token token(@PathVariable UUID id, @RequestBody TokenRequest body) {
    return sandboxes.token(
        id, body == null ? null : body.secret(), body == null ? null : body.persona());
  }

  @GetMapping("/idp/accounts")
  public List<Map<String, Object>> accounts(CommandContext ctx) {
    return sandboxes.accounts(ctx);
  }

  @PostMapping("/idp/accounts/{ref}/disable")
  public Map<String, Object> disable(CommandContext ctx, @PathVariable String ref) {
    return sandboxes.setEnabled(ctx, ref, false);
  }

  @PostMapping("/org-change")
  public Map<String, Object> orgChange(CommandContext ctx) {
    return sandboxes.publishOrgChange(ctx);
  }

  @PostMapping("/identity-change")
  public Map<String, Object> identityChange(CommandContext ctx) {
    return sandboxes.publishIdentityChange(ctx);
  }

  @PostMapping("/idp/accounts/{ref}/enable")
  public Map<String, Object> enable(CommandContext ctx, @PathVariable String ref) {
    return sandboxes.setEnabled(ctx, ref, true);
  }
}
