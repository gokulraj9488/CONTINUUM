# Manual acceptance checklist (product owner, before the freeze)

> **Testing the full product (port 8446)?** Use [PRODUCT_MANUAL_TEST_GUIDE.md](PRODUCT_MANUAL_TEST_GUIDE.md) and record
> bugs in [MANUAL_ACCEPTANCE_BUG_REGISTER.md](MANUAL_ACCEPTANCE_BUG_REGISTER.md). Sections 1 and 2 below cover the
> presenter demonstration (port 8447).

Written for the product owner, who will inspect CONTINUUM personally before the product freeze. Each check says
where to go, what to do, what you should see, and what would be a defect. Everything runs on this machine with
synthetic data. Nothing is hosted.

**No passwords are needed for the demonstration.** It has no accounts: you press **Start the demo** and act as
predefined people through the **Acting as** switcher. The product checks (section 3) use a separate local product
stack whose only account is a generated synthetic administrator; its password is in a file on your machine, never in
this document.

## 1. Start the stack

From Git Bash, in the repository root, with Docker Desktop running and no other CONTINUUM stack up:

```
ops/presenter/start-demo.sh --tag final5 --check    # prerequisites only; changes nothing
ops/presenter/start-demo.sh --tag final5            # start; ends with READY
```

`final5` is the image tag built and verified on 2026-12-14 (API image identical to `final4`; console image with the
`X-Powered-By` fix). Stop afterwards with `ops/presenter/start-demo.sh --tag final5 --down` (keeps all data and
volumes).

| Item | Value |
|---|---|
| URL | **https://localhost:8447/demo** (always `localhost`, never an IP address) |
| Certificate | Issued by the stack's own local authority. Your browser warns unless you trust it; the start script prints the command and fingerprint ([DEMO_RUNBOOK.md](DEMO_RUNBOOK.md) section 2). Proceeding past the warning on `localhost` is acceptable for this check |
| Browser | Chromium-based, window about 1440x900, zoom 100% |
| Sandbox | Private to your browser, 2 hours, lost if the API restarts. Limit: 6 starts per hour from this machine. **Start again** in the DEMO strip gives a fresh copy |
| People (Acting as) | Priya Raman (analyst), Imran Qureshi (IAM administrator), Mei Tanaka (independent verifier), Hannah Brooks (approver), Daniel Okafor (risk acceptor), Alicia Moreno (auditor), Tenant Administrator, Peter Nolan (lead: analyst, approver, risk acceptor), Olivia Grant (IAM administrator and verifier) |

Use **two sandboxes**: sandbox A for checks 1 to 8 and 10 to 15 (the assurance journey), sandbox B for check 9 and
the core case (they were verified in separate sandboxes; mixing them is not a verified path).

## 2. Checks in the demonstration (https://localhost:8447/demo)

### 1. Dashboard and work queue

| | |
|---|---|
| Go to | `/demo`, **Start the demo** |
| Do | Wait for the dashboard (skeletons for a few seconds). Then switch **Acting as** to **Tenant Administrator** |
| Expect | As Priya: amber DEMO strip (organisation, end time, Acting as, Guided tour, Start again, Exit demo); guided tour docked on the right (28 steps) without covering the content. Tiles: open investigations, pending approvals, verification needing attention, findings not yet investigated; second row: Closed without verification, Actions past their due date, Outdated conclusions, Connector health = **n/a** for the analyst. As Tenant Administrator, Connector health shows "N of M" sources active |
| Defect if | A tile stays a skeleton or shows an error; numbers are missing; Connector health shows a number to the analyst; the tour covers the content |

### 2. Organisational memory and provenance

| | |
|---|---|
| Go to | As Priya: **Findings**, open the Critical finding for Alex Rivera (R-ACCESS-001); follow the person link into **Memory** |
| Do | Read the employment and account facts |
| Expect | Employment TERMINATED, reported by the HR system, with when it became true and when CONTINUUM learned it; account `arivera` enabled, per the identity provider. Each fact names its source (provenance) |
| Defect if | A fact has no source or time; the finding's "Why" does not link the person, account and controls |

