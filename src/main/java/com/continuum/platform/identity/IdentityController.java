package com.continuum.platform.identity;

import com.continuum.platform.identity.internal.IdentityRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sign-in, MFA, sessions, invitations and organisation selection. Called only by the console's
 * server (ConsoleKeyFilter); the session token travels in the {@code X-Continuum-Session} header
 * and never reaches browser script.
 */
@RestController
@RequestMapping(path = "/api/v1/identity", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Identity")
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public class IdentityController {

  static final String SESSION = "X-Continuum-Session";
  static final String ADDRESS = "X-Continuum-Client-Address";
  static final String AGENT = "X-Continuum-Client-Agent";

  public record LoginRequest(
      @NotBlank @Size(max = 320) String email, @NotBlank @Size(max = 200) String password) {}

  public record CodeRequest(@NotBlank @Size(max = 20) String code) {}

  public record PasswordRequest(@NotBlank @Size(max = 200) String password) {}

  public record ChangePasswordRequest(
      @NotBlank @Size(max = 200) String currentPassword,
      @NotBlank @Size(max = 200) String newPassword) {}

  public record EmailRequest(@NotBlank @Size(max = 320) String email) {}

  public record TokenRequest(@NotBlank @Size(max = 100) String token) {}

  public record ResetRequest(
      @NotBlank @Size(max = 100) String token, @NotBlank @Size(max = 200) String newPassword) {}

  public record RegisterRequest(
      @NotBlank @Size(max = 320) String email,
      @NotBlank @Size(max = 200) String password,
      @NotBlank @Size(max = 200) String displayName) {}

  public record InvitationAccountRequest(
      @NotBlank @Size(max = 100) String token,
      @NotBlank @Size(max = 200) String password,
      @NotBlank @Size(max = 200) String displayName) {}

  public record MembershipTokenRequest(@NotNull UUID membershipId) {}

  public record OrganisationRequest(
      @NotBlank @Size(max = 200) String name, @NotBlank @Size(max = 63) String slug) {}

  public record ArchiveOrganisationRequest(
      @NotNull UUID tenantId,
      @NotBlank @Size(max = 63) String slug,
      @NotBlank @Size(max = 63) String confirmSlug,
      @NotBlank @Size(max = 300) String reason) {}

  public record RestoreOrganisationRequest(
      @NotNull UUID tenantId, @NotBlank @Size(max = 63) String slug) {}

  public record OidcStartRequest(@NotBlank @Size(max = 500) String redirectUri) {}

  public record OidcCallbackRequest(
      @NotBlank @Size(max = 4096) String code, @NotBlank @Size(max = 100) String state) {}

  public record SessionResponse(
      String sessionToken, boolean mfaRequired, boolean mfaEnrolmentRequired) {}

  private final AccountService accounts;
  private final OrganisationService organisations;
  private final OidcService oidc;
  private final AccessTokenService tokens;

  public IdentityController(
      AccountService accounts,
      OrganisationService organisations,
      OidcService oidc,
      AccessTokenService tokens) {
    this.accounts = accounts;
    this.organisations = organisations;
    this.oidc = oidc;
    this.tokens = tokens;
  }

  @PostMapping("/login")
  @Operation(operationId = "identityLogin", summary = "Sign in with e-mail and password")
  public SessionResponse login(
      @Valid @RequestBody LoginRequest r,
      @RequestHeader(value = ADDRESS, required = false) String address,
      @RequestHeader(value = AGENT, required = false) String agent) {
    var s = accounts.login(r.email(), r.password(), address, agent);
    return new SessionResponse(s.sessionToken(), s.mfaRequired(), s.mfaEnrolmentRequired());
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "identityLogout", summary = "End the session")
  public void logout(@RequestHeader(SESSION) String session) {
    accounts.logout(session);
  }

  @GetMapping("/session")
  @Operation(
      operationId = "identitySession",
      summary = "The signed-in account, its session and memberships")
  public AccountService.Me session(@RequestHeader(SESSION) String session) {
    return accounts.me(session);
  }

  @PostMapping("/token")
  @Operation(
      operationId = "identityToken",
      summary = "A five-minute access token for one membership")
  public OrganisationService.Token token(
      @RequestHeader(SESSION) String session, @Valid @RequestBody MembershipTokenRequest r) {
    return organisations.token(session, r.membershipId());
  }

  @PostMapping("/mfa/verify")
  @Operation(
      operationId = "identityMfaVerify",
      summary = "Present the second factor; the session is rotated")
  public SessionResponse verifyMfa(
      @RequestHeader(SESSION) String session,
      @Valid @RequestBody CodeRequest r,
      @RequestHeader(value = ADDRESS, required = false) String address) {
    return new SessionResponse(accounts.verifyMfa(session, r.code(), address), false, false);
  }

  @PostMapping("/mfa/enrol")
  @Operation(operationId = "identityMfaEnrol", summary = "Start authenticator enrolment")
  public AccountService.Enrolment enrol(@RequestHeader(SESSION) String session) {
    return accounts.startEnrolment(session);
  }

  @PostMapping("/mfa/confirm")
  @Operation(
      operationId = "identityMfaConfirm",
      summary = "Confirm the authenticator; returns recovery codes once")
  public AccountService.Confirmed confirm(
      @RequestHeader(SESSION) String session, @Valid @RequestBody CodeRequest r) {
    return accounts.confirmEnrolment(session, r.code());
  }

  @PostMapping("/mfa/disable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "identityMfaDisable",
      summary = "Remove the authenticator (password required)")
  public void disableMfa(
      @RequestHeader(SESSION) String session, @Valid @RequestBody PasswordRequest r) {
    accounts.disableMfa(session, r.password());
  }

  @GetMapping("/sessions")
  @Operation(operationId = "identitySessions", summary = "The account's live sessions")
  public List<AccountService.SessionInfo> sessions(@RequestHeader(SESSION) String session) {
    return accounts.sessions(session);
  }

  @PostMapping("/sessions/{id}/revoke")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "identityRevokeSession",
      summary = "Revoke one of the account's sessions")
  public void revoke(@RequestHeader(SESSION) String session, @PathVariable UUID id) {
    accounts.revokeSession(session, id);
  }

  @PostMapping("/password/change")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "identityChangePassword",
      summary = "Change the password; other sessions end")
  public void changePassword(
      @RequestHeader(SESSION) String session, @Valid @RequestBody ChangePasswordRequest r) {
    accounts.changePassword(session, r.currentPassword(), r.newPassword());
  }

  @PostMapping("/password/forgot")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      operationId = "identityForgotPassword",
      summary = "Request a reset link (always accepted)")
  public void forgot(@Valid @RequestBody EmailRequest r) {
    accounts.forgotPassword(r.email());
  }

  @PostMapping("/password/reset")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "identityResetPassword",
      summary = "Set a new password with a reset link; every session ends")
  public void reset(@Valid @RequestBody ResetRequest r) {
    accounts.resetPassword(r.token(), r.newPassword());
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(operationId = "identityRegister", summary = "Self-service registration (when enabled)")
  public void register(@Valid @RequestBody RegisterRequest r) {
    accounts.register(r.email(), r.password(), r.displayName());
  }

  @PostMapping("/email/verify")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "identityVerifyEmail", summary = "Confirm an e-mail address")
  public void verify(@Valid @RequestBody TokenRequest r) {
    accounts.verifyEmail(r.token());
  }

  @PostMapping("/invitations/preview")
  @Operation(operationId = "identityInvitationPreview", summary = "What an invitation offers")
  public OrganisationService.InvitationPreview preview(@Valid @RequestBody TokenRequest r) {
    return organisations.preview(r.token());
  }

  @PostMapping("/invitations/accept")
  @Operation(
      operationId = "identityInvitationAccept",
      summary = "Accept an invitation with the signed-in account")
  public IdentityRepository.MembershipChoice accept(
      @RequestHeader(SESSION) String session, @Valid @RequestBody TokenRequest r) {
    return organisations.accept(session, r.token());
  }

  @PostMapping("/invitations/register")
  @Operation(
      operationId = "identityInvitationRegister",
      summary = "Accept an invitation by creating an account")
  public SessionResponse acceptNew(
      @Valid @RequestBody InvitationAccountRequest r,
      @RequestHeader(value = AGENT, required = false) String agent) {
    var s = organisations.acceptWithNewAccount(r.token(), r.password(), r.displayName(), agent);
    return new SessionResponse(s.sessionToken(), s.mfaRequired(), s.mfaEnrolmentRequired());
  }

  @PostMapping("/organisations")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "identityCreateOrganisation",
      summary = "Create an organisation (platform administrators)")
  public IdentityRepository.MembershipChoice createOrganisation(
      @RequestHeader(SESSION) String session, @Valid @RequestBody OrganisationRequest r) {
    return organisations.create(session, r.name(), r.slug());
  }

  @PostMapping("/organisations/archive")
  @Operation(
      operationId = "identityArchiveOrganisation",
      summary =
          "Archive an organisation the operator has designated (platform administrators). Reversible;"
              + " no tenant data is touched")
  public OrganisationService.ArchiveResult archiveOrganisation(
      @RequestHeader(SESSION) String session, @Valid @RequestBody ArchiveOrganisationRequest r) {
    return organisations.archive(session, r.tenantId(), r.slug(), r.confirmSlug(), r.reason());
  }

  @PostMapping("/organisations/restore")
  @Operation(
      operationId = "identityRestoreOrganisation",
      summary = "Restore an archived organisation (platform administrators)")
  public OrganisationService.ArchiveResult restoreOrganisation(
      @RequestHeader(SESSION) String session, @Valid @RequestBody RestoreOrganisationRequest r) {
    return organisations.restore(session, r.tenantId(), r.slug());
  }

  @PostMapping("/accounts/{id}/disable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "identityDisableAccount",
      summary = "Disable an account (platform administrators)")
  public void disable(@RequestHeader(SESSION) String session, @PathVariable UUID id) {
    accounts.setAccountEnabled(session, id, false);
  }

  @PostMapping("/accounts/{id}/enable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "identityEnableAccount",
      summary = "Re-enable an account (platform administrators)")
  public void enable(@RequestHeader(SESSION) String session, @PathVariable UUID id) {
    accounts.setAccountEnabled(session, id, true);
  }

  @GetMapping("/oidc/providers")
  @Operation(operationId = "identityOidcProviders", summary = "Configured single sign-on providers")
  public List<OidcService.ProviderView> providers() {
    return oidc.providers();
  }

  @PostMapping("/oidc/{provider}/start")
  @Operation(operationId = "identityOidcStart", summary = "Begin single sign-on")
  public OidcService.Start oidcStart(
      @PathVariable String provider, @Valid @RequestBody OidcStartRequest r) {
    return oidc.start(provider, r.redirectUri());
  }

  @PostMapping("/oidc/{provider}/callback")
  @Operation(operationId = "identityOidcCallback", summary = "Complete single sign-on")
  public SessionResponse oidcCallback(
      @PathVariable String provider,
      @Valid @RequestBody OidcCallbackRequest r,
      @RequestHeader(value = AGENT, required = false) String agent) {
    var s = oidc.callback(provider, r.code(), r.state(), agent);
    return new SessionResponse(s.sessionToken(), s.mfaRequired(), s.mfaEnrolmentRequired());
  }

  @GetMapping("/jwks")
  @Operation(operationId = "identityJwks", summary = "Public keys of CONTINUUM access tokens")
  public Map<String, Object> jwks() {
    return tokens.publicKeys().toJSONObject(true);
  }
}
