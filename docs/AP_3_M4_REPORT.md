# AP-3 M4 report — Microsoft Entra ID read-only connector (ADR-032)

Status: backend complete and verified against an in-process stub. No real directory or credential has been used; a final manual check against a real directory is still required and cannot be claimed.

## Design
- `SnapshotSource` (new interface beside the frozen connector contract v1, which is unchanged): `fetch(credentials)` returns a complete population or a failure; no write method exists.
- `EntraIdSnapshotSource`: Microsoft Graph, identity population only: users (`accountEnabled`, `employeeId`) and directory-role membership (privileged = holds a directory role). Application permissions needed, and no more: `User.Read.All`, `RoleManagement.Read.Directory`. Output is canonical, sorted CSV so the same directory yields the same evidence hash.
- `SnapshotSourceService`: reads the tenant's configuration, resolves the secret through `SecretProvider` for that one fetch, calls the source (no HTTP inside a DB transaction), hands a complete population to the existing `PopulationService.importSnapshot` (hashing, provenance, validation, tokenisation, retention, audit unchanged; sourceSystem `entra-id`, asOf = fetch completion), and records the attempt. One sync per tenant at a time.
- Sync is started by a person. There is no hidden scheduler (see limitations).

## Failure handling (all verified)
Pagination (`@odata.nextLink`, page and user limits); 429/503 with `Retry-After` (capped) and exponential backoff for 5xx/network errors, bounded attempts; wrong secret, expired secret (distinct class), missing permission (403), unavailable directory, network error; partial read (error on page 2): no content, no snapshot; empty directory, malformed page, any invalid user, conflicting duplicate: refused; identical duplicate counted and dropped; paging link to another host never followed; plain HTTP accepted only on loopback; redirects disabled.
A failed or incomplete fetch is recorded (class, counts, attempts) and produces no snapshot. Health: HEALTHY, FAILING, LAGGING (older than the identity freshness policy), NOT_CONFIGURED, NEVER_SYNCED, DISABLED, with lag in seconds.

## Security
Deployment switch `continuum.assurance.entra.enabled` is off by default; endpoints are deployment configuration, never tenant input (no SSRF through tenant data); the tenant stores only a secret reference; neither secret nor token is stored, logged or returned (asserted on responses and captured application log); fixed failure messages; fail closed when the secret is missing (no request is made). New actions `assurance.source.manage` (tenant_admin, integration_admin), `.sync` (analyst, integration_admin), `.read` (analyst, tenant_admin, auditor, integration_admin), all humans only, `ai_system` DENY. The ArchUnit allow-list for outbound HTTP names the two Entra classes with their justification.

## Migration and API
V034 (new): `snapshot_source_config`, `snapshot_source_fetch` (insert-only, forced RLS, constraint that only SUCCEEDED fetches carry a snapshot). Rules 369–379 (290 per new tenant). API: `PUT /sources/entra-id`, `GET /sources`, `POST /sources/entra-id/sync`, `GET /sources/entra-id/fetches`.

## Verified
EntraIdSnapshotSourceTest (13), EntraSourceIT (5: configuration and roles, complete read becomes an ordinary identity snapshot, seven failure modes leave no snapshot and recovery clears the warning, missing secret makes no request, tenant isolation), OpenApiContractIT, TenantIsolationApiIT, ArchitectureTest, Migration ITs, ProvisioningIT (290), AiActorPolicyIT; SpotBugs 0.

## Final gap closure (2026-12-07)

Final gap closure: no authorised Entra test tenant or credential was available, so no live call was made. Status: VERIFIED AGAINST STUB; real-directory validation PENDING EXTERNAL ACCESS. Exact permissions, configuration and a 13-check repeatable procedure are in `AP_3_ENTRA_VALIDATION.md`.
