# CONTINUUM — Security, Privacy, Tenancy and Trust

| Field | Value |
|---|---|
| Document | SECURITY_AND_TRUST.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Related | [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) |

CONTINUUM will hold some of the most sensitive data a customer has: who was fired and when, which accounts are over-privileged, which controls are failing, what the organisation concluded about its own risks. A customer who cannot trust the layer will not connect their systems to it. This document sets the requirements and the design posture. Identifiers are SEC-nn and are referenced from the roadmap acceptance criteria.

---

## 1. Threat model (summary)

| Threat | Asset at risk | Primary controls |
|---|---|---|
| T1. Cross-tenant data exposure (bug or attack) | All tenant data | Tenant context mandatory; row-level security; isolation tests; dedicated-DB tier (SEC-10..13) |
| T2. Compromised connector credentials | Customer source systems | Least-privilege, read-only by default; secrets manager; rotation; scoped tokens; write-back off (SEC-20..24) |
| T3. Tampering with investigation or verification history (insider, including CONTINUUM operators) | Evidentiary value | Append-only, hash-chained audit; external anchoring; separation of duties (SEC-30..34) |
| T4. Prompt injection via connector payloads or evidence content into AI reasoning | Integrity of enrichment | Structured context, not raw payloads; citation validation; AI has no side effects (SEC-40..45) |
| T5. Sensitive data leakage to model providers | Confidentiality, regulatory | Per-tenant AI policy; data minimisation; provider contractual controls; option to disable AI (SEC-41, SEC-43) |
| T6. Over-privileged users or AI performing high-impact actions | Customer environment | Fine-grained authorisation; approvals; AI cannot transition state (SEC-50..56) |
| T7. Loss or corruption of memory | Availability and integrity | Backups, point-in-time recovery, immutability of raw events (SEC-60..62) |
| T8. Privacy non-compliance (data subject rights, retention) | Legal | Tombstoning, retention classes, residency (SEC-70..74) |
| T9. Supply chain (dependencies, model providers, connectors) | Platform integrity | SBOM, dependency scanning, signed builds, provider review (SEC-80..82) |

> **Threat model review (Phase 2, P2-AC-10).** Threats T1 to T9 were reviewed against the implemented code, schema and tests. T1 (cross-tenant exposure), T3 (tampering with history), T6 (over-privileged users) and T8 (privacy) have implemented controls with executed evidence. T2 (connector credentials), T4 and T5 (AI-related) are not applicable until connectors and AI exist. *Phase 5 (2026-11-16):* T4 and T5 now have implemented controls with executed evidence (`ContextPackagePrivacyIT`, `CitationValidatorTest`, `EnrichmentNeverChangesStateIT`, `AiActorPolicyIT`); the Phase 5 security review is [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md) and its threat model [PHASE5_AI_SECURITY_MODEL.md](PHASE5_AI_SECURITY_MODEL.md). T7 (loss of memory) and T9 (supply chain) are only partly covered: no backup or restore drill and no signed builds yet. Residual risks and findings are recorded in [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md). New residual risks identified in Phase 2: a compromised application process can set any tenant context (SR-01); erasure does not reach backups, replicas or dead tuples before vacuum (SR-02); a hash chain alone does not detect tail truncation or a consistent rewrite (SR-03).

## 2. Security principles

1. **Tenant is the first key.** Every table, every query, every cache key, every log line, every AI context package starts with the tenant.
2. **Read-only until proven necessary.** Connectors are read-only by default. Write-back is a separately licensed, separately approved capability.
3. **Claims are not permissions.** A human saying something is done does not grant the system the right to believe it; a model saying something is true does not grant it the right to record it as observed.
4. **Evidence is immutable; views are not.** The audit log and raw events cannot be edited by anyone, including operators. Presentation can be redacted.
5. **Least privilege, by role and by scope.** Roles grant capabilities; scopes (org unit, entity class, impact class) bound them.
6. **Separation of duties is modelled, not assumed.** Independence rules on verification and approval are enforced from identity, not from job titles typed into a form.
7. **Assume the model provider is outside the trust boundary.** Minimise what crosses it; record what crossed it.

## 3. Identity and authentication

| ID | Requirement |
|---|---|
| SEC-01 | Human users authenticate through the customer's identity provider via OIDC or SAML; local passwords are disabled for production tenants. |
| SEC-02 | Service-to-service and API clients use short-lived tokens issued per tenant with explicit scopes. |
| SEC-03 | MFA is required for roles that can approve, record outcomes, or administer connectors and rules; enforced through the IdP policy and verified by claims. |
| SEC-04 | Sessions for approver and administrator roles have shorter lifetimes and require re-authentication for high-impact operations (step-up). |
| SEC-05 | Every authenticated principal maps to an `Actor` record; system processes are named actors (e.g., `system:verification-runner`) and never impersonate humans. |

