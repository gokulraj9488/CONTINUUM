package com.continuum.platform.identity;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorMembershipService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.UnauthenticatedException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.identity.AccountService.Authenticated;
import com.continuum.platform.identity.internal.IdentityRepository;
import com.continuum.platform.identity.internal.IdentityRepository.InvitationRow;
import com.continuum.platform.identity.internal.IdentityRepository.MembershipRow;
import com.continuum.platform.identity.internal.Secrets;
import com.continuum.platform.tenancy.TenantTransactions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Organisations and membership: creation, access tokens per membership, invitations, product roles,
 * suspension and removal.
 *
 * <p>Two databases of truth are kept in step: the identity schema (who is a member, with which
 * product role and status) and the tenant (the member's actor, its policy roles and status, under
 * RLS, audited). The tenant side is written first, so that a failure never leaves a membership that
 * grants more than the tenant records. A token is minted only for an ACTIVE membership of an ACTIVE
 * account whose session has passed MFA; the tenant refuses a suspended actor on every request
 * regardless.
 */
@Service
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public class OrganisationService {

  private static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");
  private static final Duration INVITATION_TTL = Duration.ofDays(7);
  private static final java.util.Set<String> PROFILE_KEYS =
      java.util.Set.of("industry", "country", "description", "website", "contactEmail", "size");

  public record Token(String accessToken, Instant expiresAt, UUID membershipId, UUID tenantId) {}

  public record Organisation(
      UUID tenantId, String slug, String name, JsonNode profile, Instant createdAt) {}

  public record Invitation(
      UUID id,
      String email,
      String productRole,
      Instant createdAt,
      Instant expiresAt,
      String status,
      String acceptUrl,
      boolean emailed) {}

  public record InvitationPreview(
      String organisationName, String email, String productRole, boolean accountExists) {}

  public record Member(
      UUID membershipId,
      UUID userId,
      String email,
      String displayName,
      String productRole,
      String productRoleLabel,
      String status,
      List<String> policyRoles,
      boolean you,
      UUID actorId) {}

  private final IdentityProperties properties;
  private final IdentityRepository repository;
  private final AccountService accounts;
  private final AccessTokenService tokens;
  private final ActorMembershipService members;
  private final AuthorisationService authorisation;
  private final TenantTransactions transactions;
  private final IdentityMail mail;
  private final JsonMapper json;
  private final Clock clock;

  public OrganisationService(
      IdentityProperties properties,
      IdentityRepository repository,
      AccountService accounts,
      AccessTokenService tokens,
      ActorMembershipService members,
      AuthorisationService authorisation,
      TenantTransactions transactions,
      IdentityMail mail,
      JsonMapper json,
      Clock clock) {
    this.properties = properties;
    this.repository = repository;
    this.accounts = accounts;
    this.tokens = tokens;
    this.members = members;
    this.authorisation = authorisation;
    this.transactions = transactions;
    this.mail = mail;
    this.json = json;
    this.clock = clock;
  }

  // --------------------------------------------------------------------------- organisations

  public IdentityRepository.MembershipChoice create(String sessionToken, String name, String slug) {
    Authenticated a = accounts.authenticate(sessionToken, true);
    if (!a.user().platformAdmin() && !properties.selfServiceOrganisations()) {
      throw new AuthorisationDeniedException(
          "platform.organisation.create", "Only platform administrators create organisations");
    }
    String orgName = AccountService.displayName(name);
    String s = slug == null ? "" : slug.trim().toLowerCase(java.util.Locale.ROOT);
    if (!SLUG.matcher(s).matches()) {
      throw new ValidationException(
          "SLUG_INVALID", "Use 2 to 63 lower-case letters, digits and hyphens");
    }
    if (repository.slugTaken(s)) {
      throw new ConflictException("SLUG_TAKEN", "This identifier is already used");
    }
    String subject = AccountService.SUBJECT_PREFIX + a.user().id();
    UUID tenantId = provision(s, orgName, subject, a.user().displayName());
    Actor owner = members.actor(tenantId, subject);
    UUID membershipId = UUID.randomUUID();
    repository.insertOrganisation(tenantId, s, orgName, a.user().id());
    repository.insertMembership(
        membershipId,
        a.user().id(),
        tenantId,
        owner.id(),
        ProductRole.ORGANISATION_OWNER.name(),
        "ACTIVE");
    accounts.event(a.user().id(), tenantId, "ORGANISATION_CREATED", Map.of("slug", s));
    return new IdentityRepository.MembershipChoice(
        membershipId, tenantId, s, orgName, ProductRole.ORGANISATION_OWNER.name(), "ACTIVE");
  }

  private UUID provision(String slug, String name, String subject, String displayName) {
    IdentityProperties.Database p = properties.provisioner();
    if (p.url() == null || p.username() == null || p.password() == null) {
      throw new IllegalStateException("continuum.identity.provisioner credentials are required");
    }
    try (Connection c = DriverManager.getConnection(p.url(), p.username(), p.password());
        PreparedStatement ps =
            c.prepareStatement("SELECT platform.provision_product_tenant(?, ?, ?, ?, ?, ?)")) {
      ps.setString(1, slug);
      ps.setString(2, name);
      ps.setString(3, properties.issuer());
      ps.setString(4, slug);
      ps.setString(5, subject);
      ps.setString(6, displayName);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getObject(1, UUID.class);
      }
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException("The organisation could not be provisioned", e);
    }
  }

  /** An access token for one membership of the session's account. */
  public Token token(String sessionToken, UUID membershipId) {
    Authenticated a = accounts.authenticate(sessionToken, true);
    if (a.user().mfaRequired() && !accounts.mfaEnabled(a.user().id())) {
      throw new UnauthenticatedException("MFA_ENROLMENT_REQUIRED");
    }
    MembershipRow m =
        repository
            .membership(membershipId)
            .filter(x -> x.userId().equals(a.user().id()))
            .orElseThrow(() -> new NotFoundException("No such membership"));
    if (!"ACTIVE".equals(m.status())) {
      throw new AuthorisationDeniedException("organisation.access", "The membership is not active");
    }
    var org = repository.organisation(m.tenantId()).orElseThrow();
    AccessTokenService.Minted minted =
        tokens.mint(
            a.session().id(), m.id(), org.slug(), AccountService.SUBJECT_PREFIX + a.user().id());
    return new Token(minted.token(), minted.expiresAt(), m.id(), m.tenantId());
  }

  public Organisation organisation(CommandContext ctx) {
    transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.require(ctx, Action.ORGANISATION_READ));
    var o =
        repository
            .organisation(ctx.tenantId())
            .orElseThrow(() -> new NotFoundException("Not a product organisation"));
    return new Organisation(
        o.tenantId(), o.slug(), o.name(), json.readTree(o.profileJson()), o.createdAt());
  }

  public Organisation updateOrganisation(CommandContext ctx, String name, JsonNode profile) {
    transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.require(ctx, Action.ORGANISATION_MANAGE));
    String n = AccountService.displayName(name);
    ObjectNode clean = json.createObjectNode();
    if (profile != null && profile.isObject()) {
      for (String key : profile.propertyNames()) {
        if (!PROFILE_KEYS.contains(key)) {
          throw new ValidationException("PROFILE_KEY_UNKNOWN", "Unknown profile field: " + key);
        }
        JsonNode v = profile.get(key);
        if (!v.isString() || v.asString().length() > 500) {
          throw new ValidationException(
              "PROFILE_VALUE_INVALID", "Profile values are text up to 500 characters");
        }
        clean.put(key, v.asString().strip());
      }
    }
    repository.updateOrganisation(ctx.tenantId(), n, json.writeValueAsString(clean));
    accounts.event(memberUser(ctx), ctx.tenantId(), "ORGANISATION_UPDATED", Map.of());
    return organisation(ctx);
  }

  // ------------------------------------------------------------------------------- members

  public List<Member> members(CommandContext ctx) {
    transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.require(ctx, Action.MEMBER_READ));
    List<Member> out = new ArrayList<>();
    for (var m : repository.members(ctx.tenantId())) {
      ProductRole role = ProductRole.valueOf(m.productRole());
      out.add(
          new Member(
              m.membershipId(),
              m.userId(),
              m.email(),
              m.displayName(),
              role.name(),
              role.label(),
              m.status(),
              List.copyOf(members.effectiveRoles(ctx.tenantId(), m.actorId())),
              m.actorId().equals(ctx.actor().id()),
              m.actorId()));
    }
    return out;
  }

  public void changeRole(CommandContext ctx, UUID membershipId, ProductRole role) {
    MembershipRow m = memberOf(ctx, membershipId);
    requireManage(ctx);
    ProductRole current = ProductRole.valueOf(m.productRole());
    boolean touchesOwner =
        current == ProductRole.ORGANISATION_OWNER || role == ProductRole.ORGANISATION_OWNER;
    if (touchesOwner && callerRole(ctx) != ProductRole.ORGANISATION_OWNER) {
      throw new AuthorisationDeniedException(
          "organisation.member.manage", "Only an organisation owner grants or removes ownership");
    }
    if (current == ProductRole.ORGANISATION_OWNER
        && role != ProductRole.ORGANISATION_OWNER
        && "ACTIVE".equals(m.status())
        && repository.countActiveOwners(ctx.tenantId()) <= 1) {
      throw new ConflictException("LAST_OWNER", "An organisation keeps at least one active owner");
    }
    members.setRoles(ctx, m.actorId(), role.policyRoles(), "product role " + role.name());
    repository.updateMembership(m.id(), role.name(), m.status());
    accounts.event(
        m.userId(),
        ctx.tenantId(),
        "MEMBER_ROLE_CHANGED",
        Map.of("from", current.name(), "to", role.name(), "by", ctx.actor().id().toString()));
  }

  public void suspend(CommandContext ctx, UUID membershipId, boolean suspend, String reason) {
    MembershipRow m = memberOf(ctx, membershipId);
    requireManage(ctx);
    if (m.actorId().equals(ctx.actor().id())) {
      throw new ValidationException("SELF", "You cannot suspend yourself");
    }
    if ("REMOVED".equals(m.status())) {
      throw new ConflictException("MEMBER_REMOVED", "The member was removed; invite them again");
    }
    if (suspend
        && ProductRole.ORGANISATION_OWNER.name().equals(m.productRole())
        && repository.countActiveOwners(ctx.tenantId()) <= 1) {
      throw new ConflictException("LAST_OWNER", "An organisation keeps at least one active owner");
    }
    members.setSuspended(ctx, m.actorId(), suspend, reason == null ? "" : reason);
    repository.updateMembership(m.id(), m.productRole(), suspend ? "SUSPENDED" : "ACTIVE");
    accounts.event(
        m.userId(),
        ctx.tenantId(),
        suspend ? "MEMBER_SUSPENDED" : "MEMBER_REACTIVATED",
        Map.of("by", ctx.actor().id().toString()));
  }

  public void remove(CommandContext ctx, UUID membershipId, String reason) {
    MembershipRow m = memberOf(ctx, membershipId);
    requireManage(ctx);
    if (m.actorId().equals(ctx.actor().id())) {
      throw new ValidationException("SELF", "You cannot remove yourself");
    }
    if (ProductRole.ORGANISATION_OWNER.name().equals(m.productRole())
        && callerRole(ctx) != ProductRole.ORGANISATION_OWNER) {
      throw new AuthorisationDeniedException(
          "organisation.member.manage", "Only an organisation owner removes an owner");
    }
    if (ProductRole.ORGANISATION_OWNER.name().equals(m.productRole())
        && "ACTIVE".equals(m.status())
        && repository.countActiveOwners(ctx.tenantId()) <= 1) {
      throw new ConflictException("LAST_OWNER", "An organisation keeps at least one active owner");
    }
    members.remove(ctx, m.actorId(), reason == null ? "removed" : reason);
    repository.updateMembership(m.id(), m.productRole(), "REMOVED");
    accounts.event(
        m.userId(), ctx.tenantId(), "MEMBER_REMOVED", Map.of("by", ctx.actor().id().toString()));
  }

  // --------------------------------------------------------------------------- invitations

  public Invitation invite(CommandContext ctx, String rawEmail, ProductRole role) {
    requireManage(ctx);
    if (role == ProductRole.ORGANISATION_OWNER) {
      throw new ValidationException(
          "ROLE_NOT_INVITABLE",
          "Invite as an administrator; ownership is granted by an owner afterwards");
    }
    String email = AccountService.normalise(rawEmail);
    repository
        .userByEmail(email)
        .flatMap(u -> repository.membership(u.id(), ctx.tenantId()))
        .filter(m -> !"REMOVED".equals(m.status()))
        .ifPresent(
            m -> {
              throw new ConflictException("ALREADY_MEMBER", "This person is already a member");
            });
    String token = Secrets.newToken();
    UUID id = UUID.randomUUID();
    Instant expires = clock.instant().plus(INVITATION_TTL);
    repository.insertInvitation(
        id, ctx.tenantId(), email, role.name(), Secrets.sha256(token), memberUser(ctx), expires);
    var org = repository.organisation(ctx.tenantId()).orElseThrow();
    String url = properties.publicBaseUrl() + "/invite?token=" + token;
    boolean emailed =
        mail.delivers()
            && mail.send(
                email,
                "You are invited to " + org.name() + " on CONTINUUM",
                "You have been invited to join "
                    + org.name()
                    + " as "
                    + role.label()
                    + ". The invitation is valid for 7 days:\n\n"
                    + url);
    accounts.event(
        memberUser(ctx),
        ctx.tenantId(),
        "INVITATION_CREATED",
        Map.of("invitationId", id.toString(), "role", role.name(), "emailed", emailed));
    return new Invitation(
        id, email, role.name(), clock.instant(), expires, "PENDING", url, emailed);
  }

  public List<Invitation> invitations(CommandContext ctx) {
    transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.require(ctx, Action.MEMBER_READ));
    Instant now = clock.instant();
    List<Invitation> out = new ArrayList<>();
    for (InvitationRow r : repository.invitations(ctx.tenantId())) {
      out.add(
          new Invitation(
              r.id(),
              r.email(),
              r.productRole(),
              r.createdAt(),
              r.expiresAt(),
              status(r, now),
              null,
              false));
    }
    return out;
  }

  public void revokeInvitation(CommandContext ctx, UUID invitationId) {
    requireManage(ctx);
    if (!repository.revokeInvitation(invitationId, ctx.tenantId())) {
      throw new NotFoundException("No pending invitation");
    }
    accounts.event(
        memberUser(ctx),
        ctx.tenantId(),
        "INVITATION_REVOKED",
        Map.of("invitationId", invitationId.toString()));
  }

  public InvitationPreview preview(String token) {
    InvitationRow r = pendingInvitation(token);
    var org = repository.organisation(r.tenantId()).orElseThrow();
    return new InvitationPreview(
        org.name(),
        r.email(),
        ProductRole.valueOf(r.productRole()).label(),
        repository.userByEmail(r.email()).isPresent());
  }

  /** An existing account accepts; the signed-in address must be the invited address. */
  public IdentityRepository.MembershipChoice accept(String sessionToken, String token) {
    Authenticated a = accounts.authenticate(sessionToken, true);
    InvitationRow r = pendingInvitation(token);
    if (!r.email().equals(a.user().email())) {
      throw new AuthorisationDeniedException(
          "organisation.invitation.accept", "This invitation was sent to another address");
    }
    return join(r, a.user().id(), a.user().displayName());
  }

  /** A new account accepts: the link proves the address, so the account is verified. */
  public AccountService.SignIn acceptWithNewAccount(
      String token, String password, String displayName, String userAgent) {
    InvitationRow r = pendingInvitation(token);
    UUID userId = accounts.createVerifiedAccount(r.email(), password, displayName, false);
    join(r, userId, AccountService.displayName(displayName));
    String session = accounts.newSession(userId, "PASSWORD", null, true, userAgent);
    accounts.event(userId, null, "LOGIN", Map.of("method", "INVITATION"));
    return new AccountService.SignIn(session, false, false);
  }

  private IdentityRepository.MembershipChoice join(
      InvitationRow r, UUID userId, String displayName) {
    if (!repository.acceptInvitation(r.id(), userId)) {
      throw new ValidationException("INVITATION_INVALID", "The invitation is no longer valid");
    }
    ProductRole role = ProductRole.valueOf(r.productRole());
    CommandContext system = members.systemContext(r.tenantId(), null);
    UUID actorId =
        members.join(
            system, AccountService.SUBJECT_PREFIX + userId, displayName, role.policyRoles());
    var existing = repository.membership(userId, r.tenantId());
    UUID membershipId;
    if (existing.isPresent()) {
      membershipId = existing.get().id();
      repository.updateMembership(membershipId, role.name(), "ACTIVE");
    } else {
      membershipId = UUID.randomUUID();
      repository.insertMembership(
          membershipId, userId, r.tenantId(), actorId, role.name(), "ACTIVE");
    }
    accounts.event(
        userId,
        r.tenantId(),
        "MEMBER_JOINED",
        Map.of("invitationId", r.id().toString(), "role", role.name()));
    var org = repository.organisation(r.tenantId()).orElseThrow();
    return new IdentityRepository.MembershipChoice(
        membershipId, r.tenantId(), org.slug(), org.name(), role.name(), "ACTIVE");
  }

  public List<IdentityRepository.EventView> events(CommandContext ctx, int limit) {
    transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.require(ctx, Action.MEMBER_READ));
    return repository.eventsForTenant(ctx.tenantId(), Math.min(Math.max(limit, 1), 500));
  }

  /** The actions the caller's roles allow (for the console's role-aware controls only). */
  public Map<String, Object> me(CommandContext ctx) {
    List<String> allowed = new ArrayList<>();
    transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          for (Action action : EnumSet.allOf(Action.class)) {
            if (authorisation
                .decide(ctx, action, com.continuum.platform.authz.AuthzContext.NONE)
                .allowed()) {
              allowed.add(action.code());
            }
          }
          return null;
        });
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("tenantId", ctx.tenantId());
    out.put("actorId", ctx.actor().id());
    var m = repository.membershipByActor(ctx.tenantId(), ctx.actor().id());
    out.put("productRole", m.map(MembershipRow::productRole).orElse(null));
    out.put("policyRoles", members.effectiveRoles(ctx.tenantId(), ctx.actor().id()));
    out.put("allowedActions", allowed);
    return out;
  }

  // ------------------------------------------------------------------------------ helpers

  private InvitationRow pendingInvitation(String token) {
    InvitationRow r =
        repository
            .invitationByToken(Secrets.sha256(token == null ? "" : token))
            .orElseThrow(
                () -> new ValidationException("INVITATION_INVALID", "The invitation is invalid"));
    if (!"PENDING".equals(status(r, clock.instant()))) {
      throw new ValidationException("INVITATION_INVALID", "The invitation is no longer valid");
    }
    return r;
  }

  private static String status(InvitationRow r, Instant now) {
    if (r.acceptedAt() != null) {
      return "ACCEPTED";
    }
    if (r.revokedAt() != null) {
      return "REVOKED";
    }
    return now.isBefore(r.expiresAt()) ? "PENDING" : "EXPIRED";
  }

  private MembershipRow memberOf(CommandContext ctx, UUID membershipId) {
    return repository
        .membership(membershipId)
        .filter(m -> m.tenantId().equals(ctx.tenantId()))
        .orElseThrow(() -> new NotFoundException("No such member"));
  }

  private void requireManage(CommandContext ctx) {
    transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.require(ctx, Action.MEMBER_MANAGE));
  }

  private ProductRole callerRole(CommandContext ctx) {
    return repository
        .membershipByActor(ctx.tenantId(), ctx.actor().id())
        .map(m -> ProductRole.valueOf(m.productRole()))
        .orElse(null);
  }

  private UUID memberUser(CommandContext ctx) {
    String subject = ctx.actor().subject();
    if (subject != null && subject.startsWith(AccountService.SUBJECT_PREFIX)) {
      try {
        return UUID.fromString(subject.substring(AccountService.SUBJECT_PREFIX.length()));
      } catch (IllegalArgumentException ignored) {
        return null;
      }
    }
    return null;
  }
}
