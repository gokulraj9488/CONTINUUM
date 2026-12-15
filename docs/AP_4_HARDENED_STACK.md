# AP-4 hardened local stack (₹0, local only)

**Level reached: L1 "local production-like validated", for the items listed below. This is not a hosted production deployment and is not evidence of production readiness.** No cloud resource, paid service or external API was used. See `AP_4_EXECUTION_PLAN.md` for the two readiness levels.

## What it is

`ops/hardened/docker-compose.hardened.yml` is an overlay for the existing product and demo compose files (they are unchanged), plus `ops/hardened/Caddyfile.local`:

```
product: docker compose -p continuum-hp --env-file <env> -f ops/product/docker-compose.product.yml -f ops/hardened/docker-compose.hardened.yml up -d --no-build
demo:    docker compose -p continuum-hd --env-file <env> -f ops/demo/docker-compose.demo.yml    -f ops/hardened/docker-compose.hardened.yml up -d --no-build
```
Set `HARDENED_HTTPS_PORT` (8443 product, 8444 demo here) and `CONTINUUM_VERSION` (the image tag). The `<env>` files are generated with `ops/product/generate-product-keys.sh` / `ops/demo/generate-demo-keys.sh` and are kept outside the repository.

## Controls applied to every service

Read-only root filesystem, all Linux capabilities dropped, `no-new-privileges`, non-root user, CPU, memory and process limits, `restart: unless-stopped`. The single exception: the proxy gets `NET_BIND_SERVICE`, because its binary carries that file capability and the kernel refuses to exec it when every capability is dropped; it listens on 8443, so the capability is not used for a privileged port.

| Service | User | Memory / CPUs / PIDs | Published ports |
|---|---|---|---|
| postgres (16.4-alpine) | 70:70 | 768 MiB / 1.0 / 200 | none |
| db-roles (one-shot) | 70:70 | 128 MiB / 0.25 / 50 | none |
| api | 100:101 | 1280 MiB / 1.5 / 400 | none |
| console | 100:101 | 768 MiB / 1.0 / 200 | none |
| proxy (Caddy 2.8) | 1000:1000 | 128 MiB / 0.25 / 100 | `127.0.0.1:<port>` to 8443 (TLS) only |

## Complete writable-path inventory

Anything else fails with "Read-only file system" (checked by writing to `/` in every container and to `/app` in the API).

| Service | Writable path | Kind | Why | Lifetime |
|---|---|---|---|---|
| postgres | `/var/lib/postgresql/data` | named volume | the database | persistent |
| postgres | `/var/run/postgresql` (8 MiB), `/tmp` (64 MiB) | tmpfs | socket, pid file, temp | discarded on restart |
| db-roles | `/tmp` (8 MiB) | tmpfs | one-shot client | exits |
| api | `/tmp` (128 MiB) | tmpfs | JVM perf data, Tomcat work dir, multipart temp (logs go to stdout) | discarded on restart |
| console | `/tmp` (64 MiB), `/app/.next/cache` (64 MiB) | tmpfs | HOME and npm cache; Next.js fetch/image cache | discarded on restart |
| proxy | `/data` (16 MiB), `/config` (8 MiB), `/tmp` (8 MiB) | tmpfs | Caddy local CA and certificates, config | **the local CA and certificates are regenerated whenever the proxy is recreated** |

