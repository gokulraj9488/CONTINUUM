# CONTINUUM user guide

For the people who use the console: security analysts, IAM administrators, independent verifiers, approvers, risk acceptors, auditors and tenant administrators. It explains what each page is for, what each role can and cannot do, and the ideas you need in order to read the screens correctly.

**Status of the product, stated plainly.** This guide describes the console as it exists in the repository. It has been verified on one developer machine with synthetic data only. No CI run has been observed, nothing is hosted, live AI providers, Microsoft Entra and single sign-on (SSO) have not been exercised against real services, and no independent security review has been done. Do not treat this guide, or the product, as production-ready. The evidence behind each feature is in [AP_4_REQUIREMENTS_TRACEABILITY.md](AP_4_REQUIREMENTS_TRACEABILITY.md); a catalogue of every feature is in [FEATURE_CATALOG.md](FEATURE_CATALOG.md).

All names, accounts and organisations in the demonstration (for example "Northwind Assurance") are synthetic.

## 1. The ideas you need first

**A claim is not verified evidence.** When someone says "I disabled the account", CONTINUUM records that as a claim (basis ASSERTED). A claim changes nothing in organisational memory. It becomes verified only when something independent of the claimant confirms it: the system reading the source system back, or a different person attesting with evidence. People can only record asserted facts; observed facts come from connected source systems. The same applies to assessments imported for assurance: they are claims by their producer until a run has tested them.

**Verification must be independent of the claimant.** The person who claimed an action was done can never verify it, under any independence rule. Where a requirement says "the verifier is not the claimant", evidence registered by the claimant is refused too. "Two different people must attest" (attestation methods only) needs two people. Neither can be the claimant. The first person's VERIFIED attestation shows as inconclusive, awaiting a second person, and changes nothing. A second, different person must also attest VERIFIED before it counts. A FAILED attestation counts at once. "No independence rule" is allowed only for low-impact actions.

**A high-impact action needs an approver who is not the requester.** Actions marked High or Critical create an approval request and the investigation waits in "Awaiting approval". The requester cannot approve their own request. The owner of an investigation cannot record a risk acceptance for it. Each decision quotes the fingerprint (SHA-256) of the decision package shown to the approver; if the package differs, the decision is refused. A decision needs a written justification.

**"Resolved, verified" needs every required verification.** The system refuses this closure unless the investigation is in state Verified, no action is still open, at least one requirement exists, and every required requirement has been verified since the last reopening. The other closures (false positive, duplicate, superseded, not applicable, risk accepted) are allowed without verification and are counted on the dashboard as "closed without verification".

**AI explanations are advisory.** Every AI statement either cites a recorded fact or evidence item, or is labelled a hypothesis. AI never changes a finding's severity or assessment, a verdict, an approval or a closure; it cannot act at all. Severity and assessment come from deterministic rules. A person decides. If AI is switched off or unavailable, findings, investigations and assurance work as before.

**Evidence is immutable and versioned.** Nothing is overwritten. A correction supersedes an earlier fact and both stay readable. Evidence is stored with a SHA-256 fingerprint; assessments, populations and evidence in assurance are new versions, never edits. Closures stay in an investigation's history even when it is reopened. The one authorised exception to "never deleted" is controlled erasure of personal data, which has no console screen.

**Every change is audited.** Every command is recorded once, including the ones the system refused, in a hash-chained audit log. Downloads of kept evidence are audited too; plain reads, including the JSON and PDF exports of an investigation, are not ([SECURITY_AND_TRUST_FINAL.md](SECURITY_AND_TRUST_FINAL.md) section 3). Many records are also signed. A valid signature shows that a record has not changed since it was signed and which key signed it; it does not show that the record is correct.

## 2. Roles and what they can do

### 2.1 How roles work

Permissions come from policy roles. Product sign-ins give people one of six product roles, each a bundle of policy roles (Users and roles page). The bundles are the least-privilege defaults. A tenant administrator can change what a role may do, or create custom roles, on Settings → Roles and permissions (section 3.16). The demonstration lets you act as a predefined person, each holding one or more policy roles.

