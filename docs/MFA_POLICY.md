# Second-factor policy (BUG-06)

Decided by the product owner on 2026-12-15: platform administrators, organisation administrators and people with
approval or other privileged permissions must use an authenticator app; the same day the owner added fixing-attestation
(`verification.attest`) and raw-data reads. Only the risk analyst is an ordinary role that is not forced. Status:
implemented in source and covered by tests; **not yet in the running product** (it arrives with the next image rebuild).

## Who must use an authenticator

| Account | Required? | Why |
|---|---|---|
| Platform administrator | Yes (always) | Creates organisations and approves AI models |
| Anyone whose active organisation policy allows a privileged permission (list below) | Yes | Decides, approves, administers or erases |
| Everyone else (risk analyst, and custom roles without a privileged permission) | No. They may enrol voluntarily | Ordinary work only |

By built-in role: Owner, Organisation administrator, GRC manager, Investigator and Auditor hold privileged permissions;
Only the Risk analyst does not. A custom role counts if it is allowed any permission in the list,
because the check reads the organisation's own policy, not a list of role names.

## Privileged permissions (one definition)

`PrivilegedAccess.PRIVILEGED_ACTIONS` in the API is the only definition. It holds: `approval.decide`,
`outcome.risk_accept`, `assurance.review.record`, `trust.sign`, `platform.policy.manage`, `organisation.manage`,
`organisation.member.manage`, `platform.actor.create`, `rule.activate`, `webhook.manage`, `ai.policy.manage`,
`ai.provider.manage`, `integration.source.manage`, `integration.credential.manage`, `assurance.source.manage`,
`assurance.retention.manage`, `assurance.evidence.hold`, `memory.erasure.execute`, `assurance.subject.erase`,
`assurance.evidence.purge`, `verification.attest`, `integration.rawevent.read`, `enrichment.raw.read`.

Chosen by reading every rule of the policy templates (252 rules): the list is what approves, accepts risk, records a
review, or changes policy, people, integrations, credentials, AI settings, retention, holds or erasure.

### Not in the list (working permissions)

`rule.author`, `assurance.source.sync`, `memory.match.decide`, `investigation.close` and the read permissions other than raw
data are working permissions, not decisions of authority. To force more, add them to `PRIVILEGED_ACTIONS` (one line each)
and to `console/src/lib/mfa-policy.ts` if a built-in role would then qualify.

### Impact on investigators and auditors (owner decision, 2026-12-15)

Every investigator (they attest that a fix worked) and every auditor (they read raw events and raw enrichment payloads)
must enrol an authenticator before their first access token. Existing investigators and auditors are asked at their next
sign-in or token renewal (within 5 minutes); a session that is already open is refused on the next call that needs the
second factor. Read-only auditors are no longer authenticator-free: plan enrolment before audits. A narrower alternative,
if wanted later: a custom auditor role without the raw-data reads.

## How it is enforced (backend)

1. **Sign-in** (password and single sign-on): the account's active memberships are checked against their
   organisations' active policy. A privileged account is flagged `mfa_required`, and the sign-in answers
   "enrolment required" until an authenticator is confirmed.
2. **Access tokens**: every organisation access token is minted by `OrganisationService.token`, which checks the
   live policy again. A role granted after sign-in therefore takes effect at the next token (at most 5 minutes),
   answering 401 `MFA_ENROLMENT_REQUIRED`.
3. **Every request** through `authenticate` honours the flag, and platform administrators are always treated as
   required.
4. **Sticky**: once flagged, the requirement stays. An authenticator on such an account cannot be removed
   (`MFA_REQUIRED_BY_POLICY`), and the requirement is not lifted if the person later moves to an ordinary role.
   Lifting it needs an administrative database change; that is deliberate (a loosening should never be silent).
5. Only ALLOW rules count; DENY rules are ignored, so an ambiguous policy requires a second factor rather than
   skipping it.
6. Audit: flagging is recorded as the identity event `MFA_REQUIRED_BY_PRIVILEGE`.

Nothing was weakened: lockout, MFA verification at every sign-in, single-use codes, recovery codes and session
rotation are unchanged.

## How it shows in the console

- Sign-in and the organisation chooser route a flagged person to authenticator enrolment (existing screen).
- A role granted while someone is signed in: their next page load after the token lapses sends them to enrolment.
- Users and roles: the subtitle states the rule and the invite list marks roles that need an authenticator.

## Implications for ordinary users and operations

- An invited owner, administrator, GRC manager, investigator or auditor cannot use the product until they enrol; the invite flow works
  unchanged, and enrolment is the first screen after they join.
- Promoting an analyst to GRC manager interrupts their work at the next token (within 5 minutes) with the
  enrolment screen. Tell them beforehand.
- Lost authenticator: recovery codes (10, shown once) or an administrator's help. No bypass exists.
- Single sign-on: the identity provider's own second factor does not replace the product's authenticator for
  privileged accounts.
- Automated browser suites that sign in as GRC manager, administrator or owner through the real login must enrol
  an authenticator first (the existing product suite already does for the owner).

## Tests

- `IdentityIT.privilegedRolesMustUseASecondFactorAndOrdinaryRolesAreNotForced`: analyst gets a token without an
  authenticator and is not flagged; GRC manager is refused (401 `MFA_ENROLMENT_REQUIRED`), is routed to enrolment
  at the next sign-in, can then get a token, and cannot remove the authenticator; a role granted later takes effect
  at the next token.
- `console/tests/mfa-policy.test.ts`: the console's list of roles that need an authenticator.
- Extended 2026-12-15: investigators and auditors forced; an open session is refused after flagging.
- Results: see section 15 of DEPLOYMENT_READINESS_REPORT.md and the final report of 2026-12-15 (re-run after this extension).
- Not yet run: a browser test of the elevated-role flow (needs the rebuilt images).
