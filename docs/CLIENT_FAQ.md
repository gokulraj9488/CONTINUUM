# Client questions and honest answers

Likely questions from a prospective client evaluator (assurance, GRC, security, engineering), with answers that match what the repository shows. Status as of 2026-12-13. Everything was verified at level L1: one local machine, synthetic data, no cost. Nothing is hosted and nothing has been externally validated.

Status words used below, as in the repository's readiness records: **verified locally** (observed on one machine, synthetic data), **verified against a stub**, **pending external access**, **not done**.

Related: [CLIENT_PRESENTATION_GUIDE.md](CLIENT_PRESENTATION_GUIDE.md), [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md), [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md).

## Contents

1. [The product](#the-product): what it is, what it assesses, what the data is
2. [AI](#ai): providers, errors, authority, residency
3. [Independence and trust](#independence-and-trust): independence, tamper evidence, signatures, replay
4. [Data protection](#data-protection): erasure, multi-tenancy, backups
5. [Integrations and sign-in](#integrations-and-sign-in)
6. [Validation status](#validation-status): security review, accessibility, CI, performance
7. [Commercial and hosting](#commercial-and-hosting): hosting, Render, pricing, pilot, roadmap, certification

---

## The product

### 1. What problem does CONTINUUM solve, in one paragraph?

Organisations record what they did and who approved it, but most of those records are claims by the people who did the work, held in disconnected tools and easy to overwrite. CONTINUUM keeps what the organisation knows as sourced, versioned, hashed evidence; tests claims against it with deterministic rules; and records each human decision as a separate, attributed, signed act. It also investigates findings through to an independently verified fix. AI can explain and suggest, with citations, and cannot change a result.

**Status:** implemented and verified locally. Source: [PRODUCT_VISION.md](PRODUCT_VISION.md), [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) section 8.

### 2. What can it assess today?

Two control families: a **privileged access review** (tests PA-01 to PA-06) and a **user access recertification** (tests AR-01 to AR-07). Assessments are accepted only in a strict, structured JSON format (schema v1). CONTINUUM does not read arbitrary AI reports in PDF, spreadsheet or prose form. More control families are not built.

**Status:** implemented and verified locally. Source: [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) sections 6 (item P3) and 9.

### 3. Is the data in the demonstration real?

No. Northwind Assurance is a fictional organisation with synthetic people, accounts and systems, created for each visitor when the demonstration starts. The "AI-written review" that CONTINUUM tests is a hand-written fixture in the shape of such a tool's output, not the output of a real product. A sandbox is private to the visitor's browser, lasts two hours and is lost if the API restarts.

**Source:** [DEMO_GUIDE.md](DEMO_GUIDE.md) sections 3 to 6.

### 4. Does the product only find problems, or does it also help fix them?

Both, but it never fixes anything itself. A finding becomes an owned investigation with requested actions, approvals for high-impact actions, and a verification step that reads the source system back. An action marked "done" is recorded as a claim; the investigation only reaches "verified" when an independent read-back confirms it. CONTINUUM does not write to any source system.

**Status:** verified locally (the core case runs in an automated browser test). Source: [DEMO_GUIDE.md](DEMO_GUIDE.md) section 2.

---

## AI

### 5. Which AI providers do you support?

Adapters exist for Google Gemini, Groq, OpenAI, Anthropic Claude and Ollama (local), all behind one gateway with routing, budgets, circuit breakers and kill switches. **Only a deterministic stub has been exercised in the demonstration, and no live call to any hosted provider has ever been made.** The adapters are contract-tested against mock servers. No model quality, cost or terms review has been done, and no provider is approved for use with real data.

**Status:** adapters implemented and contract-tested; live validation pending external access (provider keys, approved spend). Source: [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md), [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-11).

### 6. What if the AI is wrong?

The design assumes it will sometimes be. Every factual statement in an AI answer must cite a recorded fact of the organisation, or be labelled a hypothesis; uncited statements are rejected, and output is checked against a schema. The answer is labelled as AI-generated and explanatory, and a **Trace** shows exactly what was sent. A person reads it, can correct it, and nothing downstream depends on it: the finding, its severity, the verdict, the evidence and the decision are produced without AI. If the AI is unavailable or wrong, the rest of the product behaves identically.

What we have not done is measure how often a real model is wrong. The demonstration's explanation comes from a deterministic stub, so it shows the boundary, not model accuracy.

**Status:** boundary verified locally; model quality not evaluated. Source: [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md) ("AI safety"), [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md).

### 7. Can the AI change a finding, a verdict, an approval or a record?

No. The AI actor is denied every state-changing action by policy rules, and an architecture test enforces that only the model gateway reaches provider adapters. Automated tests assert that an enrichment run never changes state (`EnrichmentNeverChangesStateIT`, `AiActorPolicyIT`), and a test for the assurance side asserts that enrichment has no path to an assurance result. In the demonstration you can see it: the verdict reads "Not supported" before and after "Explain this result (AI)".

**Status:** verified locally. Source: [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md).

### 8. What data would be sent to an AI provider?

Inputs are pseudonymised and redacted (names from the organisation's directory included), raw payloads are never sent, and content is delimited as untrusted. Provider, model, prompt-template version and request hashes are recorded for every call. AI is controlled by the organisation's own AI policy: whether it is on, which capabilities, which models and providers, residency and budgets. In the demonstration nothing leaves the deployment, because the model is an in-process stub.

**Status:** implemented and tested locally against stubs and mock servers; no provider reviewed for real data. Source: [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md), [PHASE5_AI_SECURITY_MODEL.md](PHASE5_AI_SECURITY_MODEL.md).

### 9. Data residency: where does our data go?

Two separate things.

- **AI routing respects the tenant's residency.** A tenant whose AI policy pins a region is routed only to a model hosted in that region. When no permitted model is in that region, nothing is sent to any model and the request records why. This is tested (`ResidencyRoutingIT`) against a test catalogue with a model in `eu-central` and one that states no region. No residency-specific provider (for example a regional cloud endpoint) is actually configured.
- **Pinning the stored data to a region is pending a cloud choice.** Where the database and evidence live is a hosting decision that has not been made, because nothing is hosted. Until it is, there is no regional guarantee for stored data.

**Status:** AI routing verified locally; data pinning not done (pending hosting decision). Source: [PHASE5_AI_SECURITY_MODEL.md](PHASE5_AI_SECURITY_MODEL.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) (SEC-16), `src/test/java/com/continuum/enrichment/ResidencyRoutingIT.java`.

---

## Independence and trust

### 10. How is independence enforced?

By separation of duties in the application, enforced by the API for every request, not by the menu:

- The requester of a high-impact action cannot approve it.
- A person who claims an action is complete cannot verify it (`06-separation-of-duty.spec.ts`); verification reads the system of record back.
- The person who submitted an assessment cannot review it; only the approver role can record the decision on the verdict.
- The AI actor is denied every state-changing action.
- Roles are checked on the server: a page the navigation greys out is also refused if you type its address.

"Independent" means independent of the author of the claim. CONTINUUM tests a claim against exports it imported itself, but it is not independent of the source systems those exports came from. If an export is wrong, the test inherits the error.

**Status:** verified locally (separation-of-duty and role tests). Source: [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) (D14 on the exact wording).

### 11. How do you make tampering evident?

Three mechanisms, each with a limit:

- **Audit log.** Append-only at the database level (the application roles have no update or delete rights) and hash-chained per tenant: each record stores the hash of the previous one and of its own content. The Audit page's **Verify the chain** recomputes it and reports the first divergence.
- **Evidence hashes.** Imported files are stored sealed with a SHA-256. Opening one re-computes the hash and shows "hash re-verified". A revised file is a new version; the old one is never overwritten.
- **Signatures.** Human decisions and assurance runs carry an ECDSA P-256 signature that anyone permitted can verify in the console.

The limit, stated in the security review: **a hash chain alone detects modification, deletion and reordering inside the chain, but not truncation of the tail or a consistent full rewrite by someone who can write to the database.** External anchoring of the chain head, which would close this, is not built. Describe it as tamper-evident, not tamper-proof.

**Status:** verified locally; external anchoring not done. Source: [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) (SEC-30 to SEC-32), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) (SR-03).

### 12. Who holds the signing keys?

In the demonstration, a local key generated for the presenter's environment and kept in a local file outside the repository. There is no key management service and no hardware protection. Rotation is possible by hand (an operator adds a new key version and restarts; earlier signatures stay verifiable under the retired key, and a key can be revoked as compromised, as automated tests show), but it is not scheduled and has never been done outside tests. For production, a managed key (KMS) and an independent review of the cryptographic design are required and have not been done.

**Status:** local key only. Source: [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-02, R-06), [CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md).

### 13. What does "replay" prove?

Replay recomputes a past result from the inputs and test versions pinned to it, using the same code, and reports whether it is identical ("equivalent"). It proves the stored result is **reproducible** and has not been altered. It does not prove the exports are true or complete, that they match the live systems, or that the original claim was right. Because the rules are deterministic, a match is expected; it is a reproducibility and tamper check, not independent validation.

**Status:** verified locally. Source: [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) section 3.

### 14. After the data was fixed, why does the verdict still say "Not supported"?

Because the reassessment tests the earlier claims against the revised data. The critical finding about the leaver's account (PA-03) is gone, but a lesser one (PA-05) appears: the assessment still declares one privileged account while the revised identity data has none enabled. The earlier claims were made about the earlier data. No rule was changed to produce a cleaner result; that is deliberate. The original run, its verdict and its signed decision are unchanged, and both runs stay readable side by side.

**Status:** verified locally (`25-showcase-journey.spec.ts`). Source: [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) section 7.

---

## Data protection

### 15. Can personal data be erased?

Yes, with stated limits. Erasure is implemented as tombstoning: personal content is removed from facts and evidence, structural history (that facts existed, their times and types) is kept, and the erasure is itself audited. It clears personal content in the live tables. It does **not** automatically reach backups, WAL archives, replicas, application logs, external systems, platform actor records (display name and subject) or dead tuples before the database vacuums. Vacuuming after an erasure and managing backup retention are operational requirements the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure, and a retention and erasure policy for restored backups does not exist yet.

**Status:** verified locally with documented limits (`ErasureIT`). Source: [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) (SEC-72), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) (SR-02), [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md).

### 16. How is one customer's data kept from another's?

Each organisation is a tenant, and tenant isolation is enforced in the database with **forced row-level security** on tenant tables, as well as in the API: tokens name the tenant, and the application database roles cannot bypass the policies. Automated tests show that two sandboxes cannot see each other and that one sandbox's secret does not open another. A documented residual risk is that a compromised application process could set any tenant context; the isolation is strong against ordinary access paths but is not a substitute for an independent review.

**Status:** verified locally; no independent security review. Source: [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) (SR-01), [DEMO_GUIDE.md](DEMO_GUIDE.md) section 3.

### 17. What about backups and disaster recovery?

An encrypted backup, a restore into a clean database and an independent verifier (migrations, row-level security, audit chain, signatures, table fingerprints) were rehearsed locally on the demonstration and product databases, and tampering with a backup was detected. The limits are large: backups sit on the **same host** as the database, there is no schedule, no retention policy, no point-in-time recovery, no stated recovery point or time objective, the encryption is AES-256-CBC with an HMAC (not an authenticated cipher mode, and not independently reviewed), and no alert is delivered to anyone. There is no off-machine disaster recovery.

**Status:** verified locally; not production-grade. Source: [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md), [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-01 to R-03, R-12).

---

## Integrations and sign-in

### 18. Which systems does it connect to?

- **Microsoft Entra ID:** a read-only snapshot source (users, enabled state, employee id, directory roles). It was **tested against an in-process stub** of the Graph and token endpoints. It has never run against a real tenant; that validation is pending external access, and the procedure is written.
- **Synthetic connectors** for an HR system and an identity provider, over a read-only connector contract (v1). They are reference implementations used by the demonstration and the tests. There are no connectors for real HR or identity products.
- **File import** for assurance populations (CSV exports of HR, identity and reviewer decisions), for evidence upload, and for GRC records (obligations, policies, controls and risks as CSV or JSON) on the Memory page.

**Status:** Entra verified against a stub; live pending external access. Source: [AP_3_ENTRA_VALIDATION.md](AP_3_ENTRA_VALIDATION.md), [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md).

### 19. Does it write back to our systems?

No, by design. The connector contract has no write method; a connector is a read-only reader of one external system. CONTINUUM reads, tests and records; fixing a source system is a person's job, and CONTINUUM checks that they did it by reading it back. For Entra, a configuration that includes any write permission is treated as a failed validation.

**Status:** verified locally. Source: [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) (decision D-5), [AP_3_ENTRA_VALIDATION.md](AP_3_ENTRA_VALIDATION.md).

### 20. How does the GRC file import work, and can we bring our register?

On the Memory page you choose a CSV or JSON file and press **Check the file**, which validates the whole file and writes nothing. **Import** then records each value as an asserted fact by the person importing, citing the file (kept by CONTINUUM as encrypted evidence, with a SHA-256 computed from the content; it can be downloaded again and is re-checked against that hash first) and the row. Importing the same file again changes nothing. It covers obligations, policies, controls and risks, with their relationships. Files up to 512 KB. It is a file import, not an integration with a GRC product, and it has been exercised on synthetic data only. Do not import real registers into the demonstration.

**Status:** verified locally (`GrcImportIT`, `26-final-features.spec.ts`). Source: [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) (segment D).

### 21. Can we sign in with our own identity provider (SSO)?

The product sign-in supports OpenID Connect, but it has been tested only against a local provider. It has **not** been validated against a live Microsoft Entra tenant or any other real identity provider, so claims, consent and token-lifetime behaviour in a real tenant are unobserved. In the demonstration there is no sign-in: visitors act as predefined fictional people.

**Status:** pending external access. Source: [AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md), [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-08).

---

## Validation status

### 22. Has it had an independent security review or a penetration test?

No. All review so far is the team's own, plus automated scanners: container image scans with no high or critical findings, a dependency audit with no production findings (eight findings in development tooling only, not in the images), and secret and misconfiguration scans. There is no second scanner and no dynamic testing. The console's Content Security Policy still permits inline scripts. An external review of the code, deployment and cryptographic design is required before real data and has not been commissioned.

**Status:** not done. Source: [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-04 to R-06), [AP_4_HARDENED_STACK.md](AP_4_HARDENED_STACK.md).

### 23. Has it been tested with users, and is it accessible?

No usability study has been run with people. Accessibility was checked with an automated scanner (axe-core, WCAG A and AA rules) with no serious or critical violations on the scanned pages, after fixes (less severe findings are not counted by that check). There has been no keyboard-only, screen-reader or manual audit, so conformance to WCAG 2.1 AA is **not established**.

**Status:** automated only; manual and user testing not done. Source: [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-07).

### 24. What testing has been done, and is there continuous integration?

Locally, in the final validation (2026-12-14, [RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md)): 355 backend unit tests and 434 integration tests with no failures, SpotBugs and formatting clean, console type-check, lint and unit tests, and browser tests against a fresh hardened container stack, including the 11-point showcase journey. **No run has been observed on a remote CI service.** The workflows exist but have never been seen running, so the gate that is meant to protect releases is unproven.

**Status:** local tests verified; remote CI pending. Source: [AP_4_READINESS_MATRIX.md](AP_4_READINESS_MATRIX.md), [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) section 7.

### 25. How does it perform and scale?

A small, bounded, read-only measurement was made on one machine (900 requests, no errors). It is **not a capacity claim**: there is no write, ingest or soak test, and datasets are small. The demonstration is a single API instance holding sandboxes in memory.

**Status:** measured locally, no capacity statement. Source: [AP_4_PERFORMANCE_MEASUREMENTS.md](AP_4_PERFORMANCE_MEASUREMENTS.md).

---

## Commercial and hosting

### 26. Is it hosted? Where can we try it?

It is **not hosted** anywhere. The only place it runs is the presenter's machine, from a hardened container stack with local-CA HTTPS. We can show it in a meeting and then hand over the keyboard in a fresh sandbox. A free showcase on Render is prepared (an infrastructure file exists) but is **not deployed**, and it would be a demonstration host only, not production hosting: free web services sleep after 15 minutes of inactivity, the free database expires after 30 days and has no backups, and nothing is highly available. If it were deployed, access would need an access code shared with an invited audience.

**Status:** not done (hosting); showcase prepared, not applied. Source: [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md), [PRESENTER_SETUP.md](PRESENTER_SETUP.md), [../ops/render/render.yaml](../ops/render/render.yaml).

### 27. What does it cost?

Pricing has not been set. Do not expect a number from this meeting. (Building and validating the product so far has cost nothing in infrastructure, which is one reason hosted production is not yet reached.)

### 28. Could we pilot it with our own data?

Not on real data today. There is no hosted environment, no independent security review, no managed keys, no off-host backups and no notification of alerts; the residual-risk register says several of these must be resolved, not accepted, before real customer data is hosted. What we can do now is explore with synthetic data, review the evidence behind any claim in this document, and discuss what external validation would be needed before a pilot.

**Status:** not available. Source: [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md), [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md).

### 29. What is on the roadmap?

No further feature phase is planned. What remains is external validation: a funded, approved hosted environment with public TLS, managed secrets or keys, off-host scheduled backups and a restore drill, external monitoring with a notification channel, a green remote CI run of a committed release, an independent security review, a live identity provider (Entra), live AI with approved spend, manual accessibility and usability sessions, and the product owner's written risk decisions. None of these has been started.

**Status:** all pending external access or not started. Source: [AP_4_READINESS_MATRIX.md](AP_4_READINESS_MATRIX.md) section 5.

### 30. Are you certified or compliant with SOC 2, ISO 27001 or similar?

No certification or attestation of any kind exists, and none is claimed. CONTINUUM helps an organisation keep the evidence and reasoning behind its own controls so that an assessor can check them; it does not certify anything, and nothing it produced in the demonstration is a real result.

**Status:** none held.
