"use client";

import Link from "next/link";
import { EntityLabel } from "@/components/entities";
import { Badge, Card, EmptyState, ErrorPanel, Loading, PageHeader, Table, td, th } from "@/components/ui";
import { fmtDateTime, label, shortId } from "@/lib/format";
import { useApi } from "@/lib/hooks";
import type { StaleConclusion } from "@/lib/types";

/**
 * Conclusions flagged as potentially outdated because a fact they relied on was superseded. The
 * flag means "review", not "wrong". A finding's conclusion is the finding itself, so the link opens
 * the finding.
 */
export default function OutdatedPage() {
  const stale = useApi<StaleConclusion[]>("/memory/conclusions/stale?limit=200");
  return (
    <div>
      <PageHeader title="Potentially outdated" subtitle="Conclusions whose supporting facts changed since they were drawn. Review them; the system never re-decides anything by itself." />
      <Card>
        {stale.error ? (
          <ErrorPanel error={stale.error} onRetry={stale.reload} />
        ) : !stale.data ? (
          <Loading rows={3} />
        ) : stale.data.length === 0 ? (
          <EmptyState title="Nothing is flagged">When a fact a conclusion relied on is superseded, the conclusion appears here.</EmptyState>
        ) : (
          <Table testId="stale-table">
            <thead>
              <tr>
                <th className={th}>Subject</th>
                <th className={th}>Conclusion</th>
                <th className={th}>Basis</th>
                <th className={th}>Flagged</th>
                <th className={th}>Cause</th>
              </tr>
            </thead>
            <tbody>
              {stale.data.map((s) => (
                <tr key={s.conclusionFactId}>
                  <td className={td}>
                    {s.predicate === "finding_state" ? (
                      <Link href={`/findings/${s.subjectEntityId}`} className="font-medium text-indigo-700 hover:underline">
                        Finding {shortId(s.subjectEntityId)}
                      </Link>
                    ) : (
                      <EntityLabel id={s.subjectEntityId} />
                    )}
                  </td>
                  <td className={td}>{label(s.predicate)}</td>
                  <td className={td}>
                    <Badge tone="slate">{label(s.basis)}</Badge>
                  </td>
                  <td className={td}>{fmtDateTime(s.flaggedAt)}</td>
                  <td className={td}>
                    <span className="font-mono text-xs text-slate-500">fact {shortId(s.causeFactId)}</span>
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
    </div>
  );
}
