"use client";

import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { useState } from "react";
import { Badge, Button, Card, CardHeader, ErrorPanel, Field, FormError, Hash, KeyValue, Loading, PageHeader, Select, Table, Textarea, td, th } from "@/components/ui";
import { ClassificationBadge, OutcomeBadge, ReviewStateBadge, VERDICT_MEANING, VerdictBadge } from "@/components/assurance";
import { Person } from "@/components/session";
import { VerifyButton } from "@/components/trust";
import { AssuranceExplanation } from "@/components/ai/assurance-explanation";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";
import { ReassessmentDiff, type Differences } from "@/components/reassessment-diff";

type Run = {
  runId: string;
  versionId: string;
  hrSnapshotId: string;
  identitySnapshotId: string;
  registryVersion: string;
  status: string;
  verdict?: string;
  resultHash?: string;
  startedAt: string;
  reviewState: string;
  decisionSnapshotId?: string;
};
type Reason = { reason: string; detail: string };
type Currency = { verdict: string; state: string; reassessable: boolean; reasons: Reason[]; explanation: string[]; note: string };
type Reassessment = { reassessmentId: string; newRunId: string; reason: string; differences?: Differences; startedAt: string };
type Test = { testId: string; testVersion: number; name?: string; outcome: string; summary: string };
type Claim = { key: string; type: string; statement?: string; basis: string; outcome: string; tests: string[] };
type Finding = { findingNo: number; testId: string; testVersion: number; type: string; classification: string; severity: string; subject?: string; explanation: string; sourceRefs?: Record<string, unknown> };
type Entry = { testId: string; provider?: string; accountId?: string; employeeRef?: string; outcome: string; assessed: boolean };
type Review = { reviewId: string; verdictReviewed: string; disposition: string; reason?: string; reviewedBy: string; reviewedAt: string; supersedesReviewId?: string; current: boolean; signedRecordType: string; signedRecordId: string };
type Replay = { replayId: string; outcome: string; originalHash?: string; recomputedHash?: string; detail: { missingDependencies?: string[]; note?: string; originalVerdict?: string; recomputedVerdict?: string; testsPinned?: string }; executedAt: string };
type Detail = {
  run: Run;
  verdictReasons: string[];
  verdictMeaning: string;
  tests: Test[];
  claims: Claim[];
  findings: Finding[];
  reconciliation: Entry[];
  reviews: Review[];
  replays: Replay[];
};

const REPLAY_TEXT: Record<string, string> = {
  EQUIVALENT: "Same result: the pinned inputs and test versions reproduce it.",
  DIFFERENT: "Different result: the stored inputs no longer reproduce it.",
  UNAVAILABLE: "Cannot be replayed: a historical dependency is missing. Nothing was substituted.",
};

