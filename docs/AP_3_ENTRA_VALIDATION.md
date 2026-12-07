# AP-3 Entra ID live-directory validation

**Status: PENDING EXTERNAL ACCESS.** No authorised Microsoft Entra test tenant or credential was available to this work. No live call to Microsoft Graph was made and none is claimed. What exists is **VERIFIED AGAINST STUB** (an in-process HTTP stub of the Graph and token endpoints): see "What is already verified". The steps below are the repeatable procedure for the owner of a test tenant to close the gap.

## Read-only, least-privilege configuration

Use a dedicated **test** tenant (a free developer tenant is enough) with synthetic users only. Never a production directory for first validation.

1. Entra admin centre > App registrations > New registration, single tenant, no redirect URI.
2. API permissions, **Application** type, Microsoft Graph, nothing else:
   - `User.Read.All` (users, `accountEnabled`, `employeeId`)
   - `RoleManagement.Read.Directory` (directory role membership, which defines "privileged")
   Grant admin consent. Do not add any `ReadWrite` permission; if one is present the validation fails.
3. Certificates & secrets: create a client secret with a short lifetime (days). Store it in the deployment's secret store (the name the `SecretProvider` resolves). It is never typed into CONTINUUM, a ticket, a log or a report.
4. Create 8–12 synthetic users (e.g. `cv-test-01`), set `employeeId` on most, disable one, leave one without `employeeId`, and assign one to a directory role (e.g. Helpdesk Administrator).

Deployment configuration (not tenant input; off by default):

```
CONTINUUM_ASSURANCE_ENTRA_ENABLED=true
# defaults already point at graph.microsoft.com and login.microsoftonline.com
```

Tenant configuration (as `tenant_admin` or `integration_admin`): `PUT /api/v1/assurance/sources/entra-id` with the directory (tenant) id, application (client) id and the **secret reference name**, not the secret.

## Procedure and expected results

| # | Check | Expected |
|---|---|---|
| 1 | Sync with the secret missing from the store | refused with the fixed failure message; **no request made** to Microsoft; no snapshot; warning shown |
| 2 | Sync with a deliberately wrong secret | `AUTH` failure, fixed message, no snapshot, previous snapshot untouched |
| 3 | Sync with valid secret and both permissions | SUCCEEDED fetch, one identity snapshot, `sourceSystem=entra-id`, `asOf` = fetch completion |
| 4 | Count | accounts in the snapshot = users in the test tenant (compare with the portal) |
| 5 | Disabled account | present with status disabled |
| 6 | Privileged flag | only the user holding a directory role is privileged |
| 7 | Missing `employeeId` | appears as a validation finding, not silently dropped |
| 8 | Second sync, no directory change | same evidence hash (canonical sorted CSV) |
| 9 | Change one user in the portal, sync again | new snapshot, different hash; assurance runs on the earlier snapshot show **stale (NEWER_SNAPSHOT)**; nothing is re-run automatically |
| 10 | Revoke `User.Read.All` consent, sync | `FORBIDDEN` failure, fixed message, no partial snapshot |
| 11 | Throttling (optional; repeat syncs quickly) | bounded retries honouring `Retry-After` (cap 60s), then failure, never a loop |
| 12 | Logs and audit | grep the application log and audit rows for the secret and any bearer token: **zero** matches |
| 13 | Tenant isolation | a second CONTINUUM tenant cannot read this source or its fetches (404) |

Record, for each check: date, operator (role, not personal data), pass/fail, and the fetch id. Update this file's status to **IMPLEMENTED AND VERIFIED** only when all 13 are recorded as pass. A partial run stays PENDING; do not describe it as verified.

## What is already verified (stub, not live)

- `EntraIdSnapshotSourceTest` (13 unit tests): paging, canonical output, privileged mapping, size and page caps, throttling and `Retry-After`, 401/403/5xx mapping, malformed JSON, redirect refusal, HTTPS-or-loopback rule.
- `EntraSourceIT` (5): configuration and roles, complete read becomes an ordinary identity snapshot, seven failure modes leave no snapshot and recovery clears the warning, missing secret makes no request, tenant isolation.
- Console: the Live sources page shows the source's status and a visibly refused sync when Entra is disabled (Playwright suite 22). Failure and incomplete-sync states are covered at backend level only, not through the UI.
- Not covered by a stub, hence the reason this stays pending: real Graph response shapes beyond the documented fields, real throttling behaviour, real consent and permission errors, token endpoint quirks.

## Security notes

Read-only permissions only; secret resolved for one fetch and dropped; endpoints are deployment configuration (no SSRF through tenant data); no redirects followed; `ai_system` is denied `assurance.source.*`. See ADR-032 and `AP_3_M4_REPORT.md`.