| Product role | Policy roles it holds |
|---|---|
| Organisation owner | tenant administrator, integration administrator, privacy administrator, approver, risk acceptor |
| Organisation administrator | tenant administrator, integration administrator |
| GRC manager | analyst, approver, risk acceptor, verifier |
| Risk analyst | analyst |
| Investigator | analyst, action owner, verifier |
| Auditor (read-only) | auditor |

Demonstration people: Priya Raman (security analyst), Imran Qureshi (IAM administrator, the action owner), Mei Tanaka (independent verifier), Hannah Brooks (approver), Daniel Okafor (risk acceptor), Alicia Moreno (auditor), a tenant administrator, Peter Nolan (analyst, approver and risk acceptor together) and Olivia Grant (IAM administrator and verifier together). Holding several roles never removes a separation-of-duty rule: Peter Nolan still cannot approve his own request.

The sidebar greys out three pages your role cannot open (Integrations, Audit, AI settings) and says who they need. That is a convenience only. The system decides on every action and shows its refusal on screen with a code. A refusal is not a fault.

### 2.2 What each role can and cannot do

| Task | Analyst | IAM admin (action owner) | Verifier | Approver | Risk acceptor | Auditor | Tenant admin |
|---|---|---|---|---|---|---|---|
| Read findings | Yes | No | No | No | No | Yes | Yes |
| Read investigations, timeline, approvals | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Open an investigation from a finding | Yes | No | No | No | No | No | No |
| Open an investigation without a finding; link a finding | Yes | No | No | No | No | No | No |
| Change owner, scope, hypothesis; start; close; reopen | Yes | No | No | No | No | No | No |
| Request an action; define verification; apply a template | Yes | No | No | No | No | No | No |
| Start work on an action | Yes | Yes | No | No | No | No | No |
| Claim an action is done (the assignee only) | No | Yes | No | No | No | No | No |
| Run a read-back verification | Yes | No | No | No | No | No | No |
| Record an attestation | No | No | Yes | No | No | No | No |
| Request an exception, propose a risk acceptance | Yes | No | No | No | No | No | No |
| Decide an action or exception approval | No | No | No | Yes | No | No | No |
| Decide a risk acceptance | No | No | No | No | Yes | No | No |
| Define, version or retire a template | Yes | No | No | No | No | No | Yes |
| Read templates | Yes | No | No | No | No | Yes | Yes |
| Export the investigation record (JSON, PDF) | No | No | No | No | No | Yes | No |
| Audit page, verify the chain | No | No | No | No | No | Yes | Yes |
| Read memory (entities, facts, outdated conclusions) | Yes | No | No | No | No | Yes | Yes |
| Write memory (GRC import, register evidence) | Yes | Evidence only | Evidence only | No | No | No | No |
| Read recorded evidence | Yes | Yes | Yes | No | No | Yes | Yes |
| Assurance: upload evidence, import populations, submit, run | Yes | No | No | No | No | No | No |
| Assurance: record a human review | No | No | No | Yes | No | No | No |
| Assurance: read runs, replay | Yes | No | No | Yes | No | Yes | Read only |
| Integrations page, connector health tile | No | No | No | No | No | Yes | Yes |
| Re-run a rule on stored evaluations | Yes | No | No | No | No | No | Yes |
| Request or rate AI analysis | Yes | No | No | No | No | No | No |
| Read AI settings; change them | No | No | No | No | No | Read | Read and change |
| Users and roles, organisation profile | Read | No | No | No | No | Read | Read and change |

Notes on the table.
- "Tenant admin" here is the policy role. Under the default policy it is administration and read access only: it cannot write memory, open or close investigations, or approve anything, which is deliberate separation of duties. An organisation can change its own policy (Settings, Roles and permissions); every change needs a reason and is recorded, and the separation-of-duty rules (for example, an approver cannot approve their own request) are enforced in code whatever the policy says.
- An action can only be claimed by its assignee, and only a person holding the action-owner role can claim. If you assign an action to someone who is only an analyst, they cannot claim it.
- The integration administrator also manages connector credentials and the live Entra source, and reads raw events. The privacy administrator is the only role that can erase personal data or purge or hold stored assurance evidence; the console has no screen for those, only the API. Neither is in the demonstration.
- The approver can read and verify signatures and decision records, read assurance runs, replay them and record the human review. The risk acceptor can only read investigations, read decision records and decide risk acceptances.
- Where a role is not allowed, the page may still open and then show an error panel or "n/a" where it could not read the data.

