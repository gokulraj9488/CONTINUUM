import { api } from "@/lib/api";
import type { ApprovalRequest, EventView, FindingSummary, Investigation, RequirementView, Summary } from "@/lib/types";

/**
 * The work the signed-in person can see across investigations. The API has no list of approval
 * requests, so they are discovered from what it does expose: an action carries the id of its approval
 * request, and the investigation timeline records every other request (risk acceptance, verification
 * exception). That is a read-side aggregation of the API's own answers; it decides nothing.
 */
export type Work = {
  details: Investigation[];
  approvals: (ApprovalRequest & { investigationTitle: string })[];
};

/** Ids of every approval request an investigation has, from its actions and its timeline. */
export function approvalIdsOf(detail: Investigation, timeline: EventView[]): string[] {
  const ids = new Set<string>();
  for (const a of detail.actions) if (a.approvalRequestId) ids.add(a.approvalRequestId);
  for (const e of timeline) {
    if (e.kind === "APPROVAL_REQUESTED" && typeof e.payload.requestId === "string") ids.add(e.payload.requestId);
  }
  return [...ids];
}

export function isPending(a: Pick<ApprovalRequest, "decision">): boolean {
  return !a.decision;
}

export type RequirementRow = RequirementView & { investigationId: string; investigationTitle: string };

/** Every requirement of the investigations that are not closed, newest status first. */
export function openRequirements(details: Investigation[]): RequirementRow[] {
  return details
    .filter((d) => d.state !== "CLOSED")
    .flatMap((d) => d.requirements.map((r) => ({ ...r, investigationId: d.investigationId, investigationTitle: d.title })));
}

export function verificationCounts(rows: RequirementView[]): Record<"VERIFIED" | "FAILED" | "INCONCLUSIVE" | "PENDING", number> {
  const c = { VERIFIED: 0, FAILED: 0, INCONCLUSIVE: 0, PENDING: 0 };
  for (const r of rows) {
    if (!r.latestResult) c.PENDING++;
    else c[r.latestResult]++;
  }
  return c;
}

/** Findings that no investigation has taken up yet. */
export function uninvestigated(findings: FindingSummary[], details: Investigation[]): FindingSummary[] {
  const taken = new Set(details.flatMap((d) => d.findingIds));
  return findings.filter((f) => !taken.has(f.findingId));
}

/** FR-A-04: investigations closed with an outcome other than a verified resolution. */
export function unverifiedClosures(details: Investigation[]): Investigation[] {
  return details.filter((d) => d.state === "CLOSED" && !!d.outcome && d.outcome !== "RESOLVED_VERIFIED");
}

/**
 * FR-A-04, the SLA measure: actions in open investigations whose due date has passed at {@code now}
 * and that are neither verified nor withdrawn.
 */
export function overdueActions(details: Investigation[], now: number): Investigation["actions"] {
  return details
    .filter((d) => d.state !== "CLOSED")
    .flatMap((d) => d.actions)
    .filter((a) => !!a.dueAt && new Date(a.dueAt).getTime() < now && !["VERIFIED", "WITHDRAWN"].includes(a.state));
}

/**
 * Applies {@code fn} to every item, at most {@code limit} at a time, and returns the results in the
 * order of the items. The first failure stops the rest from starting and is rethrown.
 */
export async function mapLimit<T, R>(items: readonly T[], limit: number, fn: (item: T) => Promise<R>): Promise<R[]> {
  const out = new Array<R>(items.length);
  let next = 0;
  let failed = false;
  async function worker(): Promise<void> {
    while (!failed && next < items.length) {
      const i = next++;
      try {
        out[i] = await fn(items[i]);
      } catch (e) {
        failed = true;
        throw e;
      }
    }
  }
  await Promise.all(Array.from({ length: Math.max(1, Math.min(limit, items.length)) }, worker));
  return out;
}

/**
 * How many API calls the dashboard has in flight at once. The hosted API runs on a small free
 * instance; asking for every investigation, timeline and approval request at the same moment queues
 * them behind each other until the console's 30-second limit passes (BACKEND_TIMEOUT).
 */
export const WORK_CONCURRENCY = 4;

export async function loadWork(signal?: AbortSignal): Promise<Work> {
  const summaries = await api<Summary[]>("/investigations?limit=200", { signal });
  const details = await mapLimit(summaries, WORK_CONCURRENCY, (s) => api<Investigation>(`/investigations/${s.investigationId}`, { signal }));
  const open = details.filter((d) => d.state !== "CLOSED");
  const perInvestigation = await mapLimit(open, WORK_CONCURRENCY, async (d) => {
    const timeline = await api<EventView[]>(`/investigations/${d.investigationId}/timeline`, { signal });
    const reqs = await mapLimit(approvalIdsOf(d, timeline), WORK_CONCURRENCY, (id) => api<ApprovalRequest>(`/investigations/approval-requests/${id}`, { signal }));
    return reqs.map((r) => ({ ...r, investigationTitle: d.title }));
  });
  return { details, approvals: perInvestigation.flat() };
}
