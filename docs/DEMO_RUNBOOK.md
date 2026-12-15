# Demonstration runbook (operator)

How to start, check, run, shut down and recover the local CONTINUUM demonstration stack for a client presentation. Level L1: one local machine, synthetic data, no cost. **Nothing is hosted** and this is not production. Companion documents: [CLIENT_PRESENTATION_GUIDE.md](CLIENT_PRESENTATION_GUIDE.md), [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md), [CLIENT_FAQ.md](CLIENT_FAQ.md). Background: [PRESENTER_SETUP.md](PRESENTER_SETUP.md), [AP_4_HARDENED_STACK.md](AP_4_HARDENED_STACK.md), [DEMO_GUIDE.md](DEMO_GUIDE.md).

**Secrets.** This runbook contains no secret, password or key value and you should never paste one into a document, a chat or a ticket. Environment files are referred to by path only (section 2).

## 1. What you are running

| Item | Value |
|---|---|
| Stack | The demo Compose file ([../ops/demo/docker-compose.demo.yml](../ops/demo/docker-compose.demo.yml)) with the hardening overlay ([../ops/hardened/docker-compose.hardened.yml](../ops/hardened/docker-compose.hardened.yml)), as its own Compose project `continuum-presenter` with its own volume |
| Services | PostgreSQL, a one-shot role-setup job, the API (Spring profile `demo`), the console (Next.js), and a Caddy reverse proxy with a local certificate authority |
| Hardening | Read-only root file systems, all Linux capabilities dropped, no-new-privileges, non-root users, memory/CPU/process limits; only the proxy publishes a port, bound to `127.0.0.1` |
| URL | `https://localhost:8447/demo` (port 8447 by default; use `localhost`, never an IP address, because the certificate cannot match one) |
| Images | `continuum-api:local` and `continuum-console:local` (tag `local` by default) |
| Container names | `continuum-presenter-api-1`, `continuum-presenter-console-1`, `continuum-presenter-proxy-1`, `continuum-presenter-postgres-1` |
| Sandboxes | One per visitor, private to the browser (a cookie), 2 hours, held in the API's memory (an API restart ends them all), at most 6 starts per hour per address in the console |
| AI | The deterministic stub: no provider, no key, nothing leaves the machine |

## 2. Start the stack

Run these from **Git Bash**, WSL, macOS or Linux, from the repository root. Requirements: Docker with Compose v2 (about 3 GB of memory for the Docker VM), OpenSSL and curl.

```
ops/presenter/start-demo.sh --check     # report prerequisites and configuration; changes nothing
ops/presenter/start-demo.sh --build     # build an image only if it is missing, create the environment, start, wait, verify
ops/presenter/start-demo.sh             # start (images already built)
ops/presenter/start-demo.sh --down      # stop; never deletes data or volumes
```

Options: `--tag TAG` (image tag, default `local`), `--port N` (HTTPS port, default `8447`). The first `--build` is slow. An existing image tag is never rebuilt.

What the script does, in order: checks prerequisites (including Docker memory, other CONTINUUM stacks, the images and the port); creates or validates the local environment; starts the hardened stack; waits for the API and console to be healthy; reads the proxy's local certificate authority and proves HTTPS verifies against it, with a negative control that the same request fails without it; prints the URL, the authority's SHA-256 fingerprint and a warning count.

**Where the configuration lives.**

| Path | What it is |
|---|---|
| `~/.continuum-presenter/demo.env` (override the directory with `CONTINUUM_PRESENTER_HOME`) | The generated environment file for the presenter stack: generated keys, database passwords and the console session secret. **Never commit, copy or share it.** Created with owner-only permissions, never overwritten; if a variable is missing the script stops and names it. |
| `~/.continuum-presenter/keys/` | The public half of the demonstration token key, mounted into the API |
| `~/.continuum-presenter/override.yml` | A Compose override the script writes to mount that public key |
| `~/.continuum-presenter/caddy-local-root.crt` | The proxy's local certificate authority (public certificate only) |
| `ops/demo/.env` | **Git-ignored and not present in the repository.** It is the environment file for running the demo Compose file by hand, outside the presenter script. Generate its values with [../ops/demo/generate-demo-keys.sh](../ops/demo/generate-demo-keys.sh), which prints them (and writes only the public key to `ops/demo/keys/`). You do not need it if you use `start-demo.sh`. |

The hand-run route (`docker compose -f ops/demo/docker-compose.demo.yml -f ops/hardened/docker-compose.hardened.yml ...` with `ops/demo/.env`) exists, but the presenter script is the supported way: it handles the public-key mount, the project name, the port, the health waits and the TLS proof. The plain demo Compose file on its own publishes ports 80 and 443 and expects a public host name, which is not what you want for a local presentation.

**Trusting the local certificate authority (your choice, once).** The certificate is issued by the stack's own authority, so a browser warns until you trust it. The script prints the exact command for your system and the fingerprint to compare. On Windows it is `certutil -user -addstore Root "<path to caddy-local-root.crt>"`; it can be removed later with `certutil -user -delstore Root "Caddy Local Authority*"`. The authority is held in memory by the proxy and **is recreated whenever the proxy container is recreated, so you must trust it again after that.** Never disable certificate checks in tools or scripts.

