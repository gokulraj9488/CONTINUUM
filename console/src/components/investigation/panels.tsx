"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { ArrowRight, Download, FileSearch, History, RotateCcw } from "lucide-react";
import { FindingAiPanel } from "@/components/ai/enrichment";
import { DraftActions, DraftNarrative, ScopeSuggestions } from "@/components/ai/investigation-ai";
import { ApprovalCard } from "@/components/approval-card";
import { EntityLabel } from "@/components/entities";
import { EvidenceDownload } from "@/components/evidence-download";
import {
  ApplyTemplateDialog,
  AttestDialog,
  ClaimDialog,
  CloseDialog,
  DefineRequirementDialog,
  DetailsDialog,
  ExceptionDialog,
  LinkFindingDialog,
  ReasonDialog,
  RequestActionDialog,
  RiskDialog,
} from "@/components/investigation/forms";
import { Person, useSession } from "@/components/session";
import { Badge, Button, Card, CardHeader, Dialog, EmptyState, ErrorPanel, Hash, KeyValue, Loading, PriorityBadge, ResultBadge, StateBadge, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime, label } from "@/lib/format";
import { useApi, useMutation } from "@/lib/hooks";
import { isUnavailable } from "@/lib/nav-access";
import type { ActionView, ApprovalRequest, AuditRecord, Evidence, EventView, FindingDetail, Investigation, RequirementView } from "@/lib/types";

export type PanelCtx = {
  inv: Investigation;
  events: EventView[];
  approvals: ApprovalRequest[];
  historical: boolean;
  refresh: () => void;
};

/* ------------------------------------------------------------------ shared bits */

export function EvidenceChip({ id }: { id: string }) {
  const [open, setOpen] = useState(false);
  const ev = useApi<Evidence>(open ? `/memory/evidence/${id}` : null);
  return (
    <>
      <button onClick={() => setOpen(true)} data-testid="evidence-chip" className="rounded-full bg-blue-50 px-2 py-0.5 font-mono text-xs text-blue-700 ring-1 ring-blue-200 ring-inset hover:bg-blue-100">
        evidence {id.slice(0, 8)}
      </button>
      <Dialog open={open} onClose={() => setOpen(false)} title="Evidence">
        {ev.error ? (
          <ErrorPanel error={ev.error} />
        ) : !ev.data ? (
          <Loading rows={3} />
        ) : (
          <dl data-testid="evidence-detail">
            <KeyValue label="Title">{ev.data.title ?? "—"}</KeyValue>
            <KeyValue label="Kind">{label(ev.data.evidenceType)}</KeyValue>
            <KeyValue label="Where kept">{ev.data.sourceReference ?? "—"}</KeyValue>
            <KeyValue label="Recorded">{fmtDateTime(ev.data.registeredAt)}</KeyValue>
            <KeyValue label="Fingerprint">
              <Hash value={ev.data.declaredContentHash} />
            </KeyValue>
            <KeyValue label="Content">
              {ev.data.storageStatus === "RETAINED" ? (
                ev.data.erased ? (
                  "Erased"
                ) : (
                  <span className="inline-flex flex-wrap items-center gap-2" data-testid="evidence-retained">
                    Kept by CONTINUUM; fingerprint computed from it{ev.data.sizeBytes ? ` (${ev.data.sizeBytes.toLocaleString()} bytes)` : ""}
                    <EvidenceDownload evidenceId={ev.data.evidenceId} />
                  </span>
                )
              ) : ev.data.declaredContentHash ? (
                "Reference only: the fingerprint is as declared and cannot be checked"
              ) : (
                "Reference only: no fingerprint was given"
              )}
            </KeyValue>
            <KeyValue label="Sensitivity">{label(ev.data.sensitivity)}</KeyValue>
          </dl>
        )}
      </Dialog>
    </>
  );
}

function Empty({ children, title }: { children?: React.ReactNode; title: string }) {
  return (
    <Card>
      <EmptyState title={title}>{children}</EmptyState>
    </Card>
  );
}

function FindingBrief({ id }: { id: string }) {
  const f = useApi<FindingDetail>(`/intelligence/findings/${id}`);
  if (f.error) return <span className="text-slate-500">Finding {id.slice(0, 8)} (you cannot read findings)</span>;
  if (!f.data) return <span className="text-slate-500">…</span>;
  return (
    <span className="inline-flex flex-wrap items-center gap-2">
      <EntityLabel id={f.data.summary.rootEntityId} />
      <span className="text-slate-500">· {label(f.data.summary.findingType)} · {f.data.summary.ruleKey}</span>
      <PriorityBadge value={f.data.summary.severity} />
      <Badge tone="slate">{label(f.data.summary.assessment)}</Badge>
    </span>
  );
}

