# CONTINUUM — Product Vision

| Field | Value |
|---|---|
| Document | PRODUCT_VISION.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Owner | Product (principal architect) |
| Related | [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md), [COMPETITIVE_POSITIONING.md](COMPETITIVE_POSITIONING.md) |

---

## 1. One-paragraph definition

CONTINUUM is a vendor-neutral, persistent **GRC intelligence layer**. It maintains an evolving, time-aware model of an organisation (obligations, policies, controls, risks, people, identities, assets, vendors, evidence and the relationships between them), consumes meaningful change events from the systems the organisation already runs, investigates what those changes mean in context, and follows each investigation through until the outcome has been **independently verified**, not merely marked done. It sits alongside existing GRC, identity, HR, security and compliance systems. It does not replace them.

## 2. The problem

Every regulated organisation already has systems that know *part* of the truth:

- The HR system knows who was terminated and when.
- The identity provider knows which accounts are enabled.
- The GRC platform knows which control says "access must be revoked within 24 hours of termination".
- The ticketing system knows that someone closed a ticket titled "offboard J. Smith".

What almost no organisation has is a system that **holds those facts together over time**, notices when they contradict each other, works out what else is affected, and refuses to call the matter closed until the real-world state has been confirmed by something other than the person who said they fixed it.

Three concrete failure modes recur in GRC practice. These are stated as observed practitioner patterns and are **assumptions to be validated with customers** (see [MASTER_PRODUCT_SPEC.md §9](MASTER_PRODUCT_SPEC.md#9-assumptions-requiring-customer-validation)):

| # | Failure mode | What goes wrong |
|---|---|---|
| P1 | **Memory loss** | The organisation's risk picture is reconstructed from scratch each audit cycle. Nobody can answer "what did we believe about this control on the day of the incident, and why?" without archaeology through tickets and email. |
| P2 | **Change blindness** | A change in one system (a termination, a new vendor, a cloud config drift, a regulation amendment) has consequences in five others, but the alerting is per-system and generic. Humans do the correlation, slowly, or not at all. |
| P3 | **Closure illusion** | A remediation task is marked complete. The risk register is updated. The account is still enabled. "Done" was a claim, not an observation. |

CONTINUUM exists to address all three together. Addressing any one of them alone is a feature of an existing product; addressing them together as a persistent, cross-system layer is the hypothesis we are testing.

## 3. The three pillars (non-negotiable)

These pillars define the product identity. Any future design that weakens one of them is a vision change and requires explicit approval.

### Pillar 1 — Persistent Organisational Memory

CONTINUUM maintains a **bitemporal, provenance-tracked model** of the organisation. For every fact it holds, it knows: what the fact asserts, which source asserted it, when the fact was true in the world, when CONTINUUM learned it, and what superseded it. It stores not only facts but **conclusions** derived from facts, with explicit dependencies, so that when an input fact changes, dependent conclusions are flagged as potentially outdated rather than silently remaining "true".

An LLM's conversation history is explicitly **not** organisational memory. Memory lives in a queryable, auditable store with a schema; AI components read from it and write back to it only through governed, attributable operations.

### Pillar 2 — Continuous Change Intelligence

CONTINUUM consumes events from connected systems, normalises them, resolves them to entities in memory, and evaluates them against **deterministic rules** and then **bounded AI reasoning** to produce findings that explain: what changed, why it matters, which entities are affected, what evidence supports that, and what remains uncertain. A finding is not an alert. It is a structured, evidence-linked claim with stated confidence and explicit unknowns.

### Pillar 3 — Persistent Investigation & Outcome Verification

A finding that warrants attention becomes an **investigation**: an owned, long-lived object with evidence, impact analysis, remediation actions, approvals, verification requirements and a recorded outcome. CONTINUUM enforces a hard distinction between three states that most tools collapse into one:

1. **Action requested** — someone has been asked to do something.
2. **Action completed** — the actor claims it is done.
3. **Outcome independently verified** — a source other than the claimant confirms the real-world state.

An investigation cannot reach a "Resolved" outcome without state 3 (or an explicit, authorised, recorded exception such as risk acceptance).

## 4. Signature use case (the product's north star)

> An employee leaves. HR reports the termination. CONTINUUM notices the identity account is still enabled, correlates that with the access-revocation control, the obligations that control serves, the risk it mitigates, and the last evidence that the control worked. It opens an investigation with traceable reasoning. An authorised administrator disables the account. CONTINUUM does not take their word for it: it re-queries the identity provider, confirms the account is disabled, records the verified outcome, closes the investigation, and updates organisational memory without erasing what was previously believed.

This scenario is deliberately mundane. Its value is that it exercises every pillar end-to-end and that it can be implemented with **synthetic data** and **simulated connectors**. It is the acceptance test for Phases 2–5 (see [PHASE_ROADMAP.md](PHASE_ROADMAP.md)).

The scenario is **not** the product. Leaver/mover access review is a feature several existing products offer (see [COMPETITIVE_POSITIONING.md](COMPETITIVE_POSITIONING.md)). The product is the general machinery that the scenario demonstrates.

## 5. What CONTINUUM is and is not

### CONTINUUM is

- A persistent, temporal model of the organisation's GRC-relevant state.
- A change-consequence engine over that model.
- A system of **investigation record** and **verification record**.
- An explainable reasoning layer where every AI-produced statement links to evidence in memory.
- API-first and integration-neutral: it ingests from and (with authorisation) writes back to the systems customers already own.

### CONTINUUM is not

- **Not a GRC system of record replacement.** It will hold copies and references of obligations, policies, controls and risks, but customers keep their existing register of record if they have one. (Where a customer has no GRC system of record, CONTINUUM can act as a lightweight one; this is a decision for Post-build Milestone 1 or later, see [PHASE_ROADMAP.md](PHASE_ROADMAP.md).)
- **Not an identity governance (IGA), SOAR or ticketing system.** It requests and verifies actions; it does not aspire to be the primary executor of them.
- **Not a generic AI assistant, chatbot or "agent platform".** Conversational access to memory may be a feature; it is never the product.
- **Not an LLM evaluation, observability or testing product.** We will need internal evaluation harnesses for our own reasoning components. Those are engineering tooling, not customer-facing proposition.
- **Not a compliance-automation evidence collector** in the Vanta/Drata sense. Automated evidence collection is an input to CONTINUUM, and we may build a minimal set of collectors for the signature use case, but framework-coverage breadth is not where we compete.

## 6. Who it is for

Primary beachhead (recommendation, with reasoning in [MASTER_PRODUCT_SPEC.md §3](MASTER_PRODUCT_SPEC.md#3-initial-customer-segment)): **mid-sized regulated organisations** (roughly 1,000–10,000 employees) in financial services, insurance, healthcare, energy/utilities and regulated SaaS, that already run a modern HR system and identity provider, have at least one GRC tool or structured spreadsheet register, and have a small GRC/security-compliance team (typically 2–15 people) accountable for outcomes they cannot see directly.

Long-term market: large global enterprises (via integration with their incumbent GRC platforms) and GRC consultancies / managed service providers (as a multi-client operating layer). Both are preserved in the architecture (multi-tenancy, vendor-neutral integration, API-first) but are not the initial go-to-market.

## 7. Value proposition (hypotheses)

Each statement below is a **hypothesis**, not a validated claim. Validation plan: [MASTER_PRODUCT_SPEC.md §9](MASTER_PRODUCT_SPEC.md#9-assumptions-requiring-customer-validation).

| ID | Hypothesis | Measure that would support it |
|---|---|---|
| V1 | GRC teams will pay for a layer that reduces the time between a consequential change and a correctly scoped investigation. | Median change-to-investigation latency in pilot < 1 hour vs. baseline of days/weeks (self-reported). |
| V2 | "Verified outcome" as a first-class state changes behaviour: fewer re-opened findings, fewer audit exceptions traceable to unverified closures. | Pilot: % of closed investigations with independent verification; audit-exception rate before/after. |
| V3 | Point-in-time organisational memory materially reduces audit preparation and incident post-mortem effort. | Time to answer "what was true on date X" queries; auditor feedback. |
| V4 | Buyers value vendor neutrality because they have heterogeneous, changing system estates and do not want their intelligence layer tied to one suite. | Qualitative; win/loss reasons. |

## 8. Guiding principles

1. **Memory is a database, not a transcript.** Every fact has provenance and time. Nothing is deleted; things are superseded.
2. **Deterministic first, probabilistic second.** Business rules that can be written as rules are written as rules. AI operates on the residue: explanation, hypothesis generation, impact scoping, prioritisation. AI output is advisory until a rule or a human confirms it.
3. **Claims are not observations.** A human saying "done" and a connector reporting "disabled" are different kinds of evidence, and the system never confuses them.
4. **Explain or do not assert.** Every finding and conclusion carries its evidence references and its uncertainty. If the system cannot cite, it says it does not know.
5. **Humans own outcomes.** AI never performs high-impact remediation, never approves its own work, never declares a risk resolved.
6. **Vendor-neutral by construction.** No connector, model provider or storage engine is privileged in the domain model.
7. **Build the narrow thing properly.** Phase scope is deliberately small; the architecture is deliberately general.

## 9. Success definition for the first 18 months

Framed as outcomes, not features:

- Three or more design-partner organisations in the beachhead segment run CONTINUUM against live (read-only) HR and identity feeds, with the signature use case operating end-to-end.
- At least one design partner reports (with data) that an unverified closure was caught that their existing process would have missed.
- An external auditor at a design partner accepts CONTINUUM's investigation and verification record as audit evidence for an access-revocation control.
- The temporal memory answers point-in-time queries that the design partner's existing tools cannot.

If none of these occur by month 18, the differentiation hypothesis in [COMPETITIVE_POSITIONING.md](COMPETITIVE_POSITIONING.md) should be treated as falsified and the product direction re-examined.

## 10. Open questions requiring approval

- **OQ-V1**: Confirm the beachhead segment recommendation (mid-sized regulated organisations) over the alternatives.
- **OQ-V2**: Confirm that "lightweight GRC system of record for customers who have none" is out of scope until at least Post-build Milestone 1.
- **OQ-V3**: Confirm that write-back actions (e.g., CONTINUUM disabling an account via connector) are out of scope for the initial releases, and that CONTINUUM only *requests* and *verifies* actions in Phases 2–5.

## 11. Assurance direction: status after AP-2 (2026-12-03)

CONTINUUM's direction is that it **independently proves what the evidence supports**. An import, a passing AI assessment or a green test suite alone is not assurance. AP-2 implements this for one workflow, privileged access review: a submitted assessment is stored as an immutable version whose claims remain **asserted**; evidence and HR/identity populations are ingested, hashed and verified; deterministic, versioned tests reconcile the claims against the populations; the result is a verdict of SUPPORTED, QUALIFIED, UNSUPPORTED or INCONCLUSIVE (no scores) with explainable findings; a human then records ACCEPT, REJECT or QUALIFY separately; both are signed and the run can be replayed. An imported assessment is never displayed as independently verified. Scope limits: one control family, synthetic CSV data, no live connectors, no AI in the assurance path.