## 4. Tenancy and isolation

| ID | Requirement |
|---|---|
| SEC-10 | Default isolation tier is **pooled**: shared database with `tenant_id` on every row and database-enforced row-level security bound to the session's tenant context (ADR-012). |
| SEC-11 | An upper tier provides **dedicated** database instances (and optionally dedicated object-store buckets and encryption keys) for customers who require it. The application code is identical across tiers. |
| SEC-12 | The data access layer refuses any query without a tenant context; this is a compile-time or startup-time check where the language allows, and a runtime check always. |
| SEC-13 | Automated isolation tests run in CI: for every API endpoint and background job, a cross-tenant access attempt must fail and must be logged. |
| SEC-14 | Caches, queues, search indexes and AI context packages are tenant-partitioned; no shared cache keys across tenants. |
| SEC-15 | Per-tenant encryption keys for evidence blobs and for sensitive columns (envelope encryption via a KMS). Key destruction supports cryptographic erasure for tenant offboarding. |
| SEC-16 | Tenant data residency is a tenant attribute; all storage and processing for that tenant stays within the chosen region, including model-provider endpoints where the provider offers regional endpoints (otherwise AI is disabled or restricted for that tenant). |

## 5. Authorisation model

### 5.1 Roles (initial)

| Role | Capabilities (summary) |
|---|---|
| `tenant_admin` | Manage users, roles, tenant policy. Cannot approve risk acceptance or record outcomes by default (separation from operations). |
| `integration_admin` | Register and configure connectors, credentials, mappings. Cannot author rules. |
| `rule_author` | Create, test, activate rules. Cannot configure connectors. |
| `analyst` | Triage findings; create and work investigations; request actions; record outcomes except `risk_accepted`. |
| `action_owner` | View assigned actions; claim completion; attach evidence. Cannot verify own actions. |
| `verifier` | Record independent attestations where connector read-back is unavailable. Cannot be the claimant of the same action. |
| `approver` | Approve/reject high-impact actions and exceptions within scope. |
| `risk_acceptor` | Record `risk_accepted` outcomes within scope and impact class. |
| `auditor_readonly` | Read everything within scope, including audit log and reasoning traces; export; no writes. Phase 5: also reads enrichments, explainability traces and raw model output; cannot rate or request enrichment. |
| `ai_system` (Phase 5) | Held only by the system actor `system:continuum-ai` (a database trigger reserves the role for it and it for the role). Allowed: `enrichment.system` and five reads (`finding.read`, `memory.fact.read`, `memory.entity.read`, `memory.evidence.read`, `investigation.read`). Every other action the application defines is an explicit DENY (SEC-54), checked exhaustively by `AiActorPolicyIT`. |
| `external_auditor` | Time-boxed, scope-limited read access; no reasoning-trace access by default (tenant-configurable). |
| `platform_operator` (CONTINUUM staff) | Operate infrastructure; **no** access to tenant domain data without a customer-approved, time-boxed, audited break-glass grant. |

### 5.2 Scopes and attributes

Roles are granted with scopes: organisational unit subtree, entity classes (e.g., only identity/access findings), impact classes (low/medium/high/critical). Authorisation decisions evaluate `(actor, action, resource, context)` where context includes impact class, the resource's scope, and relationships (e.g., `actor is claimant of action` blocks `verify`). Policies are stored as versioned data and evaluated by a policy engine (ADR-011).

### 5.3 Separation-of-duty rules (enforced)

| ID | Rule |
|---|---|
| SEC-50 | The claimant of a remediation action cannot record its verification result. |
| SEC-51 | The requester of a high-impact action cannot approve it. |
| SEC-52 | The owner of an investigation cannot record `risk_accepted` for it. |
| SEC-53 | A rule author cannot activate their own rule in production without a second `rule_author` or `tenant_admin` approval (configurable; default on). |
| SEC-54 | AI system actors have no permission to invoke any state-transition command, approval, verification or outcome operation. This is enforced by policy and by the absence of such code paths in the AI reasoning service. |
| SEC-55 | `platform_operator` cannot read tenant domain data; break-glass grants are tenant-approved, time-boxed, and generate audit records visible to the tenant. |
| SEC-56 | Write-back actions (when introduced) require a specific role, per-action approval policy, and are logged with the full request and response. |

## 6. Connector and credential security

