package com.continuum.platform.identity;

import com.continuum.platform.actor.CommandContext;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Organisation settings, members, invitations and roles, for the signed-in member's tenant. */
@RestController
@RequestMapping(path = "/api/v1/organisation", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Organisation")
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public class OrganisationController {

  public record UpdateOrganisationRequest(
      @NotBlank @Size(max = 200) String name, JsonNode profile) {}

  public record InviteRequest(@NotBlank @Size(max = 320) String email, @NotNull ProductRole role) {}

  public record RoleRequest(@NotNull ProductRole role) {}

  @io.swagger.v3.oas.annotations.media.Schema(name = "OrganisationReasonRequest")
  public record ReasonRequest(@Size(max = 300) String reason) {}

  private final OrganisationService organisations;

  public OrganisationController(OrganisationService organisations) {
    this.organisations = organisations;
  }

  @GetMapping
  @Operation(operationId = "getOrganisation", summary = "The organisation's profile")
  public OrganisationService.Organisation get(CommandContext ctx) {
    return organisations.organisation(ctx);
  }

  @PutMapping
  @Operation(
      operationId = "updateOrganisation",
      summary = "Update the organisation's name and profile")
  public OrganisationService.Organisation update(
      CommandContext ctx, @Valid @RequestBody UpdateOrganisationRequest r) {
    return organisations.updateOrganisation(ctx, r.name(), r.profile());
  }

  @GetMapping("/me")
  @Operation(
      operationId = "getMyMembership",
      summary = "The caller's product role and allowed actions")
  public Map<String, Object> me(CommandContext ctx) {
    return organisations.me(ctx);
  }

  @GetMapping("/members")
  @Operation(operationId = "listMembers", summary = "Members, product roles and status")
  public List<OrganisationService.Member> members(CommandContext ctx) {
    return organisations.members(ctx);
  }

  @PostMapping("/members/{id}/role")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "changeMemberRole", summary = "Change a member's product role")
  public void role(CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody RoleRequest r) {
    organisations.changeRole(ctx, id, r.role());
  }

  @PostMapping("/members/{id}/suspend")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(
      operationId = "suspendMember",
      summary = "Suspend a member (their access stops at once)")
  public void suspend(
      CommandContext ctx,
      @PathVariable UUID id,
      @Valid @RequestBody(required = false) ReasonRequest r) {
    organisations.suspend(ctx, id, true, r == null ? null : r.reason());
  }

  @PostMapping("/members/{id}/reactivate")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "reactivateMember", summary = "Reactivate a suspended member")
  public void reactivate(CommandContext ctx, @PathVariable UUID id) {
    organisations.suspend(ctx, id, false, "reactivated");
  }

  @PostMapping("/members/{id}/remove")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "removeMember", summary = "Remove a member (history is kept)")
  public void remove(
      CommandContext ctx,
      @PathVariable UUID id,
      @Valid @RequestBody(required = false) ReasonRequest r) {
    organisations.remove(ctx, id, r == null ? null : r.reason());
  }

  @GetMapping("/invitations")
  @Operation(operationId = "listInvitations", summary = "Invitations and their status")
  public List<OrganisationService.Invitation> invitations(CommandContext ctx) {
    return organisations.invitations(ctx);
  }

  @PostMapping("/invitations")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(operationId = "inviteMember", summary = "Invite a person; returns the acceptance link")
  public OrganisationService.Invitation invite(
      CommandContext ctx, @Valid @RequestBody InviteRequest r) {
    return organisations.invite(ctx, r.email(), r.role());
  }

  @PostMapping("/invitations/{id}/revoke")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "revokeInvitation", summary = "Revoke a pending invitation")
  public void revokeInvitation(CommandContext ctx, @PathVariable UUID id) {
    organisations.revokeInvitation(ctx, id);
  }

  @GetMapping("/events")
  @Operation(
      operationId = "listIdentityEvents",
      summary = "Membership and access events of the organisation")
  public List<IdentityRepository.EventView> events(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return organisations.events(ctx, limit);
  }
}