## 3. Pre-demo checklist

Tick each item. Do items A to C the day before, D to F an hour before, G just before the audience arrives.

### A. The host

- [ ] Docker Desktop is running and has about 3 GB or more of memory.
- [ ] **One CONTINUUM stack at a time.** The host has 7.4 GB; with other stacks up, API calls have taken 10 to 70 seconds. The script warns about other `continuum-` and `cv-e2e-` containers; stop them (it will not touch them for you).
- [ ] Heavy work is finished (test runs, builds). A full test run in progress will slow the demonstration.
- [ ] The laptop is on power, with sleep and notifications off.

### B. The stack is healthy

- [ ] `ops/presenter/start-demo.sh --check` ends with "Ready to start" and no failed item (warnings reviewed).
- [ ] `ops/presenter/start-demo.sh` ends with `READY` and `Warnings: 0` and shows both "api healthy" and "console healthy".
- [ ] `docker ps --filter "name=continuum-presenter"` shows the proxy, console, API and PostgreSQL containers up and healthy.
- [ ] HTTPS verifies against the local authority: the script printed "HTTPS verified against the local CA" and the negative control line. (On Windows the script adds `--ssl-no-revoke`, skipping only the revocation lookup, and says so.)
- [ ] The local authority is trusted by the browser you will present from (or you have decided how to handle the warning).

### C. A sandbox starts

- [ ] Open `https://localhost:8447/demo` and press **Start the demo**. Expect "Preparing your organisation..." for a few seconds (up to about half a minute cold). You land on `/dashboard?tour=1` as Priya Raman with the amber **DEMO** strip.
- [ ] The dashboard fills in (skeletons disappear after a few seconds); open investigations, pending approvals and findings show numbers.
- [ ] **Guided tour** opens docked at the right with 28 steps, and the content to its left is not covered at 1440x900.
- [ ] Walk the 10-minute path in [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) section 4 once, in this rehearsal sandbox. Check: the claim viewer opens, the PAR run says "Not supported", the approver's **Verify** reaches "Signature valid", **Explain this result (AI)** returns, the identity export shows v1 and v2, the reassessment comparison shows PA-03 removed and PA-05 added, **Replay** says equivalent.
- [ ] Note how many sandbox starts you have used in the last hour (limit 6 per hour per address). Do not burn them on rehearsal.

### D. The browser

- [ ] A Chromium-based browser (the automated runs used Chromium), a clean window, no extensions that inject into pages.
- [ ] **Window size 1440x900** (or a screen that renders at that logical size), **zoom 100%**.
- [ ] Bookmarks bar and other toolbars hidden; downloads allowed (the PDF export segment).
- [ ] Pop-ups and notifications off; a second window ready with [evidence/kiran-showcase/](evidence/kiran-showcase/) (the 18 fallback screenshots).

### E. Files for optional segments

- [ ] The sample register CSV from [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) section 5D saved somewhere easy (for example `grc-register.csv` on the desktop). Synthetic content only.

### F. People and wording

- [ ] You have re-read the "what not to say" table in [CLIENT_PRESENTATION_GUIDE.md](CLIENT_PRESENTATION_GUIDE.md) and the opening statement.
- [ ] You know the answers to the six "not done" topics (hosting, live AI, live Entra, CI, security review, usability).

### G. Immediately before the audience

- [ ] **Start a fresh sandbox** (press **Start again** in the DEMO strip and confirm, or **Exit demo** and start from `/demo`). Actions in a sandbox cannot be undone, so never present from the rehearsal one.
- [ ] Confirm the end time in the DEMO strip leaves enough room (a sandbox lasts 2 hours from creation).
- [ ] The persona is Priya Raman, the tour is hidden or open as you prefer, the URL bar is at the dashboard.

## 4. During the demonstration

- **Follow the script's order** ([CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md)). The order has been verified automatically; it is not arbitrary. In particular, publish the revised identity export before the reassessment, and only once.
- **Switching person reloads the page.** That is intended: every panel reads again as the new person.
- **"Signing pending" can appear** for a few seconds after a decision is recorded. Press **Verify again**.
- **The AI explanation can take a while.** The automated test allows 90 seconds.
- **Do not press Start again mid-demo** unless you mean to abandon the state; it replaces the whole organisation.
- **Do not let anyone import or upload real data.** The file import, evidence upload and population import accept real content. Keep it synthetic.
- **Keep an eye on the clock.** The end time is in the DEMO strip. When it passes, the next action fails and you must start a fresh sandbox.
- **Write down questions you could not answer**, with the asker's name, for follow-up.
- If something goes wrong, see section 6, say what is happening, and use the screenshots rather than improvising.

## 5. After the demonstration

