# CONTINUUM full product on Render Free + Neon Free: acceptance deployment runbook

Status: **applied** as a free acceptance environment (updated 2026-12-17). The hosted database is PostgreSQL 18, not the
16 shown below. The steps are kept as they were prepared.
This hosts the **actual product** for **manual acceptance testing with synthetic data**. It is **not production hosting
and is not claimed to be production ready.** The presenter blueprint `ops/render/render.yaml` is not used.

Files: [render-product.yaml](../ops/render/render-product.yaml) (blueprint),
[generate-product-secrets.sh](../ops/render/generate-product-secrets.sh) (secrets),
[init-neon-roles.sh](../ops/render/init-neon-roles.sh) (database roles). Branch: `deploy/render-full-product`.

## 1. Architecture

```
 browser --HTTPS--> continuum-console (Render Free web, Next.js)  --HTTPS + gateway key--> continuum-api (Render Free web, Java 21)
                                                                                                  |  TLS (sslmode=require)
                                                                                                  v
                                                                                       Neon Free PostgreSQL 16 (direct endpoint)
```

Two Render services and one Neon project. The Caddy proxy of the local stack is not needed: Render terminates TLS.
The API has a public `onrender.com` address (free services cannot receive private-network traffic), so it answers
**only** requests carrying the gateway key, except its health probes (`ApiGatewayKeyFilter`).

## 2. Limits you must plan around (nothing is assumed to stay awake)

