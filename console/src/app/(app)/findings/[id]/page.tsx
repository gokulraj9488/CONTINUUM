"use client";

import Link from "next/link";
import { useParams } from "next/navigation";
import { ArrowLeft } from "lucide-react";
import { FindingAiPanel } from "@/components/ai/enrichment";
import { BudgetNotice } from "@/components/ai/budget-notice";
import { EntityLabel, EntityLink } from "@/components/entities";
import { Badge, Card, CardHeader, ErrorPanel, KeyValue, Loading, PriorityBadge } from "@/components/ui";
import { fmtDateTime, label } from "@/lib/format";
import { useApi, useLoader } from "@/lib/hooks";
import type { FindingDetail } from "@/lib/types";
import { loadWork } from "@/lib/workqueue";

type Freshness = { predicate: string; stale: boolean; statement: string };
type PathStep = { step?: string; from: string; predicate: string; direction?: string; to: string; factId?: string };

/**
 * One finding: the deterministic finding exactly as the rules produced it (severity, assessment,
 * bindings, unknowns, freshness), and underneath, clearly separated and labelled, what the AI added.
 * Severity and assessment never come from the AI.
 */
export default function FindingPage() {
  const { id } = useParams<{ id: string }>();
  const f = useApi<FindingDetail>(`/intelligence/findings/${id}`);
  // The investigation list carries no finding ids; the work queue reads each investigation's detail.
  const work = useLoader("work", (signal) => loadWork(signal));
  const inv = work.data?.details.find((i) => i.findingIds?.includes(id));
  if (f.error) {
    return (
      <Card>
        <ErrorPanel error={f.error} onRetry={f.reload} />
      </Card>
    );
  }
  if (!f.data) {
    return (
      <Card>
        <Loading rows={5} label="Loading the finding" />
      </Card>
    );
  }
  const sm = f.data.summary;
  const latest = f.data.versions[f.data.versions.length - 1];
  const detail = (latest.detail ?? {}) as Record<string, unknown>;
  const bindings = (detail.bindings ?? {}) as Record<string, string[]>;
  const freshness = (detail.freshness ?? []) as Freshness[];
  const paths = (detail.paths ?? []) as PathStep[];
  return (
    <div>
      <Link href="/findings" className="mb-4 inline-flex items-center gap-1 text-sm text-indigo-700 hover:underline">
        <ArrowLeft className="h-4 w-4" /> Findings
      </Link>
      <div className="mb-4 flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 data-testid="finding-title" className="text-xl font-semibold tracking-tight text-slate-900">
            {label(sm.findingType)}: <EntityLabel id={sm.rootEntityId} />
          </h1>
          <div className="mt-2 flex flex-wrap items-center gap-2 text-sm text-slate-500">
            <PriorityBadge value={sm.severity} />
            <Badge tone={sm.assessment === "OPEN_ASSESSED" ? "orange" : "slate"} testId="finding-assessment">
              {label(sm.assessment)}
            </Badge>
            <span>
              {sm.ruleKey} · version {sm.version} · episode {sm.episode}
            </span>
            <span>· raised {fmtDateTime(sm.createdAt)}</span>
            {sm.predecessorId ? (
              <Link href={`/findings/${sm.predecessorId}`} className="text-indigo-700 hover:underline" data-testid="finding-predecessor">
                · recurrence of an earlier finding
              </Link>
            ) : null}
            <span className="text-xs text-slate-400">Severity and assessment come from the rule, never from AI.</span>
          </div>
        </div>
        {inv ? (
          <Link
            href={`/investigations/${inv.investigationId}`}
            className="inline-flex min-h-9 items-center gap-1.5 rounded-lg bg-indigo-600 px-3.5 py-2 text-sm font-medium text-white shadow-sm hover:bg-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-2 focus-visible:outline-none"
            data-testid="finding-investigation"
          >
            Open investigation
          </Link>
        ) : null}
      </div>
      <BudgetNotice />
      <div className="grid gap-4 xl:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
        <div className="space-y-4">
          <Card>
            <CardHeader title="What the rule found" subtitle="Deterministic: produced by the rule engine from recorded facts" />
            <dl className="px-5 py-3">
              <KeyValue label="Affected">
                <ul className="space-y-1" data-testid="finding-affected">
                  {latest.affectedEntityIds.map((e) => (
                    <li key={e}>
                      <EntityLink id={e} />
                    </li>
                  ))}
                </ul>
              </KeyValue>
              {Object.entries(bindings)
                .filter(([k, v]) => k !== "root" && v.length > 0)
                .map(([k, v]) => (
                  <KeyValue key={k} label={label(k)}>
                    <ul className="space-y-1">
                      {v.map((e) => (
                        <li key={e}>
                          <EntityLink id={e} />
                        </li>
                      ))}
                    </ul>
                  </KeyValue>
                ))}
              <KeyValue label="Why">
                {paths.length === 0 ? (
                  <span className="text-slate-500">No relationship path recorded.</span>
                ) : (
                  <ol className="space-y-1.5 text-xs text-slate-700" data-testid="finding-paths">
                    {paths.map((p, i) => (
                      <li key={i}>
                        <EntityLink id={p.from} /> <span className="font-mono text-slate-500">{p.direction?.toUpperCase().startsWith("IN") ? "←" : "→"} {p.predicate} {p.direction?.toUpperCase().startsWith("IN") ? "←" : "→"}</span> <EntityLink id={p.to} />
                      </li>
                    ))}
                  </ol>
                )}
                <div className="mt-1 text-xs text-slate-500">
                  {latest.supportingFactIds.length} supporting facts · {latest.evidenceIds.length} evidence records
                </div>
              </KeyValue>
              <KeyValue label="Not known">
                {latest.detail?.unknowns && latest.detail.unknowns.length > 0 ? (
                  <ul className="list-disc space-y-1 pl-4 text-slate-600" data-testid="finding-unknowns">
                    {latest.detail.unknowns.map((u) => (
                      <li key={u.code}>{u.statement}</li>
                    ))}
                  </ul>
                ) : (
                  "Nothing recorded."
                )}
              </KeyValue>
              <KeyValue label="Freshness">
                {freshness.length === 0 ? (
                  "—"
                ) : (
                  <ul className="space-y-1 text-xs text-slate-600">
                    {freshness.map((x, i) => (
                      <li key={i}>
                        <Badge tone={x.stale ? "amber" : "green"}>{x.stale ? "Stale" : "Fresh"}</Badge> {label(x.predicate)}
                      </li>
                    ))}
                  </ul>
                )}
              </KeyValue>
              <KeyValue label="History">
                <ol className="space-y-1 text-xs">
                  {f.data.versions.map((v) => (
                    <li key={v.version}>
                      v{v.version}: {label(v.assessment)} · {label(v.severity)} · confidence {label(v.confidenceClass)}
                    </li>
                  ))}
                </ol>
              </KeyValue>
            </dl>
          </Card>
        </div>
        <div className="min-w-0">
          <FindingAiPanel findingId={id} />
        </div>
      </div>
    </div>
  );
}