## 3. Page by page

### 3.1 Dashboard

What needs attention in your organisation. Everything is read with your own rights; where your role cannot read something the tile says "n/a" and why.

First row: Open investigations; Pending approvals; Verification needs attention (failed plus inconclusive); Findings not yet investigated.

Second row:
- **Closed without verification.** Closed investigations whose outcome is not "resolved, verified": risk accepted, false positive, duplicate, not applicable (and superseded).
- **Actions past their due date.** Actions in open investigations with a due date in the past that are not yet verified or withdrawn. This is the only service-level measure; there is no separate configuration.
- **Outdated conclusions.** Conclusions that relied on a fact since superseded. Shows "n/a" for a role that cannot read conclusions.
- **Connector health.** Active sources out of all sources, and how many recent events were rejected. Only administrators and auditors can see it; others see "n/a".

Below the tiles: pending approvals, verification status of open requirements, investigations by state, and the finding queue.

### 3.2 Findings

The findings the rules produced. **Take one up** with "Open investigation". A finding belongs to at most one investigation; asking again opens the existing one. Expand a row to see the affected entities, the assessment history and what is not known.

A finding's own page shows, under "What the rule found": affected entities, the relationship path (why), supporting facts and evidence counts, what is not known, whether each input was fresh or stale, and every version. It says severity and assessment come from the rule, never from AI. Below it, clearly labelled, is the AI panel (section 3.12). Who can: analysts, tenant administrators and auditors read findings; only an analyst opens an investigation.

### 3.3 Investigations (list)

All investigations with priority, state and owner; filter by state. "Templates" opens section 3.5. "New investigation" opens one without a finding (title required; hypothesis and priority optional); the Overview tab's "Link a finding" adds findings later. Otherwise an investigation starts from a finding (the finding page or the findings list), or from an assurance finding (section 3.11). Whoever opens it owns it unless they choose otherwise through the API.

### 3.4 An investigation

Header: title, state, priority, outcome, owner. A lifecycle bar ticks a state only if it was really passed through. States: Open, Investigating, Awaiting approval, Awaiting action, Action claimed, Awaiting verification, Verified, Closed. The date box ("View the investigation as it was at") shows the state, actions and verification recorded at or before a moment, read-only. "Start investigating" moves Open to Investigating.

**Overview.** Owner, scope, hypothesis and linked finding. "Change owner or hypothesis" saves a new version; earlier versions stay. Under it, AI scope suggestions (you add an entity to the scope yourself) and the AI consequence analysis.

**Actions and claims.**
1. "Request an action": what must be done, who does it, "Done when" (required, the condition a verifier will check), impact, optional due date. Allowed while Investigating or Awaiting action. High and Critical create an approval request and move the investigation to Awaiting approval.
2. "Apply a template" (section 3.5).
3. The assignee uses "Start work", then "Claim it is done" with a statement and optional evidence references. A claim needs at least one verification requirement covering the action, and the investigation must be Awaiting action. The claim is shown as "asserted, not verified".
4. "Withdraw" needs a reason, works only before the action is claimed, and is for the investigation's owner, or an approver who can also update actions.
5. "Show claim statements (auditors)" loads the claim text from the export, so it works only for people allowed to export.

**Verification.** "Define a verification requirement" chooses the action; the method (read the source system back, independent attestation by a person, document evidence); the independence rule; and for read-back, the account, the source system key and the account's reference at the source (the predicate is that the account is reported disabled).

*When to check.* "Once, when the action is claimed" or "Now, and periodically after closure" (read-back only). Periodic means: every N days (1 to 366), M times (1 to 24), after the investigation closes as resolved and verified. At each check the source is read again. If the account is enabled again, the closed investigation is reopened by rule ("Periodic reverification failed"), its owner is notified, and the original closure stays in the history. If the source cannot answer, it retries on the requirement's retry policy and then tells the owner without reopening. If a person reopens the investigation first, the pending re-check does nothing.

