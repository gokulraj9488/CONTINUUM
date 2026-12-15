# Free deployment assessment: Render Free showcase

Written for the product owner, who decides whether the showcase may be deployed. State on 2026-12-13.

**Status: prepared and rehearsed locally; NOT deployed.** No Render account, workspace, service or database has been
created, no payment information has been entered, and nothing is publicly reachable. Deploying is a public exposure
and needs your explicit approval after the product freeze.

## 1. What would be deployed

| Item | Value |
|---|---|
| Purpose | A demonstration of the real application for an invited audience, with fictional data (Northwind). Never production hosting |
| Resources | Two free web services (`continuum-api`, `continuum-console`) and one free PostgreSQL 16 database, from [ops/render/render.yaml](../ops/render/render.yaml). No disk, worker, cron job or add-on. `autoDeploy` is off |
| Cost | ₹0 if every resource stays on the Free plan. Stop if Render asks for payment details or preselects another plan ([RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) section 1) |
| AI | The in-process deterministic stub only: no provider, no key, no cost, no data leaves |
| Data | Synthetic only. The free database expires after 30 days and has no backups; nothing in it is worth keeping |

## 2. Security posture of the showcase

- The API's public address answers only its health probes without the gateway key that only the console's server
  holds; everything else is 404. Authentication and authorisation still apply behind the key (401 without a token).
- Starting a sandbox needs the access code given to invited viewers (403 without it), and starts are rate-limited.
- The database is closed to external connections except while `init-db-roles.sh` runs from your address.
- The application uses the same least-privileged roles as locally (no superuser, no role that bypasses row-level
  security). If Render's database user cannot create roles, the pre-flight stops and the showcase is not deployed;
  the application is never changed to a single role.
- Secrets are generated on your machine by `generate-render-secrets.sh`, entered by hand, and never committed.
- TLS is terminated by Render. Internal endpoints (actuator beyond health, API documentation) are not reachable
  without the gateway key.

Details: [SECURITY_AND_TRUST_FINAL.md](SECURITY_AND_TRUST_FINAL.md) section 5.

## 3. Evidence: local rehearsal at 512 MB / 0.1 CPU

Full table in [RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) section 4. In short: first start
with all migrations 206 to 286 s, restart (wake) 181 to 200 s, API peak memory 244 MiB of 512 MiB, console 90 MiB, no
out-of-memory event, CPU-bound throughout (throttled in most scheduling periods), 8 database connections, one sandbox
in 86 s and 3.0 MB of database. Gateway, access code and role pre-flight behaved as designed.

The rehearsal found two defects that would have broken a real deployment. Both are fixed, tested and recorded in
`CHANGELOG.md`:

1. **The API rejected the console's correct gateway key**, so on Render the demonstration could not have started.
   The filter now decodes the key exactly as the secret store does (`ApiGatewayKeyFilter`, `ApiGatewayKeyFilterTest`
   against the real secret provider).
2. **Secrets generated on Windows ended with a carriage return** in two values. Every generator now strips it.

## 4. Risks and limits that remain

| Risk | Consequence | Mitigation |
|---|---|---|
| Render's database user may lack CREATEROLE | The showcase cannot run as designed | The pre-flight stops before changing anything; demonstrate with the local presenter stack instead |
| Render's deploy health-check window (15 minutes per Render's documentation) versus the first start (206 to 286 s measured at 0.1 CPU) | Covered on paper; a deploy could still be cancelled on a slower day | Redeploy (completed migrations are kept) |
| Each health check must answer within 5 s; 60 s of failures restarts the instance (not rehearsed at 0.1 CPU; readiness includes the database) | A restart loop after the API was ready | Stop and report; never raise the plan |
| `CONSOLE_DEMO_ACCESS_CODE` left blank | Anyone with the address can start sandboxes | The guide's step 3 and stop conditions; step 7 checks that a start without the code fails |
| Sleep after 15 minutes idle; up to about 5 minutes to wake (console about 2.5 minutes, then the API about 3); open sandboxes end when the API sleeps | A visitor waits, or loses a sandbox after a pause | Tell invited viewers; open the page a few minutes before a meeting; keep the local stack as fallback |
| 750 free instance hours per month shared by both services | Services stop late in a busy month | Use is low because services sleep |
| Free database expires after 30 days | The showcase stops | Recreate it from the Blueprint; nothing in it needs to be kept |
| Render's `generateValue` must produce a Base64 value for the gateway key (Render documents a Base64 256-bit value; not checked against a live account) | If not, the API refuses to start with a clear message | Replace it with the output of `openssl rand -base64 32` in both services |
| Not measured on Render itself | Real timings may differ | Record the real timings after deployment, as the guide's step 8 says |

## 5. Assessment

The showcase is **ready to deploy on your approval**, as a demonstration only. No deploy on Render has ever been made:
the first one is itself the test of the unconfirmed points (database CREATEROLE, the 5-second health-check timeout at
0.1 CPU, the cookie's `Secure` flag behind Render's proxy, whether Render asks for a card). It is not production hosting, and the
product's production-readiness gaps (no hosted availability, no independent security review, no managed key
service, same-host backups) are unchanged by it. Nothing will be created until you approve the deployment and create
the Render workspace yourself.

## 6. Deployment record

Empty: no deployment has been made. When one is made, record the date, who approved it, the outcome of each step of
the guide, the measured timings, and when it was taken down, without any secret or URL token.
