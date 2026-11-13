# CONTINUUM — Competitive Positioning

| Field | Value |
|---|---|
| Document | COMPETITIVE_POSITIONING.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Related | [PRODUCT_VISION.md](PRODUCT_VISION.md), [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) |

---

## 1. Purpose and evidence standard

This document records what we currently know about five named vendors and states CONTINUUM's differentiation **as a hypothesis**. It uses a strict labelling scheme so that nobody downstream mistakes marketing for fact or our proposal for a proven gap.

| Label | Meaning |
|---|---|
| **[DOC-GA]** | Publicly documented in vendor product documentation or release notes, and generally available as far as we can tell. |
| **[DOC-BETA]** | Publicly documented but labelled beta/preview by the vendor. |
| **[ANN]** | Announced in a press release, blog or event; GA status not verified by us. |
| **[MKT]** | Vendor marketing claim without product documentation found; treat as unverified. |
| **[OURS]** | CONTINUUM's own architectural proposal. Not a claim about competitors. |
| **[ASSUME]** | Our unvalidated assumption. Must be tested with customers or further research. |

Research method: web search of vendor documentation, release notes, press releases and third-party coverage, performed on 2026-11-12. Depth is limited: we did not access paywalled analyst reports, run product trials, or interview customers. Several vendor sites were summarised by search tooling rather than read in full. **Every statement about a competitor below should be re-verified against the primary source before it is used externally.** Sources are listed in §7.

What we explicitly did **not** find and therefore do **not** claim: that any vendor *cannot* do bitemporal memory, cross-system consequence analysis, or independent outcome verification. Absence of documentation is not evidence of absence of capability.

## 2. Vendor-by-vendor summary

### 2.1 MetricStream

Positioning: enterprise "Connected GRC" platform for large regulated organisations; strong in operational risk, compliance, audit, cyber and third-party risk.

| Capability relevant to CONTINUUM | Status | Notes |
|---|---|---|
| Suite of context-aware AI assistants and agents embedded across risk, compliance, audit, cyber and TPRM products | [ANN]/[MKT] | Vendor pages and press (2025–2026) describe "MetricStream AI" with assistants and agents, including administration agents (Admin, Support, QA, Upgrade). We did not locate per-feature GA documentation. |
| Continuous control monitoring with real-time visibility into policy adherence | [MKT] | Marketing language; configuration and data-source documentation not located in this pass. |
| AI-driven audit evidence collection and issue escalation | [MKT] | Described as moving from periodic cycles to continuous readiness. |
| Human oversight, source-cited outputs, audit trails for AI | [MKT] | Vendor states transparent, source-cited outputs and end-to-end audit trails. |
| Third-party awards (Chartis category leader 2026; Risk.net GRC Product of the Year 2026, operational risk) | [ANN] | Third-party recognition, not capability verification. |

Implication for CONTINUUM: MetricStream is a **system of record** for large enterprises with its own AI roadmap. We should expect to integrate with it (import obligations/controls/risks; push findings and investigation outcomes back) rather than compete head-on in that segment. Its AI narrative overlaps with our "explainable, cited" language; our distinction, if any, is architectural (memory as a bitemporal store with verification semantics) and must be demonstrated, not asserted. [ASSUME]

### 2.2 ServiceNow (Integrated Risk Management, Now Assist for IRM, Continuous Authorization and Monitoring)

Positioning: platform-native GRC inside the ServiceNow workflow platform; very strong for customers already on ServiceNow for ITSM/SecOps.

| Capability relevant to CONTINUUM | Status | Notes |
|---|---|---|
| Now Assist for IRM: generative AI for summarising issues, identifying risks, reviewing controls | [DOC-GA] | Product documentation exists. |
| Agentic workflows in IRM (e.g., "Optimize GRC Issue Resolution"), issue submission/resolution agents, Risk Suggestion agent | [DOC-GA] | Documented with activation steps; running agents autonomously requires explicit configuration. May 2026 release notes list issue submission and resolution agents. |
| Model choice (Now LLM, Azure OpenAI, Google Gemini, Anthropic Claude on AWS) | [DOC-GA] | Provider abstraction at platform level. |
| Agent "Run As" controls via ACLs | [DOC-GA] | Agents execute as dynamic user or AI user. |
| Continuous Authorization and Monitoring (CAM): indicators defining acceptable/unacceptable data conditions; findings auto-generated from indicator results or attestations; NIST RMF lifecycle; SSP/SAR/POA&M outputs | [DOC-GA] | Requires IRM Advanced licence, separate subscription. Indicator-driven findings are the closest documented analogue to our rule-driven findings. |
| Access Intelligence: automated identity risk detection and remediation with ITSM support; linked to IRM | [DOC-GA]/[MKT] | Product page located; detail on orphaned-account logic not located. |
| Regional/FedRAMP restrictions on Now Assist | [DOC-GA] | Some AI features unavailable in restricted environments. |

