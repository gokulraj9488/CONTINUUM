import { describe, expect, it } from "vitest";
import type { EventView, FindingSummary, Investigation, RequirementView } from "@/lib/types";
import { approvalIdsOf, isPending, openRequirements, uninvestigated, verificationCounts } from "@/lib/workqueue";

const base: Investigation = {
  investigationId: "i1",
  title: "T",
  priority: "HIGH",
  state: "INVESTIGATING",
  ownerId: "o",
  scopeEntityIds: [],
  findingIds: ["f1"],
  actions: [],
  requirements: [],
  outcomes: [],
  createdAt: "2026-01-01T00:00:00Z",
  alreadyExisted: false,
  detailsVersion: 1,
};

const ev = (kind: string, payload: Record<string, unknown>): EventView => ({ seq: 1, kind, actorId: "a", at: "2026-01-01T00:00:00Z", payload });

const req = (latest: RequirementView["latestResult"]): RequirementView => ({
  requirementId: "r",
  predicate: {},
  method: "CONNECTOR_READBACK",
  independenceRule: "SOURCE_NOT_CLAIMANT",
  required: true,
  latestResult: latest,
  attempts: latest ? 1 : 0,
  results: [],
});

describe("the work the console discovers", () => {
  it("finds approval requests from actions and from the timeline, once each", () => {
    const inv: Investigation = {
      ...base,
      actions: [{ actionId: "a1", description: "d", assigneeId: "x", impactClass: "HIGH", state: "REQUESTED", requestedBy: "y", approvalRequestId: "ap1", claimIds: [] }],
    };
    const ids = approvalIdsOf(inv, [ev("APPROVAL_REQUESTED", { requestId: "ap1" }), ev("APPROVAL_REQUESTED", { requestId: "ap2", subject: "OUTCOME" }), ev("CREATED", { requestId: "ignored" })]);
    expect(ids.sort()).toEqual(["ap1", "ap2"]);
  });

  it("treats a request without a decision as pending", () => {
    expect(isPending({ decision: undefined })).toBe(true);
    expect(isPending({ decision: null })).toBe(true);
    expect(isPending({ decision: "APPROVED" })).toBe(false);
    expect(isPending({ decision: "REJECTED" })).toBe(false);
  });

  it("counts verification results and takes requirements only from open investigations", () => {
    const rows = openRequirements([
      { ...base, requirements: [req("VERIFIED"), req("FAILED"), req(undefined)] },
      { ...base, investigationId: "i2", state: "CLOSED", requirements: [req("VERIFIED")] },
    ]);
    expect(rows).toHaveLength(3);
    expect(verificationCounts(rows)).toEqual({ VERIFIED: 1, FAILED: 1, INCONCLUSIVE: 0, PENDING: 1 });
  });

  it("lists the findings no investigation has taken up", () => {
    const f = (id: string) => ({ findingId: id }) as FindingSummary;
    expect(uninvestigated([f("f1"), f("f2")], [base]).map((x) => x.findingId)).toEqual(["f2"]);
  });
});