| ID | Requirement |
|---|---|
| SEC-20 | Connector credentials are stored only in a secrets manager; the application receives short-lived references, never plaintext at rest in the database. |
| SEC-21 | Connectors request the minimum scopes: read employee lifecycle events and directory state; no write scopes unless write-back is enabled for that connector. |
| SEC-22 | Credential rotation is supported without downtime; rotation events are audited. |
| SEC-23 | Inbound webhooks are authenticated (signature verification or mTLS) and rate-limited per connector; unauthenticated payloads are rejected before persistence. |
| SEC-24 | Raw event payloads are stored encrypted and are accessible only to `integration_admin` and `auditor_readonly` by default; rule and AI components receive normalised facts, not raw payloads. |
| SEC-25 | Connector code (including third-party connectors in future) runs with an allowlist of outbound destinations and no access to other tenants' secrets. |

## 7. Audit, immutability and evidentiary integrity

| ID | Requirement |
|---|---|
| SEC-30 | The audit log is append-only at the database level (no UPDATE/DELETE grants to application roles) and hash-chained per tenant: each record stores the hash of the previous record and of its own content. |
| SEC-31 | Anchor hashes (e.g., the chain head) are periodically exported to customer-controlled storage or a customer-visible location so the customer can detect operator tampering (ADR-006). |
| SEC-32 | A verification utility recomputes the chain and reports the first divergence; it is runnable by `auditor_readonly`. |

> **Phase 2 status (see [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md)).** SEC-30, SEC-32, SEC-33 and SEC-35 are implemented and tested. SEC-31 (external anchoring) is **not** implemented. A hash chain alone detects modification, deletion and reordering inside the chain but **not** tail truncation or a consistent full rewrite by someone able to write to the database; those limits are demonstrated by tests and are why SEC-31 remains a post-build milestone 1 requirement.
| SEC-33 | Raw events, evidence blobs and reasoning traces are write-once; content hashes are recorded in the audit log at creation. |
| SEC-34 | Approval decision packages are snapshotted as evidence so later memory changes cannot alter what an approver saw. |
| SEC-35 | Audit records include: actor, actor type (human / named process), tenant, operation, subject references, timestamp, correlation ID, reason (where supplied), and before/after references (not full copies of PII). |

## 8. AI-specific controls

| ID | Requirement |
|---|---|
| SEC-40 | The AI reasoning service receives a **structured context package** built by code from memory, with per-field inclusion rules; it never receives raw connector payloads, free-text evidence blobs or user-pasted content without explicit, logged inclusion. |
| SEC-41 | Per-tenant AI policy defines: allowed providers, regional endpoints, whether evidence text may be included, PII categories that must be redacted or pseudonymised before invocation, and whether AI is enabled at all. |
| SEC-42 | Model outputs are parsed against a strict schema; statements with citations to IDs not in the context package are discarded and counted (citation-rejection metric). |
| SEC-43 | Every invocation is recorded: provider, model version, template version, context package hash, output, token counts, cost, latency. Context package contents are retained per tenant retention policy, with the same access controls as evidence. *Phase 5 clarification:* stored packages and outputs contain pseudonyms and redaction markers, never real personal values (SEC-41, D5-13), so the personal-data erasure function need not reach them; human correction text (SEC-46) is covered by erasure. Raw model output is readable by `auditor_readonly` only (`enrichment.raw.read`). |
| SEC-44 | AI components run with a principal that can read memory within tenant scope and write only `Enrichment` records; **no facts of any basis**, and no other permissions. *(Amended in Phase 5, decision D5-04: the earlier wording allowed `inferred` facts; the Phase 5 pipeline persists validated Enrichment records only, and the `inference_engine` role of V003 stays unused.)* The AI actor shares the application's database role: the separation is enforced by the application's authorisation boundary and build-time module rules, not by PostgreSQL privileges (residual risk recorded in [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md)). |
| SEC-45 | Prompt-injection defence: evidence or event text that is included in a context package is delimited and labelled as untrusted data in the template; templates are reviewed; outputs that attempt to issue instructions or reference tools are rejected by schema. *Phase 5:* free text (evidence text, human-entered text) is excluded from packages by default and can be included only when both the tenant policy and the platform operator allow it (`continuum.ai.free-text-inclusion-permitted`, off by default); included text is scrubbed, capped at 500 characters and placed in `untrustedText` fields; statements with links, markup or control characters are rejected (`FORBIDDEN_CONTENT`); the model has no tools. Injection is limited and measured, not prevented. |
| SEC-46 | Human correction of AI output (FR-E-03) is stored as human-asserted data and is used to improve templates through an engineering release process, never through autonomous self-modification. |

## 9. Data protection and privacy