Implication for CONTINUUM: ServiceNow can plausibly build most of what CONTINUUM proposes **for ServiceNow-centric estates**, and already has indicator-driven findings, agents, provider choice and platform-level audit. Our differentiation hypothesis against ServiceNow is (a) vendor neutrality for organisations whose HR, identity and GRC are *not* all on ServiceNow, (b) bitemporal memory with explicit claim/observation distinction, and (c) a verification model with enforced independence rules. We have **not** verified whether CAM findings or Now Assist workflows enforce independent verification before closure; this is a research item. [ASSUME]

### 2.3 Vanta

Positioning: compliance automation and trust management for growth-stage and mid-market companies; broad integration catalogue; hourly automated tests; expanding into access management and AI agents.

| Capability relevant to CONTINUUM | Status | Notes |
|---|---|---|
| Continuous monitoring via large catalogue of automated tests on a schedule (vendor and third-party figures vary: 1,200–1,400+ tests, 400+ integrations) | [DOC-GA]/[MKT] | Figures are vendor/third-party claims; the mechanism (scheduled tests against integrations) is well documented. |
| Offboarding as a first-class workflow in Access Management; automatic deprovisioning for supported systems; tasks assigned and tracked for others | [DOC-GA] | January 2026 product update. |
| Assigning deprovisioning tasks to system admins with **automatic verification of completion for integrated systems** and self-verification for manual systems | [DOC-BETA] | February 2026 open beta per Vanta product updates. **Directly overlaps our signature use case.** |
| Ongoing additions of auto-deprovisioning targets (Calendly, OpenAI, Zoom, Figma, Dropbox) | [DOC-GA] | 2026 release notes. |
| Vanta AI Agent (policy/test mismatch detection, evidence workflows); "AI Agent 2.0" | [ANN]/[DOC-GA] | Launch timing reported inconsistently across sources (mid-2025 beta, GA later; "2.0" reported January 2026). |
| Separate step to mark personnel fully offboarded after deprovisioning | [DOC-GA] | Help documentation. |

Implication for CONTINUUM: Vanta demonstrates that **automated verification of deprovisioning for integrated systems is already shipping** (beta) in the compliance-automation segment. CONTINUUM therefore must not claim "we verify offboarding and others don't". Our hypothesis is that Vanta's verification is *feature-specific* (offboarding tasks for its own integrations) whereas CONTINUUM's is a *general verification model* (any investigation, any predicate, enforced independence, bitemporal evidence) that works across a heterogeneous estate and alongside an existing GRC register. That hypothesis is unverified; Vanta's model may generalise over time. [ASSUME]

### 2.4 RegScale

Positioning: continuous controls monitoring (CCM) with a federal/FedRAMP and OSCAL heritage; "RegML" AI engine; strong in telemetry-to-control mapping.

| Capability relevant to CONTINUUM | Status | Notes |
|---|---|---|
| CCM platform linking cloud telemetry, security tools and CI/CD pipelines to compliance frameworks | [MKT]/[DOC-GA] | Platform scope described on vendor site. |
| RegML: continuous control monitoring, automated evidence collection, **triggering remediation with minimal human intervention** | [MKT]/[ANN] | Vendor press (2025–2026). Notably more autonomous in framing than our posture. |
| Cross-mapping across 250+ frameworks; OPA Rego policy evaluation; dynamic risk ledger; OSCAL SSP engine; POA&M remediation | [MKT] | Feature list from vendor site. |
| Series B (2025) funding AI agents for monitoring, evidence review, audits and risk analysis | [ANN] | Roadmap statement. |
| Gartner Hype Cycle sample vendor (2026, AI governance); Market Guide mention (regulatory intelligence) | [ANN] | Vendor-reported; underlying reports paywalled. |