export default function RunPage() {
  const { id } = useParams<{ id: string }>();
  const d = useApi<Detail>(`/assurance/runs/${id}`);
  if (d.loading && !d.data) return <Loading rows={6} />;
  if (d.error) return <ErrorPanel error={d.error} onRetry={d.reload} />;
  if (!d.data) return null;
  const run = d.data.run;
  const current = d.data.reviews.find((r) => r.current);

  return (
    <>
      <PageHeader
        title={`Assurance run ${run.runId.slice(0, 8)}`}
        subtitle={<Link href="/assurance" className="text-indigo-700 hover:underline">← All assurance runs</Link>}
      />

      <Card>
        <CardHeader title="Verdict" subtitle="CONTINUUM’s deterministic test result" />
        <div className="space-y-3 px-5 py-4">
          <div className="flex flex-wrap items-center gap-3">
            <VerdictBadge value={run.verdict} />
            <ReviewStateBadge value={run.reviewState} />
            <span className="text-xs text-slate-500">Started {fmtDateTime(run.startedAt)}</span>
          </div>
          <ul className="list-disc pl-5 text-sm text-slate-800" data-testid="verdict-reasons">
            {d.data.verdictReasons.map((r) => <li key={r}>{r}</li>)}
          </ul>
          <p className="text-xs text-slate-500">{VERDICT_MEANING}</p>
          <dl className="grid grid-cols-1 gap-2 text-sm md:grid-cols-2">
            <KeyValue label="Tests applied (pinned)">{run.registryVersion}</KeyValue>
            <KeyValue label="Result hash">{run.resultHash ? <Hash value={run.resultHash} /> : "n/a"}</KeyValue>
            <KeyValue label="Signature"><VerifyButton recordType="assurance.assurance_run" recordId={run.runId} /></KeyValue>
          </dl>
        </div>
      </Card>

      <Card className="mt-4">
        <CardHeader title="Claims tested" subtitle="Each claim was made by the assessment (asserted). The outcome is what the tests found." />
        <Table testId="claims-table">
          <thead><tr><th className={th}>Claim</th><th className={th}>Basis</th><th className={th}>Outcome</th><th className={th}>Tested by</th></tr></thead>
          <tbody>
            {d.data.claims.map((c) => (
              <tr key={c.key}>
                <td className={td}>{c.statement ?? c.type}<div className="text-xs text-slate-500">{c.type.toLowerCase().replace(/_/g, " ")}</div></td>
                <td className={td}><Badge tone="amber" title="Made by the assessment's producer, not verified by them">asserted</Badge></td>
                <td className={td}><OutcomeBadge value={c.outcome} /></td>
                <td className={`${td} text-xs`}>{c.tests.join(", ") || "not testable"}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      </Card>

      <Card className="mt-4">
        <CardHeader title="Findings" subtitle="Each finding names the data it came from. Classification separates a confirmed discrepancy from a limitation of the evidence." />
        {d.data.findings.length === 0 ? (
          <p className="px-5 py-4 text-sm text-slate-600">No findings.</p>
        ) : (
          <Table testId="findings-table">
            <thead><tr><th className={th}>#</th><th className={th}>Classification</th><th className={th}>Severity</th><th className={th}>Subject</th><th className={th}>Why</th><th className={th}></th></tr></thead>
            <tbody>
              {d.data.findings.map((f) => (
                <tr key={f.findingNo}>
                  <td className={td}>{f.findingNo}<div className="text-xs text-slate-500">{f.testId} v{f.testVersion}</div></td>
                  <td className={td}><ClassificationBadge value={f.classification} /></td>
                  <td className={td}>{f.severity.toLowerCase()}</td>
                  <td className={td}>{f.subject ?? "n/a"}</td>
                  <td className={`${td} text-sm`}>
                    {f.explanation}
                    {f.sourceRefs && Object.keys(f.sourceRefs).length > 0 && (
                      <div className="mt-1 text-xs text-slate-500" data-testid="finding-evidence">
                        Evidence: {Object.entries(f.sourceRefs).map(([k, v]) => `${k.replace(/([A-Z])/g, " $1").toLowerCase()} ${String(v)}`).join(" · ")}
                      </div>
                    )}
                  </td>
                  <td className={td}><OpenInvestigation runId={run.runId} findingNo={f.findingNo} /></td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>

      <Card className="mt-4">
        <CardHeader title="Tests" />
        <Table testId="tests-table">
          <thead><tr><th className={th}>Test</th><th className={th}>Outcome</th><th className={th}>Result</th></tr></thead>
          <tbody>
            {d.data.tests.map((t) => (
              <tr key={t.testId}>
                <td className={td}>{t.testId} v{t.testVersion}<div className="text-xs text-slate-500">{t.name}</div></td>
                <td className={td}><OutcomeBadge value={t.outcome} /></td>
                <td className={`${td} text-sm`}>{t.summary}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      </Card>

      <Card className="mt-4">
        <CardHeader title="Reconciliation" subtitle="Account-level results: what each account reconciled to." />
        <Table testId="reconciliation-table">
          <thead><tr><th className={th}>Test</th><th className={th}>Account</th><th className={th}>Employee</th><th className={th}>Result</th><th className={th}>In the assessment</th></tr></thead>
          <tbody>
            {d.data.reconciliation.map((e, i) => (
              <tr key={i}>
                <td className={td}>{e.testId}</td>
                <td className={td}>{e.provider ? `${e.provider} / ${e.accountId}` : e.accountId}</td>
                <td className={td}>{e.employeeRef ?? "none"}</td>
                <td className={td}>{e.outcome.toLowerCase().replace(/_/g, " ")}</td>
                <td className={td}>{e.assessed ? "yes" : "no"}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      </Card>

      <AssuranceExplanation runId={run.runId} />
      <ChangePanel runId={run.runId} onDone={d.reload} />
      <ReviewPanel run={run} reviews={d.data.reviews} findings={d.data.findings} current={current} onDone={d.reload} />
      <ReplayPanel runId={run.runId} replays={d.data.replays} onDone={d.reload} />
    </>
  );
}

function ReviewPanel({ run, reviews, findings, current, onDone }: { run: Run; reviews: Review[]; findings: Finding[]; current?: Review; onDone: () => void }) {
  const m = useMutation();
  const [disposition, setDisposition] = useState("ACCEPT");
  const [reason, setReason] = useState("");
  const [nos, setNos] = useState<number[]>([]);
  return (
    <Card className="mt-4">
      <CardHeader title="Human review" subtitle="Your decision about the verdict. It never changes the verdict; a correction supersedes the previous review." />
      {reviews.length > 0 && (
        <Table testId="reviews-table">
          <thead><tr><th className={th}>Disposition</th><th className={th}>Verdict reviewed</th><th className={th}>By</th><th className={th}>Reason</th><th className={th}>Signature</th></tr></thead>
          <tbody>
            {reviews.map((r) => (
              <tr key={r.reviewId}>
                <td className={td}>{r.disposition.toLowerCase()} {r.current ? <Badge tone="indigo">current</Badge> : <Badge tone="slate">superseded</Badge>}</td>
                <td className={td}><VerdictBadge value={r.verdictReviewed} testId="reviewed-verdict" /></td>
                <td className={td}><Person id={r.reviewedBy} /><div className="text-xs text-slate-500">{fmtDateTime(r.reviewedAt)}</div></td>
                <td className={`${td} text-sm`}>{r.reason ?? ""}</td>
                <td className={td}><VerifyButton recordType={r.signedRecordType} recordId={r.signedRecordId} /></td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}
      <form
        className="space-y-4 px-5 py-4"
        onSubmit={async (e) => {
          e.preventDefault();
          const ok = await m.run(
            () => api(`/assurance/runs/${run.runId}/reviews`, { method: "POST", body: { disposition, reason: reason || undefined, findingNos: nos, supersedesReviewId: current?.reviewId } }),
            "Review recorded and signed",
          );
          if (ok) {
            setReason("");
            onDone();
          }
        }}
      >
        <p className="text-xs text-slate-600">{current ? "Recording a new review supersedes the current one." : "Record the first review of this verdict."}</p>
        <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
          <Field label="Disposition" htmlFor="rv-disp">
            <Select id="rv-disp" value={disposition} onChange={(e) => setDisposition(e.target.value)} data-testid="review-disposition">
              <option value="ACCEPT">Accept the verdict</option>
              <option value="QUALIFY">Accept with qualification</option>
              <option value="REJECT">Reject the verdict</option>
            </Select>
          </Field>
          <div className="md:col-span-2">
            <Field label="Reason" htmlFor="rv-reason" required={disposition !== "ACCEPT"} hint="Required to reject or qualify.">
              <Textarea id="rv-reason" value={reason} onChange={(e) => setReason(e.target.value)} rows={2} maxLength={2000} data-testid="review-reason" />
            </Field>
          </div>
        </div>
        {findings.length > 0 && (
          <fieldset className="text-sm">
            <legend className="text-xs font-medium text-slate-600">Findings this review concerns</legend>
            <div className="mt-1 flex flex-wrap gap-3">
              {findings.map((f) => (
                <label key={f.findingNo} className="flex items-center gap-1.5">
                  <input type="checkbox" checked={nos.includes(f.findingNo)} onChange={(e) => setNos(e.target.checked ? [...nos, f.findingNo] : nos.filter((n) => n !== f.findingNo))} />
                  #{f.findingNo}
                </label>
              ))}
            </div>
          </fieldset>
        )}
        <FormError error={m.error} />
        <Button type="submit" variant="primary" busy={m.busy} data-testid="submit-review">Record review</Button>
      </form>
    </Card>
  );
}

function ReplayPanel({ runId, replays, onDone }: { runId: string; replays: Replay[]; onDone: () => void }) {
  const m = useMutation();
  return (
    <Card className="mt-4">
      <CardHeader
        title="Replay"
        subtitle="Re-compute this run from its pinned inputs and the exact test versions it used."
        actions={
          <Button busy={m.busy} data-testid="replay-run" onClick={async () => { const r = await m.run(() => api(`/assurance/runs/${runId}/replay`, { method: "POST", body: {} }), "Replay finished"); if (r) onDone(); }}>
            Replay
          </Button>
        }
      />
      <div className="px-5 py-3"><FormError error={m.error} /></div>
      {replays.length > 0 && (
        <Table testId="replays-table">
          <thead><tr><th className={th}>Outcome</th><th className={th}>Meaning</th><th className={th}>When</th></tr></thead>
          <tbody>
            {replays.map((r) => (
              <tr key={r.replayId}>
                <td className={td}><Badge tone={r.outcome === "EQUIVALENT" ? "green" : r.outcome === "DIFFERENT" ? "red" : "amber"}>{r.outcome.toLowerCase()}</Badge></td>
                <td className={`${td} text-sm`}>
                  {REPLAY_TEXT[r.outcome]}
                  {r.detail.missingDependencies && <ul className="mt-1 list-disc pl-5 text-xs">{r.detail.missingDependencies.map((x) => <li key={x}>{x}</li>)}</ul>}
                  {r.detail.note && <div className="mt-1 text-xs text-slate-600">{r.detail.note}</div>}
                </td>
                <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(r.executedAt)}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}
    </Card>
  );
}

function OpenInvestigation({ runId, findingNo }: { runId: string; findingNo: number }) {
  const m = useMutation();
  const router = useRouter();
  return (
    <Button
      busy={m.busy}
      data-testid={`open-investigation-${findingNo}`}
      onClick={async () => {
        const r = await m.run(() => api<{ investigationId: string }>(`/assurance/runs/${runId}/findings/${findingNo}/investigation`, { method: "POST", body: {} }));
        if (r) router.push(`/assurance/investigations/${r.investigationId}`);
      }}
    >
      Investigate
    </Button>
  );
}

function ChangePanel({ runId, onDone }: { runId: string; onDone: () => void }) {
  const cur = useApi<Currency>(`/assurance/runs/${runId}/staleness`);
  const list = useApi<Reassessment[]>(`/assurance/runs/${runId}/reassessments`);
  const m = useMutation();
  const router = useRouter();
  const [reason, setReason] = useState("");
  const c = cur.data;
  return (
    <Card className="mt-4">
      <CardHeader title="Currency and reassessment" subtitle="Whether this result still reflects the data that exists now. Staleness never changes the verdict or a signed decision." />
      <div className="space-y-3 px-5 py-4" data-testid="currency-panel">
        {cur.error ? <ErrorPanel error={cur.error} onRetry={cur.reload} /> : !c ? <Loading rows={2} /> : (
          <>
            <div className="flex flex-wrap items-center gap-3">
              <Badge tone={c.state === "CURRENT" ? "green" : c.state === "STALE" ? "amber" : "slate"} testId="currency-state">{c.state.toLowerCase().replace(/_/g, " ")}</Badge>
              <span className="text-xs text-slate-500">Verdict at the time: {c.verdict.toLowerCase()}</span>
            </div>
            {c.reasons.length > 0 && (
              <ul className="list-disc pl-5 text-sm text-slate-800" data-testid="stale-reasons">
                {c.reasons.map((r, i) => <li key={i}><span className="font-medium">{r.reason.toLowerCase().replace(/_/g, " ")}</span>: {r.detail}</li>)}
              </ul>
            )}
            {c.explanation.length > 0 && (
              <ul className="list-disc pl-5 text-xs text-slate-600">{c.explanation.map((e, i) => <li key={i}>{e}</li>)}</ul>
            )}
            <p className="text-xs text-slate-500">{c.note}</p>
            {c.reassessable ? (
              <form
                className="space-y-2"
                onSubmit={async (e) => {
                  e.preventDefault();
                  const r = await m.run(() => api<{ newRunId: string }>(`/assurance/runs/${runId}/reassess`, { method: "POST", body: { reason } }), "Reassessment recorded as a new run");
                  if (r) { setReason(""); onDone(); router.push(`/assurance/runs/${r.newRunId}`); }
                }}
              >
                <Field label="Reason for reassessing" htmlFor="reassess-reason" required>
                  <Textarea id="reassess-reason" value={reason} onChange={(e) => setReason(e.target.value)} required maxLength={2000} data-testid="reassess-reason" />
                </Field>
                <FormError error={m.error} />
                <Button type="submit" variant="primary" busy={m.busy} data-testid="reassess-run">Start reassessment</Button>
                <p className="text-xs text-slate-500">Creates a new run on the latest data. This run and any signed decision are kept as they are.</p>
              </form>
            ) : (
              <p className="text-sm text-slate-600" data-testid="not-reassessable">No reassessment is available for this run right now.</p>
            )}
          </>
        )}
        {list.data && list.data.length > 0 && (
          <Table testId="reassessments-table">
            <thead><tr><th className={th}>Reassessment</th><th className={th}>Comparison with this run</th></tr></thead>
            <tbody>
              {list.data.map((r) => (
                <tr key={r.reassessmentId}>
                  <td className={td}>
                    <div className="text-xs text-slate-600">{fmtDateTime(r.startedAt)}</div>
                    <div>{r.reason}</div>
                    <Link className="text-xs text-indigo-700 hover:underline" href={`/assurance/runs/${r.newRunId}`}>Open the new run ({r.newRunId.slice(0, 8)})</Link>
                  </td>
                  <td className={td}><ReassessmentDiff d={r.differences} at={r.startedAt} newRunId={r.newRunId} reason={r.reason} /></td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </div>
    </Card>
  );
}
