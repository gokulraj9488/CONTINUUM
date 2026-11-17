-- V025: product identity (docs/AUTHENTICATION_AND_IDENTITY.md).
--
-- Accounts, password credentials (Argon2id), TOTP factors, recovery codes, server-side sessions, login attempts,
-- federated identities, OIDC login state, organisations, memberships, invitations and e-mail tokens.
--
-- These rows are about PEOPLE, not about one tenant's data: a person can belong to several organisations. They live in
-- their own schema, reachable ONLY by the continuum_identity login (ops/db/00-roles.sql). The application role
-- continuum_app has no privilege here (DatabaseSecurityVerifier checks it), and the identity role has no privilege on
-- any tenant schema. Secrets are never stored in clear: session, invitation and e-mail tokens are stored as SHA-256,
-- passwords as Argon2id, TOTP secrets as AES-256-GCM ciphertext.
--
-- Unlike the tenant tables, most of these rows are mutable state (a session is revoked, a password changes). The
-- history that matters is kept in identity.event, which is append-only.

CREATE SCHEMA identity;
GRANT USAGE ON SCHEMA identity TO continuum_identity;

CREATE TABLE identity.user_account (
  id                uuid        PRIMARY KEY,
  email             text        NOT NULL UNIQUE
                                CHECK (email = lower(email) AND length(email) BETWEEN 3 AND 320 AND position('@' IN email) > 1),
  display_name      text        NOT NULL CHECK (length(display_name) BETWEEN 1 AND 200),
  status            text        NOT NULL CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'DISABLED')),
  email_verified_at timestamptz,
  platform_admin    boolean     NOT NULL DEFAULT false,
  mfa_required      boolean     NOT NULL DEFAULT false,
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE identity.password_credential (
  user_id       uuid        PRIMARY KEY REFERENCES identity.user_account (id),
  password_hash text        NOT NULL CHECK (password_hash LIKE '$argon2id$%'),
  updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE identity.totp_factor (
  user_id           uuid        PRIMARY KEY REFERENCES identity.user_account (id),
  secret_ciphertext bytea       NOT NULL,
  key_version       integer     NOT NULL CHECK (key_version > 0),
  confirmed_at      timestamptz,
  last_used_step    bigint      NOT NULL DEFAULT 0,
  created_at        timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE identity.recovery_code (
  user_id    uuid        NOT NULL REFERENCES identity.user_account (id),
  code_hash  bytea       NOT NULL CHECK (length(code_hash) = 32),
  created_at timestamptz NOT NULL DEFAULT now(),
  used_at    timestamptz,
  PRIMARY KEY (user_id, code_hash)
);

CREATE TABLE identity.session (
  id                  uuid        PRIMARY KEY,
  token_hash          bytea       NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  user_id             uuid        NOT NULL REFERENCES identity.user_account (id),
  auth_method         text        NOT NULL CHECK (auth_method IN ('PASSWORD', 'OIDC')),
  provider            text        CHECK (provider IS NULL OR length(provider) <= 40),
  mfa_satisfied       boolean     NOT NULL DEFAULT false,
  created_at          timestamptz NOT NULL DEFAULT now(),
  last_seen_at        timestamptz NOT NULL DEFAULT now(),
  idle_expires_at     timestamptz NOT NULL,
  absolute_expires_at timestamptz NOT NULL,
  revoked_at          timestamptz,
  revoked_reason      text        CHECK (revoked_reason IS NULL OR length(revoked_reason) <= 60),
  user_agent          text        CHECK (user_agent IS NULL OR length(user_agent) <= 300),
  CHECK (idle_expires_at <= absolute_expires_at)
);
CREATE INDEX session_by_user ON identity.session (user_id, created_at DESC);

CREATE TABLE identity.login_attempt (
  id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email_hash   bytea       NOT NULL CHECK (length(email_hash) = 32),
  address_hash bytea       CHECK (address_hash IS NULL OR length(address_hash) = 32),
  attempted_at timestamptz NOT NULL DEFAULT now(),
  succeeded    boolean     NOT NULL
);
CREATE INDEX login_attempt_by_email ON identity.login_attempt (email_hash, attempted_at DESC);
CREATE INDEX login_attempt_by_address ON identity.login_attempt (address_hash, attempted_at DESC);

CREATE TABLE identity.external_identity (
  issuer    text        NOT NULL CHECK (length(issuer) BETWEEN 1 AND 500),
  subject   text        NOT NULL CHECK (length(subject) BETWEEN 1 AND 255),
  provider  text        NOT NULL CHECK (length(provider) BETWEEN 1 AND 40),
  user_id   uuid        NOT NULL REFERENCES identity.user_account (id),
  linked_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (issuer, subject)
);
CREATE INDEX external_identity_by_user ON identity.external_identity (user_id);

CREATE TABLE identity.oidc_login_state (
  state_hash    bytea       PRIMARY KEY CHECK (length(state_hash) = 32),
  provider      text        NOT NULL,
  nonce         text        NOT NULL,
  code_verifier text        NOT NULL,
  redirect_uri  text        NOT NULL CHECK (length(redirect_uri) <= 500),
  created_at    timestamptz NOT NULL DEFAULT now(),
  expires_at    timestamptz NOT NULL,
  consumed_at   timestamptz
);

-- The directory of product organisations (the tenant itself lives in platform.tenant, under RLS). It is what a person
-- sees when choosing an organisation, before any tenant context exists.
CREATE TABLE identity.organisation (
  tenant_id  uuid        PRIMARY KEY,
  slug       text        NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
  name       text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
  profile    jsonb       NOT NULL DEFAULT '{}'::jsonb,
  created_by uuid        REFERENCES identity.user_account (id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE identity.membership (
  id           uuid        PRIMARY KEY,
  user_id      uuid        NOT NULL REFERENCES identity.user_account (id),
  tenant_id    uuid        NOT NULL REFERENCES identity.organisation (tenant_id),
  actor_id     uuid        NOT NULL,
  product_role text        NOT NULL CHECK (product_role IN ('ORGANISATION_OWNER', 'ORGANISATION_ADMIN', 'GRC_MANAGER',
                                                            'RISK_ANALYST', 'INVESTIGATOR', 'AUDITOR')),
  status       text        NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'REMOVED')),
  created_at   timestamptz NOT NULL DEFAULT now(),
  updated_at   timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, tenant_id),
  UNIQUE (tenant_id, actor_id)
);

CREATE TABLE identity.invitation (
  id           uuid        PRIMARY KEY,
  tenant_id    uuid        NOT NULL REFERENCES identity.organisation (tenant_id),
  email        text        NOT NULL CHECK (email = lower(email) AND length(email) BETWEEN 3 AND 320),
  product_role text        NOT NULL CHECK (product_role IN ('ORGANISATION_ADMIN', 'GRC_MANAGER', 'RISK_ANALYST',
                                                            'INVESTIGATOR', 'AUDITOR')),
  token_hash   bytea       NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  invited_by   uuid        NOT NULL REFERENCES identity.user_account (id),
  created_at   timestamptz NOT NULL DEFAULT now(),
  expires_at   timestamptz NOT NULL,
  accepted_at  timestamptz,
  accepted_by  uuid        REFERENCES identity.user_account (id),
  revoked_at   timestamptz
);
CREATE INDEX invitation_by_tenant ON identity.invitation (tenant_id, created_at DESC);

CREATE TABLE identity.email_token (
  token_hash bytea       PRIMARY KEY CHECK (length(token_hash) = 32),
  user_id    uuid        NOT NULL REFERENCES identity.user_account (id),
  purpose    text        NOT NULL CHECK (purpose IN ('VERIFY_EMAIL', 'RESET_PASSWORD')),
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  used_at    timestamptz
);

-- Append-only history of identity events (logins, failures, MFA, session revocation, membership changes).
CREATE TABLE identity.event (
  id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  occurred_at timestamptz NOT NULL DEFAULT now(),
  user_id     uuid,
  tenant_id   uuid,
  event_type  text        NOT NULL CHECK (event_type ~ '^[A-Z][A-Z_]{2,60}$'),
  detail      jsonb       NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX event_by_user ON identity.event (user_id, occurred_at DESC);
CREATE INDEX event_by_tenant ON identity.event (tenant_id, occurred_at DESC);
CREATE TRIGGER event_append_only BEFORE UPDATE OR DELETE ON identity.event
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

-- Privileges: state tables are read and written by the identity role; housekeeping tables may be pruned.
GRANT SELECT, INSERT, UPDATE ON identity.user_account, identity.password_credential, identity.totp_factor,
  identity.recovery_code, identity.session, identity.organisation, identity.membership, identity.invitation,
  identity.email_token, identity.oidc_login_state TO continuum_identity;
GRANT SELECT, INSERT ON identity.external_identity TO continuum_identity;
GRANT SELECT, INSERT, DELETE ON identity.login_attempt TO continuum_identity;
GRANT DELETE ON identity.oidc_login_state, identity.totp_factor, identity.recovery_code TO continuum_identity;
GRANT SELECT, INSERT ON identity.event TO continuum_identity;
GRANT EXECUTE ON FUNCTION platform.reject_mutation() TO continuum_identity;
GRANT USAGE ON SCHEMA platform TO continuum_identity;
