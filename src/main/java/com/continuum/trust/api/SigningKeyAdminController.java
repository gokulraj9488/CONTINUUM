package com.continuum.trust.api;

import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.identity.AccountService;
import com.continuum.trust.app.SigningKeys;
import com.continuum.trust.app.TrustService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform administration of signing keys (product identity only; reached through the console with
 * the console key, like every /api/v1/identity call). Keys are platform-wide, so this is an
 * account-level permission (platform administrator), not a tenant role. Rotation is adding a key (a
 * new secret version or a new KMS key) and restarting; it is registered and supersedes the old one
 * automatically. Revocation is here.
 */
@RestController
@RequestMapping(
    path = "/api/v1/identity/platform/signing-keys",
    produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Identity")
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public class SigningKeyAdminController {

  public record RevokeRequest(@NotBlank String reason) {}

  private final AccountService accounts;
  private final SigningKeys keys;
  private final TrustService trust;

  public SigningKeyAdminController(AccountService accounts, SigningKeys keys, TrustService trust) {
    this.accounts = accounts;
    this.keys = keys;
    this.trust = trust;
  }

  @GetMapping
  @Operation(
      operationId = "adminListSigningKeys",
      summary = "Signing keys (platform administrators)")
  public List<TrustService.KeyView> list(@RequestHeader("X-Continuum-Session") String session) {
    requireAdmin(session);
    return trust.publicKeys();
  }

  @PostMapping("/{kid}/revoke")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "adminRevokeSigningKey",
      summary = "Revoke a signing key (platform administrators)")
  public void revoke(
      @RequestHeader("X-Continuum-Session") String session,
      @PathVariable String kid,
      @Valid @RequestBody RevokeRequest r) {
    var user = requireAdmin(session);
    keys.revoke(kid, r.reason(), "user:" + user.id());
  }

  private com.continuum.platform.identity.internal.IdentityRepository.UserRow requireAdmin(
      String session) {
    var a = accounts.authenticate(session, true);
    if (!a.user().platformAdmin()) {
      throw new AuthorisationDeniedException(
          "platform.signing.manage", "Platform administrators only");
    }
    return a.user();
  }
}