| Limit | Value | Effect on acceptance testing |
|---|---|---|
| Render Free web service memory and CPU | 512 MB and 0.1 CPU per service (the figures used by the earlier presenter rehearsal; Render's own pages did not state them in the search made for this document, so confirm them on the service's page) | The API is CPU-starved: slow start, slow requests. Memory for the Java API is tight (section 6) |
| Render Free sleep | A free web service **spins down after 15 minutes without inbound traffic** ([Render](https://render.com/docs/free)) | After any pause the next visit waits for the console, then the API, to start |
| Render instance hours | **750 free instance hours per workspace per calendar month**, shared by every free service ([summary](https://dev.to/build996/render-free-hosting-review-2026-deploy-web-apps-databases-and-cron-jobs-for-free-b39)) | Two services awake all day use 48 hours a day: **both can stay awake for about 15 days**. One alone can stay awake all month. Services that sleep use no hours |
| Neon Free compute | Latest Neon FAQ: **100 CU-hours per project per month**; older pages: 191.9 compute-hours ([Neon FAQ](https://neon.com/faqs/free-plan-limits-and-quotas), [Neon free plan](https://neon.com/docs/introduction/free-plan)). Confirm on neon.com/pricing | The product's outbox worker polls the database every 2 s while the API is awake, so **the Neon compute is awake whenever the API is**. At 0.25 CU that is 6 CU-hours a day: about 16 days of a continuously awake API (100 CU-hours) |
| Neon Free storage and transfer | 0.5 GB or 1 GB per project depending on the page; 5 GB transfer per month. Growth beyond the cap blocks writes | Synthetic acceptance data is small; do not load bulk data |
| Neon scale-to-zero | Compute suspends after **5 idle minutes**; this is fixed on Free ([Neon](https://neon.com/faqs/free-plan-limits-and-quotas)) | A connection after suspension waits for the compute to wake (seconds). The API's pools reconnect |
| Neon connections | A small compute allows a limited number of connections | Pools are small (app 5, worker 3, payload 2, identity 3) |
| Cold start of the API | Estimated **4 to 8 minutes** on 0.1 CPU (the presenter demo measured 181 to 286 s with 41 migrations; the product has 43 and more modules). **Not measured for the product** | The first deploy runs all migrations over the network from a starved CPU. Render's deploy health-check window versus this time is **not verified**; if a deploy is reported failed while the logs show progress, retry the deploy |
| In-memory state | Lost at every sleep and restart (login throttle counters, caches) | Per-account lockout is stored in the database and survives |

Keeping both services awake with an external ping is possible but spends the 750 hours (about 15 days) and the Neon
compute hours at the same time. Decide deliberately; do not leave a ping running unattended.

## 3. What is and is not enabled

| Item | State |
|---|---|
| Profile | `product` (not `demo`). The API refuses to combine the product with the public demonstration |
| Sign-in | Real accounts. Self-signup **off**: people join by invitation. Authenticator (MFA) is required for privileged roles ([MFA_POLICY.md](MFA_POLICY.md)) |
| E-mail | **Off** (`CONTINUUM_MAIL_MODE=disabled`): invitation, verification and reset links are shown to the administrator to pass on |
| Live AI | **Off.** Only the deterministic test model exists; no provider key or reference is configured, so no request can leave the API |
| Scheduled Entra synchronisation | **Off** (default, and stated explicitly). The live Entra connector is also off. Enabling either needs your explicit configuration and validation |
| Data | **Synthetic only.** Do not load real customer data into this environment |
| Backups | **None automatic.** Take a dump before the Neon limits or your testing window end (section 9) |

## 4. Before you start

1. The branch `deploy/render-full-product` must be on GitHub (the owner approves the push; never `main`: a push to `main` triggers the old AWS deployment). CI runs on the branch but never deploys.
2. A Render account (free) with GitHub access to the repository, and a Neon account (free). **Enter no payment details anywhere.** If either asks for payment information for any step, stop.
3. On your machine: `openssl`, and either `psql` 16 or Docker (the roles script uses the `postgres:16.4-alpine` image if `psql` is absent).

## 5. Exact steps

### A. Neon (about 10 minutes)

1. neon.com > sign up > **Create project**. Name `continuum-acceptance`; Postgres version **16**; region **AWS Asia Pacific (Singapore)** (the same region as the Render services); keep the default database name `neondb` and the default owner role `neondb_owner`.
2. Open **Connect** (or Connection details). Select the **direct** connection (turn the **Connection pooling** switch **off**): the host must **not** contain `-pooler`. Copy the connection string; it ends with `?sslmode=require`. Treat it as a secret: it contains the owner password. Do not paste it into chat or into a file in the repository.
3. Compose the **JDBC** form for later: `jdbc:postgresql://<the same host>/neondb?sslmode=require` (no user or password in it; the roles carry those separately).

### B. Secrets on your machine

```
ops/render/generate-product-secrets.sh "$HOME/continuum-render-secrets" "platform.admin@acceptance.test"
```
The directory must be **outside** the repository. The script refuses to overwrite and prints no secret. The file
`product-secrets.env` holds the six database passwords, the application keys, the first administrator's e-mail and
generated password, and the console identity key. On Windows the file is not protected by `chmod`: keep the directory in a
folder only you can read, or in a password manager. Never commit it.

### C. Prove Neon accepts the six-role design (the pre-flight)

```
export NEON_DATABASE_URL='<the DIRECT connection string from step A2>'
ops/render/init-neon-roles.sh --check "$HOME/continuum-render-secrets"
```
This runs the real `ops/db/00-roles.sql` in a transaction that is **rolled back**, so nothing remains. Expected ending:
`PASS (dry run): Neon let this role run the complete role script, and nothing was changed`.
**If it fails, stop and report the exact message.** Do not edit the role script and do not use one database user: the
application refuses to run that way, by design.

### D. Create the roles (once)

```
ops/render/init-neon-roles.sh "$HOME/continuum-render-secrets"
unset NEON_DATABASE_URL
```
It creates the six login roles and the erasure role, verifies that none can bypass row-level security, create roles or be
a superuser, and proves each login role can sign in over TLS. It prints no password.

### E. Render (about 15 minutes of clicking, then waiting)

1. dashboard.render.com > **New** > **Blueprint**. Connect the GitHub repository. **Branch: `deploy/render-full-product`.** In **Blueprint file path** enter `ops/render/render-product.yaml`. (Never the default `render.yaml`, and never branch `main`.)
2. Render lists two services, both **Free**. If any plan shows a price, stop.
3. Render asks for the values marked "sync: false". Paste them from `product-secrets.env` (names match exactly) and from Neon:

| Service | Variable | Value from |
|---|---|---|
| continuum-api | `CONTINUUM_DB_URL` | the JDBC string (A3) |
| continuum-api | `CONTINUUM_DB_OWNER_PASSWORD`, `_APP_`, `_WORKER_`, `_PROVISIONER_`, `_PAYLOAD_`, `_IDENTITY_PASSWORD` | `product-secrets.env` |
| continuum-api | `CONTINUUM_SECRETS_REFS_PAYLOADKEY_0_VALUE`, `..._TRUSTSIGNING_0_VALUE`, `..._ASSURANCEEVIDENCE_0_VALUE`, `..._IDENTITYTOKEN_0_VALUE`, `..._IDENTITYMFA_0_VALUE`, `..._IDENTITYCONSOLE_0_VALUE`, `..._AICREDENTIAL_0_VALUE`, `..._BOOTSTRAPADMIN_0_VALUE` | `product-secrets.env` |
| continuum-api | `CONTINUUM_IDENTITY_BOOTSTRAP_EMAIL` | `product-secrets.env` |
| continuum-api | `CONTINUUM_PUBLIC_BASE_URL` | `https://continuum-console.onrender.com` (correct it in step F if Render gives the console a different address) |
| continuum-console | `CONSOLE_API_BASE_URL` | `https://continuum-api.onrender.com` (same note) |
| continuum-console | `CONSOLE_IDENTITY_KEY` | `product-secrets.env` |
| continuum-console | `CONSOLE_PUBLIC_BASE_URL` | `https://continuum-console.onrender.com` (same note) |

   The gateway key and the console session secret are **created by Render**; you never see or type them.
4. **Apply.** Render builds both Docker images from the repository (the API build runs Maven inside Docker and takes several minutes).

### F. Fix the addresses if needed, then wait for the first start

1. Open each service's page and read its actual `https://...onrender.com` address. If they differ from the guesses above, edit the three address variables (`CONTINUUM_PUBLIC_BASE_URL`, `CONSOLE_API_BASE_URL`, `CONSOLE_PUBLIC_BASE_URL`) and **Manual Deploy > Deploy latest commit** both services.
2. Watch **continuum-api > Logs**. Expect the Flyway migrations (43 steps), then the database-role verification, then "Started". Reports of out-of-memory events or repeated restarts are the signal to read section 6.
3. The API is ready when `https://<api address>/actuator/health/readiness` answers `{"status":"UP"}` (this health path is answered without the gateway key).

### G. Sign in

Login URL: **`https://continuum-console.onrender.com/login`**, or `https://<the console's address>/login`.
E-mail and password: `ADMIN_EMAIL` and `ADMIN_PASSWORD` from `product-secrets.env`. The first sign-in requires you to enrol
an authenticator app and shows recovery codes once; then create an organisation and invite people (the invitation link is
shown on screen, because e-mail is off).

### H. Smoke checklist (record each result)

1. `/login` loads over HTTPS; the padlock is valid; `/demo` answers 404.
2. A wrong password gives the uniform refusal message.
3. First administrator: authenticator enrolment, recovery codes, create organisation, dashboard.
4. Invite a Risk analyst; open the link in a private window; register; the analyst sees no administration controls.
5. Invite an Investigator; sign-in is refused until an authenticator is enrolled (BUG-06).
6. Open Evidence, Findings, Investigations, Approvals, Assurance, Memory, Verification, Integrations, Audit, AI settings: each opens with data or an explanation, never "Something went wrong".
7. Load the synthetic samples in `docs/acceptance-samples/` through the product's import screens.
8. Stop using it for 20 minutes, then reload: the console wakes, the API wakes, the session survives or sign-in works again.
9. In the browser developer tools, confirm no request goes to the API's address and no response, script or cookie contains the gateway key.

## 6. Memory risk of the Java API (read this before the first deploy)

The JVM is capped with `-Xmx208m`, a 128 MB metaspace limit and a 40 MB code cache, which should keep the process near
430 MB of the 512 MB. The full product has **never run at this size**: the presenter demo peaked at 244 MiB, the product
at 332 MiB with a 768 MB heap on the development machine. If Render reports the API as out of memory:
1. lower `SERVER_TOMCAT_THREADS_MAX` to 8 and `CONTINUUM_DATABASE_APP_MAXIMUMPOOLSIZE` to 3;
2. if it persists, this free plan cannot run the product reliably; the minimum viable alternative is a host with at least 1 GB for the API (paid on Render, or an always-free virtual machine elsewhere). **Do not remove product functionality to make it fit.**

## 7. Security review

| Requirement | How it is met | Verified |
|---|---|---|
| Gateway key stays server-side | Created by Render (`generateValue`), passed to the console by `fromService`. The console reads it as `CONSOLE_API_GATEWAY_KEY` in server code only. No `NEXT_PUBLIC_` variable exists in the console. The browser reaches only console routes; `connect-src 'self'` in the Content-Security-Policy forbids direct browser calls to the API | Source review: `grep NEXT_PUBLIC` finds none; the key is read in `console/src/lib/server` only |
| API answers only the console | `ApiGatewayKeyFilter` (constant-time comparison); only health probes are open | `ApiGatewayKeyFilterTest` (5) and the earlier presenter rehearsal. **Not yet exercised on Render** |
| CORS | No CORS configuration exists in the API and none is added: browsers never call it | Source review |
| Session cookie | `httpOnly`, `SameSite=Lax`, **Secure forced on** when `CONSOLE_PUBLIC_BASE_URL` is https, or when the proxy says TLS was terminated, or when the request is HTTPS (new helper `cookieSecure`, 5 unit tests; applied to all six cookie-setting routes) | Console unit tests 76 of 76; typecheck, lint |
| Security headers | CSP, HSTS, `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy`, Permissions-Policy (`next.config.ts`) | Source review; not re-measured on Render |
| Database TLS | The roles script refuses a connection string without `sslmode=require`; the blueprint documents the JDBC URL with it; the roles script proves each role connects with TLS on | **Not run against Neon yet** (section 8) |
| Database least privilege | Six login roles, none superuser, none `BYPASSRLS`, none `CREATEROLE`; the API verifies this at start (`verify-database-roles`) | `MigrationAndPrivilegeIT` and the startup verifier on the local stack; Neon: see section 8 |
| Secrets | Not in Git (the script writes outside the repository, refuses to overwrite, prints none); `sync: false` in the blueprint; not in logs | Script tested with throw-away values (no value printed except in my own test, since deleted) |
| Live AI and scheduled Entra sync | Off, stated explicitly in the blueprint | Blueprint review |
| Residual risk: client address | The console takes the first `X-Forwarded-For` entry for the per-address sign-in limit. A caller may be able to forge it, which weakens only the per-address limit; the per-account lockout is stored in the database and unaffected | Review; not changed (Render's header behaviour was not verified) |
| Residual risk: public API address | Reachable by anyone, but every request without the gateway key is refused (except health). A leaked key would expose the API's authentication surface; rotate it by changing the API's `..._GATEWAY_0_VALUE` and redeploying both services | By design |

## 8. Neon role-initialisation verification: status

- **Static analysis of the exact script** ([ops/db/00-roles.sql](../ops/db/00-roles.sql)). It needs: `CREATE ROLE ... NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS NOREPLICATION` (needs `CREATEROLE`; the `NO...` attributes need no extra right), `GRANT continuum_eraser TO continuum_owner` (PostgreSQL 16 gives the creating role `ADMIN OPTION` on a role it creates, which is what this grant needs), and `REVOKE`/`GRANT` on the database (needs database ownership). Neon's documentation says the default role is a member of `neon_superuser` (`CREATEDB`, `CREATEROLE`, ...) and owns its database, and that it is not a superuser. On those documented facts the script should run unchanged.
- **Not tested.** No Neon account was used. The local emulation (a non-superuser `CREATEROLE` owner on a throw-away PostgreSQL 16 with TLS) could not be run because the Docker engine on this machine was stopped after a restart, and starting it would also start the local acceptance product. **Run the dry run in step C: it is the authoritative test on the real Neon database.** If it fails, stop and report it.
- Not verified either: that Neon accepts connections from every role over the direct endpoint with `sslmode=require` through pgjdbc (expected), and the product's 43 migrations running as `continuum_owner` on Neon (they run as that role on the local stack; they use no extensions).

## 9. Expiry, backup and teardown

- **Neon:** the free project has no 30-day expiry (unlike Render's own free database), but it has compute, storage and transfer limits (section 2) and the data is only as safe as one free instance. Before ending a test window, dump it: `pg_dump` with the owner connection (see [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md)); the dump contains audit and evidence content, so store it privately.
- **Render:** a free web service holds no data of its own. Suspend or delete the two services when testing ends; this does not touch Neon.
- **Teardown of data:** delete the Neon project from its dashboard only when you decide to. Keep `product-secrets.env`: without those keys the data in a restored dump cannot be read.
- **The keys are tied to the data.** Never regenerate them over an existing database (the generator refuses to overwrite).

## 10. Known limitations and deployment risks

1. Free Render services sleep after 15 minutes; the Java API takes minutes to wake. Interactive acceptance testing will include long waits.
2. Both services share 750 hours a month; Neon's compute hours drain whenever the API is awake. A continuously awake pair lasts about 15 days.
3. The product has not run at 512 MB and 0.1 CPU; out-of-memory restarts are possible (section 6).
4. The first deploy's start time and Render's deploy health window are unmeasured; a retry may be needed.
5. The Neon role pre-flight and TLS path are unverified until you run step C.
6. No e-mail: links are passed on by hand. No automatic backups. No monitoring beyond Render and Neon logs.
7. The local test suites were not rerun against this configuration; the browser suites were not run on the hosted URL (manual acceptance does that).
8. Remote CI, independent security review, live Entra and live AI remain unverified. **Do not describe this environment as production.**
