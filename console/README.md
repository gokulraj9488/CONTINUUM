# CONTINUUM operator console

A thin, credible interface over the Phase 4 backend: dashboard, findings, investigations (ownership, scope, hypothesis, state, timeline), actions and claims, approvals with the fixed decision package, independent verification (attempts, retry status, evidence references), outcomes (verified resolution, risk acceptance with expiry, reopening history), the audit history and the evidentiary export.

It is a **client** of the REST/OpenAPI contract (`docs/api/openapi.json`). It has no database access, no business logic and no AI. What a person may do is decided only by the backend; a refusal (not permitted, rule broken, wrong state) is shown exactly as the server gave it. Scope, API mapping, known backend gaps and evidence: [../docs/CONSOLE_SCOPE_AND_API_MAPPING.md](../docs/CONSOLE_SCOPE_AND_API_MAPPING.md).

## Architecture

```
Browser ──► Next.js (this app)                       ──► CONTINUUM REST API (Spring Boot)
            pages: client components, no business logic    bearer JWT, tenant from the token
            /api/session   sign-in (httpOnly, same-site cookie; token never reaches page scripts)
            /api/backend/* allow-listed pass-through that adds the bearer token (src/lib/proxy-policy.ts)
            /api/harness/* demo only: control of the synthetic identity provider
```

| Path | Purpose |
|---|---|
| `src/app/(app)/` | Screens: dashboard, findings, investigations (+ detail), approvals, audit, demo identity provider |
| `src/components/investigation/` | The investigation detail panels and the forms (every form shows the server's refusal in place) |
| `src/components/approval-card.tsx` | Decision package, its SHA-256 and the decision form (a decision quotes the displayed hash) |
| `src/lib/api.ts`, `hooks.ts` | One call wrapper (`ApiError` carries the server's problem), loading and mutation hooks |
| `src/lib/workqueue.ts` | Read-side aggregation (the API has no list of approvals; they are found from actions and timelines) |
| `src/lib/server/session.ts`, `src/app/api/*` | Session cookie, proxy, demo harness |
| `tests/` | Unit tests (allow-list, cookie, aggregation): `npm test` |
| `e2e/` | Browser tests against the real backend: `npm run e2e` |

## Run it

Needs Node 22, Docker and JDK 21.

```
powershell -ExecutionPolicy Bypass -File ops/console/start-console-env.ps1   # backend + synthetic tenant + people
cd console
npm install
npm run build
npm start                                                                    # http://localhost:3100
```

Sign in as one of the demonstration people (each holds the role their title says; two hold several roles on purpose, to try the separation-of-duty rules), or paste a bearer token. Settings: `CONSOLE_API_BASE_URL` (default: the URL in the sign-in file), `CONSOLE_PERSONAS_FILE`, `CONSOLE_DEMO=off` (disable the demonstration sign-in and the harness for a real deployment). Stop the backend with `ops/console/stop-console-env.ps1`.

## Checks

```
npm run typecheck && npm run lint && npm test && npm run build
CONSOLE_URL=http://localhost:3100 npm run e2e    # against a FRESHLY started environment; the tests use up its findings
```

## Limits

Demonstration sign-in is a stand-in for an OpenID Connect sign-in (not built). The console does not edit an investigation's scope, define templates, schedule periodic re-verification or export PDF (not built in the backend either). See the findings M1 to M7 in the scope document.
