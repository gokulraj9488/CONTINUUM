import { describe, expect, it } from "vitest";
import { isAllowed } from "@/lib/proxy-policy";

const U = "123e4567-e89b-12d3-a456-426614174000";

describe("the proxy allow-list", () => {
  it("forwards the Phase 4 investigation operations", () => {
    expect(isAllowed("GET", "/api/v1/investigations")).toBe(true);
    expect(isAllowed("POST", "/api/v1/investigations")).toBe(true);
    expect(isAllowed("GET", `/api/v1/investigations/${U}`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/investigations/${U}/timeline`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/investigations/${U}/export`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/investigations/${U}/export/pdf`)).toBe(true);
    expect(isAllowed("POST", "/api/v1/memory/imports")).toBe(true);
    expect(isAllowed("GET", "/api/v1/memory/imports")).toBe(false);
    expect(isAllowed("POST", `/api/v1/investigations/${U}/outcomes`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/investigations/approval-requests/${U}/decision`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/investigations/verification-requirements/${U}/attestations`)).toBe(true);
    expect(isAllowed("GET", "/api/v1/investigations/notifications")).toBe(true);
  });

  it("forwards the scenario run operations and nothing else under that prefix", () => {
    expect(isAllowed("GET", "/api/v1/scenario/runs")).toBe(true);
    expect(isAllowed("POST", "/api/v1/scenario/runs")).toBe(true);
    expect(isAllowed("GET", `/api/v1/scenario/runs/${U}`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/scenario/runs/${U}/report`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/scenario/runs/${U}/replay`)).toBe(true);
    expect(isAllowed("GET", "/api/v1/scenario/compare")).toBe(true);
    expect(isAllowed("PUT", `/api/v1/scenario/runs/${U}`)).toBe(false);
    expect(isAllowed("DELETE", `/api/v1/scenario/runs/${U}`)).toBe(false);
    expect(isAllowed("POST", `/api/v1/scenario/runs/${U}`)).toBe(false);
    expect(isAllowed("POST", `/api/v1/scenario/runs/${U}/report`)).toBe(false);
    expect(isAllowed("GET", "/api/v1/scenario/runs/not-a-uuid")).toBe(false);
  });

  it("forwards investigation template calls (FR-I-14) and nothing else under that prefix", () => {
    expect(isAllowed("GET", "/api/v1/investigation-templates")).toBe(true);
    expect(isAllowed("GET", `/api/v1/investigation-templates/${U}`)).toBe(true);
    expect(isAllowed("POST", "/api/v1/investigation-templates")).toBe(true);
    expect(isAllowed("POST", `/api/v1/investigation-templates/${U}/versions`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/investigations/${U}/template-applications`)).toBe(true);
    expect(isAllowed("PUT", `/api/v1/investigation-templates/${U}`)).toBe(false);
    expect(isAllowed("DELETE", `/api/v1/investigation-templates/${U}`)).toBe(false);
    expect(isAllowed("POST", `/api/v1/investigation-templates/${U}`)).toBe(false);
    expect(isAllowed("GET", "/api/v1/investigation-templates/not-a-uuid")).toBe(false);
  });

  it("forwards the read-only and evidence calls the screens need", () => {
    expect(isAllowed("GET", "/api/v1/intelligence/findings")).toBe(true);
    expect(isAllowed("GET", `/api/v1/intelligence/findings/${U}`)).toBe(true);
    expect(isAllowed("GET", "/api/v1/audit/records")).toBe(true);
    expect(isAllowed("POST", "/api/v1/audit/verification")).toBe(true);
    expect(isAllowed("GET", `/api/v1/memory/entities/${U}/facts`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/memory/evidence/${U}`)).toBe(true);
    expect(isAllowed("POST", "/api/v1/memory/evidence")).toBe(true);
    expect(isAllowed("POST", "/api/v1/memory/evidence/files")).toBe(true);
    expect(isAllowed("GET", `/api/v1/memory/evidence/${U}/content`)).toBe(true);
    expect(isAllowed("PUT", `/api/v1/memory/evidence/${U}/content`)).toBe(false);
    expect(isAllowed("GET", "/api/v1/memory/evidence/files")).toBe(false);
  });

  it("forwards the Phase 5 AI enrichment, policy and budget calls", () => {
    expect(isAllowed("GET", "/api/v1/enrichment/enrichments")).toBe(true);
    expect(isAllowed("GET", `/api/v1/enrichment/enrichments/${U}`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/enrichment/enrichments/${U}/trace`)).toBe(true);
    expect(isAllowed("POST", "/api/v1/enrichment/requests")).toBe(true);
    expect(isAllowed("POST", `/api/v1/enrichment/enrichments/${U}/feedback`)).toBe(true);
    expect(isAllowed("GET", "/api/v1/ai/policy")).toBe(true);
    expect(isAllowed("POST", "/api/v1/ai/policy")).toBe(true);
    expect(isAllowed("GET", "/api/v1/ai/budget")).toBe(true);
    expect(isAllowed("GET", "/api/v1/ai/catalogue")).toBe(true);
    expect(isAllowed("GET", `/api/v1/memory/facts/${U}`)).toBe(true);
    expect(isAllowed("GET", "/api/v1/memory/conclusions/stale")).toBe(true);
    expect(isAllowed("POST", "/api/v1/ai/budget")).toBe(false);
    expect(isAllowed("POST", `/api/v1/enrichment/enrichments/${U}`)).toBe(false);
    expect(isAllowed("POST", "/api/v1/memory/conclusions/stale")).toBe(false);
  });

  it("does not forward anything that writes facts, rules, sources, actors or policy", () => {
    expect(isAllowed("POST", "/api/v1/memory/facts")).toBe(false);
    expect(isAllowed("POST", "/api/v1/memory/entities")).toBe(false);
    expect(isAllowed("POST", `/api/v1/memory/entities/${U}/erasure`)).toBe(false);
    expect(isAllowed("POST", "/api/v1/intelligence/rules")).toBe(false);
    expect(isAllowed("POST", `/api/v1/intelligence/findings/${U}`)).toBe(false);
    expect(isAllowed("POST", "/api/v1/integration/events")).toBe(false);
    expect(isAllowed("POST", "/api/v1/integration/sources")).toBe(false);
    expect(isAllowed("POST", "/api/v1/actors")).toBe(false);
    expect(isAllowed("GET", "/api/v1/platform/policy-rollouts")).toBe(false);
    expect(isAllowed("GET", "/api/v1/outbox/dead")).toBe(false);
  });

  it("forwards the tenant roles-and-permissions calls (FR-A-02) and nothing else under platform", () => {
    expect(isAllowed("GET", "/api/v1/platform/policy")).toBe(true);
    expect(isAllowed("POST", "/api/v1/platform/policy/changes")).toBe(true);
    expect(isAllowed("PUT", `/api/v1/platform/actors/${U}/custom-roles`)).toBe(true);
    expect(isAllowed("POST", "/api/v1/platform/policy")).toBe(false);
    expect(isAllowed("PUT", "/api/v1/platform/policy/changes")).toBe(false);
    expect(isAllowed("GET", "/api/v1/platform/policy/changes")).toBe(false);
    expect(isAllowed("PUT", "/api/v1/platform/actors/not-a-uuid/custom-roles")).toBe(false);
    expect(isAllowed("PUT", `/api/v1/platform/actors/${U}/roles`)).toBe(false);
    expect(isAllowed("POST", "/api/v1/platform/policy-rollouts")).toBe(false);
  });

  it("does not allow other methods, other prefixes or odd paths", () => {
    expect(isAllowed("DELETE", `/api/v1/investigations/${U}`)).toBe(false);
    expect(isAllowed("PUT", `/api/v1/investigations/${U}`)).toBe(false);
    expect(isAllowed("GET", "/actuator/health")).toBe(false);
    expect(isAllowed("GET", "/v3/api-docs")).toBe(false);
    expect(isAllowed("GET", "/api/v1/investigations/../actors")).toBe(false);
    expect(isAllowed("GET", "/api/v1/investigations//x")).toBe(false);
    expect(isAllowed("GET", "/api/v1/investigations/a.b")).toBe(false);
    expect(isAllowed("GET", "/api/v1/investigations/%2e%2e")).toBe(false);
    expect(isAllowed("GET", "https://evil.example/api/v1/investigations")).toBe(false);
    expect(isAllowed("GET", "/api/v1/memory/entities/not-a-uuid/facts")).toBe(false);
  });
});

