# Render Free showcase: limitations

Written for the product owner and anyone who would show CONTINUUM from Render Free. It covers what the free tier
imposes, what that means for a demonstration, and what must never be claimed. The configuration is prepared, **not
deployed**.

Facts about Render are from Render's public documentation as read in December 2026. Re-check them before use. **If any
step asks for payment information, stop and report it. Never select a paid plan, a persistent disk or a paid database,
and never upgrade a service.**

## 1. What Render Free imposes

| Limit (per Render's documentation) | Effect on CONTINUUM |
|---|---|
| Web services sleep after 15 minutes without inbound traffic; the next request wakes them, which takes time | The first visitor after a pause waits while the API (Java) and the console start. The measured start time on a 512 MB / 0.1 CPU equivalent is in [RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) section 4. **Every open sandbox ends when the API sleeps**, because sandboxes live in the API process |
| 512 MB memory and 0.1 CPU per free web service | The JVM is sized down (heap 224 MB, serial GC, C1 compiler only), with small connection pools and few background threads. Sandbox creation and assurance runs are much slower than locally |
| 750 free instance hours per workspace per month, shared by all free services | Two services awake around the clock would need about 1,488 hours. Sleeping keeps real use far lower, but heavy use late in a month could exhaust the hours, and services then stop until the next month |
| Ephemeral filesystem; no persistent disk on free services | Nothing is stored on the web services' disks; all state is in PostgreSQL. Render Secret Files (read-only) hold the demo's public key |
| Free services cannot receive private-network traffic | The API needs a public `onrender.com` address. It is protected by the gateway key (it answers only the console), as described in [SECURITY_AND_TRUST_FINAL.md](SECURITY_AND_TRUST_FINAL.md) section 5 |
| Free PostgreSQL: 1 GB, expires after 30 days, no backups | See [RENDER_DATABASE_AND_BACKUP.md](RENDER_DATABASE_AND_BACKUP.md). The showcase must be rebuilt monthly and holds nothing worth keeping |
| Build minutes for Docker builds are limited on the free workspace | Each deploy builds the Java image with Maven and the console with npm, which takes several minutes. `autoDeploy: false`, so builds happen only when you choose |
| No uptime guarantee on free services | Not suitable for a scheduled client meeting without a local fallback |
| Free bandwidth is limited; per Render's free-tier page, exceeding it without a payment method on file suspends free services for the rest of the month | The showcase stops until the next month. Never add a payment method to avoid it |
| Health checks must answer within 5 seconds; an instance failing them for 60 seconds is restarted | Not rehearsed at 0.1 CPU; see [RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) section 4 |

## 2. What the showcase therefore is

- A **demonstration** of the real application on a public HTTPS address, for an invited audience who have the access
  code, using fictional data (the Northwind organisation).
- AI uses the deterministic in-process stub: no provider, no key, no cost, no data leaving.
- Periodic background work (re-verification checks, outbox processing) runs only while the API is awake.

## 3. What it is not, and must never be called

- Not production hosting. Not highly available. Not backed up. Not for real data, real people or a real identity
  provider.
- **Never put any of these on it:** real personal data (names, e-mail addresses, HR or identity exports of real
  people); real customer evidence, policies, registers or audit files; real credentials, keys or tokens other than the
  showcase's own generated secrets; a production Microsoft Entra ID (or any real identity) tenant; a paid AI provider
  key. The file import, evidence upload and population import accept whatever is given to them, so this rule is
  enforced by the people using the showcase, not by the software.
- Not a performance or capacity indication. Free-tier timings say nothing about the product on adequate hardware.
- Not a security certification. TLS is Render's; the application's controls are the same as locally, but no external
  review has been done.

## 4. Recommendation for client meetings

Run the meeting from the local presenter stack ([DEMO_RUNBOOK.md](DEMO_RUNBOOK.md)), which is faster and under your
control. Use the Render showcase, if deployed after the deployment review, only to let invited people try the
demonstration on their own. Wake it several minutes before anyone uses it.
