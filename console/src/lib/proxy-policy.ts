/**
 * The console talks to the CONTINUUM REST API only through its own server (a thin proxy). This file
 * decides which API calls the proxy will forward. Everything else is refused before it leaves the
 * console, so the console cannot be used as a general-purpose tunnel into the API. It is an
 * allow-list of paths and methods; authorisation itself is always decided by the backend.
 */

const UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

type Rule = { method: "GET" | "POST" | "PUT"; pattern: RegExp };

const RULES: Rule[] = [
  // Phase 4: investigations, actions, claims, approvals, verification, outcomes, export, notifications
  { method: "GET", pattern: /^\/api\/v1\/investigations(\/[A-Za-z0-9/_-]+)?$/ },
  { method: "POST", pattern: /^\/api\/v1\/investigations(\/[A-Za-z0-9/_-]+)?$/ },
  // Investigation templates (FR-I-14): list, read, define, revise. Applying one is under investigations.
  { method: "GET", pattern: new RegExp(`^/api/v1/investigation-templates(/${UUID})?$`) },
  { method: "POST", pattern: /^\/api\/v1\/investigation-templates$/ },
  { method: "POST", pattern: new RegExp(`^/api/v1/investigation-templates/${UUID}/versions$`) },
  // Findings (read only)
  { method: "GET", pattern: new RegExp(`^/api/v1/intelligence/findings(/${UUID})?$`) },
  // Audit history and chain verification
  { method: "GET", pattern: /^\/api\/v1\/audit\/records$/ },
  { method: "POST", pattern: /^\/api\/v1\/audit\/verification$/ },
  // Names of people (administrators only; others are refused by the backend)
  { method: "GET", pattern: /^\/api\/v1\/actors$/ },
  // Evidence references and the entities they and the facts are about
  { method: "GET", pattern: new RegExp(`^/api/v1/memory/evidence/${UUID}$`) },
  { method: "POST", pattern: /^\/api\/v1\/memory\/evidence$/ },
  // FR-M-11: evidence whose bytes CONTINUUM keeps (sealed, hash computed) and their audited,
  // re-verified read; the backend authorises per role (never the AI actor) and tenant
  { method: "POST", pattern: /^\/api\/v1\/memory\/evidence\/files$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/memory/evidence/${UUID}/content$`) },
  // FR-M-12: import of obligations, policies, controls and risks (asserted facts by the importer)
  { method: "POST", pattern: /^\/api\/v1\/memory\/imports$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/memory/entities/${UUID}(/facts)?$`) },
  // Phase 5: AI enrichment (read, request, rate), the explainability trace, the tenant AI policy,
  // budget and catalogue, cited facts, and potentially outdated conclusions
  { method: "GET", pattern: new RegExp(`^/api/v1/enrichment/enrichments(/${UUID}(/trace)?)?$`) },
  { method: "POST", pattern: /^\/api\/v1\/enrichment\/requests$/ },
  { method: "POST", pattern: new RegExp(`^/api/v1/enrichment/enrichments/${UUID}/feedback$`) },
  { method: "GET", pattern: /^\/api\/v1\/ai\/(policy|budget|catalogue)$/ },
  { method: "POST", pattern: /^\/api\/v1\/ai\/policy$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/memory/facts/${UUID}$`) },
  { method: "GET", pattern: /^\/api\/v1\/memory\/conclusions\/stale$/ },
  // Product evolution: evidence register, change intelligence (rules, runs), integrations (read)
  { method: "GET", pattern: /^\/api\/v1\/memory\/evidence$/ },
  { method: "GET", pattern: /^\/api\/v1\/enrichment\/recent$/ },
  { method: "GET", pattern: /^\/api\/v1\/intelligence\/rules$/ },
  { method: "GET", pattern: /^\/api\/v1\/intelligence\/rules\/[A-Za-z0-9_-]+\/versions\/[0-9]+$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/intelligence/runs/${UUID}$`) },
  { method: "POST", pattern: /^\/api\/v1\/intelligence\/runs\/(dry-run|replay)$/ },
  { method: "GET", pattern: /^\/api\/v1\/intelligence\/webhooks$/ },
  { method: "GET", pattern: /^\/api\/v1\/integration(\/(sources|events|rejections))?$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/integration/events/${UUID}$`) },
  // Cryptographic trust: signatures, verification, decision records and replay
  { method: "GET", pattern: /^\/api\/v1\/trust\/(summary|signatures|public-keys|decisions)$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/trust/decisions/${UUID}$`) },
  { method: "POST", pattern: /^\/api\/v1\/trust\/verify$/ },
  { method: "POST", pattern: new RegExp(`^/api/v1/trust/decisions/${UUID}/replay$`) },
  // Organisation administration (product sign-in; the backend decides who may)
  { method: "GET", pattern: /^\/api\/v1\/organisation(\/(me|members|invitations|events))?$/ },
  { method: "PUT", pattern: /^\/api\/v1\/organisation$/ },
  { method: "POST", pattern: /^\/api\/v1\/organisation\/invitations$/ },
  { method: "POST", pattern: new RegExp(`^/api/v1/organisation/invitations/${UUID}/revoke$`) },
  { method: "POST", pattern: new RegExp(`^/api/v1/organisation/members/${UUID}/(role|suspend|reactivate|remove)$`) },
  // FR-A-02: the tenant's roles and permissions (read, change with a reason) and custom-role
  // assignment; the backend enforces who may and refuses unsafe changes
  { method: "GET", pattern: /^\/api\/v1\/platform\/policy$/ },
  { method: "POST", pattern: /^\/api\/v1\/platform\/policy\/changes$/ },
  { method: "PUT", pattern: new RegExp(`^/api/v1/platform/actors/${UUID}/custom-roles$`) },
  // AI providers: organisation-held keys (write-only), connectivity test, usage
  { method: "GET", pattern: /^\/api\/v1\/ai\/providers(\/usage)?$/ },
  { method: "PUT", pattern: /^\/api\/v1\/ai\/providers\/[a-z][a-z0-9-]{1,30}\/credential$/ },
  { method: "POST", pattern: /^\/api\/v1\/ai\/providers\/[a-z][a-z0-9-]{1,30}\/(credential\/revoke|test)$/ },
  // AP-2: independent assurance (evidence, populations, assessments, runs, reviews, replay).
  // Evidence content is forwarded only by the single read-only rule below (showcase F4).
  { method: "GET", pattern: /^\/api\/v1\/assurance\/(evidence|snapshots|assessments|runs|tests|retention)$/ },
  { method: "GET", pattern: /^\/api\/v1\/assurance\/evidence\/deletions$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/assurance/(evidence|snapshots|assessments|runs)/${UUID}$`) },
  { method: "GET", pattern: new RegExp(`^/api/v1/assurance/runs/${UUID}/reviews$`) },
  // Read-only evidence viewer: the backend re-verifies the hash, authorises the caller and audits the read.
  { method: "GET", pattern: new RegExp(`^/api/v1/assurance/evidence/${UUID}/content$`) },
  { method: "POST", pattern: /^\/api\/v1\/assurance\/(evidence|snapshots|assessments|runs)$/ },
  { method: "POST", pattern: new RegExp(`^/api/v1/assurance/runs/${UUID}/(replay|reviews)$`) },
  { method: "POST", pattern: new RegExp(`^/api/v1/assurance/evidence/${UUID}/(verify|hold|hold/release|purge)$`) },
  { method: "PUT", pattern: /^\/api\/v1\/assurance\/retention\/(LOW|MEDIUM|HIGH|RESTRICTED)$/ },
  // AP-3: change intelligence (staleness, human-started reassessment), investigation of findings,
  // and the live Entra source. Staleness is shown; reassessment and investigation are person-started.
  { method: "GET", pattern: new RegExp(`^/api/v1/assurance/runs/${UUID}/(staleness|reassessments)$`) },
  { method: "POST", pattern: new RegExp(`^/api/v1/assurance/runs/${UUID}/reassess$`) },
  { method: "POST", pattern: new RegExp(`^/api/v1/assurance/runs/${UUID}/findings/[0-9]{1,6}/investigation$`) },
  { method: "POST", pattern: new RegExp(`^/api/v1/assurance/investigations/${UUID}/findings$`) },
  { method: "GET", pattern: new RegExp(`^/api/v1/assurance/investigations/${UUID}/explanation$`) },
  { method: "GET", pattern: /^\/api\/v1\/assurance\/sources(\/entra-id\/fetches)?$/ },
  { method: "PUT", pattern: /^\/api\/v1\/assurance\/sources\/entra-id$/ },
  { method: "POST", pattern: /^\/api\/v1\/assurance\/sources\/entra-id\/sync$/ },
  { method: "PUT", pattern: /^\/api\/v1\/assurance\/sources\/entra-id\/schedule$/ },
  // Unified demonstration: scenario runs. Starting and replaying are further limited by the backend
  // to organisations the operator designated as synthetic showcases.
  { method: "GET", pattern: /^\/api\/v1\/scenario\/(runs|compare)$/ },
  { method: "GET", pattern: new RegExp(`^/api/v1/scenario/runs/${UUID}(/report)?$`) },
  { method: "POST", pattern: /^\/api\/v1\/scenario\/runs$/ },
  { method: "POST", pattern: new RegExp(`^/api/v1/scenario/runs/${UUID}/replay$`) },
];

/** True when the proxy may forward this call. `path` has no query string. */
export function isAllowed(method: string, path: string): boolean {
  if (!/^\/[A-Za-z0-9/_-]+$/.test(path) || path.includes("//")) return false;
  const m = method.toUpperCase();
  return RULES.some((r) => r.method === m && r.pattern.test(path));
}