/* ------------------------------------------------------------------ overview */

export function OverviewPanel({ ctx }: { ctx: PanelCtx }) {
  const { inv, historical } = ctx;
  const [editing, setEditing] = useState(false);
  const [linking, setLinking] = useState(false);
  return (
    <div className="space-y-4">
      <Card>
      <CardHeader
        title="Overview"
        subtitle={historical ? "As it was at the chosen moment" : "Ownership, scope and the working hypothesis"}
        actions={
          !historical &&
          inv.state !== "CLOSED" && (
            <div className="flex gap-2">
              <Button small data-testid="link-finding" onClick={() => setLinking(true)}>
                Link a finding
              </Button>
              <Button small data-testid="edit-details" onClick={() => setEditing(true)}>
                Change owner or hypothesis
              </Button>
            </div>
          )
        }
      />
      <dl className="px-5 py-3">
        <KeyValue label="Owner">
          <span data-testid="overview-owner">
            <Person id={inv.ownerId} />
          </span>
        </KeyValue>
        <KeyValue label="Scope">
          <ul className="space-y-1" data-testid="overview-scope">
            {inv.scopeEntityIds.map((e) => (
              <li key={e}>
                <EntityLabel id={e} />
              </li>
            ))}
          </ul>
        </KeyValue>
        <KeyValue label="Hypothesis">
          <span data-testid="overview-hypothesis">{inv.hypothesis ?? "—"}</span>
        </KeyValue>
        <KeyValue label={inv.findingIds.length === 1 ? "Finding" : "Findings"}>
          {inv.findingIds.length === 0 && <span className="text-slate-600">Opened without a finding</span>}
          <ul className="space-y-1" data-testid="overview-findings">
            {inv.findingIds.map((f) => (
              <li key={f}>
                <FindingBrief id={f} />
              </li>
            ))}
          </ul>
        </KeyValue>
        <KeyValue label="Opened">{fmtDateTime(inv.createdAt)}</KeyValue>
      </dl>
      {editing && <DetailsDialog inv={inv} open onClose={() => setEditing(false)} onDone={ctx.refresh} />}
      {linking && <LinkFindingDialog inv={inv} open onClose={() => setLinking(false)} onDone={ctx.refresh} />}
      </Card>
      {!historical && <ScopeSuggestions inv={inv} historical={historical} onChange={ctx.refresh} />}
      {!historical && inv.findingIds[0] && (
        <div data-testid="overview-ai">
          <FindingAiPanel findingId={inv.findingIds[0]} capabilities={["CONSEQUENCE_ANALYSIS"]} compact />
        </div>
      )}
    </div>
  );
}

/* ------------------------------------------------------------------ actions and claims */

type ClaimDetail = { claimId: string; claimantId: string; statement: string; evidenceIds: string[]; claimedAt: string };

