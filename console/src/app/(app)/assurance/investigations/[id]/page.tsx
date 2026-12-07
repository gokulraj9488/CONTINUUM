"use client";

import Link from "next/link";
import { useParams } from "next/navigation";
import { Badge, Card, CardHeader, ErrorPanel, Loading, PageHeader, Table, td, th } from "@/components/ui";
import { ClassificationBadge } from "@/components/assurance";
import { useApi } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";

type Finding = { linkId: string; runId: string; findingNo: number; testId: string; classification: string; severity: string; subject?: string; explanation: string; linkedAt: string; note?: string };
type Block = { runId: string; verdict: string; reviewState: string; currency: { state: string; reasons: { reason: string; detail: string }[] }; humanDecisions: { reviewId: string; disposition: string; reviewedAt: string }[]; reassessments: { reassessmentId: string; newRunId: string; reason: string }[]; latestReplay?: string };
type Explanation = { investigationId: string; title: string; state: string; outcome?: string; findings: Finding[]; runs: Block[]; conclusionPossiblyStale: boolean; narrative: string[]; note: string };

export default function AssuranceInvestigationPage() {
  const { id } = useParams<{ id: string }>();
  const d = useApi<Explanation>(`/assurance/investigations/${id}/explanation`);
  if (d.loading && !d.data) return <Loading rows={5} />;
  if (d.error) return <ErrorPanel error={d.error} onRetry={d.reload} />;
  if (!d.data) return null;
  const e = d.data;
  return (
    <>
      <PageHeader title={e.title} subtitle={<Link href="/assurance" className="text-indigo-700 hover:underline">← Independent assurance</Link>} />
      <Card>
        <CardHeader title="Why this was opened and what changed" subtitle="Assembled deterministically from the linked findings, run currency and human decisions." />
        <div className="space-y-3 px-5 py-4">
          <div className="flex gap-2">
            <Badge tone="slate">{e.state.toLowerCase()}</Badge>
            {e.conclusionPossiblyStale && <Badge tone="amber" data-testid="possibly-stale">conclusion possibly stale</Badge>}
          </div>
          <ul className="list-disc pl-5 text-sm text-slate-800" data-testid="narrative">{e.narrative.map((n, i) => <li key={i}>{n}</li>)}</ul>
          <p className="text-xs text-slate-500">{e.note}</p>
        </div>
      </Card>
      <Card className="mt-4">
        <CardHeader title="Linked findings" />
        <Table testId="linked-findings">
          <thead><tr><th className={th}>Finding</th><th className={th}>Classification</th><th className={th}>Subject</th><th className={th}>Why</th><th className={th}>Linked</th></tr></thead>
          <tbody>
            {e.findings.map((f) => (
              <tr key={f.linkId}>
                <td className={td}><Link className="text-indigo-700 hover:underline" href={`/assurance/runs/${f.runId}`}>{f.runId.slice(0, 8)} #{f.findingNo}</Link><div className="text-xs text-slate-500">{f.testId}</div></td>
                <td className={td}><ClassificationBadge value={f.classification} /></td>
                <td className={td}>{f.subject ?? "n/a"}</td>
                <td className={`${td} text-sm`}>{f.explanation}</td>
                <td className={td}>{fmtDateTime(f.linkedAt)}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      </Card>
      <Card className="mt-4">
        <CardHeader title="Runs, decisions and reassessments" />
        <Table testId="investigation-runs">
          <thead><tr><th className={th}>Run</th><th className={th}>Verdict</th><th className={th}>Currency</th><th className={th}>Human decisions</th><th className={th}>Reassessments</th></tr></thead>
          <tbody>
            {e.runs.map((r) => (
              <tr key={r.runId}>
                <td className={td}><Link className="text-indigo-700 hover:underline" href={`/assurance/runs/${r.runId}`}>{r.runId.slice(0, 8)}</Link></td>
                <td className={td}>{r.verdict.toLowerCase()}</td>
                <td className={td}>{r.currency.state.toLowerCase().replace(/_/g, " ")}</td>
                <td className={td}>{r.humanDecisions.map((h) => h.disposition.toLowerCase()).join(", ") || "none"}</td>
                <td className={td}>{r.reassessments.length}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      </Card>
    </>
  );
}