Implication for CONTINUUM: RegScale's "Rego-based policy evaluation" is a documented approach to deterministic rules over telemetry, comparable to our rule engine. Its stated direction toward low-human-intervention remediation is the **opposite** of our human-in-the-loop verification posture; this is a positioning choice, not a capability gap on either side. We should expect RegScale to be strong where the customer's problem is cloud/technical control telemetry and framework mapping; CONTINUUM's proposed focus is organisational change (people, identities, vendors, obligations) with persistent investigation. [ASSUME]

### 2.5 OneTrust

Positioning: privacy, consent, data governance and increasingly GRC/tech-risk; positions itself as system of record for obligations, policies, controls, third parties and AI governance.

| Capability relevant to CONTINUUM | Status | Notes |
|---|---|---|
| Tech Risk & Compliance: 55+ frameworks, evidence broken into tasks, "collect once" evidence mapping, pre-built collectors, continuous controls monitoring across frameworks | [MKT]/[DOC-GA] | Product pages; detailed technical docs not located in this pass. |
| Third-Party Risk Agent (intake, assessment, summarisation, flagging, monitoring guidance) | [ANN] | Announced 2025. |
| OneTrust Copilot (originally in DataGuidance, extended across platform with Spring 2026 release); separate agent built on Microsoft Security Copilot (March 2025) | [ANN]/[DOC-GA] | |
| **CORIE**: a shared intelligence layer across privacy, consent, tech risk, third-party and AI governance, working with native, customer-built and third-party agents | [ANN] | Announced at TrustWeek, September 2026. **Naming and framing ("intelligence layer") overlaps with CONTINUUM's positioning.** GA scope unverified. Note: this announcement post-dates the model knowledge cutoff used in preparing this document and was found via search; it must be read in the primary source. |

Implication for CONTINUUM: OneTrust's CORIE announcement is the most direct positioning overlap found ("intelligence layer" language). As far as the search surfaced, CORIE is a layer *within the OneTrust platform* connecting OneTrust modules and agents, whereas CONTINUUM proposes a layer *across heterogeneous vendors*. Whether CORIE offers bitemporal memory, cross-system consequence analysis beyond OneTrust's data, or independent outcome verification is unknown to us. [ASSUME] This is the highest-priority competitive research item for Phase 2.

### 2.6 Adjacent categories (not researched in depth)

