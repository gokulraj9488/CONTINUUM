import { describe, expect, it } from "vitest";
import type { ActionView, EventView, FindingSummary, Investigation, RequirementView } from "@/lib/types";
import { approvalIdsOf, isPending, openRequirements, overdueActions, uninvestigated, unverifiedClosures, verificationCounts } from "@/lib/workqueue";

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

  // FR-A-04: the second row of dashboard tiles.
  it("counts closures without a verified resolution, and only those", () => {
    const closed = (outcome: Investigation["outcome"], id: string): Investigation => ({ ...base, investigationId: id, state: "CLOSED", outcome });
    const got = unverifiedClosures([
      closed("RESOLVED_VERIFIED", "a"),
      closed("RISK_ACCEPTED", "b"),
      closed("FALSE_POSITIVE", "c"),
      closed("DUPLICATE", "d"),
      { ...base, investigationId: "e" },
    ]);
    expect(got.map((d) => d.investigationId)).toEqual(["b", "c", "d"]);
  });

  it("counts actions past their due date in open investigations that are not verified or withdrawn", () => {
    const now = Date.parse("2026-06-01T00:00:00Z");
    const act = (id: string, dueAt: string | undefined, state: ActionView["state"]): ActionView =>
      ({ actionId: id, description: "d", assigneeId: "a", dueAt, impactClass: "LOW", state, requestedBy: "r", claimIds: [] }) as ActionView;
    const got = overdueActions(
      [
        {
          ...base,
          actions: [
            act("late", "2026-05-01T00:00:00Z", "IN_PROGRESS"),
            act("future", "2026-07-01T00:00:00Z", "IN_PROGRESS"),
            act("no-date", undefined, "REQUESTED"),
            act("verified", "2026-05-01T00:00:00Z", "VERIFIED"),
            act("withdrawn", "2026-05-01T00:00:00Z", "WITHDRAWN"),
            act("claimed", "2026-05-01T00:00:00Z", "COMPLETED_CLAIMED"),
          ],
        },
        { ...base, investigationId: "closed", state: "CLOSED", actions: [act("closed-late", "2026-05-01T00:00:00Z", "IN_PROGRESS")] },
      ],
      now,
    );
    expect(got.map((a) => a.actionId)).toEqual(["late", "claimed"]);
  });
});
