# CONTINUUM full product: manual test guide

For the product owner, testing the **full product** at **https://localhost:8446** (project `continuum-acceptance`,
images `final5`). The presenter demo (port 8447) is not part of this guide.

Follow the [suggested order](#suggested-order): later tests use data created by earlier ones. Record every problem in
[MANUAL_ACCEPTANCE_BUG_REGISTER.md](MANUAL_ACCEPTANCE_BUG_REGISTER.md) and continue; bugs are fixed together later.

## How these expectations were established

- The steps and labels were read from the source code. **They have not been clicked through in a signed-in session of
  this running product.** If a label differs slightly but the function works, record it as Low.
- The verdicts in section E were checked by running the sample files through the real assurance engine, outside the
  product. No product data was touched.
- The results in A6, H2 and H4 were observed on the running stack on 2026-12-15.
- The running images do not contain the BUG-03 fix. That fix is tested after the rebuild.

## Before you start

**Rules for this phase.** Do not change the administrator's password or authenticator. Do not stop, restart or rebuild
anything. Use synthetic data only.

**Data marks.** Every test says whether it changes stored data. **No** = reading only. **Yes** = changes data, but can be
undone or is harmless. **Permanent** = cannot be removed in the product. Even reading and refused actions can add audit
entries; that is normal.

**What a test needs.** "Owner only" means the existing administrator is enough. "Extra users" means the invited accounts
below. Everything that needs external credentials or integrations is in [section I](#i-not-testable-in-this-installation).

**Accounts.** Create the last four in test B2. Use a separate browser profile for each, so sessions do not mix. (All
private windows of one browser share one session, so private windows serve only one extra account.)

| Short name | Role | Suggested address | Used for |
|---|---|---|---|
| **Owner** | existing administrator | existing | Organisation, users, roles, AI settings |
| **Analyst** | Risk analyst | `analyst@example.test` | Imports, evidence, assurance runs, investigations |
| **Investigator** | Investigator | `investigator@example.test` | Doing and claiming actions |
| **Manager** | GRC manager | `manager@example.test` | Approvals, reviews, attestation, risk decisions |
| **Auditor** | Auditor | `auditor@example.test` | Reading, audit trail, exports |

**The Owner cannot upload, import, run assurance or open investigations.** That is designed separation of duties, not a
bug. Buttons may be visible to a role that may not use them; the server must refuse. A visible button is not a bug. An
accepted forbidden action is.

**Sample files** are in [acceptance-samples/](acceptance-samples/). All are synthetic.

---

## A. Authentication

### A1. Sign-in and MFA
- **Go to:** `https://localhost:8446/login`
- **Account:** Owner only
- **Do:** Sign in once with a wrong password. Then use the correct one, enter one wrong code, then the right code.
- **Expect:** The wrong password gives a general refusal that does not say which part was wrong. The password alone does
  not open the product. The wrong code is refused; the right code lets you in.
- **Bug if:** You get in without a code; the message reveals whether the account exists.
- **Changes data:** No. Do not repeat wrong attempts: 10 in 15 minutes locks the account.

### A2. Session persistence
- **Go to:** Dashboard
- **Account:** Owner only
- **Do:** Reload. Open `https://localhost:8446/findings` in a new tab.
- **Expect:** You stay signed in to the same organisation. A session ends after 30 minutes without use, and after 12
  hours in any case.
- **Bug if:** A reload signs you out; you are still signed in after more than 30 idle minutes with all tabs closed.
- **Changes data:** No

### A3. Sessions list and revocation
- **Go to:** Settings → Security and signing → "Your sessions"
- **Account:** Owner only, signed in from two browser profiles
- **Do:** In the first, revoke the session of the second. Wait 15 seconds, then use the second.
- **Expect:** The second must sign in again. The first keeps working.
- **Bug if:** The revoked session still loads data after 15 seconds.
- **Changes data:** Yes (ends one session)

### A4. Optional authenticator for an invited person
- **Go to:** Settings → Security and signing → "Two-step verification" → **Set up an authenticator**
- **Account:** Auditor (extra users). **Never do this with the Owner.**
- **Do:** Enrol an authenticator. Sign out and in again. Afterwards remove it with that account's password.
- **Expect:** After enrolling, the code is required at sign-in. After removal, it is not.
- **Bug if:** An enrolled account can sign in without the code.
- **Changes data:** Yes (reversible)
- **Note:** Invited people are not required to use an authenticator; only the administrator is. See BUG-06.

### A5. Sign-out
- **Go to:** Sign-out icon, top right
- **Account:** Owner only
- **Do:** Sign out, press the browser's Back button, reload.
- **Expect:** The sign-in page.
- **Bug if:** Organisation data loads after the reload.
- **Changes data:** No

### A6. Unauthorized access
- **Go to:** In a browser profile that is not signed in: `/dashboard`, `/audit`, `/api/backend/api/v1/investigations`
- **Account:** None
- **Do:** Open each address.
- **Expect:** The pages redirect to `/login`. The API address answers `NOT_SIGNED_IN` (401).
- **Bug if:** Any data appears. Already known: `/api/auth/session` answers 400 (BUG-02), `/demo` shows a page (BUG-01).
- **Changes data:** No

---

## B. Organisation management

### B1. Organisation settings
- **Go to:** Settings → Organisation
- **Account:** Owner only
- **Do:** Add a description, press **Save**, reload.
- **Expect:** The description is kept. The identifier is shown but cannot be edited. "Access history" lists events.
- **Bug if:** The change is lost; the identifier can be changed.
- **Changes data:** Yes

### B2. Invitations and acceptance
- **Go to:** Settings → Users and roles → "Invite a person"
- **Account:** Owner only (this creates the extra users)
- **Do:** Invite the four accounts above. Copy each link from the screen and open it in that person's browser profile.
  Complete the form. Then open one used link again.
- **Expect:** Each person joins with the invited role. "Owner" is not offered. The used link is refused. No e-mail is
  sent; showing the link on screen is correct here.
- **Bug if:** A link works twice; a person gets another role; no link is shown.
- **Changes data:** Yes. Keep these accounts for the whole guide.

### B3. Revoke an invitation
- **Go to:** Settings → Users and roles → "Invitations"
- **Account:** Owner only
- **Do:** Invite `unused@example.test`, copy the link, press **Revoke**, open the link.
- **Expect:** The link is refused.
- **Bug if:** It can still be accepted.
- **Changes data:** Yes

### B4. Suspend and reactivate a member
- **Go to:** Settings → Users and roles → "Members"
- **Account:** Owner, with the Auditor signed in elsewhere (extra users)
- **Do:** Suspend the Auditor. Reload the Auditor's window. Then reactivate.
- **Expect:** The suspended person loses access at once and regains it after reactivation, possibly after a new sign-in.
- **Bug if:** A suspended person still reads data.
- **Changes data:** Yes (reversible)

### B5. Create a custom role
- **Go to:** Settings → Roles and permissions → "Change a permission"
- **Account:** Owner only
- **Do:** Grant the action `audit.read` to a new custom role named `custom_audit_reader`. Try without a reason, then
  with one.
- **Expect:** It cannot be submitted without a reason. With one, the role appears and "Change history" shows the change.
- **Bug if:** It is accepted without a reason; AI or system roles can be edited.
- **Changes data:** **Permanent** (the history entry stays)

### B6. Permission enforcement with the custom role
- **Go to:** Settings → Users and roles → **Custom roles** on the Investigator's row
- **Account:** Owner and Investigator (extra users)
- **Do:** As Investigator open `/audit`. As Owner assign `custom_audit_reader`, with a reason. As Investigator open
  `/audit` again, then `/ai-settings`. As Owner remove the role again.
- **Expect:** `/audit` is refused before, opens after, and is refused again once the role is removed. `/ai-settings`
  stays refused.
- **Bug if:** Access does not follow the role, or the role opens more than its one permission.
- **Changes data:** Yes (reversible; the history stays)

### B7. Forbidden actions are refused by the server
- **Go to:** Assurance → **Upload evidence**
- **Account:** Owner, then Auditor (extra users)
- **Do:** Fill in the form and press **Store evidence** as each of them.
- **Expect:** Both are refused with a clear message. Nothing appears on the Evidence tab.
- **Bug if:** The evidence is stored, or the message is misleading.
- **Changes data:** No, if refused

### B8. Second organisation and isolation (optional, do it last)
- **Go to:** The switch-organisation icon in the header → create an organisation
- **Account:** Owner only
- **Do:** First copy the addresses of an investigation, an assurance run and a memory entity. Create "Isolation Test",
  identifier `isolation-test`. Inside it, open those addresses and look at every list.
- **Expect:** Each address says "Not found". All lists are empty. Switching back shows the original data.
- **Bug if:** Any name, number or record of the first organisation appears in the second.
- **Changes data:** **Permanent.** An organisation cannot be deleted. Skip this test if you do not want a second one.
- **Known:** If "cannot be reached" appears (BUG-03), **do not press Create again**. Refresh and look for the new
  organisation. Note the exact time and how long it took.

---

## C. Organisational memory

### C1. Create facts by import
- **Go to:** Memory → import card
- **Account:** Analyst (extra users)
- **Do:** Choose `memory-v1.csv`, press **Check the file**, then **Import**. Note the time: this is **T1**. Open CTL-1
  from the result table and keep its address.
- **Expect:** The check writes nothing. The import creates four entities. CTL-1 says "…within one day" and is linked to
  its policy and its risk.
- **Bug if:** The check creates data; facts or relationships are missing.
- **Changes data:** **Permanent.** There is no form for a single fact; importing is the way in.

### C2. Provenance
- **Go to:** CTL-1's page → click a fact
- **Account:** Analyst
- **Do:** Read the fact's origin.
- **Expect:** Source file and row, who asserted it, since when it is valid, when it was recorded, and its evidence. It is
  labelled asserted, not verified.
- **Bug if:** The source or a time is missing; an imported fact is shown as verified.
- **Changes data:** No

### C3. Repeat, update and history
- **Go to:** Memory → import card
- **Account:** Analyst
- **Do:** Import `memory-v1.csv` again. At least three minutes after T1, import `memory-v2.csv`, where only CTL-1's
  description differs. Open CTL-1.
- **Expect:** The repeat changes nothing. After version 2 the text is "…within four hours" and the old text is under
  "Superseded".
- **Bug if:** The repeat creates duplicates; the old text is gone; other facts change.
- **Changes data:** **Permanent**

### C4. Bitemporal views
- **Go to:** CTL-1's page → **Now**, **As it was**, **As we knew it**
- **Account:** Analyst
- **Do:** For **As we knew it** and then **As it was**, enter a time between T1 and the second import and press **Show**.
  Repeat with a time before T1. Return to **Now**.
- **Expect:** Between the imports both views show "…within one day". Before T1 there are no facts. **Now** shows
  "…within four hours". Both historical views agree because this import does not backdate anything.
- **Bug if:** An earlier time shows the new text; times are off by your time zone.
- **Changes data:** No

### C5. A bad file is refused as a whole
- **Go to:** Memory → import card
- **Account:** Analyst
- **Do:** Choose `memory-bad.csv` (one good row, one bad), press **Check the file**, then try **Import**.
- **Expect:** Refused, naming row `BAD-1`. The good row is not imported either.
- **Bug if:** The good row is imported; the message does not name the row.
- **Changes data:** No

Staleness is tested in E6. The **Outdated** page is expected to stay empty here (section I).

---

## D. Evidence

### D1. Upload
- **Go to:** Assurance → **Upload evidence**
- **Account:** Analyst (extra users)
- **Do:** Reference `signoff-acceptance`, source system `synthetic-grc`, file `signoff-v1.txt`, **Store evidence**. On the
  Evidence tab press **View content**.
- **Expect:** Version 1 is listed. The text is readable and the viewer says the hash was re-verified before opening.
- **Bug if:** The content differs from the file; no hash is shown.
- **Changes data:** **Permanent**

### D2. Versioning and preservation
- **Go to:** Assurance → **Upload evidence**
- **Account:** Analyst
- **Do:** Upload `signoff-v2.txt` with the **same** reference. View both versions.
- **Expect:** Version 2 is added and version 1 still shows its original text. There is no edit or delete control.
- **Bug if:** Version 1 is overwritten or missing.
- **Changes data:** **Permanent**

### D3. Independent hash check
- **Go to:** Recorded evidence
- **Account:** Analyst
- **Do:** Find the imported `memory-v1.csv` and press **Download**. In PowerShell run
  `Get-FileHash "<file>" -Algorithm SHA256` on the download and on your original. Also verify its signature on the page.
- **Expect:** Both hashes equal the one on screen. The signature is valid.
- **Bug if:** Any hash differs; the signature is still not valid after a minute.
- **Changes data:** No

### D4. Access restriction
- **Go to:** Assurance → Evidence tab → **View content**
- **Account:** Owner, then Auditor (extra users)
- **Do:** Open version 1 as each of them.
- **Expect:** The Owner sees the list but is refused the content. The Auditor can read it.
- **Bug if:** The Owner can read the content; the Auditor cannot.
- **Changes data:** No

---

## E. Independent assurance

**Order matters:** a newer import makes earlier runs stale. Enter **2026-12-14** as "Data as of" unless a test says
otherwise.

### E1. Not supported: the assessment missed a leaver
- **Go to:** Assurance
- **Account:** Analyst (extra users). Needs D1.
- **Do:**
  1. **Import population**: HR export, reference `acc-hr`, source `synthetic-hris`, file `hr-1.csv`.
  2. **Import population**: Identity export, reference `acc-idp`, source `synthetic-idp`, file
     `identity-leaver-enabled.csv`.
  3. **Submit assessment**: replace the example with the content of `assessment-A-leaver.json`.
  4. **Run assurance**: ACC-PAR-A with these two populations, **Run tests**. Keep the address: this is **run A**.
- **Expect:** The assessment is labelled "Asserted · not verified", although it says PASSED. The verdict is **Not
  supported**. Test PA-03 fails and one critical finding names `ops-e1003`. The claim about leavers is contradicted.
- **Bug if:** Any other verdict; the finding does not name its source data; PASSED is shown as verified.
- **Changes data:** **Permanent**

### E2. Human review and signed decision
- **Go to:** Run A → "Human review"
- **Account:** Analyst, then Manager (extra users)
- **Do:** As Analyst try to record **Accept**. As Manager choose **Reject**: first without a reason, then with one. Press
  **Verify** beside the review's signature.
- **Expect:** The Analyst is refused. The Manager must give a reason. The review shows person, time, reason and, after
  some seconds, a valid signature. The verdict stays **Not supported**.
- **Bug if:** The submitter can review; the review changes the verdict; the signature never becomes valid.
- **Changes data:** **Permanent** (signed)

### E3. Replay
- **Go to:** Run A → "Replay"
- **Account:** Manager (extra users)
- **Do:** Start the replay.
- **Expect:** **Equivalent**. Run A is unchanged.
- **Bug if:** It says different or unavailable.
- **Changes data:** Yes (a replay record)

### E4. Supported
- **Go to:** Assurance
- **Account:** Analyst (extra users)
- **Do:** Import `identity-leaver-disabled.csv` (Identity, reference `acc-idp-2`, source `synthetic-idp`). Submit
  `assessment-B-clean.json`. Run ACC-PAR-B with the `acc-hr` population and the new identity population.
- **Expect:** **Supported**, no findings, and still "Not yet reviewed".
- **Bug if:** Any other verdict; it counts as reviewed without a person.
- **Changes data:** **Permanent**

### E5. Inconclusive
- **Go to:** Assurance
- **Account:** Analyst (extra users)
- **Do:** Import `hr-1.csv` again (HR, reference `acc-hr-old`), "Data as of" **2026-09-01**. Run ACC-PAR-B with it and the
  same identity population as in E4.
- **Expect:** **Inconclusive**: the HR data is more than 35 days away from the assessment date. It does not say that the
  control failed.
- **Bug if:** The verdict is Supported or Not supported.
- **Changes data:** **Permanent**

### E6. Change detection, staleness and reassessment
- **Go to:** Run A → "Currency and reassessment"
- **Account:** Analyst (extra users)
- **Do:** Read the state. Import `hr-2.csv` (HR, reference `acc-hr-2`). Reload run A, enter a reason, press **Start
  reassessment**.
- **Expect:** Run A is **stale** and names the newer snapshots (already after E4). The new run uses the newest data: PA-03
  now passes, but PA-05 fails because the assessment counted three accounts, so it is still **Not supported**. Run A
  keeps its verdict and signed review, and shows a comparison.
- **Bug if:** Run A's result changes; no reason is shown; a reassessment starts by itself.
- **Changes data:** **Permanent**

### E7. Second control: access recertification
- **Go to:** Assurance
- **Account:** Analyst (extra users)
- **Do:** Import `identity-recertification.csv` (Identity, reference `acc-idp-uar`) and `decisions.csv` (Reviewer
  decisions, reference `acc-dec`). Submit `assessment-C-recertification.json`. Run it with the `acc-hr` population and
  the two new ones.
- **Expect:** **Not supported**. Test AR-06 fails and the finding names `acct-e1003`, a leaver whose access was certified.
- **Bug if:** Any other verdict; the leaver is not named.
- **Changes data:** **Permanent**

### E8. Signed decision records
- **Go to:** Decision records, then Verification
- **Account:** Auditor (extra users)
- **Do:** Replay one decision record. Verify one signed record.
- **Expect:** **Intact**, and a valid signature. If Decision records is empty, return after F2.
- **Bug if:** It says altered; the signature is invalid.
- **Changes data:** No

---

## F. Investigations

### F1. Create, and use a template
- **Go to:** Investigations → **Templates** → **Define a template**; then Investigations → **New investigation**
- **Account:** Analyst (extra users)
- **Do:** Define "Leaver access removal" with one action of **High** impact, verified by "An independent person". Create
  the investigation "Leaver still has access" and press **Start investigating**. On "Actions and claims" apply the
  template, with the Investigator as assignee.
- **Expect:** One action and one verification requirement appear, not verified. The High action waits for approval.
- **Bug if:** The template verifies, approves or closes anything.
- **Changes data:** **Permanent** (investigations are closed, never deleted)

### F2. Approve, act, verify, close
- **Go to:** The F1 investigation, and Approvals
- **Account:** Analyst, Manager, Investigator (extra users)
- **Do:**
  1. Analyst: try to close it as "resolved verified" now.
  2. Analyst: try to approve the action. Then Manager: approve it on Approvals.
  3. Investigator: **Start work**, then **Claim it is done**.
  4. Investigator: try to attest it on "Verification". Then Manager: attest it, adding evidence of the Manager's own (a
     title and where it is kept are enough).
  5. Analyst: close it as "resolved verified".
- **Expect:** The early closure, the Analyst's approval and the Investigator's attestation are refused. The claim stays
  "asserted, not verified" until the Manager attests. Then closing works.
- **Bug if:** Any of those three is accepted; a claim alone counts as verification.
- **Changes data:** **Permanent** (includes signed decisions)

### F3. Investigate an assurance finding
- **Go to:** Run A → Findings → **Investigate**
- **Account:** Analyst (extra users)
- **Do:** Press it, go back, press it again.
- **Expect:** An investigation linked to the run and the finding. The second press opens the same one.
- **Bug if:** A second investigation is created.
- **Changes data:** **Permanent**

### F4. Automatic reopening when a risk acceptance expires
- **Go to:** A new investigation "Expiry test" → Outcome → **Propose accepting the risk**
- **Account:** Analyst and Manager (extra users)
- **Do:** Press **Start investigating**, then propose with "Accepted until" about 10 minutes ahead. As Manager approve it
  on Approvals **before** that time. Reload a few minutes after that time.
- **Expect:** It first closes as risk accepted. After the time it is open again, reopened by rule and not by a person. The
  earlier outcome stays in the history. The Analyst gets a notification (bell).
- **Bug if:** It is still closed 5 minutes after the time; a person is named as having reopened it; history is lost.
- **Changes data:** **Permanent**
- The two other automatic rules need a connected source (section I).

### F5. Manual reopening
- **Go to:** The F2 investigation → Outcome → **Reopen**
- **Account:** Analyst (extra users)
- **Do:** Try without a reason, then with one.
- **Expect:** A reason is required. The first closure stays in the outcome history.
- **Bug if:** It reopens without a reason; the closure disappears.
- **Changes data:** **Permanent** (the history stays)

### F6. PDF and JSON exports
- **Go to:** The F2 investigation → "Audit and export"
- **Account:** Auditor, then Analyst (extra users)
- **Do:** As Auditor export the PDF and then the JSON. As Analyst try the same.
- **Expect:** Both files download and state the same **record content hash**. The Analyst is refused.
- **Bug if:** The hashes differ although nothing changed in between; a file cannot be opened; the Analyst can export.
- **Changes data:** No (audit entries only)

### F7. Audit history
- **Go to:** Audit → **Verify the chain**; then the Timeline tab of the F2 investigation
- **Account:** Auditor (extra users)
- **Do:** Verify, then look for your own earlier actions.
- **Expect:** The chain is valid. Actions are listed under the right people, including refused ones. The timeline is in
  order.
- **Bug if:** The chain is invalid; an action is missing or under the wrong person.
- **Changes data:** No

---

## G. AI

This installation uses a **deterministic test model** (`stub-a`), not a live AI service. You can test labels, citations
and limits, but not the quality of real AI answers.

### G1. AI is off until enabled
- **Go to:** AI settings; then run A
- **Account:** Owner for the settings, Analyst for the request (extra users)
- **Do:** As Owner, look only. As Analyst press **Explain this result (AI)**.
- **Expect:** AI settings show "the built-in default" with AI off. No explanation is produced; the request is shown as
  skipped. Everything else works.
- **Bug if:** An explanation appears; the page breaks.
- **Changes data:** Yes (a skipped request is recorded)

### G2. Enable the test model
- **Go to:** AI settings
- **Account:** Owner only
- **Do:** Tick "AI enrichment on for this tenant" and the provider `stub`. Set the primary model of the assurance
  explanation to `stub-a`. Press **Save policy** and reload.
- **Expect:** It is saved as a new version and still set after the reload.
- **Bug if:** It is not kept.
- **Changes data:** Yes (AI can be switched off again; the versions stay)

### G3. Explanation, citations and labels
- **Go to:** Run A → **Explain this result (AI)**
- **Account:** Analyst (extra users)
- **Do:** Note run A's verdict, result hash and review first. Request the explanation, wait up to two minutes, open a
  citation, then **Trace**.
- **Expect:** "AI-generated, explanatory only". Verified facts each cite an item of the run. Interpretation is marked not
  verified. Suggestions are left to a person.
- **Bug if:** A stated fact has no citation; a label is missing; it is presented as a live AI service.
- **Changes data:** Yes (stored separately from the verdict)

### G4. AI cannot change the verdict
- **Go to:** Run A
- **Account:** Manager (extra users)
- **Do:** Reload, compare with your notes from G3, then replay the run.
- **Expect:** Verdict, result hash and review are identical. The replay is **Equivalent**. No control applies an AI result
  to a verdict.
- **Bug if:** Any of them changed.
- **Changes data:** Yes (a replay record)

---

## H. Operations and security

H1, H2 and H4 use Git Bash. Paste this once in the window you use; it only reads:

```bash
CA="$(cygpath -m ~/.continuum-acceptance/caddy-local-root.crt)"
get() { MSYS_NO_PATHCONV=1 curl -s --ssl-no-revoke --cacert "$CA" "$@"; echo; }
```

### H1. Health and monitoring
- **Go to:** Git Bash
- **Account:** None
- **Do:** `docker ps --filter name=continuum-acceptance`, then `get https://localhost:8446/api/health`
- **Expect:** Console, API and PostgreSQL are "healthy"; the proxy is "Up" (it has no health check). Only the proxy
  publishes a port, on `127.0.0.1:8446`. The health address answers status ok.
- **Bug if:** Something is unhealthy or restarting; the API or database publishes a port.
- **Changes data:** No
- **Note:** The product has no monitoring page. Monitoring is an operator script (`ops/monitoring/`) that sends no
  notifications.

### H2. Internal addresses are hidden
- **Go to:** Git Bash
- **Account:** None
- **Do:** `get -o NUL -w "%{http_code}" https://localhost:8446/actuator/health`, then the same with `/v3/api-docs`
- **Expect:** 404 for both.
- **Bug if:** Either answers 200.
- **Changes data:** No

### H3. API authorization
- **Go to:** Any product page, F12 → Console
- **Account:** Auditor (extra users)
- **Do:** Paste this. It tries to create an investigation with, then without, the console's protection header:
  ```js
  for (const h of [{"X-Continuum-Console":"1"}, {}]) {
    const r = await fetch("/api/backend/api/v1/investigations", {method:"POST",
      headers:{"Content-Type":"application/json",...h}, body:JSON.stringify({title:"must be refused"})});
    console.log(r.status, (await r.json()).code);
  }
  ```
- **Expect:** 403 both times, the second with `CSRF_HEADER_MISSING`. No such investigation exists afterwards.
- **Bug if:** Either answers 200 or 201.
- **Changes data:** No, if refused

### H4. Security headers
- **Go to:** Git Bash
- **Account:** None
- **Do:** `get -D - -o NUL https://localhost:8446/login`
- **Expect:** `Content-Security-Policy`, `Strict-Transport-Security`, `X-Frame-Options: DENY`,
  `X-Content-Type-Options: nosniff`, `Referrer-Policy` and `Permissions-Policy`. No `Server` or `X-Powered-By`.
- **Bug if:** One is missing; a software name or version is shown.
- **Changes data:** No

**Tenant isolation** is test B8. If you skip B8, isolation is covered only by the automated tests.

---

## I. Not testable in this installation

Do not record these as bugs.

| Feature | What it needs |
|---|---|
| Rule findings (Findings page), Outdated conclusions | A connected source system and active rules |
| Connector read-back, periodic checks, reopening by drift or recurrence | A connected source system |
| Webhooks | A receiving system; API only, no page |
| Live Microsoft Entra ID import | An Entra test tenant and credentials. *Scheduled* synchronization is not built; decision AP3-R5c is open |
| Single sign-on | An identity provider |
| E-mail, password reset, self-registration | A mail service; not available here |
| Real AI answers | A provider key; none is used (₹0 budget) |
| Cloud key management, hosting, public certificate, remote CI | External services |

## Suggested order

A1 A2 A3 A5 A6 → B1 B2 B3 B4 B5 B6 B7 → A4 → C1 to C5 → D1 to D4 → **E1 E2 E3 F3 E4** E5 E6 E7 → F1 F2 F4 F6 F7 F5 →
E8 → G1 to G4 → H1 to H4 → B8 (optional)

## Progress

Write Pass, Fail with the bug ID, or Skipped.

| Test | Result | Test | Result | Test | Result | Test | Result |
|---|---|---|---|---|---|---|---|
| A1 | | B5 | | D3 | | F3 | |
| A2 | | B6 | | D4 | | F4 | |
| A3 | | B7 | | E1 | | F5 | |
| A4 | | B8 | | E2 | | F6 | |
| A5 | | C1 | | E3 | | F7 | |
| A6 | | C2 | | E4 | | G1 | |
| B1 | | C3 | | E5 | | G2 | |
| B2 | | C4 | | E6 | | G3 | |
| B3 | | C5 | | E7 | | G4 | |
| B4 | | D1 | | E8 | | H1 | |
| H2 | | D2 | | F1 | | H3 | |
| H4 | | | | F2 | | | |