export function ActionsPanel({ ctx }: { ctx: PanelCtx }) {
  const { inv, events, approvals, historical } = ctx;
  const [requesting, setRequesting] = useState(false);
  const [applying, setApplying] = useState(false);
  const [claiming, setClaiming] = useState<ActionView | null>(null);
  const [withdrawing, setWithdrawing] = useState<ActionView | null>(null);
  const [claimDetails, setClaimDetails] = useState<Record<string, ClaimDetail>>({});
  const m = useMutation();

  async function start(a: ActionView) {
    const r = await m.run(() => api(`/investigations/actions/${a.actionId}/start`, { method: "POST", body: {} }), "Work started");
    if (r) ctx.refresh();
  }

  async function loadStatements() {
    const ex = await m.run(() => api<{ record: { actions: { action: { actionId: string }; claims: ClaimDetail[] }[] } }>(`/investigations/${inv.investigationId}/export`));
    if (ex) {
      const map: Record<string, ClaimDetail> = {};
      for (const a of ex.record.actions) for (const c of a.claims) map[c.claimId] = c;
      setClaimDetails(map);
    }
  }

  const claimsOf = (a: ActionView) => events.filter((e) => e.kind === "ACTION_CLAIMED" && e.payload.actionId === a.actionId);

  return (
    <div className="space-y-4">
      <div className="flex justify-end gap-2">
        {inv.actions.some((a) => a.claimIds.length > 0) && (
          <Button small data-testid="load-statements" onClick={loadStatements} busy={m.busy}>
            <FileSearch className="h-3.5 w-3.5" /> Show claim statements (auditors)
          </Button>
        )}
        {!historical && (inv.state === "INVESTIGATING" || inv.state === "AWAITING_ACTION") && (
          <Button data-testid="apply-template" onClick={() => setApplying(true)}>
            Apply a template
          </Button>
        )}
        {!historical && inv.state !== "CLOSED" && (
          <Button variant="primary" data-testid="request-action" onClick={() => setRequesting(true)}>
            Request an action
          </Button>
        )}
      </div>
      {inv.actions.length === 0 ? (
        <Empty title="No actions have been requested">Request an action to remediate the finding, and say who must do it and how it will be verified.</Empty>
      ) : (
        inv.actions.map((a) => {
          const approval = approvals.find((r) => r.requestId === a.approvalRequestId);
          const claims = claimsOf(a);
          return (
            <Card key={a.actionId}>
              <div data-testid={`action-${a.actionId}`}>
                <CardHeader
                  title={a.description}
                  subtitle={<>Requested by <Person id={a.requestedBy} /></>}
                  actions={
                    <>
                      <PriorityBadge value={a.impactClass} />
                      <StateBadge value={a.state} testId="action-state" />
                    </>
                  }
                />
                <dl className="px-5 py-3">
                  <KeyValue label="Assigned to">
                    <Person id={a.assigneeId} />
                  </KeyValue>
                  <KeyValue label="Done when">{a.acceptanceCriteria ?? "—"}</KeyValue>
                  {a.dueAt && <KeyValue label="Due">{fmtDateTime(a.dueAt)}</KeyValue>}
                  {a.approvalRequestId && (
                    <KeyValue label="Approval">
                      <span data-testid="action-approval">
                        {approval ? <ResultBadge value={approval.decision ?? undefined} /> : "…"}
                        {approval && !approval.decision && <span className="ml-2 text-xs text-slate-500">waiting for an approver</span>}
                      </span>
                    </KeyValue>
                  )}
                  <KeyValue label="Claims">
                    {claims.length === 0 ? (
                      <span className="text-slate-500">None yet</span>
                    ) : (
                      <ul className="space-y-2" data-testid="claims">
                        {claims.map((c) => {
                          const d = claimDetails[String(c.payload.claimId)];
                          return (
                            <li key={c.seq} className="rounded-lg bg-slate-50 px-3 py-2">
                              <div className="text-xs text-slate-500">
                                <Person id={c.actorId} /> claimed it done · {fmtDateTime(c.at)} · <Badge tone="amber">asserted, not verified</Badge>
                              </div>
                              {d && (
                                <div className="mt-1 text-sm">
                                  “{d.statement}”
                                  {d.evidenceIds.length > 0 && (
                                    <span className="ml-2 inline-flex flex-wrap gap-1">
                                      {d.evidenceIds.map((e) => (
                                        <EvidenceChip key={e} id={e} />
                                      ))}
                                    </span>
                                  )}
                                </div>
                              )}
                            </li>
                          );
                        })}
                      </ul>
                    )}
                  </KeyValue>
                </dl>
                {!historical && a.state !== "VERIFIED" && a.state !== "WITHDRAWN" && inv.state !== "CLOSED" && (
                  <div className="flex flex-wrap justify-end gap-2 border-t border-slate-100 px-5 py-3">
                    {a.state === "REQUESTED" && (
                      <Button small data-testid="start-action" busy={m.busy} onClick={() => start(a)}>
                        Start work
                      </Button>
                    )}
                    <Button small variant="primary" data-testid="claim-action" onClick={() => setClaiming(a)}>
                      Claim it is done
                    </Button>
                    <Button small variant="danger-subtle" data-testid="withdraw-action" onClick={() => setWithdrawing(a)}>
                      Withdraw
                    </Button>
                  </div>
                )}
              </div>
            </Card>
          );
        })
      )}
      {!historical && inv.state !== "CLOSED" && <DraftActions inv={inv} historical={historical} />}
      {requesting && <RequestActionDialog inv={inv} open onClose={() => setRequesting(false)} onDone={ctx.refresh} />}
      {applying && <ApplyTemplateDialog inv={inv} open onClose={() => setApplying(false)} onDone={ctx.refresh} />}
      {claiming && <ClaimDialog inv={inv} action={claiming} open onClose={() => setClaiming(null)} onDone={ctx.refresh} />}
      {withdrawing && (
        <ReasonDialog
          open
          title="Withdraw the action"
          path={`/investigations/actions/${withdrawing.actionId}/withdraw`}
          success="Action withdrawn"
          submitLabel="Withdraw"
          testId="withdraw"
          destructive
          onClose={() => setWithdrawing(null)}
          onDone={ctx.refresh}
        />
      )}
    </div>
  );
}