| ID | Requirement |
|---|---|
| SEC-60 | Encryption in transit (TLS 1.2+) everywhere, including internal service-to-service; encryption at rest for all stores. |
| SEC-61 | Backups are encrypted, tested by restore drills each phase, and support point-in-time recovery; raw events and the audit log are included. |
| SEC-62 | Disaster recovery targets for pilot: RPO ≤ 1 hour, RTO ≤ 8 hours; to be tightened for GA. |
| SEC-70 | **Data minimisation**: connectors map only the fields the canonical schema needs; mapping definitions make included fields explicit and reviewable. |
| SEC-71 | **Retention classes** per entity/evidence type, configurable per tenant, with legal-hold override. |
| SEC-72 | **Data subject erasure** is implemented as tombstoning (FR-M-09): personal content is removed from facts and evidence, structural history (that facts existed, their times, their types) is retained, and the erasure is itself audited. Phase 2 limits: it clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure. |
| SEC-73 | **Purpose limitation**: CONTINUUM processes personal data for GRC purposes defined in the tenant agreement; the AI policy cannot expand this. |
| SEC-74 | Privacy impact assessment is produced for the signature use case (employee termination data is sensitive HR data in most jurisdictions) before any real-data pilot. |

## 10. Platform and supply chain

| ID | Requirement |
|---|---|
| SEC-80 | Software bill of materials generated per build; dependency vulnerability scanning blocks releases on critical findings. |
| SEC-81 | Builds are reproducible and signed; deployments verify signatures. |
| SEC-82 | Model providers and third-party connectors undergo a documented review (data handling, residency, retention, sub-processors) before being enabled for any tenant. |
| SEC-83 | Secure development lifecycle: threat model updated each phase; security review gate in the phase exit criteria ([PHASE_ROADMAP.md](PHASE_ROADMAP.md)). |

## 11. Compliance posture (target, not current)

CONTINUUM's own compliance programme is a credibility requirement for selling into regulated organisations. Targets (not commitments) in order: SOC 2 Type I during Post-build Milestone 1 (Pilot Readiness and Hardening), SOC 2 Type II within 12 months of GA, ISO/IEC 27001 thereafter. The product's audit log, verification model and immutable evidence are designed so that CONTINUUM can use itself for its own control evidence. This is a useful demonstration but is not a customer proposition.

## 12. Trust features visible to customers

| Feature | Why it matters to the buyer |
|---|---|
| Tenant-visible audit chain anchors | They can prove to their auditor that we did not alter history. |
| Reasoning traces with provider and version | They can show a regulator what the AI saw and said. |
| Independence enforcement | They can show that "verified" meant something. |
| AI kill-switch and provider choice per tenant | They can meet their own AI governance policies. |
| Read-only by default | Security teams can approve the integration without a change-control fight. |
| Export of full investigation records | They are not locked in; their evidence is theirs. |

## 13. Open security questions

| ID | Question | Default |
|---|---|---|
| OQ-S1 | Should `external_auditor` see reasoning traces by default? | No; tenant can enable. |
| OQ-S2 | Should pooled-tier tenants have the option of customer-managed keys (BYOK)? | Dedicated tier only, initially. |
| OQ-S3 | Which regions are offered at pilot? | Decide with design partners (ADR-013). |
| OQ-S4 | Do we allow tenant-authored AI prompt templates? | No in Phases 2–5 and the post-build milestones; templates are product-managed. |

## AP-3 addendum: control families, change intelligence, live source (2026-12-07)

Entra source: secrets resolved only via SecretProvider by reference, never stored in the database or logged; endpoints are deployment configuration only; HTTPS (or loopback for the stub), no redirects, paging links must stay on the configured host; fail closed on any partial or invalid sync; tenant isolation by forced RLS on all new tables; new actions ASSURANCE_INVESTIGATION_LINK, ASSURANCE_SOURCE_MANAGE/SYNC/READ with explicit `ai_system` DENY rules (policy rules now 290). Reassessment differences hold tokens and ids only, so erasure of subjects remains complete. Not verified: behaviour against a real Entra directory (PENDING EXTERNAL ACCESS; procedure in AP_3_ENTRA_VALIDATION.md).

AI explanation of runs (ASSURANCE_EXPLANATION): the model sees only tokenised aliases of run items (verdict, tests, limitations, claims, findings, evidence statuses, populations, decisions); no identities, no evidence content, no raw ids. Claim text asserted by an AI tool is passed as untrusted text and never as instruction. The provider output is schema-validated, every claim must cite an item of this run, an undeclared alias, wrong citation type, uncited claim or an all-hypothesis answer is rejected and nothing is stored. The request is authorised for the requesting person against `assurance.run.read`; the AI actor stays denied every assurance action; provider failure leaves the run unchanged. Tests: AssuranceExplanationIT (hallucinated reference, unsupported claim, wrong citation type, provider failure, prompt-injection text absent from the model view, tenant and right checks), AiActorPolicyIT, ArchitectureTest.
