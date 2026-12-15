# CONTINUUM: final product overview

Written for client evaluators and the product owner. State at the product freeze, 2026-12-13.

## 1. What CONTINUUM is

CONTINUUM is a governance, risk and compliance (GRC) intelligence layer. It remembers what an organisation knows about
its people, accounts, systems, controls and risks; notices when a change breaks a control; runs the investigation of
that break to an *independently verified* fix; and tests compliance assessments against evidence instead of trusting
them.

Its central rule is simple: **a claim is not evidence.** A person saying "I disabled the account" is recorded as a
claim. The account counts as disabled only when someone or something independent of the claimant has verified it,
for example by reading the account back from the identity provider. The same rule applies to compliance assessments:
an assessment is a claim, and an assurance run tests it against independently imported data.

## 2. The four pillars

| Pillar | What it does | Key properties |
|---|---|---|
| Persistent organisational memory | Entities and facts from many sources, with valid time and transaction time, provenance on every fact, conclusions that depend on facts, entity resolution across sources | Nothing is overwritten or deleted (erasure is the only, audited exception). Any past state can be queried. A conclusion whose input changed is flagged as possibly outdated |
| Continuous change intelligence | Versioned deterministic rules evaluate every change and raise findings (for example "a leaver still has an enabled privileged account") | Replayable: the same inputs and rule versions give the same result |
| Investigation and independent verification | Investigations with actions, claims, approvals, verification requirements, outcomes, templates and periodic re-verification | High-impact actions need an approver who is not the requester; verification must be independent of the claimant (two people where the requirement says so); "resolved, verified" needs every required verification; drift after closure reopens the case by rule |
| Assurance | Access reviews and privileged-access reviews: submitted assessments are tested against imported identity and HR evidence; verdicts, signed human decisions, replay and reassessment | Evidence is stored with its SHA-256, immutable and versioned; decisions are digitally signed; a run can be replayed to the same result; a reassessment shows exactly what changed |

Around them: an advisory AI layer (explanations and drafts that cite facts and never change a finding, a verdict or a
state), multi-tenancy with database row-level security, a hash-chained audit log, product accounts with MFA and single
sign-on, and a self-service demonstration with a fictional organisation.

## 3. A typical flow

1. The HR system says Alex Rivera left; the identity provider still shows Alex's privileged account enabled.
2. A rule raises a finding. An analyst opens an investigation, perhaps from a template.
3. The IAM administrator is asked to disable the account. Because the impact is high, an approver who is not the
   requester must approve first. The administrator then *claims* it is done.
4. Verification reads the account back from the identity provider. Only an independent, observed result makes the
   action verified; only then can the case close as "resolved, verified". It can be re-checked periodically.
5. Every step is an audited command; the record exports as JSON (authoritative) or PDF.
6. In assurance, a quarterly access-review assessment that "certifies" Alex is tested against the HR and identity
   exports: the run finds the certified leaver, the reviewer records a signed decision, and a later reassessment on a
   revised export shows which findings disappeared and which appeared.

## 4. Status

**Complete with explicitly documented external dependencies, verified locally** (final validation rounds
2026-12-13 and 2026-12-14, [RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md)); awaiting the product owner's
manual acceptance ([MANUAL_ACCEPTANCE_CHECKLIST.md](MANUAL_ACCEPTANCE_CHECKLIST.md)). Every Must and Should requirement that the
product can fulfil by itself is implemented and tested. Three Should requirements depend on something outside it:
real-system connectors beyond Entra (FR-X-03, chosen with design partners), measured availability (NFR-07, needs a
host) and regional data pinning (NFR-13, needs the cloud and region choice that ADR-013 defers). Performance and
accessibility (NFR-04/06/08, NFR-14) are measured only on one machine and by automated scans. The remaining open items
are external validations or deliberate deferrals, listed in [PRODUCT_LIMITATIONS.md](PRODUCT_LIMITATIONS.md):

- no live AI provider, live Entra tenant, real SSO, SMTP or key-management service has been exercised (all tested
  against stubs or local substitutes);
- no CI run has been observed, nothing is hosted, and there has been no independent security review, penetration test,
  accessibility audit or usability study;
- scheduled Entra sync (an AP-3 programme item, not a product requirement) and write-back to external systems (FR-X-04, priority C, excluded by decision D-5) are not built;
- encryption at rest of the database disk, a key-management service and external monitoring depend on a host (NFR-09, NFR-10).

CONTINUUM is **not** production-ready and is not hosted. A ₹0 showcase on Render Free is prepared but not deployed
([FREE_DEPLOYMENT_ASSESSMENT.md](FREE_DEPLOYMENT_ASSESSMENT.md)); it would be a demonstration with synthetic data,
never production hosting.

## 5. Where to read more

| Need | Document |
|---|---|
| Use the product | [PRODUCT_USER_GUIDE.md](PRODUCT_USER_GUIDE.md), [FEATURE_CATALOG.md](FEATURE_CATALOG.md) |
| Understand the design | [FINAL_SYSTEM_ARCHITECTURE.md](FINAL_SYSTEM_ARCHITECTURE.md), [DOMAIN_MODEL_EXPLAINED.md](DOMAIN_MODEL_EXPLAINED.md), [DATA_MODEL_AND_FLOWS.md](DATA_MODEL_AND_FLOWS.md), [API_REFERENCE.md](API_REFERENCE.md) |
| Security and trust | [SECURITY_AND_TRUST_FINAL.md](SECURITY_AND_TRUST_FINAL.md) |
| Run it | [LOCAL_SETUP.md](LOCAL_SETUP.md), [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md), [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md), [TROUBLESHOOTING.md](TROUBLESHOOTING.md) |
| Present it | [CLIENT_PRESENTATION_GUIDE.md](CLIENT_PRESENTATION_GUIDE.md), [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md), [CLIENT_FAQ.md](CLIENT_FAQ.md) |
| Readiness and evidence | [RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md), [AP_4_REQUIREMENTS_TRACEABILITY.md](AP_4_REQUIREMENTS_TRACEABILITY.md), [PRODUCT_LIMITATIONS.md](PRODUCT_LIMITATIONS.md), [AP_4_PERFORMANCE_MEASUREMENTS.md](AP_4_PERFORMANCE_MEASUREMENTS.md) |
| Accept it | [MANUAL_ACCEPTANCE_CHECKLIST.md](MANUAL_ACCEPTANCE_CHECKLIST.md) |
| Free showcase | [RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md), [RENDER_FREE_LIMITATIONS.md](RENDER_FREE_LIMITATIONS.md), [RENDER_ENVIRONMENT_VARIABLES.md](RENDER_ENVIRONMENT_VARIABLES.md), [RENDER_DATABASE_AND_BACKUP.md](RENDER_DATABASE_AND_BACKUP.md) |