- **Sandboxes expire by themselves after 2 hours.** There is nothing to clean up by hand: each visitor's organisation was synthetic and private, and the scenario is code, so a new start always gives a clean copy. Optionally press **Exit demo** (it clears your session and returns to the introduction).
- **Stopping.** `ops/presenter/start-demo.sh --down` stops the stack. It keeps all data and volumes. Starting it again later reuses them, although sandboxes are held in the API's memory and are lost when the API restarts, so every visitor starts again anyway.
- **Do not** run `docker compose down -v`, `docker volume rm`, `docker system prune`, or [../ops/demo/reset-demo.sh](../ops/demo/reset-demo.sh) as part of ordinary cleanup. The reset script removes a database volume; it is meant for a deliberate reset of a demo deployment, not for the presenter stack, and it is never needed here.
- **If you trusted the local certificate authority for the meeting,** you may remove it again with the command in section 2 (it is regenerated when the proxy is recreated anyway).
- **The environment directory** (`~/.continuum-presenter`) stays on your machine. It holds secrets: do not copy it, zip it, attach it or commit it.
- **Follow up** the list of questions you could not answer. Update the "not done" answers if anything changed: the status documents ([KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md), [AP_4_READINESS_MATRIX.md](AP_4_READINESS_MATRIX.md)) are the source of truth.

## 6. Failure recovery at the host level

Container names are in section 1. Read logs with `docker logs <name>`; never paste them anywhere without checking they contain no secret (they should not, but check).

| Symptom | Likely cause | What to do |
|---|---|---|
| `start-demo.sh` says Docker daemon not reachable | Docker Desktop not running | Start Docker Desktop, wait until it is ready, re-run. |
| Script says an image is missing | No local image with the tag | Re-run with `--build` (slow the first time), or build it as the script prints. |
| Script says the port is in use | Another program, or another stack, holds 8447 | Stop that program, or choose another port with `--port N` and use that port in the URL. |
| Script says a variable is missing from the environment file | An older or edited `demo.env` | The file is never overwritten. Add the named variable, or move the file aside so a new one is generated (then the old data, which is only demonstration data, will not match: expect to start fresh). |
| "api did not become healthy" | Memory pressure, a database role problem, or a start-up error | `docker logs continuum-presenter-api-1` (and `-postgres-1`). Close other applications and stacks, raise Docker's memory to at least 3 GB, and re-run. The script waits several minutes for health before it gives up. |
| "console did not become healthy" | The console cannot reach the API yet | `docker logs continuum-presenter-console-1`. Wait for the API first, then re-run. |
| Browser shows a certificate warning | The local authority is not trusted, or the proxy was recreated and the authority changed | Trust the authority again (section 2), or proceed deliberately. Use `localhost`, not an IP address. Never disable checks in scripts. |
| Health check from the command line fails | Windows curl and revocation lookup for a private authority | Use `curl --ssl-no-revoke --cacert <path to caddy-local-root.crt> https://localhost:8447/api/health`. |
| Sandbox start hangs or errors | API busy, a cold start, or memory pressure | Wait up to a minute. Check the API is healthy (`docker ps`). If it persists: `docker restart continuum-presenter-api-1`, wait for healthy, try again. Restarting ends every existing sandbox. |
| "You have started several demonstrations recently" (`DEMO_RATE_LIMITED`) | The limit of 6 starts per hour per address | Use **Continue my demonstration** if you have one; otherwise wait. Plan your starts so you do not reach it during a meeting. |
| A capacity message (`DEMO_CAPACITY`) | The API admits 200 sandboxes per process lifetime | Restart the API container (`docker restart continuum-presenter-api-1`). This ends every sandbox. |
| You are sent back to `/demo`, or pages say you are not signed in | The sandbox ended (2 hours), the API restarted, or cookies were cleared | Start a fresh sandbox. |
| Everything is very slow | Another stack or a build is running | Stop it. Wait; under load calls have taken 10 to 70 seconds on this host. |
| The stack will not come back up | Corrupt state or a bad local image | Do not delete volumes. Run `--down`, then `--check`, then start again. If it still fails, present from the screenshots and fix it afterwards. |

In-application problems (a persona switch that does not change, "Signing pending", a slow AI explanation, a comparison that does not look as scripted) are handled in [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) section 6.

### The fallback

If the stack cannot be recovered in the room, present from the screenshots in [evidence/kiran-showcase/](evidence/kiran-showcase/) (18 images, 1440x900, taken on 2026-12-09 from the same journey). Say plainly that they are screenshots of an earlier run and not live. Do not describe them as a current result. They are kept as taken: in screenshots 14, 15 and 16 (the reassessment comparison, and the top of 16 where the same panel is scrolled into view) a few subject names appear as internal pseudonym tokens (`idp/~S:...~`), a display defect fixed on 2026-12-14; the current build shows the names. Skip those three, or say so if you show them.

## 7. Facts worth keeping at hand

- This is level L1: one local machine, synthetic data. Not hosted, not production, not externally validated.
- A free showcase on Render is prepared ([../ops/render/render.yaml](../ops/render/render.yaml)) but **not deployed**, and would not be production hosting.
- The verified journey is `console/e2e/25-showcase-journey.spec.ts`; the core case is `console/e2e/09-public-demo.spec.ts`; the optional segments are `console/e2e/26-final-features.spec.ts`.
- Sandbox facts: 2 hours; private to the browser; lost if the API restarts; 6 starts per hour per address; 200 per API process lifetime.
