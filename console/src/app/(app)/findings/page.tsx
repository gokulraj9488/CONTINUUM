"use client";

import { Fragment, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { ChevronDown, ChevronRight } from "lucide-react";
import { EntityLabel, useEntities } from "@/components/entities";
import { Badge, Button, Card, EmptyState, ErrorPanel, Loading, PageHeader, PriorityBadge, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime, label } from "@/lib/format";
import { useApi, useLoader, useMutation } from "@/lib/hooks";
import type { FindingDetail, FindingSummary, Investigation } from "@/lib/types";
import { loadWork } from "@/lib/workqueue";

function FindingDetailRow({ id }: { id: string }) {
  const d = useApi<FindingDetail>(`/intelligence/findings/${id}`);
  if (d.error) return <ErrorPanel error={d.error} onRetry={d.reload} />;
  if (!d.data) return <Loading rows={2} />;
  const latest = d.data.versions[d.data.versions.length - 1];
  return (
    <div className="grid gap-4 p-5 text-sm md:grid-cols-3">
      <div>
        <div className="text-xs font-medium text-slate-500 uppercase">Affected</div>
        <ul className="mt-1 space-y-1">
          {latest.affectedEntityIds.map((e) => (
            <li key={e}>
              <EntityLabel id={e} />
            </li>
          ))}
        </ul>
      </div>
      <div>
        <div className="text-xs font-medium text-slate-500 uppercase">Assessment history</div>
        <ol className="mt-1 space-y-1">
          {d.data.versions.map((v) => (
            <li key={v.version}>
              v{v.version}: {label(v.assessment)} <span className="text-slate-400">· confidence {label(v.confidenceClass)}</span>
            </li>
          ))}
        </ol>
      </div>
      <div>
        <div className="text-xs font-medium text-slate-500 uppercase">What is not known</div>
        {latest.detail?.unknowns && latest.detail.unknowns.length > 0 ? (
          <ul className="mt-1 list-disc space-y-1 pl-4 text-slate-600">
            {latest.detail.unknowns.map((u) => (
              <li key={u.code}>{u.statement}</li>
            ))}
          </ul>
        ) : (
          <div className="mt-1 text-slate-500">Nothing recorded.</div>
        )}
      </div>
    </div>
  );
}

export default function FindingsPage() {
  const router = useRouter();
  const findings = useApi<FindingSummary[]>("/intelligence/findings?limit=200");
  const work = useLoader("work", (signal) => loadWork(signal));
  const [expanded, setExpanded] = useState<string | null>(null);
  const create = useMutation();
  const [creating, setCreating] = useState<string | null>(null);

  const names = useEntities((findings.data ?? []).map((f) => f.rootEntityId));
  const byFinding = new Map<string, Investigation>();
  for (const d of work.data?.details ?? []) for (const f of d.findingIds) byFinding.set(f, d);

  async function open(f: FindingSummary) {
    setCreating(f.findingId);
    const inv = await create.run(() => api<Investigation>("/investigations", { method: "POST", body: { findingId: f.findingId, title: `${label(f.findingType)}: ${names[f.rootEntityId]?.label ?? "entity " + f.rootEntityId.slice(0, 8)}` } }), "Investigation opened");
    setCreating(null);
    if (inv) router.push(`/investigations/${inv.investigationId}`);
  }

  return (
    <div>
      <PageHeader title="Findings" subtitle="Findings produced by the rules. Take one up to open an investigation; a finding belongs to at most one." />
      <Card>
        {findings.error ? (
          <ErrorPanel error={findings.error} onRetry={findings.reload} />
        ) : !findings.data ? (
          <Loading rows={4} />
        ) : findings.data.length === 0 ? (
          <EmptyState title="There are no findings">When a rule finds a condition that is not met it appears here, with its evidence.</EmptyState>
        ) : (
          <Table testId="findings-table">
            <thead>
              <tr>
                <th className={th} />
                <th className={th}>Finding</th>
                <th className={th}>Severity</th>
                <th className={th}>Current assessment</th>
                <th className={th}>Raised</th>
                <th className={th}>Investigation</th>
              </tr>
            </thead>
            <tbody>
              {findings.data.map((f) => {
                const inv = byFinding.get(f.findingId);
                const isOpen = expanded === f.findingId;
                return (
                  <Fragment key={f.findingId}>
                    <tr data-testid={`finding-row-${f.findingId}`}>
                      <td className={td}>
                        <button aria-label={isOpen ? "Hide details" : "Show details"} onClick={() => setExpanded(isOpen ? null : f.findingId)} className="text-slate-400 hover:text-slate-700">
                          {isOpen ? <ChevronDown className="h-4 w-4" /> : <ChevronRight className="h-4 w-4" />}
                        </button>
                      </td>
                      <td className={td}>
                        <div className="font-medium text-slate-900">
                          <Link href={`/findings/${f.findingId}`} data-testid={`finding-link-${f.findingId}`} className="hover:underline">
                            <EntityLabel id={f.rootEntityId} />
                          </Link>
                        </div>
                        <div className="text-xs text-slate-500">
                          {label(f.findingType)} · {f.ruleKey}
                        </div>
                      </td>
                      <td className={td}>
                        <PriorityBadge value={f.severity} />
                      </td>
                      <td className={td}>
                        <Badge tone={f.assessment === "OPEN_ASSESSED" ? "orange" : "slate"}>{label(f.assessment)}</Badge>
                      </td>
                      <td className={td}>{fmtDateTime(f.createdAt)}</td>
                      <td className={td}>
                        {inv ? (
                          <Link href={`/investigations/${inv.investigationId}`} className="font-medium text-indigo-700 hover:underline">
                            Open investigation
                          </Link>
                        ) : (
                          <Button small variant="primary" data-testid={`open-investigation-${f.findingId}`} busy={creating === f.findingId} onClick={() => open(f)}>
                            Open investigation
                          </Button>
                        )}
                      </td>
                    </tr>
                    {isOpen && (
                      <tr>
                        <td colSpan={6} className="border-t border-slate-100 bg-slate-50/60">
                          <FindingDetailRow id={f.findingId} />
                        </td>
                      </tr>
                    )}
                  </Fragment>
                );
              })}
            </tbody>
          </Table>
        )}
      </Card>
    </div>
  );
}
