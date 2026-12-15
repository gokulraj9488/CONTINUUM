# Render Free showcase: deployment guide

Written for the product owner, or whoever they authorise, to put the CONTINUUM demonstration on Render Free at ₹0.
**Status: prepared and checked locally; not deployed.** No Render account, service or database has been created by
this work. Deploying is a public exposure and needs the owner's explicit approval after the product freeze and the
deployment review ([FREE_DEPLOYMENT_ASSESSMENT.md](FREE_DEPLOYMENT_ASSESSMENT.md)).

Read first: [RENDER_FREE_LIMITATIONS.md](RENDER_FREE_LIMITATIONS.md). This is a showcase with synthetic data, never
production hosting.

## 1. Stop conditions (check at every step)

Stop and report, without working around it, if any of these happens:

- Render asks for payment information, or a plan other than Free is preselected.
- A persistent disk, a paid database or a paid workspace feature appears in the plan.
- `ops/render/init-db-roles.sh` reports that the database user may not create roles.
- The API does not become ready, or answers anything except its health probes without the gateway key.
- A demo sandbox can be started without the access code.
- The API keeps restarting after it was ready (health checks failing).

## 2. What gets created

| Render resource | Plan | From |
|---|---|---|
| `continuum-db` (PostgreSQL 16, 1 GB, expires after 30 days) | Free | [ops/render/render.yaml](../ops/render/render.yaml) `databases` |
| `continuum-api` (Docker, `./Dockerfile`) | Free | `services[0]` |
| `continuum-console` (Docker, `./console/Dockerfile`) | Free | `services[1]` |

Nothing else: no disk, no private service, no background worker, no cron job, no paid add-on. `autoDeploy` is off.

## 3. Steps

1. **Prerequisites.** A Render workspace on the free tier, created by the owner (never on their behalf). The source
   pushed to a Git host Render can read, which needs the owner's approval. On your machine: `openssl`, and either `psql` 16 or Docker (the roles script can run from the
   `postgres:16.4-alpine` image).
2. **Secrets.** `ops/render/generate-render-secrets.sh ~/continuum-render-secrets` (outside the repository). Keep the
   directory private; delete it or move the values to a password manager afterwards.
3. **Blueprint.** In Render: New → Blueprint → choose the repository, and set the Blueprint path to
   `ops/render/render.yaml`. Review the plan list: three resources, all **Free**. Enter the `sync: false` values from
   `render-secrets.env` (see [RENDER_ENVIRONMENT_VARIABLES.md](RENDER_ENVIRONMENT_VARIABLES.md)). Leave
   `CONTINUUM_DB_URL` and `CONSOLE_API_BASE_URL` for steps 5 and 6. **`CONSOLE_DEMO_ACCESS_CODE` must not be left
   blank:** the console treats a blank code as "no code required" (that is how the local presenter stack runs), so on a
   public address anyone could start sandboxes. Do not open the console to anyone until step 7 shows the code is
   enforced. Creating the Blueprint starts a first deploy of both services at once; expect it to fail or be cancelled
   until steps 4 to 6 are done. That is normal.
4. **Database roles.** Follow [RENDER_DATABASE_AND_BACKUP.md](RENDER_DATABASE_AND_BACKUP.md) section 2: allow your IP
   address, run `init-db-roles.sh` (it stops if CREATEROLE is missing), then remove your address again.
5. **API.**
   1. Set `CONTINUUM_DB_URL` to `jdbc:postgresql://<internal host>:5432/continuum`.
   2. Add the Secret File `demo-signing-public.pem`.
   3. Deploy and wait for readiness (`/actuator/health/readiness`). The first start runs all migrations and is slow on
      0.1 CPU.
   4. Check from your machine:
      - `curl -s -o /dev/null -w "%{http_code}" https://<api>.onrender.com/api/v1/investigations` gives **404** (no
        gateway key);
      - `/actuator/health/readiness` gives **200**.
6. **Console.**
   1. Set `CONSOLE_API_BASE_URL=https://<api>.onrender.com`.
   2. Deploy.
   3. Open `https://<console>.onrender.com/demo`, enter the access code, and start the demonstration.
7. **Smoke test** (about 10 minutes):
   - the guided tour opens;
   - switch to approver and auditor;
   - open an evidence item (hash verified);
   - start an assurance run;
   - export a PDF as the auditor.
   Starting without the access code must fail with "needs the access code". In the browser's developer tools, the
   session cookie set by the demo start must carry `Secure`, `HttpOnly` and `SameSite=Strict` (the console derives
   `Secure` from the `X-Forwarded-Proto` header that Render's proxy sends; confirmed behind the local Caddy proxy, not
   yet on Render).