/* ------------------------------------------------------------------ verification */

function observed(r: { evidence: Record<string, unknown> }): string {
  const e = r.evidence;
  if ("observed" in e) return `${String(e.attribute ?? "value")} = ${String(e.observed)} (expected ${String(e.expected)})`;
  if (typeof e.statement === "string") return `Attested: ${e.statement}`;
  return "—";
}

function timingText(timing?: Record<string, unknown>): string {
  if (timing?.kind === "scheduled") return `At ${new Date(String(timing.at)).toLocaleString()}, not before (or when the action is claimed, if later)`;
  if (timing?.kind !== "periodic") return "Once, when the action is claimed";
  const seconds = Number(timing.intervalSeconds);
  const every = seconds % 86400 === 0 ? `${seconds / 86400} day(s)` : `${seconds} s`;
  return `When claimed, then every ${every} after a verified closure, ${String(timing.occurrences)} time(s). A failed re-check reopens the investigation.`;
}

function retryStatus(req: RequirementView, action?: ActionView): string {
  const max = req.retryPolicy?.maxAttempts;
  const every = req.retryPolicy?.intervalSeconds;
  switch (req.latestResult) {
    case "VERIFIED":
      return "Verified. The requirement is met.";
    case "FAILED":
      return "Failed. The action was reopened for its assignee.";
    case "INCONCLUSIVE":
      return max !== undefined && req.attempts >= max
        ? `Inconclusive after ${req.attempts} attempts. Retries are exhausted: a person must act.`
        : `Inconclusive. Retrying every ${every ?? "?"} s (attempt ${req.attempts} of ${max ?? "?"}).`;
    default:
      return action && (action.state === "COMPLETED_CLAIMED" || action.state === "VERIFICATION_FAILED")
        ? "Verification is scheduled."
        : "Waiting for the action to be claimed.";
  }
}

