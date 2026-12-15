# Hosting feasibility: the real CONTINUUM product on a free host

Written for the product owner on 2026-12-15. **Nothing is deployed, no Render account exists and no public service
was created.** This assesses the **full product** (sign-in, authenticator, organisations, roles, invitations, the
Operator Console against the real API) and not the presenter demo. `ops/render/render.yaml` is the **presenter
demo** blueprint and is not used here; there is no blueprint for the full product yet.

Everything below is marked **measured** (from this machine), **documented** (from Render's published limits as
recorded in [RENDER_FREE_LIMITATIONS.md](RENDER_FREE_LIMITATIONS.md)) or **not verified**. Nothing in this document was
tested on Render itself.

## 1. What the full product consists of

| Part | Image | Needed on a host |
|---|---|---|
| API (Java 21, Spring Boot) | `continuum-api` | Yes |
| Console (Next.js server) | `continuum-console` | Yes |
| PostgreSQL 16 | `postgres:16` | Yes, with **6 database roles** and row-level security |
| TLS proxy (Caddy) | `caddy` | Locally only. A host that terminates TLS replaces it |

The API refuses to start without: the console gateway key, the identity MFA key, the audit/signing keys, six database
passwords, and the first administrator's credential. The console needs the matching gateway key and a session secret.
Outbound e-mail (invitations, verification, reset) needs an SMTP or mail service; without it links are shown in the
console for the administrator to pass on (works, but is not how a team normally onboards).

## 2. Resources

| Resource | Full product, measured locally | Render Free (documented) | Verdict |
|---|---|---|---|
| API memory | peak 332 MiB while testing, limit 1280 MiB; JVM heap capped 768 MiB | 512 MB per service | **Tight.** The demo build peaked at 244 MiB at 512 MB; the full product has more modules and has **never run at 512 MB** |
| Console memory | peak 80 MiB, limit 768 MiB | 512 MB | Fits |
| Postgres memory | peak 104 MiB | managed by Render | Fits |
| CPU | API limit 1.5 CPU locally | **0.1 CPU** per free service | The main problem. Start-up and every request are CPU-bound |
| API cold start (migrations V001 to V041) | local start time not re-measured in this pass | demo rehearsal at 0.1 CPU: first start **206 to 286 s**, restart **181 to 200 s** (measured, demo build) | The full product adds identity and more tables, so expect the same or worse. Not rehearsed |
| Request latency at 0.1 CPU | dashboard plus a read 39 s in the demo rehearsal | same | Poor for interactive use, acceptable only for a patient reviewer |
| Idle behaviour | none locally | free web services **sleep after 15 minutes idle**; wake takes minutes | Every visit after a pause waits several minutes; in-memory state (login throttling, token cache) is lost |

## 3. Requirements and how a free host meets them

| Requirement | Needed because | Render Free | Gap |
|---|---|---|---|
| **Database persistence** | The product keeps people, audit trail, signed decisions, evidence | Free PostgreSQL **expires after 30 days** (documented) | **Blocker for a real product.** Data is destroyed at expiry |
| **Backups** | Audit and signed records must survive failure | **None** on the free database (documented) | Blocker. The product has a tested backup and restore ([BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md)) but needs a persistent database and a place to store dumps |
| **Migrations** | 42 Flyway steps, run by a privileged role at start | Run at API start; needs a database user that can create roles | **Not verified:** whether Render's free database user may `CREATE ROLE` (the product has no mode with a single role by design). `ops/render/init-db-roles.sh` was written for the demo and not tested for the product |
| **HTTPS** | Cookies are `Secure`; the console needs TLS | Provided by Render on the service address | Met |
| **Health checks** | The platform restarts unhealthy services | Needs an HTTP path; the API has health probes that the gateway answers without the key | Window: Render's deploy health window versus a 200 to 300 s cold start is **not verified** |
| **Authentication** | Real accounts, MFA for privileged roles ([MFA_POLICY.md](MFA_POLICY.md)) | Works as built; needs the identity MFA key and a first administrator secret entered by hand | Met, once secrets are generated locally and entered by hand. Mail is the gap: free tiers of hosts often restrict outbound mail (**not verified for Render**) |
| **Secrets** | Generated, never committed, never regenerated | Entered in the dashboard | Met. Losing them with the database loses the data |
| **Gateway** | The API must answer only the console | A private link between services is a paid feature on some hosts; otherwise the API is public behind the gateway key | Met by the key, as designed for the demo; **not verified** for the product |
| **Persistent evidence content** | Stored encrypted in the database (not on disk) | No disk needed | Met |
| **Monitoring** | Audit chain, metrics | Render logs only | Partial |

## 4. Verdict

| Use | Feasible on Render Free? |
|---|---|
| A **time-boxed trial of the full product** for invited reviewers, with throw-away data, accepting 3 to 5 minute wake-ups, slow responses, and loss of data at 30 days | **Possibly.** Needs a product blueprint, a local rehearsal at 512 MB and 0.1 CPU per service (₹0, about one day), and confirmation that the database user can create roles. Cannot be promised until that rehearsal passes |
| The product as a **real, lasting installation** that people rely on | **No.** No persistence beyond 30 days, no backups, sleeping services, 0.1 CPU. This is a limit of the free plan, not of the product |

Because the budget is ₹0, a lasting installation has no free option documented here. What fits ₹0 today is what already
runs: the full stack on a machine the owner controls, with the tested backup and restore.

## 5. Options (decision for the owner; nothing done)

1. **Keep the full product local or self-hosted** (current state). ₹0. Persistent, backed up by the scripts in
   `ops/backup`, reachable only where the owner exposes it.
2. **Full-product trial on Render Free**, after a local rehearsal at the free limits. ₹0. Disposable. Needs: a product
   blueprint (a new file, not the presenter one), the role check, a tested mail setup or link-sharing, and the owner's
   explicit approval before any account or service is created.
3. **A paid host** with a persistent database and backups. Outside the ₹0 rule; requires the owner's separate approval.
   Not researched here.

## 6. What must happen before any hosted deployment (none of it done)

1. Owner approves source changes; images rebuilt once; product restarted; manual acceptance re-run ([DEPLOYMENT_READINESS_REPORT.md](DEPLOYMENT_READINESS_REPORT.md)).
2. For option 2: write the product blueprint; rehearse locally at 512 MB and 0.1 CPU per service, including first start,
   restart, sign-in with an authenticator, invitation, and a restore from backup; record peak memory and timings.
3. Confirm database role creation on the target database; stop if it is refused (the product is never changed to one role).
4. Decide mail delivery or link-sharing, and the access-control stance (a public address means anyone can reach the
   sign-in page; rate limiting and lockout exist).
5. The owner's explicit approval before creating any account, service or database.