- Compliance automation peers to Vanta (e.g., Drata, Secureframe, Thoropass) likely have similar offboarding checks. [ASSUME]
- Identity governance (SailPoint, Saviynt, Okta Identity Governance) own the *execution* of joiner/mover/leaver and typically have their own verification of deprovisioning within IGA scope. CONTINUUM should integrate, not compete. [ASSUME]
- SOAR and workflow tools (Torq, Tines) can script "terminate → disable → open ticket" flows; they are execution engines without persistent GRC memory. [ASSUME]
- Newer AI-native GRC entrants (e.g., Trustero's multi-agent "Playbooks") exist and are moving fast. [ANN]

## 3. Capability comparison matrix (as currently understood)

Cells state what we found, with labels. Blank means "not found", **not** "absent".

| Capability | MetricStream | ServiceNow IRM/CAM | Vanta | RegScale | OneTrust | CONTINUUM |
|---|---|---|---|---|---|---|
| GRC system of record (obligations, policies, controls, risks) | Yes [DOC-GA] | Yes [DOC-GA] | Partial (frameworks/controls) [DOC-GA] | Yes (controls, OSCAL) [DOC-GA] | Yes [MKT] | **No by design** [OURS] |
| Deterministic continuous monitoring / indicators producing findings | [MKT] | Yes (CAM indicators) [DOC-GA] | Yes (automated tests) [DOC-GA] | Yes (Rego policies) [MKT] | [MKT] | Yes, rule engine [OURS] |
| Generative AI assistants/agents in GRC workflows | [ANN] | Yes [DOC-GA] | Yes [DOC-GA]/[ANN] | [ANN] | [ANN] | Enrichment only, cited, no state transitions [OURS] |
| Model-provider choice | — | Yes [DOC-GA] | — | — | — | Yes, per tenant [OURS] |
| Offboarding deprovisioning with automatic completion verification | — | — | Yes, integrated systems [DOC-BETA] | — | — | General verification model incl. this case [OURS] |
| Enforced independence rule (verifier ≠ claimant, system of record preferred) | — | — | — | — | — | Yes [OURS]; **not found elsewhere, not claimed absent** |
| Bitemporal memory (valid time + transaction time) with per-fact provenance | — | — | — | — | — | Yes [OURS]; **not found elsewhere, not claimed absent** |
| Conclusion staleness tracking (dependency invalidation) | — | — | — | — | — | Yes [OURS]; **not found elsewhere, not claimed absent** |
| Cross-vendor "intelligence layer" positioning | — | Platform-native | — | — | CORIE [ANN], within OneTrust | Vendor-neutral [OURS] |
| Autonomous remediation posture | Human-in-loop [MKT] | Configurable autonomy [DOC-GA] | Auto-deprovision for supported systems [DOC-GA] | "Minimal human intervention" [MKT] | — | No autonomous high-impact action [OURS] |

## 4. Differentiation hypothesis (restated precisely)

> CONTINUUM can differentiate through the **combination** of (1) bitemporal, provenance-per-fact organisational memory with conclusion-staleness tracking, (2) cross-system consequence analysis over a vendor-neutral estate, and (3) a general, independence-enforced verification model that distinguishes action requested, action completed and outcome verified, delivered as a layer that works alongside the customer's existing GRC, HR, identity and security systems.

Each of the three components individually has partial analogues in the market (CAM indicators, Vanta offboarding verification, OneTrust CORIE framing, RegScale Rego evaluation). The claim is that the **combination, as a persistent layer across vendors**, is not currently offered as a product. This is **[ASSUME]** until:

1. Primary-source review of ServiceNow CAM, Vanta offboarding verification, and OneTrust CORIE confirms their scope limits (research item CR-1, Phase 2).
2. Design-partner interviews confirm the three failure modes (P1–P3 in [PRODUCT_VISION.md](PRODUCT_VISION.md)) are felt and unresolved by their current tools (validation item A-01..A-04 in [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md)).
3. A working signature use case demonstrates the combination end-to-end on synthetic data (Phase 5 exit).

## 5. Positioning statements we may and may not make

**May say (with evidence):**
- "CONTINUUM is a vendor-neutral intelligence layer designed to work alongside your existing GRC, HR and identity systems."
- "CONTINUUM distinguishes action requested, action completed and outcome independently verified, and enforces that distinction."
- "CONTINUUM records what was true and when it was known, so you can answer point-in-time questions."
- "Every AI-generated statement in CONTINUUM cites the evidence it rests on or is labelled a hypothesis."

**Must not say (no supporting evidence):**
- "Competitors cannot verify outcomes." (Vanta documents automatic verification for integrated systems.)
- "Competitors have no continuous monitoring." (ServiceNow CAM, Vanta tests, RegScale CCM are documented.)
- "CONTINUUM is the only intelligence layer." (OneTrust announced CORIE.)
- Any market-size, win-rate or customer-validation claim. None exists yet.

## 6. Where CONTINUUM deliberately does not compete

| Area | Leader(s) | CONTINUUM stance |
|---|---|---|
| Framework-breadth compliance automation and evidence collection | Vanta, Drata, Secureframe, OneTrust | Integrate; consume their evidence as facts. |
| Enterprise GRC system of record | MetricStream, ServiceNow, OneTrust, Archer | Integrate; import registers, push findings and outcomes. |
| Identity execution (JML, provisioning) | SailPoint, Saviynt, Okta, Microsoft Entra | Integrate; verify, do not provision. |
| Cloud/technical control telemetry mapping | RegScale, cloud-native CSPM/CCM | Integrate later; initial focus is organisational change. |
| AI evaluation / LLM observability / agent platforms | Various | Out of scope by vision. |

## 7. Sources (accessed 2026-11-12)

MetricStream
- https://www.metricstream.com/metricstream-ai-for-grc.htm
- https://www.metricstream.com/solutions/ai-powered-grc
- https://www.metricstream.com/blog/top-grc-trends-agentic-ai-enterprise-cyber-grc-2026.html
- https://www.metricstream.com/pressnews/enterprise-grc-and-category-leader-by-chartis-research.html
- https://www.metricstream.com/pressnews/metricstream-named-grc-product-of-the-year.html
- https://www.businesswire.com/news/home/20251211904098/en

ServiceNow
- https://www.servicenow.com/docs/r/yokohama/governance-risk-compliance/grc-common-functions/now-assist-for-irm.html
- https://www.servicenow.com/docs/r/C17ZqvSaMwUVpMBg8Nc5sg/2uL2o9vf2MApjgXrxnA8dg (Now Assist for IRM release notes)
- https://www.servicenow.com/docs/r/Z61H6JNUJXKe8NNPQzK7MQ/N5xjaEAn9_dq8v8qliS1_A (Use agentic AI in Now Assist for IRM)
- https://www.servicenow.com/docs/r/58nREOfWVzvpFqFMrwRwsw/gsOWQ~tYeYmF4596EA2itQ (Activate agentic workflows)
- https://www.servicenow.com/docs/r/release-notes/grc-cam-rn.html (CAM release notes)
- https://www.servicenow.com/products/continuous-authorization-monitoring.html
- https://www.servicenow.com/community/grc-articles/introduction-to-continuous-authorization-and-monitoring-cam/ta-p/3563558
- https://www.servicenow.com/au/products/access-intel.html

Vanta
- https://vanta.com/resources/new-in-vanta-january-2026
- https://www.vanta.com/resources/new-in-vanta-may-2026
- https://help.vanta.com/en/articles/11345422-product-updates
- https://help.vanta.com/en/articles/11345609-offboarding-personnel
- https://help.vanta.com/en/articles/11345909-add-personnel-offboarding-tasks
- https://vanta.com/resources/introducing-vantas-agentic-trust-platform
- https://venturebeat.com/ai/vantas-ai-agent-wants-to-run-your-compliance-program-and-it-just-might
- https://www.helpnetsecurity.com/2025/09/09/vanta-ai-risk-management-workflows/

RegScale
- https://regscale.com/
- https://regscale.com/blog/regscale-gartner-hypecycle-ai-governance-2026/
- https://www.businesswire.com/news/home/20250917219184/en
- https://cybermagazine.com/globenewswire/3377481
- https://www.generation-nt.com/communiques-presse/regscale-collaborates-with-microsoft-to-support-accelerated-fedramp-2079959

OneTrust
- https://www.onetrust.com/news/onetrust-unveils-platform-and-product-innovations-to-govern-ai-at-enterprise-scale/
- https://www.corporatecomplianceinsights.com/onetrust-update-ai/
- https://www.corporatecomplianceinsights.com/onetrust-launches-ai-agent-built-with-microsoft-security-copilot/
- https://www.dbta.com/Editorial/News-Flashes/OneTrust-Unveils-Suite-of-AI-Agents-and-New-Capabilities-to-Deliver-AI-Ready-Governance-171459.aspx
- https://www.onetrust.com/solutions/tech-risk-and-compliance/
- https://onetrust.com/products/compliance-automation

Adjacent
- https://www.pulse.bot/ai/news/trustero-announces-ai-powered-playbooks-a-multi-agent-framework-that-uplevels-grc-practitioners-8f16c0cc-f6f0-464d-a34f-d940b0651360/
- https://kb.torq.io/en/articles/14801963-workflow-template-automated-employee-offboarding
- https://www.cyberark.com/resources/least-privilege/chasing-digital-ghosts-across-modern-iga-environments

## 8. Competitive research backlog

| ID | Item | Phase |
|---|---|---|
| CR-1 | Primary-source read of OneTrust CORIE announcement and any documentation; determine whether it is cross-vendor and whether it has temporal/verification semantics. | 2 |
| CR-2 | Primary-source read of ServiceNow CAM indicator and finding closure rules; determine whether independent verification is enforced. | 2 |
| CR-3 | Trial or documentation review of Vanta offboarding verification: which systems, what evidence, whether verifier independence is modelled. | 2 |
| CR-4 | Identify whether any vendor exposes point-in-time ("as of date") queries of control/risk state in product or API. | 3 |
| CR-5 | Survey IGA vendors' leaver verification to define the integration boundary precisely. | 3 |
| CR-6 | Track AI-native GRC entrants quarterly. | ongoing |
