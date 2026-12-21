package com.continuum.platform.identity.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the identity schema, as the continuum_identity login only. */
@Repository
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public class IdentityRepository {

  public record UserRow(
      UUID id,
      String email,
      String displayName,
      String status,
      Instant emailVerifiedAt,
      boolean platformAdmin,
      boolean mfaRequired,
      Instant createdAt) {}

  public record SessionRow(
      UUID id,
      UUID userId,
      String authMethod,
      String provider,
      boolean mfaSatisfied,
      Instant createdAt,
      Instant lastSeenAt,
      Instant idleExpiresAt,
      Instant absoluteExpiresAt,
      Instant revokedAt,
      String userAgent) {
    public boolean liveAt(Instant now) {
      return revokedAt == null && now.isBefore(idleExpiresAt) && now.isBefore(absoluteExpiresAt);
    }
  }

  public record TotpRow(byte[] secretCiphertext, Instant confirmedAt, long lastUsedStep) {}

  public record OrganisationRow(
      UUID tenantId,
      String slug,
      String name,
      String profileJson,
      Instant createdAt,
      Instant archivedAt) {}

  public record MembershipRow(
      UUID id,
      UUID userId,
      UUID tenantId,
      UUID actorId,
      String productRole,
      String status,
      Instant createdAt) {}

  public record MemberView(
      UUID membershipId,
      UUID userId,
      String email,
      String displayName,
      String productRole,
      String status,
      UUID actorId,
      Instant createdAt) {}

  public record MembershipChoice(
      UUID membershipId,
      UUID tenantId,
      String slug,
      String organisationName,
      String productRole,
      String status) {}

  public record InvitationRow(
      UUID id,
      UUID tenantId,
      String email,
      String productRole,
      UUID invitedBy,
      Instant createdAt,
      Instant expiresAt,
      Instant acceptedAt,
      Instant revokedAt) {}

  public record OidcState(
      String provider, String nonce, String codeVerifier, String redirectUri, Instant expiresAt) {}

  private final IdentityDatabase db;

  public IdentityRepository(IdentityDatabase db) {
    this.db = db;
  }

  private JdbcClient jdbc() {
    return db.jdbc();
  }

  // ----------------------------------------------------------------------------------- accounts

  public long countUsers() {
    return jdbc().sql("SELECT count(*) FROM identity.user_account").query(Long.class).single();
  }

  public Optional<UserRow> userByEmail(String email) {
    return jdbc()
        .sql("SELECT * FROM identity.user_account WHERE email = :e")
        .param("e", email)
        .query(IdentityRepository::user)
        .optional();
  }

  public Optional<UserRow> userById(UUID id) {
    return jdbc()
        .sql("SELECT * FROM identity.user_account WHERE id = :id")
        .param("id", id)
        .query(IdentityRepository::user)
        .optional();
  }

  public void insertUser(
      UUID id, String email, String displayName, String status, boolean verified, boolean admin) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.user_account (id, email, display_name, status, email_verified_at, platform_admin)
            VALUES (:id, :email, :name, :status, CASE WHEN :verified THEN now() END, :admin)
            """)
        .param("id", id)
        .param("email", email)
        .param("name", displayName)
        .param("status", status)
        .param("verified", verified)
        .param("admin", admin)
        .update();
  }

  public void setUserStatus(UUID id, String status) {
    jdbc()
        .sql("UPDATE identity.user_account SET status = :s, updated_at = now() WHERE id = :id")
        .param("s", status)
        .param("id", id)
        .update();
  }

  public void markEmailVerified(UUID id) {
    jdbc()
        .sql(
            """
            UPDATE identity.user_account
               SET email_verified_at = COALESCE(email_verified_at, now()),
                   status = CASE WHEN status = 'PENDING_VERIFICATION' THEN 'ACTIVE' ELSE status END,
                   updated_at = now()
             WHERE id = :id
            """)
        .param("id", id)
        .update();
  }

  public void setMfaRequired(UUID id, boolean required) {
    jdbc()
        .sql(
            "UPDATE identity.user_account SET mfa_required = :r, updated_at = now() WHERE id = :id")
        .param("r", required)
        .param("id", id)
        .update();
  }

  public void setPlatformAdmin(UUID id, boolean admin) {
    jdbc()
        .sql(
            "UPDATE identity.user_account SET platform_admin = :a, updated_at = now() WHERE id = :id")
        .param("a", admin)
        .param("id", id)
        .update();
  }

  public Optional<String> passwordHash(UUID userId) {
    return jdbc()
        .sql("SELECT password_hash FROM identity.password_credential WHERE user_id = :u")
        .param("u", userId)
        .query(String.class)
        .optional();
  }

  public void setPassword(UUID userId, String hash) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.password_credential (user_id, password_hash) VALUES (:u, :h)
            ON CONFLICT (user_id) DO UPDATE SET password_hash = EXCLUDED.password_hash, updated_at = now()
            """)
        .param("u", userId)
        .param("h", hash)
        .update();
  }

  // ----------------------------------------------------------------------------------------- MFA

  public Optional<TotpRow> totp(UUID userId) {
    return jdbc()
        .sql(
            "SELECT secret_ciphertext, confirmed_at, last_used_step FROM identity.totp_factor WHERE user_id = :u")
        .param("u", userId)
        .query(
            (rs, i) ->
                new TotpRow(
                    rs.getBytes("secret_ciphertext"),
                    instant(rs, "confirmed_at"),
                    rs.getLong("last_used_step")))
        .optional();
  }

  public void putPendingTotp(UUID userId, byte[] ciphertext, int keyVersion) {
    jdbc()
        .sql("DELETE FROM identity.totp_factor WHERE user_id = :u AND confirmed_at IS NULL")
        .param("u", userId)
        .update();
    jdbc()
        .sql(
            """
            INSERT INTO identity.totp_factor (user_id, secret_ciphertext, key_version) VALUES (:u, :c, :v)
            ON CONFLICT (user_id) DO NOTHING
            """)
        .param("u", userId)
        .param("c", ciphertext)
        .param("v", keyVersion)
        .update();
  }

  public void confirmTotp(UUID userId, long step) {
    jdbc()
        .sql(
            """
            UPDATE identity.totp_factor SET confirmed_at = now(), last_used_step = :s
             WHERE user_id = :u AND confirmed_at IS NULL
            """)
        .param("u", userId)
        .param("s", step)
        .update();
  }

  /** Advances the last used step; false when the step was already used (replay). */
  public boolean useTotpStep(UUID userId, long step) {
    return jdbc()
            .sql(
                """
                UPDATE identity.totp_factor SET last_used_step = :s
                 WHERE user_id = :u AND confirmed_at IS NOT NULL AND last_used_step < :s
                """)
            .param("u", userId)
            .param("s", step)
            .update()
        == 1;
  }

  public void deleteTotp(UUID userId) {
    jdbc().sql("DELETE FROM identity.totp_factor WHERE user_id = :u").param("u", userId).update();
    jdbc().sql("DELETE FROM identity.recovery_code WHERE user_id = :u").param("u", userId).update();
  }

  public void replaceRecoveryCodes(UUID userId, List<byte[]> hashes) {
    jdbc().sql("DELETE FROM identity.recovery_code WHERE user_id = :u").param("u", userId).update();
    for (byte[] h : hashes) {
      jdbc()
          .sql("INSERT INTO identity.recovery_code (user_id, code_hash) VALUES (:u, :h)")
          .param("u", userId)
          .param("h", h)
          .update();
    }
  }

  public boolean useRecoveryCode(UUID userId, byte[] hash) {
    return jdbc()
            .sql(
                """
                UPDATE identity.recovery_code SET used_at = now()
                 WHERE user_id = :u AND code_hash = :h AND used_at IS NULL
                """)
            .param("u", userId)
            .param("h", hash)
            .update()
        == 1;
  }

  // ------------------------------------------------------------------------------------ sessions

  public void insertSession(
      UUID id,
      byte[] tokenHash,
      UUID userId,
      String method,
      String provider,
      boolean mfaSatisfied,
      Instant idleExpires,
      Instant absoluteExpires,
      String userAgent) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.session (id, token_hash, user_id, auth_method, provider, mfa_satisfied,
                                          idle_expires_at, absolute_expires_at, user_agent)
            VALUES (:id, :h, :u, :m, :p, :mfa, :idle, :abs, :ua)
            """)
        .param("id", id)
        .param("h", tokenHash)
        .param("u", userId)
        .param("m", method)
        .param("p", provider)
        .param("mfa", mfaSatisfied)
        .param("idle", Timestamp.from(idleExpires))
        .param("abs", Timestamp.from(absoluteExpires))
        .param("ua", userAgent)
        .update();
  }

  public Optional<SessionRow> sessionByTokenHash(byte[] hash) {
    return jdbc()
        .sql("SELECT * FROM identity.session WHERE token_hash = :h")
        .param("h", hash)
        .query(IdentityRepository::session)
        .optional();
  }

  public Optional<SessionRow> sessionById(UUID id) {
    return jdbc()
        .sql("SELECT * FROM identity.session WHERE id = :id")
        .param("id", id)
        .query(IdentityRepository::session)
        .optional();
  }

  public List<SessionRow> sessionsOf(UUID userId) {
    return jdbc()
        .sql(
            """
            SELECT * FROM identity.session WHERE user_id = :u AND revoked_at IS NULL
               AND idle_expires_at > now() AND absolute_expires_at > now()
             ORDER BY created_at DESC LIMIT 50
            """)
        .param("u", userId)
        .query(IdentityRepository::session)
        .list();
  }

  public void touchSession(UUID id, Instant now, Instant idleExpires) {
    jdbc()
        .sql(
            """
            UPDATE identity.session SET last_seen_at = :now, idle_expires_at = LEAST(:idle, absolute_expires_at)
             WHERE id = :id AND revoked_at IS NULL
            """)
        .param("now", Timestamp.from(now))
        .param("idle", Timestamp.from(idleExpires))
        .param("id", id)
        .update();
  }

  /** Rotates the session token (after MFA), so a token seen before the second factor is dead. */
  public void rotateSessionToken(UUID id, byte[] newHash, boolean mfaSatisfied) {
    jdbc()
        .sql(
            "UPDATE identity.session SET token_hash = :h, mfa_satisfied = :m WHERE id = :id AND revoked_at IS NULL")
        .param("h", newHash)
        .param("m", mfaSatisfied)
        .param("id", id)
        .update();
  }

  public int revokeSession(UUID id, String reason) {
    return jdbc()
        .sql(
            "UPDATE identity.session SET revoked_at = now(), revoked_reason = :r WHERE id = :id AND revoked_at IS NULL")
        .param("r", reason)
        .param("id", id)
        .update();
  }

  public int revokeSessionsOf(UUID userId, String reason) {
    return jdbc()
        .sql(
            "UPDATE identity.session SET revoked_at = now(), revoked_reason = :r WHERE user_id = :u AND revoked_at IS NULL")
        .param("r", reason)
        .param("u", userId)
        .update();
  }

  // ------------------------------------------------------------------------ login protection

  public void recordAttempt(byte[] emailHash, byte[] addressHash, boolean succeeded) {
    jdbc()
        .sql(
            "INSERT INTO identity.login_attempt (email_hash, address_hash, succeeded) VALUES (:e, :a, :s)")
        .param("e", emailHash)
        .param("a", addressHash)
        .param("s", succeeded)
        .update();
  }

  /** Consecutive failures for the account since its last success, within the window. */
  public int recentFailuresForEmail(byte[] emailHash, Instant since) {
    return jdbc()
        .sql(
            """
            SELECT count(*) FROM identity.login_attempt
             WHERE email_hash = :e AND attempted_at > :since AND NOT succeeded
               AND attempted_at > COALESCE((SELECT max(attempted_at) FROM identity.login_attempt
                                             WHERE email_hash = :e AND succeeded), '-infinity')
            """)
        .param("e", emailHash)
        .param("since", Timestamp.from(since))
        .query(Integer.class)
        .single();
  }

  public int recentFailuresForAddress(byte[] addressHash, Instant since) {
    if (addressHash == null) {
      return 0;
    }
    return jdbc()
        .sql(
            """
            SELECT count(*) FROM identity.login_attempt
             WHERE address_hash = :a AND attempted_at > :since AND NOT succeeded
            """)
        .param("a", addressHash)
        .param("since", Timestamp.from(since))
        .query(Integer.class)
        .single();
  }

  public void pruneAttempts(Instant before) {
    jdbc()
        .sql("DELETE FROM identity.login_attempt WHERE attempted_at < :b")
        .param("b", Timestamp.from(before))
        .update();
  }

  // --------------------------------------------------------------------------- federated login

  public Optional<UUID> userForExternal(String issuer, String subject) {
    return jdbc()
        .sql("SELECT user_id FROM identity.external_identity WHERE issuer = :i AND subject = :s")
        .param("i", issuer)
        .param("s", subject)
        .query(UUID.class)
        .optional();
  }

  public void linkExternal(String issuer, String subject, String provider, UUID userId) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.external_identity (issuer, subject, provider, user_id)
            VALUES (:i, :s, :p, :u) ON CONFLICT DO NOTHING
            """)
        .param("i", issuer)
        .param("s", subject)
        .param("p", provider)
        .param("u", userId)
        .update();
  }

  public void insertOidcState(
      byte[] stateHash,
      String provider,
      String nonce,
      String verifier,
      String redirectUri,
      Instant expires) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.oidc_login_state (state_hash, provider, nonce, code_verifier, redirect_uri, expires_at)
            VALUES (:h, :p, :n, :v, :r, :x)
            """)
        .param("h", stateHash)
        .param("p", provider)
        .param("n", nonce)
        .param("v", verifier)
        .param("r", redirectUri)
        .param("x", Timestamp.from(expires))
        .update();
  }

  /** Consumes a login state exactly once; empty when unknown, expired or already used. */
  public Optional<OidcState> consumeOidcState(byte[] stateHash, Instant now) {
    Optional<OidcState> s =
        jdbc()
            .sql(
                """
                UPDATE identity.oidc_login_state SET consumed_at = :now
                 WHERE state_hash = :h AND consumed_at IS NULL AND expires_at > :now
                RETURNING provider, nonce, code_verifier, redirect_uri, expires_at
                """)
            .param("h", stateHash)
            .param("now", Timestamp.from(now))
            .query(
                (rs, i) ->
                    new OidcState(
                        rs.getString("provider"),
                        rs.getString("nonce"),
                        rs.getString("code_verifier"),
                        rs.getString("redirect_uri"),
                        instant(rs, "expires_at")))
            .optional();
    jdbc()
        .sql("DELETE FROM identity.oidc_login_state WHERE expires_at < :old")
        .param("old", Timestamp.from(now.minusSeconds(3600)))
        .update();
    return s;
  }

  // ------------------------------------------------------------------------------ organisations

  public void insertOrganisation(UUID tenantId, String slug, String name, UUID createdBy) {
    jdbc()
        .sql(
            "INSERT INTO identity.organisation (tenant_id, slug, name, created_by) VALUES (:t, :s, :n, :c)")
        .param("t", tenantId)
        .param("s", slug)
        .param("n", name)
        .param("c", createdBy)
        .update();
  }

  public boolean slugTaken(String slug) {
    return jdbc()
            .sql("SELECT count(*) FROM identity.organisation WHERE slug = :s")
            .param("s", slug)
            .query(Integer.class)
            .single()
        > 0;
  }

  public Optional<OrganisationRow> organisation(UUID tenantId) {
    return jdbc()
        .sql(
            "SELECT tenant_id, slug, name, profile::text AS profile, created_at, archived_at FROM identity.organisation WHERE tenant_id = :t")
        .param("t", tenantId)
        .query(
            (rs, i) ->
                new OrganisationRow(
                    rs.getObject("tenant_id", UUID.class),
                    rs.getString("slug"),
                    rs.getString("name"),
                    rs.getString("profile"),
                    instant(rs, "created_at"),
                    instant(rs, "archived_at")))
        .optional();
  }

  /** Marks the organisation archived; false when it already was (nothing changes). */
  public boolean archiveOrganisation(UUID tenantId, UUID archivedBy, String reason) {
    return jdbc()
            .sql(
                """
                UPDATE identity.organisation
                   SET archived_at = now(), archived_by = :u, archive_reason = :r, updated_at = now()
                 WHERE tenant_id = :t AND archived_at IS NULL
                """)
            .param("t", tenantId)
            .param("u", archivedBy)
            .param("r", reason)
            .update()
        == 1;
  }

  /** Clears the archive mark; false when the organisation was not archived. */
  public boolean restoreOrganisation(UUID tenantId) {
    return jdbc()
            .sql(
                """
                UPDATE identity.organisation
                   SET archived_at = NULL, archived_by = NULL, archive_reason = NULL, updated_at = now()
                 WHERE tenant_id = :t AND archived_at IS NOT NULL
                """)
            .param("t", tenantId)
            .update()
        == 1;
  }

  /** The accounts that are members of the organisation, whatever their status except removed. */
  public List<UUID> memberUserIds(UUID tenantId) {
    return jdbc()
        .sql("SELECT user_id FROM identity.membership WHERE tenant_id = :t AND status <> 'REMOVED'")
        .param("t", tenantId)
        .query(UUID.class)
        .list();
  }

  public void updateOrganisation(UUID tenantId, String name, String profileJson) {
    jdbc()
        .sql(
            """
            UPDATE identity.organisation SET name = :n, profile = CAST(:p AS jsonb), updated_at = now()
             WHERE tenant_id = :t
            """)
        .param("n", name)
        .param("p", profileJson)
        .param("t", tenantId)
        .update();
  }

  // -------------------------------------------------------------------------------- memberships

  public void insertMembership(
      UUID id, UUID userId, UUID tenantId, UUID actorId, String role, String status) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.membership (id, user_id, tenant_id, actor_id, product_role, status)
            VALUES (:id, :u, :t, :a, :r, :s)
            """)
        .param("id", id)
        .param("u", userId)
        .param("t", tenantId)
        .param("a", actorId)
        .param("r", role)
        .param("s", status)
        .update();
  }

  public Optional<MembershipRow> membership(UUID id) {
    return jdbc()
        .sql("SELECT * FROM identity.membership WHERE id = :id")
        .param("id", id)
        .query(IdentityRepository::membership)
        .optional();
  }

  public Optional<MembershipRow> membership(UUID userId, UUID tenantId) {
    return jdbc()
        .sql("SELECT * FROM identity.membership WHERE user_id = :u AND tenant_id = :t")
        .param("u", userId)
        .param("t", tenantId)
        .query(IdentityRepository::membership)
        .optional();
  }

  public Optional<MembershipRow> membershipByActor(UUID tenantId, UUID actorId) {
    return jdbc()
        .sql("SELECT * FROM identity.membership WHERE tenant_id = :t AND actor_id = :a")
        .param("t", tenantId)
        .param("a", actorId)
        .query(IdentityRepository::membership)
        .optional();
  }

  public List<MembershipChoice> choicesFor(UUID userId) {
    return jdbc()
        .sql(
            """
            SELECT m.id, m.tenant_id, o.slug, o.name, m.product_role, m.status
              FROM identity.membership m JOIN identity.organisation o ON o.tenant_id = m.tenant_id
             WHERE m.user_id = :u AND m.status <> 'REMOVED' AND o.archived_at IS NULL
             ORDER BY o.name
            """)
        .param("u", userId)
        .query(
            (rs, i) ->
                new MembershipChoice(
                    rs.getObject("id", UUID.class),
                    rs.getObject("tenant_id", UUID.class),
                    rs.getString("slug"),
                    rs.getString("name"),
                    rs.getString("product_role"),
                    rs.getString("status")))
        .list();
  }

  public List<MemberView> members(UUID tenantId) {
    return jdbc()
        .sql(
            """
            SELECT m.id, m.user_id, u.email, u.display_name, m.product_role, m.status, m.actor_id, m.created_at
              FROM identity.membership m JOIN identity.user_account u ON u.id = m.user_id
             WHERE m.tenant_id = :t ORDER BY m.status, u.display_name
            """)
        .param("t", tenantId)
        .query(
            (rs, i) ->
                new MemberView(
                    rs.getObject("id", UUID.class),
                    rs.getObject("user_id", UUID.class),
                    rs.getString("email"),
                    rs.getString("display_name"),
                    rs.getString("product_role"),
                    rs.getString("status"),
                    rs.getObject("actor_id", UUID.class),
                    instant(rs, "created_at")))
        .list();
  }

  public int countActiveOwners(UUID tenantId) {
    return jdbc()
        .sql(
            """
            SELECT count(*) FROM identity.membership
             WHERE tenant_id = :t AND product_role = 'ORGANISATION_OWNER' AND status = 'ACTIVE'
            """)
        .param("t", tenantId)
        .query(Integer.class)
        .single();
  }

  public void updateMembership(UUID id, String role, String status) {
    jdbc()
        .sql(
            "UPDATE identity.membership SET product_role = :r, status = :s, updated_at = now() WHERE id = :id")
        .param("r", role)
        .param("s", status)
        .param("id", id)
        .update();
  }

  // -------------------------------------------------------------------------------- invitations

  public void insertInvitation(
      UUID id,
      UUID tenantId,
      String email,
      String role,
      byte[] tokenHash,
      UUID invitedBy,
      Instant expires) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.invitation (id, tenant_id, email, product_role, token_hash, invited_by, expires_at)
            VALUES (:id, :t, :e, :r, :h, :b, :x)
            """)
        .param("id", id)
        .param("t", tenantId)
        .param("e", email)
        .param("r", role)
        .param("h", tokenHash)
        .param("b", invitedBy)
        .param("x", Timestamp.from(expires))
        .update();
  }

  public Optional<InvitationRow> invitationByToken(byte[] hash) {
    return jdbc()
        .sql("SELECT * FROM identity.invitation WHERE token_hash = :h")
        .param("h", hash)
        .query(IdentityRepository::invitation)
        .optional();
  }

  public Optional<InvitationRow> invitation(UUID id) {
    return jdbc()
        .sql("SELECT * FROM identity.invitation WHERE id = :id")
        .param("id", id)
        .query(IdentityRepository::invitation)
        .optional();
  }

  public List<InvitationRow> invitations(UUID tenantId) {
    return jdbc()
        .sql(
            "SELECT * FROM identity.invitation WHERE tenant_id = :t ORDER BY created_at DESC LIMIT 200")
        .param("t", tenantId)
        .query(IdentityRepository::invitation)
        .list();
  }

  public boolean invitationsForEmailPending(String email, Instant now) {
    return jdbc()
            .sql(
                """
                SELECT count(*) FROM identity.invitation
                 WHERE email = :e AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > :now
                """)
            .param("e", email)
            .param("now", Timestamp.from(now))
            .query(Integer.class)
            .single()
        > 0;
  }

  public boolean acceptInvitation(UUID id, UUID userId) {
    return jdbc()
            .sql(
                """
                UPDATE identity.invitation SET accepted_at = now(), accepted_by = :u
                 WHERE id = :id AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > now()
                """)
            .param("id", id)
            .param("u", userId)
            .update()
        == 1;
  }

  public boolean revokeInvitation(UUID id, UUID tenantId) {
    return jdbc()
            .sql(
                """
                UPDATE identity.invitation SET revoked_at = now()
                 WHERE id = :id AND tenant_id = :t AND accepted_at IS NULL AND revoked_at IS NULL
                """)
            .param("id", id)
            .param("t", tenantId)
            .update()
        == 1;
  }

  // ------------------------------------------------------------------------------- e-mail tokens

  public void insertEmailToken(byte[] hash, UUID userId, String purpose, Instant expires) {
    jdbc()
        .sql(
            "INSERT INTO identity.email_token (token_hash, user_id, purpose, expires_at) VALUES (:h, :u, :p, :x)")
        .param("h", hash)
        .param("u", userId)
        .param("p", purpose)
        .param("x", Timestamp.from(expires))
        .update();
  }

  /** Consumes an e-mail token once; returns its user when valid. */
  public Optional<UUID> consumeEmailToken(byte[] hash, String purpose) {
    return jdbc()
        .sql(
            """
            UPDATE identity.email_token SET used_at = now()
             WHERE token_hash = :h AND purpose = :p AND used_at IS NULL AND expires_at > now()
            RETURNING user_id
            """)
        .param("h", hash)
        .param("p", purpose)
        .query(UUID.class)
        .optional();
  }

  // ------------------------------------------------------------------------------------- events

  public void event(UUID userId, UUID tenantId, String type, String detailJson) {
    jdbc()
        .sql(
            """
            INSERT INTO identity.event (user_id, tenant_id, event_type, detail)
            VALUES (:u, :t, :type, CAST(:d AS jsonb))
            """)
        .param("u", userId)
        .param("t", tenantId)
        .param("type", type)
        .param("d", detailJson == null ? "{}" : detailJson)
        .update();
  }

  @io.swagger.v3.oas.annotations.media.Schema(name = "IdentityEventView")
  public record EventView(Instant occurredAt, UUID userId, String eventType, String detail) {}

  public List<EventView> eventsForTenant(UUID tenantId, int limit) {
    return jdbc()
        .sql(
            """
            SELECT occurred_at, user_id, event_type, detail::text AS detail FROM identity.event
             WHERE tenant_id = :t ORDER BY id DESC LIMIT :l
            """)
        .param("t", tenantId)
        .param("l", limit)
        .query(
            (rs, i) ->
                new EventView(
                    instant(rs, "occurred_at"),
                    rs.getObject("user_id", UUID.class),
                    rs.getString("event_type"),
                    rs.getString("detail")))
        .list();
  }

  // ------------------------------------------------------------------------------------ mappers

  private static Instant instant(ResultSet rs, String col) throws SQLException {
    Timestamp t = rs.getTimestamp(col);
    return t == null ? null : t.toInstant();
  }

  private static UserRow user(ResultSet rs, int i) throws SQLException {
    return new UserRow(
        rs.getObject("id", UUID.class),
        rs.getString("email"),
        rs.getString("display_name"),
        rs.getString("status"),
        instant(rs, "email_verified_at"),
        rs.getBoolean("platform_admin"),
        rs.getBoolean("mfa_required"),
        instant(rs, "created_at"));
  }

  private static SessionRow session(ResultSet rs, int i) throws SQLException {
    return new SessionRow(
        rs.getObject("id", UUID.class),
        rs.getObject("user_id", UUID.class),
        rs.getString("auth_method"),
        rs.getString("provider"),
        rs.getBoolean("mfa_satisfied"),
        instant(rs, "created_at"),
        instant(rs, "last_seen_at"),
        instant(rs, "idle_expires_at"),
        instant(rs, "absolute_expires_at"),
        instant(rs, "revoked_at"),
        rs.getString("user_agent"));
  }

  private static MembershipRow membership(ResultSet rs, int i) throws SQLException {
    return new MembershipRow(
        rs.getObject("id", UUID.class),
        rs.getObject("user_id", UUID.class),
        rs.getObject("tenant_id", UUID.class),
        rs.getObject("actor_id", UUID.class),
        rs.getString("product_role"),
        rs.getString("status"),
        instant(rs, "created_at"));
  }

  private static InvitationRow invitation(ResultSet rs, int i) throws SQLException {
    return new InvitationRow(
        rs.getObject("id", UUID.class),
        rs.getObject("tenant_id", UUID.class),
        rs.getString("email"),
        rs.getString("product_role"),
        rs.getObject("invited_by", UUID.class),
        instant(rs, "created_at"),
        instant(rs, "expires_at"),
        instant(rs, "accepted_at"),
        instant(rs, "revoked_at"));
  }
}
