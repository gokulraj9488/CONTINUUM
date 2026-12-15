# Authentication and identity

Status: **implemented and tested** in the authenticated product (`product` profile), locally. **Not hosted**: the
product runs only in local isolated environments; no hosting exists or has been approved. The demonstration sandboxes
(local presenter stack; a public reviewer host was planned but never deployed) have no product sign-in, registration
or AI provider settings. Single sign-on was tested only against a local OpenID Connect provider, and e-mail only in
capture mode.

## Architecture

| Part | Where | What it does |
|---|---|---|
| Identity service | `platform.identity` (API) | Accounts, password and TOTP verification, sessions, organisations, memberships, invitations, federated sign-in, CONTINUUM access tokens |
| Identity data | schema `identity` (V025), login `continuum_identity` | People are not tenant data: a person may belong to several organisations. Only `continuum_identity` reaches this schema; the application role has no privilege on it (checked at startup and on every readiness probe), and `continuum_identity` has none on any tenant schema |
| Console (BFF) | Next.js server routes `/api/auth/*`, `/auth/start/*`, `/auth/callback/*` | Holds the session token in an httpOnly cookie and calls the identity API with the shared console key. The browser never sees a token |
| Resource server | Spring Security | Accepts CONTINUUM access tokens (and, where configured, an organisation's own issuer); every request then resolves tenant and actor exactly as before (policy-as-data, RLS) |

Identity endpoints (`/api/v1/identity/**`) answer only requests that carry the console key
(`X-Continuum-Console-Key`, compared in constant time). Sign-in, MFA and session calls therefore cannot be made by a
browser directly, even if the API were reachable.

## Sign-in

- **Built-in accounts.** Passwords are hashed with **Argon2id** (Spring Security `Argon2PasswordEncoder`, BouncyCastle;
  19 MiB memory, 2 iterations, parallelism 1, 16-byte salt, 32-byte hash). Policy (NIST SP 800-63B): 12 to 128
  characters, a list of common passwords, at least five distinct characters, not containing the e-mail name.
- **Uniform failures.** An unknown account and a wrong password give the same answer (`INVALID_CREDENTIALS`) and take
  the same time (a dummy Argon2id check). The account state (unverified, disabled) is stated only after a correct
  password.
- **Lockout.** Failures are counted per account (10 in 15 minutes by default) and per client address (30); beyond the
  limit every sign-in for that account or address is refused (`429 LOGIN_LOCKED`) for the window, even with the right
  password. A success resets the account counter.
- **Authenticator MFA (TOTP, RFC 6238).** HMAC-SHA1, 30-second steps, 6 digits, one step of tolerance either side. A
  code's step must be newer than the last one used, so a code cannot be replayed. Seeds are sealed with AES-256-GCM
  (`SecretBox`, key `identitymfa`, bound to the account). Ten single-use recovery codes are shown once and stored as
  SHA-256. Accounts can be marked "MFA required" (the first platform administrator always is): until enrolment, nothing
  but enrolment is allowed. Since 2026-12-15 the requirement also applies to every platform administrator and to anyone whose
  organisation policy allows a privileged permission (approve, accept risk, administer); it is checked at sign-in and at each
  access-token mint and cannot be removed once set. See [MFA_POLICY.md](MFA_POLICY.md).
- **Federated sign-in (OpenID Connect).** Generic, with Microsoft Entra ID and Google Workspace as configured kinds.
  Authorization Code flow with PKCE (S256), a single-use `state` and a `nonce`, all kept server-side (10 minutes); the
  console also binds the state to the browser with a short-lived httpOnly cookie. The code is exchanged server to
  server; the ID token's signature is verified against the provider's published keys, and its issuer, audience,
  expiry, issue time and nonce are checked. Providers are configured by the operator only (HTTPS required); the server
  never fetches a URL a user supplied. An identity links to an existing account only when the provider vouches for the
  e-mail address (`email_verified`, or `trust-email` for Entra). A new account is created only with self-service
  sign-up on, or when an invitation is waiting for that address. Optional allowed e-mail domains. MFA done at the
  provider (`amr` contains `mfa`) satisfies CONTINUUM's second factor.

## Sessions and tokens

- A session is a server-side row; the browser holds an opaque 256-bit token (only its SHA-256 is stored) in the
  `ct_session` cookie: httpOnly, `Secure` over HTTPS, `SameSite=Lax` (needed for the return from a single sign-on
  provider), HMAC-signed by the console. State-changing console routes also require the `x-continuum-console` header
  and the same origin (CSRF).
- Lifetime: 30 minutes without activity, 12 hours at most. The token is **rotated** when the second factor is
  presented, so a token seen before MFA is dead.
- **Access tokens**: ES256 JWTs minted by the API for **one membership**, valid **5 minutes**, with the session id
  (`sid`), membership id, tenant claim and the member's actor subject. Signed with a versioned P-256 key
  (`identitytoken`); every version verifies, the newest signs.
- **Revocation within 15 seconds.** Every request re-checks that the token's session is live, through a cache that
  keeps an answer for at most `revocation-cache-ttl` (15 s). Logging out, revoking a session, changing or resetting a
  password and disabling an account all revoke sessions.
- **Suspension is immediate.** A suspended member's actor is refused on the very next request, whatever their token.

## Organisations and roles

- Organisations are created by platform administrators (or by any account with `self-service-organisations`). Creation
  provisions a tenant with `platform.provision_product_tenant` (the provisioner login) and makes the creator its
  **Organisation owner**. The tenant is one transaction and the directory entry, the owner's membership and the event
  are another (two database roles, neither of which may touch the other's schema). If the second fails, the API logs
  it and answers `ORGANISATION_SETUP_INCOMPLETE`; the same administrator creating the same identifier again finishes
  it. Nobody else can take it over, and one identifier never yields two organisations.
- The console allows 90 s for a creation. If no answer arrives it does not repeat the request: it reads the person's
  memberships until the organisation appears, and looks again before any later attempt.
- Invitations: an owner or administrator invites an e-mail address with a product role; the link (7 days, single use,
  stored as SHA-256) is e-mailed when SMTP is configured and is always shown to the inviting administrator. A new
  person creates their account through the link (the link proves the address); an existing account accepts while
  signed in **as that address**.
- **Product roles are bundles of the existing policy roles**; policy-as-data and separation of duties are unchanged:

| Product role | Policy roles |
|---|---|
| Organisation owner | `tenant_admin`, `integration_admin`, `privacy_admin`, `approver`, `risk_acceptor` |
| Organisation administrator | `tenant_admin`, `integration_admin` |
| GRC manager | `analyst`, `approver`, `risk_acceptor`, `verifier` |
| Risk analyst | `analyst` |
| Investigator | `analyst`, `action_owner`, `verifier` |
| Auditor (read-only reviewer) | `auditor_readonly` |
| Platform administrator | an account flag: creates organisations, administers accounts and signing keys; reads no tenant data |

- **Role removal without deleting history** (V026): `platform.actor_role` stays append-only; a removal is a `REVOKE` row
  in `platform.actor_role_event`, a re-grant a `GRANT` row; the effective roles are the grants whose latest event is
  not a revocation. **Suspension**: a `SUSPENDED` row in `platform.actor_status_event`. **Removal**: every role revoked
  and the actor suspended. Every change is an audited command in the tenant's hash-chained log, and an identity event.
  An organisation always keeps at least one active owner; only an owner grants or removes ownership.
- Switching organisations mints a token for another of the person's own active memberships; the browser can only
  choose among memberships the server lists for the session.

## E-mail

`continuum.identity.mail.mode`: `disabled` (default: nothing is sent; invitation links are shown to administrators;
self-service registration is refused because it needs a verified address), `smtp` (password from the secret store), or
`capture` (tests only; refused under `prod`). Message bodies are never logged.

## First administrator

When no account exists and `continuum.identity.bootstrap.email` is set, startup creates that account once as platform
administrator with MFA required, its password from the secret `bootstrapadmin`. Nothing happens once any account
exists.

## Tests

`IdentityIT` (10): console-key gate; enrolment required; rotation at MFA; code replay refused; wrong password and
unknown account identical; lockout; onboarding by invitation; role-based access; cross-organisation token refusal;
role change revokes and re-grants; suspension stops an existing token at once; removal keeps grant rows; revocation
within the cache window; idle expiry; registration with verification; password reset ends every session; the
application role cannot read identity data and the identity role cannot read tenant data. `OidcIT` (3): PKCE, state
single use and binding, forged signature, wrong nonce, unverified and unknown addresses, redirect allow-list.
Browser: `console/e2e/20-product.spec.ts` in the isolated product environment.

## Not done

- No live test against a real Entra ID or Google tenant (needs an application registration: external).
- No WebAuthn/passkeys; TOTP only.
- No SMTP delivery tested against a real server (needs credentials: external).
- No organisation deletion; no account self-deletion (erasure of a person's identity data is not implemented).
