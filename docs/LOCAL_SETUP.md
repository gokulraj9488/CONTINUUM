# Local setup

Written for engineers and presenters who run CONTINUUM on their own machine. Everything here runs locally with
synthetic data and costs nothing. Nothing in this document deploys anything.

There are three ways to run it. Pick the one that matches what you need:

| Goal | Route | Section |
|---|---|---|
| Build and run the automated tests | Maven + Docker (Testcontainers) | 2 |
| Show the product to someone (the demonstration with the guided tour) | the presenter stack: hardened Docker images behind HTTPS | 3 |
| Work on the console against a seeded synthetic organisation | the console environment script + `npm` | 4 |

## 1. Prerequisites

| Tool | Version | Used for |
|---|---|---|
| JDK | 21 (the build enforces it; `JAVA_HOME` must point to it) | backend build and tests |
| Maven | 3.9 or later | backend build and tests |
| Docker Desktop (or Docker Engine) with Compose v2 | recent | integration tests (PostgreSQL 16.4 via Testcontainers), the demonstration stacks |
| Node.js | 22 (as in `console/Dockerfile`) | the console, its unit tests and Playwright |
| Git Bash or another POSIX shell | | the `ops/**.sh` scripts on Windows |
| PowerShell | 5.1 or later | `ops/console/*.ps1`; also run Vitest from PowerShell on Windows (see TROUBLESHOOTING.md) |
| OpenSSL | any recent | key generation in the `ops/**/generate-*.sh` scripts |

Memory: the development host for this project has 7.4 GB of RAM. Run one heavy job at a time (a full `mvn verify`, an
image build, or a demonstration stack with a browser), not several in parallel.

## 2. Build and test

```bash
mvn clean verify                    # compile, unit + architecture tests, all integration tests, Spotless, SpotBugs
mvn test                            # unit and architecture tests only (no Docker)
mvn verify -Dit.test=GrcImportIT -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false   # one integration test class
```

The integration tests start a real PostgreSQL in Docker, apply every Flyway migration (V001 to V041) and run as the
non-owner, non-superuser application role, as production would. More commands: [README.md](../README.md#build-and-test).

Console checks (from `console/`):

```bash
npm ci
npm run typecheck && npm run lint && npm test && npm run build
```

After an intended API change, regenerate the committed contract snapshot:
`mvn verify -Dit.test=OpenApiContractIT -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false -Dopenapi.update=true`
and review the diff of [api/openapi.json](api/openapi.json).

## 3. The demonstration (presenter stack)

One command builds or reuses the two images, creates secrets outside the repository (in `~/.continuum-presenter`,
mode 700), starts the hardened stack on `https://localhost:8447` with a local certificate authority, and checks it:

```bash
ops/presenter/start-demo.sh --build     # first time (slow: builds both images)
ops/presenter/start-demo.sh             # afterwards
ops/presenter/start-demo.sh --check     # report only; changes nothing
ops/presenter/start-demo.sh --down      # stop; never deletes volumes or data
```

Then open the URL it prints, choose **Start the demo**, and follow the guided tour. Details and the presenter checklist:
[PRESENTER_SETUP.md](PRESENTER_SETUP.md), [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md).

The stack uses its own Compose project (`continuum-presenter`) and volume. It never touches the other CONTINUUM
projects or volumes on the machine.

## 4. Console development environment

```powershell
powershell -ExecutionPolicy Bypass -File ops/console/start-console-env.ps1   # backend + synthetic tenant + people
cd console
npm install
npm run build
npm start                                                                    # http://localhost:3100
```

The script writes a sign-in file (`console-session/personas.json`, git-ignored: it holds bearer tokens) that the
console's `/login` page offers as people to sign in as. Stop it with `ops/console/stop-console-env.ps1`.
Browser tests against it: `CONSOLE_URL=http://localhost:3100 npm run e2e` on a freshly started environment (the tests
use up its findings). See [console/README.md](../console/README.md).

## 5. Browser tests against the hardened stack

```bash
ops/hardened/run-e2e.sh demo  <env-file> <image-tag> e2e/09-public-demo.spec.ts e2e/26-final-features.spec.ts
ops/hardened/run-e2e.sh product <env-file> <image-tag>
```

Each run creates a throwaway Compose project (`cv-e2e-*`) with its own database volume and removes only that project
afterwards. On a small host set `E2E_TIMEOUT_SCALE=4`. See [AP_4_HARDENED_STACK.md](AP_4_HARDENED_STACK.md).

## 6. What must never happen locally

- Do not run `docker system prune`, `docker volume prune` or `docker compose down -v` on a project you did not create.
  Several preserved volumes on the development host hold earlier evidence.
- Do not commit `.env` files, `console-session/`, `ops/demo/keys/`, or anything the `generate-*` scripts print.
- Use synthetic data only. The demonstration organisation (Northwind) and its people are fictional.

Related: [TROUBLESHOOTING.md](TROUBLESHOOTING.md), [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md),
[RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) (prepared, not deployed).