No bind mount is writable. The only bind mounts are read-only (the Caddyfile, and the demo's public signing key).

## TLS with a local certificate authority

Caddy issues a certificate for `localhost` from its internal CA (leaf certificates last about 12 hours and renew automatically). The CA is **not publicly trusted**. Verified: with the CA root (`/data/caddy/pki/authorities/local/root.crt`) a request returns 200 with a verified chain (curl on Windows also needs `--ssl-no-revoke` because the local CA publishes no revocation data); without it the handshake is refused; plain HTTP to the TLS port returns 400; the responses carry HSTS, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`. Session cookies are `Secure`, `HttpOnly`, `SameSite=Lax` behind the proxy (checked in a browser). Browsers need the root imported, or Playwright is run with `CONSOLE_INSECURE_TLS=1` (test-only flag in `console/playwright.config.ts`; never for a hosted URL).

## Verification results (2026-12-07/08, this machine)

First round (images `ap4-hard`: the AP-3 checkpoint 496925b build plus the console redirect fix). The results are repeated on the final images `ap4-hard3` further down, after the scan and accessibility fixes. Both stacks run only one at a time on this 7.4 GB host.

| Check | Result |
|---|---|
| Hardened product stack: Flyway 35 migrations, API and console healthy | verified |
| `20-product.spec.ts` over HTTPS on a fresh database | **4 of 4 passed** |
| `09-public-demo.spec.ts` over HTTPS on the hardened demo stack | **6 of 6 passed** |
| `23-demo-ap3-tour.spec.ts` over HTTPS on the hardened demo stack | **8 of 8 passed** |
| Real-schema backup, restore into a clean cluster, independent verification, fingerprint comparison (`ops/backup/rehearse-restore.sh`) on the hardened **product** database | passed: backup 0.6 MB, restore 9.5 s |
| The same on the hardened **demo** database (25 tenants, 10 522 audit records, 626 signatures, 26 decision records) | passed: backup 5.8 MB, restore 19.3 s; audit chains, signatures, forced RLS and 17-table fingerprints identical |

The earlier (non-hardened) stacks `continuum-ap4` and `continuum-ap4-demo` and their volumes are preserved, stopped.

## Defects and test problems found by this work (all fixed, none hidden)

1. **Redirects behind a TLS proxy (product defect).** The console built redirects with `new URL(path, request.url)`. Behind the proxy that URL carries the internal host and port, so leaving the demonstration sent the visitor to `https://localhost:3100/`, an address that does not exist. Fixed with `console/src/lib/server/redirect.ts` (relative `Location`, same-origin paths only) used by the demo exit and the SSO start/callback routes; unit tests added (Vitest now 27). Confirmed: the exit route now answers `Location: /`. This could also have affected any earlier proxied deployment of the demo.
2. **Caddy would not start with all capabilities dropped** (see above): one capability added back, documented.
3. **Test races, not product defects:** the demo-start click could happen before hydration on a cold server (`networkidle` wait added in specs 09 and 23), and the tour links in spec 23 resolve ids asynchronously (the spec now waits for the link target).
4. **Host instability, not a stack fault:** with four stacks and an image build running, the 7.4 GB host stalled (health requests took minutes, "thread starvation or clock leap" in the API logs) and suites failed intermittently. Stopping the extra stacks fixed it. Spec 20 is single-use per database (it enrols the admin's MFA), which is why a rerun needs a fresh volume.

## What this does NOT establish (unchanged limitations)

- **Not production.** One machine, one Docker host, no managed secrets or KMS, no public TLS or DNS, no external uptime monitoring, no independent security review, no live Entra or live AI, no real users. L2 hosted production is PENDING EXTERNAL ACCESS and unfunded.
- **Backups:** AES-256-CBC with a separate HMAC-SHA256 (encrypt-then-MAC), not an authenticated cipher, because the `openssl` command line has no AEAD file mode; the master key is a local file; **backups, source and restore target are on the same machine and Docker host**, so a disk or host loss loses everything; datasets are small, so the 9 to 19 s restore is not a capacity or RTO statement.
- **Application verification:** the audit chain and signatures were verified by an independent script from the stored rows and the application booted against the restored database with readiness UP, but the application's own per-tenant verification endpoints (`/trust/verify`, audit verification) were not run on restored data.
- **Secrets** reach the containers through the compose environment from an env file kept outside the repository, not from a secret store; tmpfs holds the Caddy CA in RAM.
- CSP still allows `'unsafe-inline'` scripts (a Next.js limitation noted in `PRODUCTION_READINESS.md`); not changed here.

## Monitoring and fault injection (local, no notifications)

`ops/monitoring/monitor.py` (stdlib only) observes one Compose project: container state, health, restarts and OOM kills; HTTPS status, latency and certificate expiry; database reachability, connection use and outbox lag; API 5xx and ERROR log rate; tmpfs, memory and disk headroom; backup age; and, optionally, the independent database verifier (`--integrity-db container:db`). A rule fires after N consecutive failing cycles and resolves after one clean cycle. Alert state is persisted in `active-alerts.json`, so a restarted monitor still resolves an alert that was firing. Output is local only: `alerts.jsonl`, `active-alerts.json`, `metrics.prom`. **No alert is delivered anywhere**; no notification channel is wired.

`ops/monitoring/fault-test.py` injects each fault and requires the same monitor process to raise FIRING and then RESOLVED, after a quiet baseline. **Final uninterrupted run on the hardened demo stack, 2026-12-08: 18 of 18 cases passed** (baseline, 12 real faults, 5 lowered thresholds).

| Case | Fault | Result |
|---|---|---|
| baseline | none | no alerts |
| api-stopped | `docker stop` API | ContainerDown fired, resolved |
| api-crash-restart | `docker kill`, then the process is started again | ContainerRestarted fired, resolved |
| database-stopped | stop PostgreSQL | DatabaseUnreachable fired, resolved |
| proxy-stopped | stop proxy | HttpsDown fired, resolved |
| console-stopped | stop console | ContainerDown fired, resolved |
| tmpfs-full | 115 MB written to API `/tmp` | TmpfsFull fired (90%), resolved |
| outbox-backlog | one synthetic stuck (PROCESSING, locked) message, removed afterwards | OutboxBacklog fired, resolved |
| backup-stale | newest backup 3 days old | BackupStale fired, resolved |
| integrity-failure | one audit row of a scratch copy of the database altered, then restored | IntegrityCheckFailed fired (`audit violations=2`), resolved |
| api-error-rate | PostgreSQL stopped and 10 requests sent that need it (5xx and ERROR lines; `err_window_s=60`) | ApiErrorRate fired, resolved |
| container-unhealthy | `docker pause` the console until its health check fails | ContainerUnhealthy fired, resolved |
| container-oom-killed | console memory limit lowered to 24 MiB, then restored | ContainerOOMKilled fired (kernel OOM event), resolved |
| https-slow | **threshold lowered** (`latency_warn_ms=1`) | fired; resolved at the normal threshold |
| db-connections-high | **threshold lowered** (`db_conn_pct=1`) | fired; resolved at the normal threshold |
| cert-expiry | **threshold lowered** (no safe real fault) | fired; a second monitor at the normal threshold on the same state resolved it |
| disk-low | **threshold lowered** | fired; resolved at the normal threshold |
| memory-high | **threshold lowered** (`mem_pct=0.001`) | fired; resolved at the normal threshold |

**All 16 rule families have now fired and resolved at least once.** Five did so only at a lowered threshold (HttpsSlow, DatabaseConnectionsHigh, CertExpiringSoon, DiskLow, MemoryHigh), because no safe real fault exists or one would risk the host; a real fault for them was not manufactured. OOM detection uses the Docker event log (a window), because `inspect` forgets the OOM flag when the container restarts.

Defects found in the monitor itself while testing, all fixed: restart detection relied on `RestartCount`, which Docker does not increment when a killed container is started again (now also keyed on `StartedAt`); the disk check used `os.statvfs`, absent on Windows, and swallowed the error (now `shutil.disk_usage`, and a failure raises an alert); the outbox fixture was a PENDING row the live relay consumed (now a stuck PROCESSING row); alert state was in memory only (now persisted). The first full run was 7 of 11 and the failures were fixed and rerun in parts before the final uninterrupted 13 of 13; both are recorded here. While the API was stopped the real outbox backlog grew, which is the alert working as intended.

Limits: one host, polling, no history beyond the files, no paging, and the monitor shares the host it watches.

## Free scans (2026-12-08, Trivy 0.57 in Docker, `npm audit`, `git grep`)

| Scan | Result |
|---|---|
| Image `continuum-api` before the change | 9 HIGH, all fixable Alpine packages (busybox, openssl, libssl, libcrypto); Java libraries 0 |
| Image `continuum-console` before the change | **1 CRITICAL and 32 HIGH, all fixable, all inside npm bundled in the `node:22-alpine` base image** (cross-spawn, tar, brace-expansion), not in the application |
| Fix | `Dockerfile`: `apk upgrade --no-cache`; `console/Dockerfile`: `apk upgrade`, npm, npx and corepack removed from the runtime image, Next.js started with `node` directly |
| Both images after the change (`ap4-hard3`) | **0 HIGH or CRITICAL** (OS packages and libraries) |
| Trivy filesystem scan, secrets and misconfiguration, all severities | 0 findings (two Dockerfiles checked for misconfiguration) |
| `git grep` for private-key headers and common token formats; tracked `.env`, key and persona files | none |
| `npm audit --omit=dev` | 0 vulnerabilities |
| `npm audit` (all) | 8 (1 critical, 7 moderate), **open**: `cross-spawn`, `minimatch` and the `@typescript-eslint` chain, development tooling only, not present in any image |

Not done: OWASP Dependency-Check or a second Java scanner, SAST beyond SpotBugs, a DAST run, container escape testing, an independent review. Scanner databases are point-in-time and results can change tomorrow. `apk upgrade` makes the image build less reproducible (it takes whatever the repository holds at build time); pinning by digest is a production task.

## Accessibility (automated, 2026-12-08)

`console/e2e/24-accessibility.spec.ts` runs axe-core (WCAG 2.0/2.1 A and AA rules) on the landing, demo introduction and sign-in pages and on all 15 workspace screens of a demonstration sandbox. It first found **serious colour-contrast failures on every workspace screen**: white on the amber DEMO badge (2.13:1), slate text on the dark sidebar (3.74:1), slate-500 on the page background (4.44:1), slate-400 on white (2.63:1), a lighter amber text (4.12:1) and `opacity-70` code lines. Fixed in the console (badge text, sidebar footer, a darker slate-500 token, slate-400 text moved to slate-500, amber-800 text, opacity 85). After the fix: **0 violations of any impact on all 18 pages**.

This is an automated check, not a conformance claim. axe finds a defined class of problems; it does not test keyboard-only operation, focus order, screen-reader output, zoom or reflow, or whether the language is clear. No person has done that. No usability session with real users has been held (the waiver P3-AC-09 stands).

## Isolated end-to-end runs

`ops/hardened/run-e2e.sh product|demo <env-file> <image-tag> [suite...]` creates a throwaway Compose project (`cv-e2e-*`, own database volume) from the hardened overlay, runs the suites, restarts the console before each suite (so the per-address demo-start limiter, which is unchanged, never carries over) and removes only its own project and volume. Suite 20 therefore always starts from a fresh database. `E2E_TIMEOUT_SCALE` (default 1) multiplies Playwright timeouts for a slow host; this host measured API calls of 10 to 70 s when memory-starved, and the scale was 4.

Results on the final images `ap4-hard3`, each in its own fresh project: product `20-product.spec.ts` **4 of 4**; demo `09-public-demo.spec.ts` **6 of 6**, `23-demo-ap3-tour.spec.ts` **8 of 8**, `24-accessibility.spec.ts` **2 of 2**.

A further test defect was found and fixed here: in spec 09 the tour link to the finding was clicked before its target was resolved (the same asynchronous-id race as spec 23); it now waits for the link target.

## Performance and a measurement artefact

See `AP_4_PERFORMANCE_MEASUREMENTS.md` (small read-only measurement, not a capacity claim). It also records that resolving `localhost` on this Windows host adds about 2 s per new connection (IPv6 first), which explains the monitor's first-request latency of about 2.1 s and the `HttpsSlow` threshold of 5000 ms; the monitor still connects through `localhost`.