describe("the proxy allow-list for assurance", () => {
  it("forwards the assurance operations the screens need", () => {
    for (const r of ["evidence", "snapshots", "assessments", "runs", "tests", "retention"]) {
      expect(isAllowed("GET", `/api/v1/assurance/${r}`)).toBe(true);
    }
    expect(isAllowed("GET", "/api/v1/assurance/evidence/deletions")).toBe(true);
    expect(isAllowed("GET", `/api/v1/assurance/runs/${U}`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/assurance/runs/${U}/reviews`)).toBe(true);
    // Read-only evidence viewer: GET only, never a write to the content path.
    expect(isAllowed("GET", `/api/v1/assurance/evidence/${U}/content`)).toBe(true);
    for (const m of ["POST", "PUT", "DELETE", "PATCH"]) {
      expect(isAllowed(m, `/api/v1/assurance/evidence/${U}/content`)).toBe(false);
    }
    expect(isAllowed("GET", "/api/v1/assurance/evidence/not-a-uuid/content")).toBe(false);
    expect(isAllowed("POST", "/api/v1/assurance/runs")).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/runs/${U}/replay`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/runs/${U}/reviews`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/evidence/${U}/purge`)).toBe(true);
    // AP-3
    expect(isAllowed("GET", `/api/v1/assurance/runs/${U}/staleness`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/assurance/runs/${U}/reassessments`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/runs/${U}/reassess`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/runs/${U}/findings/3/investigation`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/investigations/${U}/findings`)).toBe(true);
    expect(isAllowed("GET", `/api/v1/assurance/investigations/${U}/explanation`)).toBe(true);
    expect(isAllowed("GET", "/api/v1/assurance/sources")).toBe(true);
    expect(isAllowed("GET", "/api/v1/assurance/sources/entra-id/fetches")).toBe(true);
    expect(isAllowed("PUT", "/api/v1/assurance/sources/entra-id")).toBe(true);
    expect(isAllowed("POST", "/api/v1/assurance/sources/entra-id/sync")).toBe(true);
    expect(isAllowed("PUT", "/api/v1/assurance/sources/entra-id/schedule")).toBe(true);
    // Only the known source, and nothing else under it.
    expect(isAllowed("PUT", "/api/v1/assurance/sources/other")).toBe(false);
    expect(isAllowed("DELETE", "/api/v1/assurance/sources/entra-id")).toBe(false);
    expect(isAllowed("POST", `/api/v1/assurance/runs/${U}/findings/x/investigation`)).toBe(false);
    expect(isAllowed("POST", `/api/v1/assurance/evidence/${U}/hold/release`)).toBe(true);
    expect(isAllowed("PUT", "/api/v1/assurance/retention/RESTRICTED")).toBe(true);
  });

  it("forwards evidence content only as a signed-in GET (read-only viewer), and never malformed paths", () => {
    // AP-2 blocked this path; the showcase remediation (F4) allows exactly this one read, which the backend
    // authorises per role and tenant, re-verifies against the stored hash and audits. No write method exists.
    expect(isAllowed("GET", `/api/v1/assurance/evidence/${U}/content`)).toBe(true);
    expect(isAllowed("POST", `/api/v1/assurance/evidence/${U}/content`)).toBe(false);
    expect(isAllowed("GET", `/api/v1/assurance/evidence/${U}/content/x`)).toBe(false);
    expect(isAllowed("DELETE", `/api/v1/assurance/evidence/${U}`)).toBe(false);
    expect(isAllowed("PUT", "/api/v1/assurance/retention/UNKNOWN")).toBe(false);
    expect(isAllowed("GET", "/api/v1/assurance/runs/not-a-uuid")).toBe(false);
    expect(isAllowed("POST", `/api/v1/assurance/tests`)).toBe(false);
  });
});