*Independence.* "The verifier is not the claimant" (the default), "The system of record is the source" (read-back only), "Two different people must attest" (attestation methods only) or "No independence rule" (low-impact actions only). Under the two-person rule the first VERIFIED attestation shows as inconclusive, awaiting a second person, and nothing moves until a different person who did not claim the action also attests VERIFIED.

Each requirement shows its status, retry policy, timing and every attempt with the source, result, what was seen and why. "Run verification now" reads the source back. "Record an attestation" is for requirements verified by a person: VERIFIED or FAILED, a statement of what you checked, and at least one evidence reference (add a reference with a kind, title, where it is kept and optionally the file's SHA-256). "Ask to allow an attestation" asks an approver for an exception (see section 5).

**Approvals.** Each request shows the decision package as fixed when it was made, its fingerprint, and the decision. Decisions are made here or on the Approvals page (section 3.6).

**Outcome.** Shows "n of m required verifications are verified" and the closure buttons.
- "Close the investigation": choose resolved (verified), false positive, duplicate, superseded or not applicable, with a closing summary (required). Duplicate and superseded take the identifier of the other investigation. Resolved is refused unless every required verification is verified. False positive, duplicate, superseded and not applicable are allowed from Investigating with no open actions.
- "Propose accepting the risk": a justification and an "accepted until" date. A risk acceptor other than the owner decides. When the acceptance expires the investigation reopens by rule.
- "Reopen" (after closure) needs a reason; the earlier closure stays. Outcome history and reopening history are listed below, marked as by a person or automatically.

*When an investigation reopens by itself (FR-I-10).* Exactly three rules reopen a closed investigation, always as the named system process, never by AI: (1) a **risk acceptance expires**; (2) a **periodic re-check** after a "resolved, verified" closure finds the requirement no longer met; (3) the **condition recurs**: a new episode of the finding (for example the account is enabled again) contradicts a "resolved, verified" closure, so the new episode is linked to the investigation. A closure of any other kind (risk accepted, false positive, not applicable, duplicate, superseded) is not reopened by a recurrence, because it never claimed the condition was gone. In every case the owner is notified, the timeline shows "Reopened by rule" with the reason, and the original closure record is kept unchanged: it cannot be edited or deleted, and its signature still verifies.
- On the Actions tab, "Draft action descriptions" asks the AI for cited suggestions: proposed actions, how to check each is done, and open points. It creates nothing; you request any action yourself.
- "Draft closing narrative" asks the AI for a cited draft only when you ask. "Use as draft of the closing summary" copies it into the close form; you edit it and submit it as yourself.

**Timeline.** Everything that happened, in order, with who and what.

**Audit and export.** See section 3.14.

### 3.5 Investigation templates

Investigations, then Templates. A template holds the standard hypothesis, actions and verification for a recurring finding type, such as a leaver with an enabled account. It is guidance, not authority. No templates are shipped; your organisation defines them.

- **Define a template.** Name, optional finding rule it answers, description, starting hypothesis, and one or more actions (up to 20): what must be done, done when, impact, due in days (1 to 366), and "verified by" reading the source back, an independent person, or not verified by this template. For read-back you give the source system key and may choose a periodic re-check (every N days, M times). **A template holds no account.** The account and its reference at the source are chosen when the template is applied. **At most one action may be High or Critical**, because each needs its own approval.
- **Version.** "New version" saves a new version; earlier versions are kept. A stale edit is refused if someone saved a newer version first.
- **Retire.** "Retire" saves a new version marked retired. It is never a deletion. "Show retired" lists them. A retired template cannot be applied.
- **Apply.** In an investigation that is Investigating or Awaiting action, Actions tab, "Apply a template". Choose the template, who the actions go to, and for read-back the account in scope and its reference at the source. **Applying creates ordinary actions and verification requirements, exactly as if you had made them by hand, and verifies nothing.** A high-impact action still needs an approver (it is created last, and the investigation then waits for approval). The template's hypothesis is used only if the investigation has none. Applying is one audited command that lists everything it created.

Who can: analysts and tenant administrators define, version and retire; analysts, tenant administrators and auditors read. Applying needs the analyst's rights. An approver, verifier, IAM administrator or risk acceptor cannot open the template list.

### 3.6 Approvals

High-impact actions, verification exceptions and risk acceptances wait here for someone other than the requester. Open a request to see the package, its fingerprint ("Show the package as recorded" shows the raw record), choose Approve or Reject, write the justification and "Record decision". Decided requests appear below, for open investigations. Action and exception requests need an approver; a risk acceptance needs a risk acceptor. If you are the requester, or (for a risk acceptance) the owner, the system refuses.

### 3.7 Memory

Organisational memory: people, accounts, assets, controls, obligations and risks, with every fact's source, validity and history.
- **Open an entity** by pasting its identifier (from a finding, a trace or the audit history). The list below shows the subjects of your findings. The API has no entity search.
- **An entity page** has three views: Now; As it was (what was true then, using everything known today); As we knew it (what the system believed then about then). Relationships can be read from this entity or to it. Each fact shows basis (observed, asserted, derived or inferred), source, validity and status (Disputed when sources conflict, Corroborated when several agree). Open a fact for its provenance, evidence, dependencies, supersessions and conflicts. "Superseded" and "Learned later" lists show facts replaced by later information and facts recorded only afterwards.

**Import obligations, policies, controls and risks from a file (CSV or JSON).**
1. Choose the file. The format is set from the name; check it.
2. **"Check the file"** validates the whole file and writes nothing. It reports records, how many would be new and how many exist.
3. **"Import"** writes. Each value becomes an **asserted** fact by you (not observed), citing the file and the row. The file itself is kept as evidence, encrypted, with a SHA-256 that CONTINUUM computes from it; you can download it again from the Evidence page, and it is re-checked against that hash before you get it.
4. Importing the same file again changes nothing ("unchanged"). A changed file supersedes the earlier facts.
5. **Rows removed from a later file are not retracted.** Delete or supersede them yourself.
6. One invalid row refuses the whole file. Limits: 512 KB and 500 records per file; split larger files.
7. CSV needs a header with `ref` and `type` (OBLIGATION, POLICY, CONTROL or RISK), attribute columns (such as `identifier`, `title`, `description`, `status`) and the relationship columns `satisfies` (policy to obligation), `implements` (control to policy) and `mitigates` (control to risk), refs separated by ";". The page shows an example.

Importing needs the analyst's rights. This is file import only: there is no live connection to a GRC system.

### 3.8 Outdated

"Potentially outdated" lists conclusions whose supporting facts changed since they were drawn: subject, conclusion, basis, when flagged and the fact that caused it. "Outdated" means review, not wrong. The system never re-decides anything by itself. A finding's conclusion links to the finding.

### 3.9 Recorded evidence

Evidence the memory holds: kind, sensitivity, source, content fingerprint ("content checked" or "declared by the source"), capture time. "Verify" checks the record's signature. Each item says whether CONTINUUM keeps the file itself ("Kept by CONTINUUM; computed from the content", with **Download**, which re-checks the bytes against their SHA-256 first) or holds only a reference ("reference only; declared, not checked"). Files are kept when they are uploaded with "Keep the file" in a claim or attestation dialog, or come from a Memory file import; they are sealed under the organisation's own key. It does not include the HR, identity and decision exports imported for assurance; those are under Assurance.

### 3.10 Change intelligence and AI recommendations

**Change intelligence** lists the deterministic rules, each version kept with its state and fingerprint. "Re-run" re-evaluates the version's stored evaluations and reports whether all are identical; it creates no findings. The page also lists webhook subscriptions to other systems, with the events each receives (finding changes, investigation state changes or both). Writing, activating and dry-running rules, and creating webhooks, are done through the API; the console shows them but has no form.

**AI recommendations** lists advisory analyses: the model (or "Deterministic test model"), how many statements were kept and how many were rejected for lacking a valid citation, how many reviews exist, and a signature check.

### 3.11 Assurance

Independent testing of a control's claims against data imported separately from the claimant. Today it covers two control families: privileged access review and user access recertification.

1. **Upload evidence**: a reference, source system key, sensitivity and a file (text, CSV or JSON, up to 5 MB). It is hashed, sealed and immutable.
2. **Import population**: HR export, identity export, or reviewer decisions for a recertification. Rows are validated; rejected or conflicting rows make the population "Not usable" for assurance and are listed.
3. **Submit assessment**: the producer's structured JSON. It is stored as an immutable version and labelled "Asserted - not verified".
4. **Run assurance**: pick the assessment version and the populations. The run applies versioned tests (PA-01 to PA-06 for privileged access review, AR-01 to AR-07 for recertification) and gives a machine **verdict**: supported, qualified, not supported or inconclusive. It is never "supported" on missing, corrupt or stale data.

A run's page shows the verdict and reasons, claims tested (each "asserted"), findings with their classification and the data they came from, tests, account-level reconciliation, then:
- **Explain this result (AI)**, only when asked. Explanatory only; it cannot change the verdict, a test result, evidence or a decision.
- **Currency and reassessment.** Whether the result still reflects current data, with each reason. Staleness never changes a verdict or a signed decision. "Start reassessment" (with a reason) creates a new run on the latest data and records the differences; the original stays. A reassessment is always started by a person.
- **Human review.** Accept, accept with qualification, or reject the verdict, with a reason for the last two. It is separate from the verdict, signed, and a later review supersedes the earlier one. The person who submitted the assessment cannot review it. Only approvers can record a review.
- **Replay.** Recomputes the run from its pinned inputs and test versions: same result, different result, or cannot be replayed (a historical input is missing; nothing is substituted).
- **Investigate**, beside each finding, opens or returns an investigation (shown on its own page with the deterministic explanation of why it was opened and what has changed).

"View content" on the Evidence tab and "View claims" on the Assessments tab open read-only viewers. **Live sources** (Assurance, then Live sources) configures a read-only Microsoft Entra ID source by directory id, client id and the name of a server-side secret (the secret is never shown) and syncs it manually (there is no scheduled sync). A sync either imports a complete population or fails; a partial sync is never usable. Live Entra has only been tested against a stub; no real directory has been connected.

### 3.12 AI on findings and investigations

A finding's AI panel offers consequence analysis, similar cases and scope suggestion, each marked "AI-generated, advisory". Statements are "Claim" (cites facts or evidence you can open) or "Hypothesis" (dashed outline, "No citation: this is the model's hypothesis"). "Trace" shows exactly what the model received after pseudonymisation, what was never sent, and how the model was chosen. "Run" or "Run again" asks again. "Rate this analysis" records your rating and optional correction as your own statement; it never retrains a model. Auditors read ratings but do not rate. Only the deterministic stub has been exercised.

### 3.13 Integrations

Sources that send change to CONTINUUM, with kind, connector version and state, plus recent accepted event identifiers and rejected events. Read-only. Only synthetic connectors exist; there is no write-back to any source system.

### 3.14 Audit, and exporting an investigation

**Audit page.** "Verify the chain" recomputes every record's hash and checks each points at the previous one. Detection is inside the chain only: truncation of the end of the log is not detected and the chain head is not anchored outside. The command history can be filtered to investigation commands; open a row for details and hashes. Refused commands appear as Denied or Rejected.

**An investigation's Audit tab** has "Export PDF" and "Export JSON". The **JSON is the authoritative record**: versions, states, claims, approvals, verification results, outcomes, every evidence hash and a content hash, following the published schema in [api/investigation-export.schema.json](api/investigation-export.schema.json). The **PDF is a rendering** of the same record for reading; it states the record's content hash and claims are shown as asserted. It is unsigned, is not PDF/A, and shows characters outside Latin-1 as "?". The tab also lists audit records mentioning the investigation. Only auditors can export; the audit list needs an administrator or auditor.

### 3.15 Verification and Decision records

**Verification** lists signed records by type, with fingerprint, key and "Verify". "Verify a record" takes a type and identifier. Statuses: signature valid, signing pending (try again), changed after signing, erased after signing, signature invalid, key compromised, record missing, not signed. Public signing keys are listed with their status (local key store or AWS KMS).

**Decision records** lists each human decision that matters (AI recommendation reviews, approval decisions, investigation outcomes) with the recommendation, evidence, rules, model and policy version relied on. "Replay" re-checks fingerprints and signatures and re-runs the rules, giving Intact or Altered with each check.

### 3.16 AI settings and administration

**AI settings** (administrators and auditors read; administrators change): the tenant on/off switch, allowed providers, the model for each capability (consequence analysis, similar cases, scope suggestion, draft narrative, draft action descriptions, assurance explanation) with a fallback, monthly token and cost caps, and the model catalogue. Personal data is always pseudonymised or redacted; that is shown, not editable. Each save is one audited change.

Product sign-ins also show, under Settings: **Organisation** (profile; access history), **Users and roles** (change a member's role, suspend, reactivate, remove, invite by e-mail address with a product role; an invitation is valid for 7 days; if e-mail is not configured you share the link yourself), **Roles and permissions** (tenant administrators: each role's permissions, grant or revoke with a reason, create a custom role by granting it a first permission, and the history of changes; your own administration permissions cannot be removed; the "Custom roles" button on Users and roles gives a person custom roles), **AI providers** (an organisation's own key, write-only; test; usage) and **Security and signing** (your authenticator, password and sessions). These do not exist in the demonstration sandboxes (which have predefined people instead of accounts).

**Signing in.** Passwords need at least 12 characters. Accounts can have two-step verification with an authenticator app and recovery codes. Repeated failures lock an account for a period. Single sign-on appears as "Continue with ..." where configured. E-mail may be in capture mode. None of this has been verified against a real SSO provider or mail server.

## 4. Typical tasks by role

**Analyst.** Findings, "Open investigation". "Start investigating". Request an action or apply a template. Define how each action will be verified. Wait for the assignee to claim and for verification. Close as resolved when every required verification shows Verified. Use "Propose accepting the risk" if it will not be fixed.

**IAM administrator (action owner).** Open the investigation you were assigned to. "Start work", do the work in the source system, then "Claim it is done" with a statement and evidence. A failed verification returns the action to you.

**Independent verifier.** In the Verification tab, "Record an attestation" for a requirement verified by a person: state what you checked and cite evidence. You cannot attest your own claim or cite evidence the claimant registered under the "not the claimant" rule.

**Approver.** Approvals. Read the package, check the fingerprint, approve or reject with a justification. You cannot decide a request you made. In Assurance, record a human review of a run.

**Risk acceptor.** Approvals. Decide a proposed risk acceptance. You cannot decide one for an investigation you own or proposed. The investigation reopens when the acceptance expires.

**Auditor.** Read everything listed above, verify signatures and the audit chain, replay runs and decisions, and export investigation records. You cannot change anything; every write is refused and recorded.

**Tenant administrator.** Users and roles, AI settings, organisation profile, the audit chain, and connector health. Under the default policy you cannot approve, close or write memory.

## 5. Things that do not work the way the screen suggests

These were found by reading the code. Treat them as known issues.
- **Exceptions on read-back requirements.** A read-back requirement offers only "Run verification now". "Ask to allow an attestation" appears only on an attestation requirement whose source a connector could read back; this console's requirement form does not create such requirements, so you will rarely see it.
- **Export and audit buttons.** In a demonstration sandbox or a product sign-in, roles that cannot export see a note instead of "Export PDF" and "Export JSON" (only auditors can export). With developer personas the buttons show and the system refuses. The audit list works only for administrators and auditors.
- **Other buttons offered regardless of role.** "Run verification now", the Assurance buttons and "Save policy" are visible to roles that cannot use them; the system refuses with a message.
- **Claims need a claimant with the right role.** See the note under the role table.
- **No rule editor.** Rules, webhooks, entity matches and erasure are API only.
- **No live providers.** AI, Entra, single sign-on and signing keys in a key service have been exercised only against test doubles.
- **Notifications** appear in the bell menu only; no e-mail is sent for them.
- **Demonstration** sandboxes live in memory and end after a fixed time (the default is two hours) or when the server restarts.

## 6. Where to go next

- [FEATURE_CATALOG.md](FEATURE_CATALOG.md): every feature, its page, API and status.
- [DEMO_GUIDE.md](DEMO_GUIDE.md): the guided demonstration.
- [AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md) and [CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md): sign-in and signing in depth.