### 3. Evidence preservation and hash verification

| | |
|---|---|
| Go to | **Assurance**, **Evidence** tab; then **Recorded evidence** in the left navigation |
| Do | **View content** on `par-2026-q4-ai-signoff` and on `idp-export-PAR-2026-Q4` (v1). For the upload path: **Memory**, card "Import obligations, policies, controls and risks", choose a small synthetic CSV (example in [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) section 5D), **Check the file**, then **Import**. On **Recorded evidence**, find the imported file and press **Download**. In PowerShell: `Get-FileHash <downloaded file> -Algorithm SHA256` |
| Expect | Read-only viewer with a green **Hash re-verified before opening** badge, source `synthetic-grc`, content beginning "SYNTHETIC DEMONSTRATION DATA"; the identity export shows `arivera,E2002,ENABLED,true`. No edit, replace or delete control. The imported file is listed as "Kept by CONTINUUM; computed from the content"; the downloaded file's SHA-256 equals the hash shown, and equals the hash of the file you uploaded |
| Defect if | Any control can change or delete stored evidence; the badge is missing; the downloaded hash differs |

### 4. Assurance assessment and verdict explanation

| | |
|---|---|
| Go to | **Assurance**, **Assessments**: **View claims** on PAR-2026-Q4. Then open the privileged access review run through the guided tour's **Go there** link at step "Open an investigation from a finding" |
| Expect | Both assessments carry an amber **Asserted · not verified** badge. The run: verdict **Not supported**; **PA-03** fails; the finding names **arivera** (critical, confirmed discrepancy) with the snapshot and row; the claim "No leaver holds privileged access" is **contradicted**. The recertification run (tour step "Tests AR-01 to AR-07"): AR-03, AR-04, AR-05, AR-06 fail, AR-07 passes; AR-06 names **mellis** |
| Defect if | The claim is shown as verified; the verdict is Supported; the finding has no supporting rows |

### 5. Human decision and signed decision history

| | |
|---|---|
| Do | Switch to **Hannah Brooks: Approver**; on the privileged access review run, **Human review**: **Accept with qualification**, a reason, **Record review**; then **Verify** in the Signature cell (press **Verify again** if it says "Signing pending"). Then open **Decision records** and **Verification** in the navigation |
| Expect | A review row by Hannah Brooks with the reason; **Signature valid**; the verdict above still **Not supported**. Verification lists signed records with a Verify button for each |
| Defect if | The decision changes the verdict; the signature is not valid after a few seconds; Priya (who did not submit) or the submitter can do something the approver alone should |

### 6. Replay and comparison

| | |
|---|---|
| Do | After check 8: as Hannah, on the **original** run, **Replay** |
| Expect | The replays table shows **equivalent** (pinned inputs and test versions reproduce it). The reassessment comparison (check 8) is readable: names, not internal tokens |
| Defect if | Replay is not equivalent; the comparison shows strings like `~S:...~` |

### 7. Investigation creation and lifecycle

| | |
|---|---|
| Do | As Priya, on the privileged access review run, **Investigate** next to the arivera finding; press it a second time. Then **Investigations**, **Templates**, **Define a template** and **Apply a template** to that investigation ([CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) section 5B) |
| Expect | An investigation page explaining why it was opened, linked to the run and finding; the second press opens the same investigation. The template is listed as v1; applying it creates an ordinary action and a verification requirement, **not verified** |
| Defect if | A second investigation is created; applying a template verifies or closes anything |

### 8. Change detection and reassessment

| | |
|---|---|
| Do | As Priya: **Demo identity provider** (bottom of the navigation), **Publish revised identity export** (once only). Then **Assurance**, **Evidence**; then the original run: enter a reason and **Start reassessment** |
| Expect | Evidence shows `idp-export-PAR-2026-Q4` **v1** and **v2** (v1 still ENABLED, v2 DISABLED). The original run reads **stale** with a reason; its verdict, tests and signed review are unchanged. The new run is **current**: PA-03 passes, **PA-05** fails. The original run's comparison: verdict Not supported to Not supported (unchanged); PA-03 removed, PA-05 added; evidence v1 to v2 |
| Defect if | v1 changed or disappeared; the original run's verdict or review changed; the comparison is missing or shows internal tokens |

