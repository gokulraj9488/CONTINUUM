"use client";

import { ArrowRight } from "lucide-react";
import { Hash } from "@/components/ui";
import { ClassificationBadge, VerdictBadge } from "@/components/assurance";
import { fmtDateTime } from "@/lib/format";

type Change = { from?: string | null; to?: string | null; changed?: boolean };
type EvidenceRef = { logicalRef?: string; version?: number; sha256?: string } | null;
type FindingRef = { testId: string; type: string; classification: string; severity: string; subject?: string };
type TestChange = { testId: string; versionFrom?: number | null; versionTo?: number | null; outcomeFrom?: string | null; outcomeTo?: string | null };

export type Differences = {
  verdict?: Change;
  resultHashChanged?: boolean;
  snapshots?: Record<string, Change>;
  evidenceVersions?: Record<string, { from: EvidenceRef; to: EvidenceRef; changed?: boolean }>;
  tests?: TestChange[];
  findings?: { added?: FindingRef[]; removed?: FindingRef[]; unchanged?: number };
  inputsThatChanged?: string[];
  note?: string;
};

const KIND: Record<string, string> = { HR: "HR export", IDENTITY: "Identity export", REVIEW_DECISION: "Reviewer decisions" };

function FindingList({ items, testId, empty }: { items: FindingRef[]; testId: string; empty: string }) {
  if (items.length === 0) return <p className="text-xs text-slate-600" data-testid={testId}>{empty}</p>;
  return (
    <ul className="space-y-1" data-testid={testId}>
      {items.map((f, i) => (
        <li key={i} className="flex flex-wrap items-center gap-2 text-xs text-slate-800">
          <span className="font-mono">{f.testId}</span>
          <ClassificationBadge value={f.classification} />
          <span>{f.severity.toLowerCase()}</span>
          <span className="font-medium">{f.subject}</span>
        </li>
      ))}
    </ul>
  );
}

/**
 * The comparison recorded when a person started a reassessment: what the previous run concluded, what
 * the new run concluded, which findings appeared or went away, and exactly which versions of which
 * evidence each side used. Everything shown is read from the recorded differences; the raw
 * machine-readable record stays available behind the disclosure. The original run is never altered.
 */
export function ReassessmentDiff({ d, at, newRunId, reason }: { d?: Differences; at: string; newRunId: string; reason: string }) {
  if (!d) return <span className="text-xs text-slate-500">No comparison was recorded.</span>;
  const added = d.findings?.added ?? [];
  const removed = d.findings?.removed ?? [];
  const tests = d.tests ?? [];
  const evidence = Object.entries(d.evidenceVersions ?? {});
  const snaps = Object.entries(d.snapshots ?? {});
  return (
    <div className="space-y-3" data-testid="reassessment-diff">
      <p className="text-xs text-slate-600">
        Reassessed {fmtDateTime(at)} · reason: <span className="text-slate-800">{reason}</span> · new run {newRunId.slice(0, 8)}
      </p>
      <div className="flex flex-wrap items-center gap-2 text-sm">
        <span className="text-xs font-medium text-slate-700">Verdict</span>
        <VerdictBadge value={d.verdict?.from} testId="diff-verdict-from" />
        <ArrowRight className="h-4 w-4 text-slate-500" aria-hidden="true" />
        <VerdictBadge value={d.verdict?.to} testId="diff-verdict-to" />
        <span className="text-xs text-slate-600" data-testid="diff-verdict-changed">{d.verdict?.changed ? "changed" : "unchanged"}</span>
      </div>
      <div className="grid gap-3 sm:grid-cols-3">
        <div>
          <h4 className="mb-1 text-xs font-semibold text-slate-800">Findings removed ({removed.length})</h4>
          <FindingList items={removed} testId="diff-findings-removed" empty="None removed." />
        </div>
        <div>
          <h4 className="mb-1 text-xs font-semibold text-slate-800">Findings added ({added.length})</h4>
          <FindingList items={added} testId="diff-findings-added" empty="None added." />
        </div>
        <div>
          <h4 className="mb-1 text-xs font-semibold text-slate-800">Findings unchanged</h4>
          <p className="text-xs text-slate-600" data-testid="diff-findings-unchanged">{d.findings?.unchanged ?? 0} carried over</p>
        </div>
      </div>
      {tests.length > 0 && (
        <div>
          <h4 className="mb-1 text-xs font-semibold text-slate-800">Tests whose result changed</h4>
          <ul className="space-y-1 text-xs text-slate-800" data-testid="diff-tests">
            {tests.map((t) => (
              <li key={t.testId}>
                <span className="font-mono">{t.testId}</span>: {(t.outcomeFrom ?? "none").toLowerCase()} <ArrowRight className="inline h-3 w-3" aria-hidden="true" /> {(t.outcomeTo ?? "none").toLowerCase()}
                {t.versionFrom !== t.versionTo ? ` (test version ${t.versionFrom ?? "-"} to ${t.versionTo ?? "-"})` : ""}
              </li>
            ))}
          </ul>
        </div>
      )}
      <div>
        <h4 className="mb-1 text-xs font-semibold text-slate-800">Evidence used</h4>
        {evidence.length > 0 ? (
          <ul className="space-y-1 text-xs text-slate-800" data-testid="diff-evidence">
            {evidence.map(([k, v]) => (
              <li key={k} className="flex flex-wrap items-center gap-2">
                <span className="font-medium">{KIND[k] ?? k}</span>
                {v.changed ? (
                  <>
                    <span>{v.from ? `${v.from.logicalRef} v${v.from.version}` : "none"}</span>
                    <ArrowRight className="h-3 w-3" aria-hidden="true" />
                    <span>{v.to ? `${v.to.logicalRef} v${v.to.version}` : "none"}</span>
                    {v.to?.sha256 && <Hash value={v.to.sha256} />}
                  </>
                ) : (
                  <span className="text-slate-600">same evidence ({v.to ? `${v.to.logicalRef} v${v.to.version}` : "none"})</span>
                )}
              </li>
            ))}
          </ul>
        ) : (
          <ul className="space-y-1 text-xs text-slate-800" data-testid="diff-evidence">
            {snaps.map(([k, v]) => (
              <li key={k}>
                <span className="font-medium">{KIND[k] ?? k}</span>: {v.changed ? "a newer snapshot was used" : "same snapshot"}
              </li>
            ))}
          </ul>
        )}
      </div>
      {(d.inputsThatChanged ?? []).length > 0 && (
        <p className="text-xs text-slate-600">What had changed: {(d.inputsThatChanged ?? []).join("; ")}</p>
      )}
      <p className="text-xs text-slate-600">The original run, its findings, its human decision and its signature are unchanged.</p>
      <details className="text-xs text-slate-600">
        <summary className="cursor-pointer font-medium text-slate-700">Raw comparison record (JSON)</summary>
        <pre className="mt-2 max-h-64 overflow-auto rounded bg-slate-50 p-2 text-[11px] text-slate-800" data-testid="diff-raw">{JSON.stringify(d, null, 2)}</pre>
      </details>
    </div>
  );
}