export function VerificationPanel({ ctx }: { ctx: PanelCtx }) {
  const { inv, historical } = ctx;
  const [defining, setDefining] = useState(false);
  const [attesting, setAttesting] = useState<RequirementView | null>(null);
  const [excepting, setExcepting] = useState<RequirementView | null>(null);
  const m = useMutation();

  async function run(r: RequirementView) {
    const out = await m.run(() => api(`/investigations/verification-requirements/${r.requirementId}/runs`, { method: "POST", body: {} }), "Verification ran");
    if (out) ctx.refresh();
  }

  return (
    <div className="space-y-4">
      {!historical && inv.state !== "CLOSED" && (
        <div className="flex justify-end">
          <Button variant="primary" data-testid="define-requirement" onClick={() => setDefining(true)} disabled={inv.actions.filter((a) => a.state !== "WITHDRAWN").length === 0}>
            Define a verification requirement
          </Button>
        </div>
      )}
      {inv.requirements.length === 0 ? (
        <Empty title="Nothing is set up to be verified">Define how an action will be independently verified before it is claimed done.</Empty>
      ) : (
        inv.requirements.map((r) => {
          const action = inv.actions.find((a) => a.actionId === r.actionId);
          const p = r.predicate as { entityId?: string; sourceKey?: string; sourceRef?: string; expected?: boolean; statement?: string };
          return (
            <Card key={r.requirementId}>
              <div data-testid={`requirement-${r.requirementId}`}>
                <CardHeader
                  title={label(r.method)}
                  subtitle={<>Independence: {label(r.independenceRule)}{r.required ? " · required for closure" : " · optional"}</>}
                  actions={<ResultBadge value={r.latestResult} testId="requirement-latest" />}
                />
                <dl className="px-5 py-3">
                  <KeyValue label="Must be true">
                    {p.entityId ? (
                      <>
                        <EntityLabel id={p.entityId} /> is reported {p.expected === false ? "disabled" : "enabled"} by <span className="font-mono text-xs">{p.sourceKey}</span> (<span className="font-mono text-xs">{p.sourceRef}</span>)
                      </>
                    ) : (
                      (p.statement ?? "—")
                    )}
                  </KeyValue>
                  {action && <KeyValue label="For action">{action.description}</KeyValue>}
                  <KeyValue label="Status">
                    <span data-testid="retry-status">{retryStatus(r, action)}</span>
                  </KeyValue>
                  <KeyValue label="Retry policy">
                    up to {r.retryPolicy?.maxAttempts ?? "?"} attempts, {r.retryPolicy?.intervalSeconds ?? "?"} s apart
                  </KeyValue>
                  <KeyValue label="When checked">
                    <span data-testid="requirement-timing">{timingText(r.timing)}</span>
                  </KeyValue>
                </dl>
                <div className="px-5 pb-4">
                  <div className="mb-2 text-xs font-medium tracking-wide text-slate-500 uppercase">Attempts ({r.attempts})</div>
                  {r.results.length === 0 ? (
                    <p className="text-sm text-slate-500">No attempt has been made yet.</p>
                  ) : (
                    <Table testId="attempts">
                      <thead>
                        <tr>
                          <th className={th}>#</th>
                          <th className={th}>When</th>
                          <th className={th}>Source</th>
                          <th className={th}>Result</th>
                          <th className={th}>What was seen</th>
                          <th className={th}>Why</th>
                        </tr>
                      </thead>
                      <tbody>
                        {r.results.map((x) => {
                          const evIds = Array.isArray(x.evidence.evidenceIds) ? (x.evidence.evidenceIds as string[]) : [];
                          return (
                            <tr key={x.resultId} data-testid="attempt-row">
                              <td className={td}>{x.attemptNo}</td>
                              <td className={td}>{fmtDateTime(x.attemptedAt)}</td>
                              <td className={td}>
                                {x.source.startsWith("connector:") ? x.source : <Person id={x.actorId} />}
                              </td>
                              <td className={td}>
                                <ResultBadge value={x.result} />
                              </td>
                              <td className={td}>
                                {observed(x)}
                                {evIds.length > 0 && (
                                  <div className="mt-1 flex flex-wrap gap-1">
                                    {evIds.map((e) => (
                                      <EvidenceChip key={e} id={e} />
                                    ))}
                                  </div>
                                )}
                                {typeof x.evidence.factId === "string" && (
                                  <div className="mt-1 text-xs text-slate-500">
                                    Recorded in memory as observed fact <span className="font-mono">{x.evidence.factId.slice(0, 8)}</span>
                                  </div>
                                )}
                              </td>
                              <td className={td}>{x.failureReason ? label(x.failureReason) : "—"}</td>
                            </tr>
                          );
                        })}
                      </tbody>
                    </Table>
                  )}
                </div>
                {!historical && inv.state !== "CLOSED" && (
                  <div className="flex flex-wrap justify-end gap-2 border-t border-slate-100 px-5 py-3">
                    {/* A read-back requirement is verified only by reading the source back; the backend refuses an
                        attestation on it (METHOD_IS_READBACK), so none is offered. An attestation requirement that
                        names a source a connector can read needs an approver's exception first
                        (CONNECTOR_READBACK_REQUIRED), which is offered here. */}
                    {r.method === "CONNECTOR_READBACK" ? (
                      <Button small data-testid="run-verification" busy={m.busy} onClick={() => run(r)}>
                        Run verification now
                      </Button>
                    ) : (
                      <>
                        {typeof r.predicate?.sourceKey === "string" && (
                          <Button small data-testid="request-exception" onClick={() => setExcepting(r)}>
                            Ask to allow an attestation
                          </Button>
                        )}
                        <Button small variant="primary" data-testid="attest" onClick={() => setAttesting(r)}>
                          Record an attestation
                        </Button>
                      </>
                    )}
                  </div>
                )}
              </div>
            </Card>
          );
        })
      )}
      {defining && <DefineRequirementDialog inv={inv} open onClose={() => setDefining(false)} onDone={ctx.refresh} />}
      {attesting && <AttestDialog inv={inv} req={attesting} open onClose={() => setAttesting(null)} onDone={ctx.refresh} />}
      {excepting && <ExceptionDialog inv={inv} req={excepting} open onClose={() => setExcepting(null)} onDone={ctx.refresh} />}
    </div>
  );
}

/* ------------------------------------------------------------------ approvals */

export function ApprovalsPanel({ ctx }: { ctx: PanelCtx }) {
  if (ctx.approvals.length === 0) {
    return <Empty title="No approvals were requested for this investigation">A high or critical impact action, a risk acceptance or a verification exception creates an approval request.</Empty>;
  }
  return (
    <div className="space-y-4" data-testid="approvals-panel">
      {ctx.approvals.map((a) => (
        <ApprovalCard key={a.requestId} approval={a} onDecided={ctx.refresh} />
      ))}
    </div>
  );
}