### 9. Investigation reopening (sandbox B)

| | |
|---|---|
| Do | **Start again** for a fresh sandbox. Follow the guided tour steps `hr` to `close` (optional segment A in [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md)): Hannah approves; Imran claims without disabling (verification fails); Imran disables arivera in the **Demo identity provider** and claims again (verified); Priya closes as "resolved, verified". Then step `recur`: as Imran, enable arivera again. Open the investigation. Then, as Alicia (auditor), **Verification**, filter to investigation outcomes, **Verify** the closure |
| Expect | Closing before verification is refused. After `recur`: a new finding linked to the earlier one; the investigation is **reopened by rule** (timeline entry "Reopened by rule"; the **Reopening history** card shows a violet "Automatically: ..." badge, not a person); the original "resolved, verified" closure is still listed in the outcome history; the owner has a notification; the closure's signature verifies **valid** |
| Defect if | The investigation stays closed; the earlier closure disappears or changes; its signature is invalid; the reopening is attributed to a person or to AI |

Manual reopen (also sandbox B, optional): on a closed investigation, **Reopen** needs a reason and keeps the closure.

### 10. Evidence and investigation exports

| | |
|---|---|
| Do | As **Alicia Moreno: Auditor**: **Investigations**, a closed investigation (Dana Whitfield's case), **Audit and export** tab: **Export PDF**, then **Export JSON** |
| Expect | A PDF downloads; the panel states its size, the **record content hash** and the SHA-256 of the PDF file; the JSON states the same record content hash. Evidence content downloads come from **Recorded evidence** (check 3) |
| Defect if | The two record hashes differ; the export fails for the auditor |

### 11. Custom roles and permission enforcement

The custom-role editor exists only for product sign-ins (section 3). In the demonstration check enforcement:

| | |
|---|---|
| Do | As Priya, look at **Audit**, **Integrations**, **AI settings** in the navigation; type `/audit` in the address bar. Switch to Alicia: open **Audit**. As Alicia, look for any button that changes something |
| Expect | For Priya those pages are marked unavailable ("an administrator or auditor") and `/audit` shows a "not permitted" panel. Alicia can read the audit chain and verify it, and can change nothing |
| Defect if | Priya can open the audit page; the auditor can change anything |

### 12. Tenant isolation

| | |
|---|---|
| Do | In sandbox A, open an investigation and copy its address. Open a **second browser profile** (or a private window), start its own sandbox, and paste that address |
| Expect | "Not found" (the other organisation's investigation does not exist for you). Same for an evidence content address |
| Defect if | Any content of the other sandbox appears |

### 13. AI explanations, citations and disclaimers

| | |
|---|---|
| Do | On the privileged access review run, **Explain this result (AI)** (allow up to a minute or two); open a citation and **Trace**; reload the page |
| Expect | A panel marked **AI-generated, explanatory only**; verified facts each cite an item of the run (T-numbered); interpretation is labelled not verified; Trace shows what was sent; after reload the verdict is still **Not supported**. The model is labelled as the deterministic test model |
| Defect if | Any uncited factual statement; the verdict, a test, evidence or a decision changes; the panel presents itself as a live AI model |

### 14. Audit history

| | |
|---|---|
| Do | As Alicia: **Audit**, **Verify the chain**; look for your own earlier actions (the review, the reassessment) |
| Expect | The chain verifies (valid, with the number of records checked); each action is attributed to the named person or a named system process; refused actions are recorded too |
| Defect if | The chain does not verify; an action you took is missing or attributed to someone else |

### 15. Monitoring and operational health

| | |
|---|---|
| Do | In Git Bash: `docker ps --filter "name=continuum-presenter"`; `curl --ssl-no-revoke --cacert ~/.continuum-presenter/caddy-local-root.crt https://localhost:8447/api/health` |
| Expect | console, API and PostgreSQL "Up ... (healthy)"; the proxy "Up" (it has no health check of its own); only the proxy publishes a port, on `127.0.0.1:8447`; the health call answers 200 with `{"status":"ok","revision":"final5"}`. `/actuator/health` through the proxy answers 404 (not exposed) |
| Defect if | The API or database publishes a host port; actuator endpoints answer through the proxy |

The automated monitor and fault test (`ops/monitoring/`) are operator tools; their results are in
[RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md). There is no notification channel.

## 3. Product sign-in checks (custom roles, organisations)

Only needed for check 11's editor and for invitations. Stop the presenter stack first (one stack at a time on this
host). Uses a separate project and volume; it never touches the preserved `continuum-hp` volume.

```
mkdir -p ~/.continuum-acceptance && chmod 700 ~/.continuum-acceptance
[ -f ~/.continuum-acceptance/product.env ] || ops/product/generate-product-keys.sh > ~/.continuum-acceptance/product.env
chmod 600 ~/.continuum-acceptance/product.env
HARDENED_HTTPS_PORT=8446 CONTINUUM_VERSION=final5 docker compose -p continuum-acceptance \
  --env-file ~/.continuum-acceptance/product.env \
  -f ops/product/docker-compose.product.yml -f ops/hardened/docker-compose.hardened.yml up -d --no-build
```

These commands were run on 2026-12-14: the stack became healthy in under a minute, the administrator account was
created, and the stack was then stopped. Nobody has signed in, so the authenticator enrolment is yours. The same `up -d`
command starts it again; the browser warns about the certificate as in section 1 (this stack has its own local CA).

Open **https://localhost:8446/login**. Account: `platform.admin@product.test`; password: the value of
`PRODUCT_ADMIN_PASSWORD` in `~/.continuum-acceptance/product.env` (read it locally; do not paste it anywhere). You need
an authenticator app (any TOTP app) for the first sign-in.

| Step | Expect | Defect if |
|---|---|---|
| Sign in with a wrong password | A uniform refusal message | The message says which part was wrong |
| Sign in correctly, enrol the authenticator, create an organisation | You become its owner | Sign-in possible without the authenticator |
| **Settings**, **Users and roles**: invite a member (any `@example.test` address); open the invitation link (shown on screen; no e-mail is sent) in a private window, set a name and password | The member joins with the invited role | The link works twice, or for another address |
| **Settings**, **Roles and permissions**: create a custom role (`custom_...`) by granting it one permission, with a reason; then try without a reason | Created with the reason recorded in the change history; refused without a reason. System and AI roles are not offered; your own administration permissions cannot be removed | A change is accepted without a reason; you can remove your own administration permissions; a system or AI role is editable |
| **Users and roles**, **Custom roles**: give the custom role to the member (with a reason); in the member's window open a page the role allows and one it does not | Allowed page opens; the other is refused by the server, not just hidden | The refused page's data loads |
| Create a second organisation (or a second account) and try the first organisation's addresses | Not found | Any data from the other organisation |

Stop with the same `docker compose ... stop` command (use `stop`, not `down -v`: no volume is ever deleted).

## 4. What cannot be checked manually here

These need external credentials or infrastructure that do not exist (₹0 budget). They are not claimed:

| Item | Why not |
|---|---|
| Live Microsoft Entra ID sync (AP3-R5b) and any scheduled sync (AP3-R5c, not implemented) | No authorised test tenant or credentials |
| Live AI provider answers and their quality (P5-AC-02) | No provider keys, no approved spend; the demonstration uses the deterministic stub |
| Real single sign-on, real e-mail delivery, an AWS KMS signer | Tested only against a local provider, capture mode and a fake |
| Hosted availability, publicly trusted TLS, disk encryption at rest, off-host backups (NFR-07, NFR-09 host part, NFR-13) | Nothing is hosted |
| Remote CI (AP3-CI) | No run has been observed |
| Render Free showcase | Prepared, not deployed; needs your account and approval |
| Independent security review, penetration test, usability sessions | Need other people |
| Second-person review of the traceability matrix (AP4-TRACE) and the formal review of ADR-029 | Need a second person / your formal review |
