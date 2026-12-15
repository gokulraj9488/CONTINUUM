# Troubleshooting

Written for engineers and presenters running CONTINUUM locally (and, later, the Render Free showcase). Each entry is a
symptom seen on this project, its cause, and what to do. Error codes are the stable `code` field of the API's
problem+json answers or the console's own answers.

## 1. Build and tests

| Symptom | Cause | What to do |
|---|---|---|
| Vitest fails to start or finds no tests when run from Git Bash on Windows | Path handling of the Git Bash shell | Run `npm test` from PowerShell in `console/` |
| An integration test fails with `CannotCreateTransactionException: Could not open JDBC Connection`, and the log shows Hikari `Thread starvation or clock leap detected (housekeeper delta=…s)` | The host paused under memory pressure (7.4 GB host; a browser, IDE and Docker running) and the test database connections were closed | Not a product defect. Close other heavy programs and rerun that class alone: `mvn verify -Dit.test=<Class> -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false`. Run heavy jobs one at a time |
| `OpenApiContractIT` fails with "array found, object expected" | A response field typed as `JsonNode` is documented as an object | Use a typed list for arrays in the response record |
| `OpenApiContractIT` fails after an intended API change | The committed snapshot `docs/api/openapi.json` is older than the code | Regenerate with `-Dopenapi.update=true` and review the diff (additions should be the only change unless you meant otherwise) |
| `TenantIsolationApiIT` fails with "endpoint not covered" | A new endpoint has no cross-tenant case | Add one: another tenant's identifier must answer 404 (or 403), never data |
| `AiActorPolicyIT` fails after adding an `Action` | Every action needs an explicit DENY rule for the AI actor (`ai_system`) | Add the DENY rule in the migration that adds the action |
| `ProvisioningIT` rule count differs | A migration added policy template rules | Update the expected count deliberately, after checking the new rules |
| Spotless fails | Formatting | `mvn spotless:apply` |
| ESLint `react-hooks/purity` on `Date.now()` | Impure call during render | Use `const [now] = useState(() => Date.now())` |

## 2. Starting the application

| Symptom | Cause | What to do |
|---|---|---|
| The API refuses to start: `Database security model violated; refusing to start: …` | `DatabaseSecurityVerifier` found a role with a right it must not have (for example the application role owns tables, can bypass row-level security, or the payload role can write) | Recreate the roles with `ops/db/00-roles.sql`; never run the application as the database owner or a superuser |
| The API refuses to start: `continuum.identity requires a console key …` | Product identity is on without its console key | Set the secret reference `identityconsole` (see `docs/ENVIRONMENT_CONFIGURATION.md`) |
| The API refuses to start: `continuum.security.gateway-key-ref is set, but … holds no key of at least 24 bytes` | The gateway key reference is configured without a strong key | Set `CONTINUUM_SECRETS_REFS_GATEWAY_0_VALUE` to a Base64 value of at least 32 characters, or remove `CONTINUUM_SECURITY_GATEWAY_KEY_REF` on a private network |
| The console shows "The demonstration is not available on this installation" and the API answers 404 to everything except health | The console's `CONSOLE_API_GATEWAY_KEY` is not the API's `CONTINUUM_SECRETS_REFS_GATEWAY_0_VALUE` | Give both the same value (on Render the Blueprint links them). Builds before 2026-12-13 never matched a real key; use a current image |
| Readiness stays DOWN | Database unreachable, or the security verifier failed | `GET /actuator/health/readiness` shows only the status; read the API log for the reason |
| Flyway: `validate failed` | A migration file changed after it was applied | Never edit an applied migration; add a new one |
| `service "db-roles" didn't complete successfully: exit 2` on the first start of a new volume | Older Compose files checked Postgres readiness over the Unix socket, which also answers during the image's initialisation; `db-roles` then connected over TCP too early | Use the current Compose files (healthcheck `pg_isready -h 127.0.0.1 …`), then `docker compose up -d` again; no data is lost because initialisation completes on its own |

## 3. Console

