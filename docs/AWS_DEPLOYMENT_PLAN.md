# AWS deployment plan for the reviewer demonstration (`continuum.gokul.quest`)

| Item | Value |
|---|---|
| Audience | The owner, who decides and approves the deployment, a separate stage |
| Status | **Recommendation only. Nothing has been deployed, and no AWS resource has been created or inspected.** The existing EC2 instance (Broks Forge) was not examined; its size and load are unknown here |
| Scope | The self-service demonstration ([DEMO_GUIDE.md](DEMO_GUIDE.md)) with fictional data. Not a production deployment for a real organisation |

## 1. What has to run (measured or configured, not guessed)

| Component | Requirement | Evidence |
|---|---|---|
| API (Java 21, profile `demo`) | Heap capped at 1 GB (`-Xmx1g`). Resident memory was **not measured**; a 2 GB task leaves room for the JVM's off-heap memory. 1 vCPU. **Exactly one instance** (the sandbox registry and synthetic connectors are in memory) | Rehearsal 2026-11-17 with `-Xmx1g`: started in 10.5 s; seeding one sandbox took about 20 s |
| Console (Next.js 16, Node 22) | Memory **not measured**; a 0.5 GB task is an allowance. 0.25 vCPU | Local `next start` |
| PostgreSQL 16 | Small: each sandbox adds a few hundred rows per table. 200 sandboxes stay in the tens of MB. Five login roles from `ops/db/00-roles.sql`, and forced row-level security | Migrations V001 to V024 run by the API at start |
| TLS ingress | HTTPS for `continuum.gokul.quest`; only the console is public | `ops/demo/Caddyfile` / load balancer |
| Secrets | Five database passwords, the demonstration signing key (RSA, PKCS#8), the payload key, the console session secret | `ops/demo/.env.demo.example`, `ops/demo/generate-demo-keys.sh` |
| Health | API `GET /actuator/health/readiness`; console `GET /` | Dockerfiles' `HEALTHCHECK` |
| Outbound internet | None needed at run time (the AI is the in-process stub) | |

Images:
- `Dockerfile` (API).
- `console/Dockerfile` (console).

**Not yet built in this repository's environment:** the base images could not be pulled offline. The images must be built in CI or on the target, then tested there before the first deployment.

## 2. Options

### Option A: separate ECS Fargate service with RDS (recommended)

```
Route 53 continuum.gokul.quest ──► ALB (HTTPS, ACM certificate, HTTP→HTTPS redirect)
                                    └─► ECS service "console" (Fargate, 0.25 vCPU / 0.5 GB)  ─┐  security groups:
                                         ECS service "api" (Fargate, 1 vCPU / 2 GB, desired 1) ◄┘  ALB → console only;
                                         RDS PostgreSQL 16 (db.t4g.micro, private, encrypted)       console → api;
Secrets Manager (DB passwords, signing key, payload key, session secret) → task definitions          api → RDS only
CloudWatch Logs (both services), RDS automated backups (7 days)
```

- **Isolation:** its own VPC or subnets and security groups. Broks Forge is not touched. Its own database, holding demonstration data only.
- **Ingress:**
  - only the ALB is public (443, plus 80 redirected);
  - the console accepts traffic from the ALB only;
  - the API is reachable from the console only (Service Connect, or an internal ALB / Cloud Map name);
  - RDS is reachable from the API only, never public.
- **Secrets:** Secrets Manager values are injected as environment variables by ECS. The public key is a secret or SSM parameter written to a file at start. No secret is in an image or in the console bundle.
- **Backups:** RDS automated backups. For a demonstration, "recovery" is a fresh database: the baseline is code.
- **Reset:** restore nothing. Point the API at a new empty database, or drop and recreate it, and restart the API task (see [DEMO_GUIDE.md](DEMO_GUIDE.md) section 5).
- **Avoid a NAT gateway** (about 33 USD a month): no outbound access is needed. Use public subnets with security groups that allow inbound traffic only from the ALB, or private subnets with VPC endpoints for ECR, Logs and Secrets Manager.

### Option B: a separate, isolated stack on the existing EC2 instance

`ops/demo/docker-compose.demo.yml`:
- PostgreSQL;
- a one-shot role job;
- the API;
- the console;
- Caddy with automatic certificates.

This stack is validated locally with `docker compose config`, and with the same configuration run as a jar.

- **Incremental cost:** close to zero, if the instance has 2.5 to 3 GB of spare memory and a spare core (unknown here).
- **Risks to Broks Forge:**
  - **Memory contention:** the JVM (1 GB heap plus off-heap), PostgreSQL and Node need an estimated 2.5 to 3 GB together (an allowance, not a measurement); an out-of-memory event could stop Broks Forge.
  - **Ports 80 and 443:** probably already taken by Broks Forge's reverse proxy. CONTINUUM would then have to be routed through that proxy, which changes Broks Forge's configuration.
  - **Shared fate:** one machine, one security boundary. A compromise or a reboot of either affects both.
  - **Backups:** Docker volumes on EBS; snapshots must be arranged by hand.

### Option C (alternative): a small dedicated EC2 instance running the same compose stack

A `t4g.medium` (2 vCPU, 4 GB, ARM) with 20 GB gp3 and an Elastic IP: the simplest isolated setup, reusing the compose file as is. Isolation from Broks Forge is complete; operations (patching, snapshots, TLS through Caddy) are manual.

## 3. Recommendation

**Option A (ECS Fargate with RDS)**, because:
1. It leaves Broks Forge completely untouched: no shared memory, ports, proxy or failure domain.
2. It gives managed TLS (ACM), managed backups (RDS), health-checked restarts and central logs without hand-run operations.
3. The database is private by construction.
4. It scales down to one small API task, which is exactly the shape the demonstration needs.

**Option B is not recommended:** its only advantage is cost, and its main risk falls on Broks Forge's availability, which must be preserved.

If cost matters more than managed operations, **Option C** is a sound, isolated, cheaper choice.

## 4. Estimated monthly cost (Option A)

Assumptions:
- region us-east-1, on-demand, ARM64 (Graviton) Fargate;
- running 24/7;
- light traffic (a few reviewers a day);
- no NAT gateway.

Prices are list prices as known to the author at the time of writing (2026). **They are not quotes: confirm them with the AWS Pricing Calculator before approving.**

| Item | Basis | Approx. USD / month |
|---|---|---|
| Fargate API | 1 vCPU, 2 GB, 730 h | 29 |
| Fargate console | 0.25 vCPU, 0.5 GB, 730 h | 7 |
| Application Load Balancer | fixed hourly plus a few LCUs | 20 to 25 |
| RDS PostgreSQL | db.t4g.micro, single-AZ, 20 GB gp3, 7-day backups | 15 to 18 |
| Secrets Manager | about 8 secrets | 3 to 4 |
| CloudWatch Logs | a few GB | 1 to 3 |
| Route 53 | the existing hosted zone and queries | about 1 |
| ECR | images, about 1 GB | under 1 |
| **Total** | | **about 75 to 90** |

Scheduling the services to zero outside review hours (an EventBridge schedule) reduces Fargate to a fraction of the above. The ALB and RDS still cost about 35 to 45 a month, unless the database is stopped too.

For comparison:
- **Option C:** t4g.medium about 25, plus EBS about 2, plus public IPv4 about 4: **about 31 a month**.
- **Option B:** no new instance cost.

## 5. Safeguards checklist (before switching DNS on)

- [ ] HTTPS only (ACM on the ALB, or Caddy); HTTP redirects; HSTS.
- [ ] All secrets in Secrets Manager or SSM SecureString; nothing in task-definition plain text, images or the repository.
- [ ] RDS: private, encrypted, not publicly accessible; security group allows only the API.
- [ ] API not publicly reachable; console reachable only through the ALB.
- [ ] Profile `demo` on the API; `CONSOLE_PUBLIC_DEMO=on`; `CONSOLE_SESSION_SECRET` set; **no** `CONSOLE_PERSONAS_FILE`; no `CONTINUUM_OIDC_*` (DemoGuard refuses a real issuer).
- [ ] API desired count exactly 1.
- [ ] Health checks on both services; logs retained (for example 30 days).
- [ ] Budget alarm in AWS Budgets (for example 100 USD per month).
- [ ] A dedicated database: never shared with any future real organisation's deployment.
- [ ] After deployment: run `console/e2e/09-public-demo.spec.ts` against the public URL (`CONSOLE_URL=https://continuum.gokul.quest`).

## 6. Known limitations to state to reviewers

- Fictional organisation and synthetic connectors.
- The AI is a deterministic stub.
- An API restart ends open demonstrations.
- No sign-in through an organisation's own identity provider.
- No connectors for real HR or identity systems.
- Not production-ready.