8. **Record the result** in [FREE_DEPLOYMENT_ASSESSMENT.md](FREE_DEPLOYMENT_ASSESSMENT.md) (date, outcome, timings),
   without any secret or URL token.

To take it down: suspend or delete the two services and the database in the dashboard. Nothing else exists. The
database would expire after 30 days anyway.

## 4. Local equivalent run (512 MB / 0.1 CPU)

A local rehearsal, **not a Render run**: the same images (`continuum-api:final3`, `continuum-console:final3`), the
environment of `ops/render/render.yaml` (including `JAVA_TOOL_OPTIONS`, pool sizes and the gateway key), each service in
a Docker container limited to 512 MB (no swap) and 0.1 CPU (`cpu.max` 10000/100000), and PostgreSQL 16.4 with a
Render-like non-superuser owner that has CREATEROLE. Secrets came from `generate-render-secrets.sh`; the database roles
from `init-db-roles.sh` run in a `postgres:16.4-alpine` client container. Measured on 2026-12-13 on the 7.4 GB
development host (which was itself under memory pressure, so times are pessimistic rather than optimistic).

| Check | Result |
|---|---|
| Roles pre-flight, user without CREATEROLE | refused, exit 3, nothing changed |
| Roles as the Render-like owner; rerun | created (no role can bypass RLS or create roles); rerun idempotent |
| API first start (all 41 migrations) to readiness | 286 s (two earlier runs on the same day: 206 s, 209 s) |
| API restart to readiness (migrations applied; what a wake from sleep costs) | 181 s (earlier: 200 s) |
| Console start to health | 134 to 146 s |
| API peak memory (cgroup `memory.peak`, first start, migrations and one sandbox) | 244 MiB of 512 MiB; after a restart 218 MiB |
| Console peak memory | 90 MiB of 512 MiB |
| Out-of-memory kills, restarts | none (`memory.events`: oom 0, oom_kill 0) |
| CPU | the quota is the limit: the API was throttled in 78% of 100 ms periods (3,947 of 5,075) during start and the first sandbox; the console in 96% |
| Database connections | 8 in total (application 3, worker 3, payload 2) |
| Health without the gateway key | liveness 200, readiness 200 |
| Anything else without the key | 404 (`GET /api/v1/investigations`, `POST /api/v1/demo/sandboxes`) |
| With the key but no user token | 401 (authentication still applies) |
| Demo start without the access code; with a wrong code; with the code | 403, 403, 200 |
| One sandbox | 86 s to start; database 14.4 MB to 17.4 MB (3.0 MB per sandbox) |
| Dashboard page and one investigations read, authenticated | both 200, 39 s together |

**Failures found by this rehearsal, and fixed (see `CHANGELOG.md`):**
1. The API refused the console's correct gateway key (the header was compared with the Base64-decoded secret read as
   text). On Render every console call would have been answered 404 and the demonstration could not have started.
   Fixed in `ApiGatewayKeyFilter`, with a test against the real secret provider.
2. On Windows (Git Bash), `generate-render-secrets.sh` left a carriage return at the end of two keys. Fixed.

**What this does not show.** Render's real network, TLS, cold-start scheduler, disk and database performance were not
used; no Render account exists. The free database's 1 GB limit was not reached (about 300 sandboxes at 3 MB each,
before expiry and reset). At 0.1 CPU every page is slow (tens of seconds). A visitor after an idle period can wait up
to about five minutes: the console wakes first (about 2.5 minutes measured) and the API after it (about 3 minutes
measured), because the API sleeps on its own and wakes only when the console calls it. Acceptable for an invited
showcase, not for anything else. Render's documentation (health checks, read December 2026) gives a deploy 15 minutes
to pass its health check, which covers the measured 206 to 286 s first start. Two health-check behaviours were **not**
rehearsed: each check must answer within 5 seconds, and an instance that fails checks for 60 seconds is restarted.
At 0.1 CPU (the API was throttled in 78% of periods) a slow answer is possible; the readiness check also includes the
database, so a maintenance restart of the free database could restart the API. If the API restarts repeatedly, stop
and report it; never raise the plan. The free database itself (0.1 CPU, 256 MB per Render's Blueprint documentation)
was not imitated: the rehearsal's PostgreSQL was unconstrained.