| Symptom / code | Cause | What to do |
|---|---|---|
| `PROXY_PATH_NOT_ALLOWED` (404) | The console does not forward this path: its proxy is an allow-list (`console/src/lib/proxy-policy.ts`) | Expected for anything the console does not use. For a new screen, add the exact method and path pattern and a test in `console/tests/proxy-policy.test.ts` |
| `CSRF_HEADER_MISSING` (403) | A state-changing call without the console's `X-Continuum-Console: 1` header | Use the console's `api()` helper; never call the proxy from another site |
| `CROSS_ORIGIN` (403) | The `Origin` header does not match the host | Open the console on the address it is served from |
| `NOT_SIGNED_IN` (401), or you are sent back to `/login` | The session cookie expired or a sandbox ended (2 hours) | Sign in again or start a new demonstration |
| `BACKEND_UNAVAILABLE` (502) | The console's server could not connect to the API; the request was not received | Check the API container and `CONSOLE_API_BASE_URL` |
| `BACKEND_TIMEOUT` (504) | The API is reachable but did not answer within the limit (30 s; 20 s for sign-in calls; 90 s for creating an organisation) | With `outcomeUnknown: true` the change may have been made: check before repeating it. The console log has an `upstream_failure` line with the operation and the time taken |
| `BACKEND_CONNECTION_LOST` (502) | The connection broke after the request was sent | As for `BACKEND_TIMEOUT`; check whether the API restarted |
| `ORGANISATION_SETUP_INCOMPLETE` or `ORGANISATION_SETUP_UNAVAILABLE` (503) | Creating an organisation failed part-way, or its setup connection failed | Create it again with the same identifier, as the same person: it is finished, not duplicated |
| Creating an organisation is slow | See the API log line `slow organisation creation`, which gives the milliseconds of each step (`resolveHostMs`, `connectMs`, `provisionMs`, `disconnectMs`, `ownerLookupMs`, `recordMs`) | The longest step shows where to look |
| A page says "your role cannot …" or a tile shows "n/a" | The backend refused the read for this role (403) | Expected: the console shows refusals as they are. Switch to a persona with the right role |
| The dashboard's connector-health tile shows "n/a" | Only administrators and auditors may read connector sources | Expected |

## 4. Demonstration

| Symptom / code | Cause | What to do |
|---|---|---|
| "Preparing your organisation…" takes long | A sandbox is built through the real pipeline (about 17 s on the development host; longer on a slow or sleeping host) | Wait; the console waits up to 120 s. On Render Free see section 6 |
| `DEMO_RATE_LIMITED` (429) | More than the allowed demonstration starts per hour from one address (`CONSOLE_DEMO_STARTS_PER_HOUR`, default 6) | Continue the current demonstration, or wait |
| `ACCESS_CODE_INVALID` (403) | The installation requires an access code (`CONSOLE_DEMO_ACCESS_CODE`) and none or a wrong one was given | Enter the code you were given |
| `DEMO_DISABLED` (404) | The public demonstration is off on this installation | Expected on product installations |
| The persona switch does not change the person | The switch is still loading, or the sandbox ended | Wait for the name in the header to change; if the sandbox ended, start again |
| The guided tour covers content | Small window | Hide it from the demonstration bar, or use 1440x900 or larger |

## 5. Evidence and investigations

| Symptom / code | Cause | What to do |
|---|---|---|
| Evidence viewer: "could not be verified against its recorded hash" (409) | The stored content no longer matches its SHA-256, or it was purged | Nothing is shown by design; the integrity event is recorded. Investigate the store; never replace the content |
| `TEMPLATE_RETIRED`, `TEMPLATE_ACCOUNT_REQUIRED`, `TEMPLATE_ENTITY_NOT_IN_SCOPE` | Applying a retired template; a read-back template applied without an account; an account outside the investigation's scope | Choose a current template; give the account and its reference at the source |
| `TEMPLATE_VERSION_CONFLICT` | Someone saved a newer version first | Reload and revise the latest version |
| `IMPORT_ROW_INVALID` "Row N: …" | A row of the GRC file is invalid (unknown type or attribute, personal data, wrong relationship direction, unknown target) | Fix the named row; nothing from the file was written |
| Re-importing a GRC file "changes nothing" although a row was deleted from it | Import never retracts: removed rows and attributes stay as they were | Expected (stated limitation). Correct the record through the memory screens |
| Closing as "resolved, verified" is refused | A required verification is not VERIFIED | Run the verification, or close with another outcome |
| After the API was stopped or crashed, findings, signatures ("Signing pending") or AI results appear several minutes late; the monitor raises OutboxBacklog | Events the API had claimed when it stopped keep their 5-minute lease; later events of the same partition wait behind them | Wait about 5 minutes: they are then processed and the alert resolves. Do not edit the outbox table. If the backlog persists well beyond that, read `docker logs <api container>` |

## 6. Render Free showcase (prepared, not deployed)

| Symptom | Cause | What to do |
|---|---|---|
| The first page takes a minute or more | Free web services sleep after 15 minutes without traffic and must start again | Open the console and the API's health address a few minutes before showing it |
| The API answers 404 to everything except its health probes | The gateway key is missing or differs between the API and the console | Check that `CONSOLE_API_GATEWAY_KEY` comes from the API's `CONTINUUM_SECRETS_REFS_GATEWAY_0_VALUE` |
| `init-db-roles.sh` stops with "may not create roles" | The Render database user lacks CREATEROLE | Stop. Do not run the application as one all-powerful user. See RENDER_DATABASE_AND_BACKUP.md |
| The database stops working after 30 days | Render Free databases expire | Expected. Nothing in it is real data; create a new one and run the roles script again |

Related: [LOCAL_SETUP.md](LOCAL_SETUP.md), [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md), [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md).