/* ------------------------------------------------------------------ outcome */

export function OutcomePanel({ ctx }: { ctx: PanelCtx }) {
  const { inv, events, approvals, historical } = ctx;
  const [closing, setClosing] = useState(false);
  const [draftSummary, setDraftSummary] = useState("");
  const [risk, setRisk] = useState(false);
  const [reopening, setReopening] = useState(false);
  const required = inv.requirements.filter((r) => r.required);
  const verified = required.filter((r) => r.latestResult === "VERIFIED").length;
  const gateOk = required.length > 0 && verified === required.length;
  const pendingRisk = approvals.filter((a) => a.subjectKind === "OUTCOME" && !a.decision);
  const reopenings = events.filter((e) => e.kind === "REOPENED_BY_PERSON" || e.kind === "REOPENED_BY_RULE");
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 5000);
    return () => clearInterval(t);
  }, []);

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader title="Outcome" subtitle="How this investigation ends" />
        <div className="space-y-3 px-5 py-4 text-sm">
          {inv.state === "CLOSED" ? (
            <div className="flex flex-wrap items-center gap-3" data-testid="outcome-closed">
              <StateBadge value="CLOSED" />
              <Badge tone={inv.outcome === "RESOLVED_VERIFIED" ? "green" : "amber"} testId="outcome-kind">
                {label(inv.outcome)}
              </Badge>
              {!historical && (
                <Button small data-testid="reopen" onClick={() => setReopening(true)}>
                  <RotateCcw className="h-3.5 w-3.5" /> Reopen
                </Button>
              )}
            </div>
          ) : (
            <>
              <div data-testid="verification-gate" className={`rounded-lg px-3 py-2 ${gateOk ? "bg-emerald-50 text-emerald-900" : "bg-amber-50 text-amber-900"}`}>
                {required.length === 0
                  ? "No verification is required yet. Resolving as verified needs every required verification to be verified."
                  : `${verified} of ${required.length} required verification${required.length === 1 ? " is" : "s are"} verified. Resolving as verified is possible only when all are.`}
              </div>
              {!historical && (
                <div className="flex flex-wrap gap-2">
                  <Button variant="primary" data-testid="close-investigation" onClick={() => setClosing(true)}>
                    Close the investigation
                  </Button>
                  <Button data-testid="propose-risk" onClick={() => setRisk(true)}>
                    Propose accepting the risk
                  </Button>
                </div>
              )}
              {pendingRisk.length > 0 && (
                <div className="rounded-lg bg-violet-50 px-3 py-2 text-violet-900" data-testid="risk-pending">
                  A risk acceptance is waiting for a decision. <span className="font-medium">See the Approvals tab.</span>
                </div>
              )}
            </>
          )}
        </div>
      </Card>

      <DraftNarrative
        inv={inv}
        historical={historical}
        onUseDraft={(text) => {
          setDraftSummary(text);
          setClosing(true);
        }}
      />

      <Card>
        <CardHeader title="Outcome history" subtitle="Every closure stays in the record, including those that were later reopened" />
        {inv.outcomes.length === 0 ? (
          <EmptyState title="No outcome has been recorded" />
        ) : (
          <Table testId="outcome-history">
            <thead>
              <tr>
                <th className={th}>Outcome</th>
                <th className={th}>Recorded</th>
                <th className={th}>By</th>
                <th className={th}>Summary</th>
                <th className={th}>Accepted until</th>
              </tr>
            </thead>
            <tbody>
              {inv.outcomes.map((o) => (
                <tr key={o.outcomeId} data-testid="outcome-row">
                  <td className={td}>
                    <Badge tone={o.kind === "RESOLVED_VERIFIED" ? "green" : "amber"}>{label(o.kind)}</Badge>
                  </td>
                  <td className={td}>{fmtDateTime(o.recordedAt)}</td>
                  <td className={td}>
                    <Person id={o.recordedBy} />
                  </td>
                  <td className={td}>{o.summary ?? "—"}</td>
                  <td className={td}>
                    {o.expiryAt ? (
                      <>
                        {fmtDateTime(o.expiryAt)}
                        <div className="text-xs text-slate-500">{new Date(o.expiryAt).getTime() < now ? "expired" : "in force"}</div>
                      </>
                    ) : (
                      "—"
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>

      <Card>
        <CardHeader title="Reopening history" subtitle="When a closed investigation was brought back, and by whom" />
        {reopenings.length === 0 ? (
          <EmptyState title="It has not been reopened" />
        ) : (
          <ul className="divide-y divide-slate-100" data-testid="reopenings">
            {reopenings.map((e) => (
              <li key={e.seq} className="flex items-center gap-3 px-5 py-3 text-sm" data-testid="reopening-row">
                <History className="h-4 w-4 text-slate-500" />
                <span>{fmtDateTime(e.at)}</span>
                {e.kind === "REOPENED_BY_RULE" ? <Badge tone="violet">Automatically: {label(String(e.payload.rule))}</Badge> : <Badge tone="blue">By <Person id={e.actorId} /></Badge>}
              </li>
            ))}
          </ul>
        )}
      </Card>

      {closing && <CloseDialog inv={inv} open initialSummary={draftSummary} onClose={() => { setClosing(false); setDraftSummary(""); }} onDone={ctx.refresh} />}
      {risk && <RiskDialog inv={inv} open onClose={() => setRisk(false)} onDone={ctx.refresh} />}
      {reopening && (
        <ReasonDialog
          open
          title="Reopen the investigation"
          path={`/investigations/${inv.investigationId}/reopen`}
          success="Investigation reopened"
          submitLabel="Reopen"
          hint="The earlier closure stays in the history."
          testId="reopen"
          onClose={() => setReopening(false)}
          onDone={ctx.refresh}
        />
      )}
    </div>
  );
}

/* ------------------------------------------------------------------ timeline */

function describe(e: EventView): string {
  const p = e.payload;
  if (e.kind === "STATE_CHANGED") return `${label(String(p.from))} → ${label(String(p.to))}${p.reason ? ` · ${String(p.reason)}` : ""}`;
  const parts = Object.entries(p)
    .filter(([, v]) => v !== null && v !== undefined)
    .map(([k, v]) => `${k.replace(/([A-Z])/g, " $1").toLowerCase()}: ${typeof v === "string" && /^[0-9a-f-]{36}$/.test(v) ? v.slice(0, 8) : String(v)}`);
  return parts.join(" · ");
}

export function TimelinePanel({ ctx }: { ctx: PanelCtx }) {
  return (
    <Card>
      <CardHeader title="Timeline" subtitle="Everything that happened to this investigation, in order" />
      {ctx.events.length === 0 ? (
        <EmptyState title="Nothing has happened yet" />
      ) : (
        <Table testId="timeline">
          <thead>
            <tr>
              <th className={th}>When</th>
              <th className={th}>Who</th>
              <th className={th}>What</th>
              <th className={th}>Detail</th>
            </tr>
          </thead>
          <tbody>
            {ctx.events.map((e) => (
              <tr key={e.seq} data-testid="timeline-row" data-kind={e.kind}>
                <td className={`${td} whitespace-nowrap`}>{fmtDateTime(e.at)}</td>
                <td className={td}>
                  <Person id={e.actorId} />
                </td>
                <td className={td}>{label(e.kind)}</td>
                <td className={`${td} text-slate-600`}>{describe(e)}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}
    </Card>
  );
}

/* ------------------------------------------------------------------ audit and export */

export function AuditPanel({ ctx }: { ctx: PanelCtx }) {
  const { inv } = ctx;
  const records = useApi<AuditRecord[]>("/audit/records?limit=1000");
  const exporter = useMutation();
  const [exported, setExported] = useState<{ contentHash: string; evidence: number } | null>(null);
  const pdfExporter = useMutation();
  const [pdf, setPdf] = useState<{ recordContentHash: string; sha256: string; sizeBytes: number } | null>(null);

  async function exportPdf() {
    const doc = await pdfExporter.run(
      () => api<{ fileName: string; mediaType: string; recordContentHash: string; sha256: string; sizeBytes: number; contentBase64: string }>(`/investigations/${inv.investigationId}/export/pdf`),
      "PDF ready",
    );
    if (doc) {
      setPdf({ recordContentHash: doc.recordContentHash, sha256: doc.sha256, sizeBytes: doc.sizeBytes });
      const raw = atob(doc.contentBase64);
      const bytes = new Uint8Array(raw.length);
      for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
      const url = URL.createObjectURL(new Blob([bytes], { type: "application/pdf" }));
      const a = document.createElement("a");
      a.href = url;
      a.download = doc.fileName;
      a.click();
      URL.revokeObjectURL(url);
    }
  }

  async function exportJson() {
    const doc = await exporter.run(() => api<{ contentHash: string; record: { evidence: unknown[] } }>(`/investigations/${inv.investigationId}/export`), "Export ready");
    if (doc) {
      setExported({ contentHash: doc.contentHash, evidence: doc.record.evidence.length });
      const blob = new Blob([JSON.stringify(doc, null, 2)], { type: "application/json" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `investigation-${inv.investigationId}.json`;
      a.click();
      URL.revokeObjectURL(url);
    }
  }

  const mine = (records.data ?? []).filter((r) => r.details?.includes(inv.investigationId));
  // Exporting the record is an auditor's right (investigation.export). Where the role is known not to
  // hold it, say so instead of offering buttons the backend will refuse; nothing is granted or hidden.
  const s = useSession();
  const personaRole = s.sandbox?.personas.find((p) => p.key === s.sandbox?.persona)?.role ?? null;
  const cannotExport = isUnavailable(
    { action: "investigation.export", roles: ["auditor_readonly"], who: "auditors" },
    { productAllowedActions: s.product ? (s.product.allowedActions ?? []) : null, sandboxRole: personaRole },
  );

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader
          title="Export the evidentiary record"
          subtitle="The whole record as JSON: versions, states, claims, approvals, verification results, outcomes and every evidence hash, with a content hash. The PDF renders the same record for reading; the JSON stays authoritative."
          actions={
            cannotExport ? (
              <span className="text-xs text-slate-600" data-testid="export-unavailable">
                Exporting the record is for auditors; your role cannot export it.
              </span>
            ) : (
            <div className="flex gap-2">
              <Button data-testid="export-pdf" busy={pdfExporter.busy} onClick={exportPdf}>
                <Download className="h-4 w-4" /> Export PDF
              </Button>
              <Button variant="primary" data-testid="export" busy={exporter.busy} onClick={exportJson}>
                <Download className="h-4 w-4" /> Export JSON
              </Button>
            </div>
            )
          }
        />
        {pdf && (
          <div data-testid="export-pdf-result" className="space-y-1 border-b border-slate-100 px-5 py-4 text-sm">
            <div>PDF of {Math.max(1, Math.round(pdf.sizeBytes / 1024))} KB. It states the record&apos;s content hash:</div>
            <div className="flex items-center gap-2">
              Record content hash: <Hash value={pdf.recordContentHash} />
            </div>
            <div className="flex items-center gap-2">
              SHA-256 of the PDF file: <Hash value={pdf.sha256} />
            </div>
          </div>
        )}
        {exported && (
          <div data-testid="export-result" className="space-y-1 px-5 py-4 text-sm">
            <div>
              Exported with <span className="font-medium">{exported.evidence}</span> evidence reference{exported.evidence === 1 ? "" : "s"}.
            </div>
            <div className="flex items-center gap-2">
              Content hash: <Hash value={exported.contentHash} />
            </div>
          </div>
        )}
      </Card>
      <Card>
        <CardHeader title="Audit history of this investigation" subtitle="Commands recorded in the audit chain, including those the system refused" />
        {records.error ? (
          <ErrorPanel error={records.error} onRetry={records.reload} />
        ) : !records.data ? (
          <Loading />
        ) : mine.length === 0 ? (
          <EmptyState title="No audit records mention this investigation" />
        ) : (
          <Table testId="investigation-audit">
            <thead>
              <tr>
                <th className={th}>#</th>
                <th className={th}>When</th>
                <th className={th}>Who</th>
                <th className={th}>Command</th>
                <th className={th}>Outcome</th>
              </tr>
            </thead>
            <tbody>
              {mine.map((r) => (
                <tr key={r.id} data-testid="audit-row">
                  <td className={td}>{r.sequence}</td>
                  <td className={td}>{fmtDateTime(r.occurredAt)}</td>
                  <td className={td}>
                    <Person id={r.actorId} />
                  </td>
                  <td className={`${td} font-mono text-xs`}>{r.commandType}</td>
                  <td className={td}>
                    <Badge tone={r.outcome === "SUCCESS" ? "green" : r.outcome === "REJECTED" ? "amber" : "red"}>{r.outcome}</Badge>
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      <p className="flex items-center gap-1 text-xs text-slate-500">
        <ArrowRight className="h-3 w-3" /> The whole chain and its integrity check are on the <Link href="/audit" className="text-indigo-700 underline">Audit</Link> page.
      </p>
    </div>
  );
}
