# Running and showing CONTINUUM

| Item | Value |
|---|---|
| Status | **Not publicly deployed.** CONTINUUM runs on one machine (reproducible below). Nothing is hosted on the internet |
| Audience | Whoever runs the demonstration, and whoever decides whether and how to expose it |

## 1. What runs where

```
Browser ──HTTPS?──► Console (Next.js, port 3100) ──server-side proxy──► CONTINUUM API (Spring Boot, random port)
                       sign-in, allow-listed proxy                         PostgreSQL 16 (Testcontainers, throw-away)
                       demo harness ──────────────────────────────────────► synthetic identity provider (127.0.0.1 only)
```

* The browser talks **only** to the console. The API is reached by the console's server through an allow-list of paths (`console/src/lib/proxy-policy.ts`); the bearer token never reaches page scripts.
* The backend environment is `ConsoleEnvironmentIT` (Maven profile `console`): the real application on a fresh PostgreSQL container, with two synthetic tenants (Northwind Assurance, and a second organisation for isolation), synthetic HRIS and identity-provider data loaded through the real connector contract, people created through the real actor administration, AI enabled in tenant A with two **stub** model providers. Its data is **not persistent**: stopping it discards the database.
* AI in the demonstration uses the deterministic stub. It is labelled as such in every provenance block (`provider: stub`). No live model is called.

## 2. Run it locally

Needs Docker Desktop, JDK 21, Maven, Node 22. About 3 GB of free memory for Docker.

```
powershell -ExecutionPolicy Bypass -File ops/console/start-console-env.ps1   # waits for "CONSOLE ENVIRONMENT READY"
cd console
npm ci
npm run build
npm start                                                                    # http://localhost:3100 (introduction), /login, /demo
```

Sign in by choosing a person. Each holds one role and the backend enforces it:

| Person | Role | Use it to |
|---|---|---|
| Priya Raman | analyst | take up a finding, run the investigation, read the AI analysis, rate it, apply scope suggestions, close the case |
| Imran Qureshi | action_owner (IAM administrator) | claim the action; use **Demo identity provider** to disable (or re-enable) the account at the provider |
| Hannah Brooks, Daniel Okafor, Mei Tanaka | approver, risk_acceptor, verifier | approvals, risk acceptance, independent verification |
| Peter Nolan, Olivia Grant | several roles each | separation of duty: the role allows the action, the rule still refuses it (a requester cannot approve, an owner cannot accept the risk, a claimant cannot verify) |
| Alicia Moreno | auditor_readonly | read everything, including raw model output and the audit chain; change nothing |
| Tenant Administrator | tenant_admin | AI settings: kill switch, providers per capability, budget |
| Noah Fischer (other organisation) | analyst | show that another tenant sees none of tenant A's data |

The sign-in file `console-session/personas.json` holds bearer tokens valid for six hours. It is gitignored; never commit or share it. Stop the backend with `ops/console/stop-console-env.ps1`.

**Health:** the backend exposes `/actuator/health` on its port (printed as `API:` by the start script, also in `console-session/base-url.txt`).

## 3. The demonstration path (about 15 minutes)

0. **The self-service path** (what a reviewer sees on the public deployment): `http://localhost:3100/` → **Explore the interactive demo** → **Start the demo** gives a sandbox of one's own with the guided tour ([DEMO_GUIDE.md](DEMO_GUIDE.md)). The steps below use the sign-in file instead (`/login`), where the dashboard is `/dashboard`.
1. **Dashboard → Findings.** Jordan Lee has left (HRIS) but the identity provider still reports the account enabled: finding `R-ACCESS-001`, severity from the rule.
2. **Finding page.** Left: what the rule found, deterministically (affected entities, the relationship path that explains *why*, unknowns, freshness). Right, labelled *AI-generated, advisory*: consequence analysis (claims citing facts, explicit hypotheses, unknowns), similar earlier cases, scope suggestions. Open a citation chip: it resolves to the real fact. Open the trace: the exact context package (pseudonymised), routing, validation report, tokens, cost.
3. **Memory.** Open the person or the account: facts now, *as it was* and *as we knew it* at any time, each with source, basis, validity, supersessions.
4. **Investigation.** Open it from the finding; add a suggested entity to scope (a person's command, audited); plan the action with a `CONNECTOR_READBACK` verification requirement.
5. **The claim that is not true.** As the IAM administrator, claim the account is disabled without doing it. Independent read-back fails; the action reopens; the owner is notified.
6. **The real fix.** Demo identity provider → *Disable at the provider*; claim again; read-back verifies.
7. **Closure.** Only now does *Close as resolved* pass the verification gate. The AI draft narrative can be used as a starting point; the person edits and submits it.
8. **History.** Point-in-time view of the investigation between the failure and the second claim; the audit chain verifies; the auditor exports the evidentiary record.
9. **Recurrence.** Demo identity provider → *Enable again*: a new finding (episode 2) linked to the earlier one; the earlier conclusion is flagged on *Outdated*.
10. **Tenant isolation and AI control.** Sign in as the other organisation: nothing of tenant A is visible. As the administrator, switch the kill switch or a provider: audited, effective on the next enrichment.

## 4. Showing it to someone who is not at this machine

Not done. The safe options, in order of preference:

1. **Screen share** from this machine. No exposure at all.
2. **An HTTPS tunnel to the console only** (port 3100), never to the API port, the harness or PostgreSQL. Before starting the console set:
   ```
   CONSOLE_SESSION_SECRET=<at least 32 random characters, generated on the day, not stored in the repository>
   CONSOLE_DEMO_ACCESS_CODE=<a code shared with the viewer out of band>
   ```
   With these, the session cookie is signed (a forged cookie is refused) and the demo sign-in requires the access code. Prefer a tunnel that itself authenticates the viewer (for example one restricted to named e-mail addresses). Stop the tunnel and the environment afterwards: demo tokens are valid for six hours.
3. **Hosted deployment.** Needs work that is not done: a standalone backend profile with a persistent PostgreSQL and real secrets, an OpenID Connect sign-in instead of the demo personas, a host, a domain and TLS. That is a product-owner decision with a cost.

**Do not** expose the backend's port directly. It listens on all interfaces of this machine; on an untrusted network, keep the Windows firewall closed to it.

## 5. What the demonstration does not show

* A live model: the stub produces the AI output (P5-AC-02 NOT RUN).
* Real users' judgement of the AI output (P5-AC-08 HUMAN VERIFICATION PENDING).
* A real identity provider or HRIS: both are synthetic connectors through the frozen connector contract v1.
* Persistence across restarts, multiple instances or load.
