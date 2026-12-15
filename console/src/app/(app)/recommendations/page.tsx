"use client";

import Link from "next/link";
import { Sparkles } from "lucide-react";
import { PageHeader, Card, Table, th, td, Loading, EmptyState, ErrorPanel, Badge } from "@/components/ui";
import { VerifyButton } from "@/components/trust";
import { useApi } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";

type Recommendation = {
  enrichmentId: string;
  subjectKind: string;
  subjectId: string;
  capability: string;
  label?: string;
  providerId: string;
  modelId: string;
  templateId: string;
  templateVersion: number;
  statementsTotal: number;
  statementsValid: number;
  statementsRejected: number;
  feedbackCount: number;
  createdAt: string;
};

export default function RecommendationsPage() {
  const list = useApi<Recommendation[]>("/enrichment/recent?limit=200");
  return (
    <>
      <PageHeader
        title="AI recommendations"
        subtitle={"Advisory enrichments: every statement cites the organisation’s own facts and evidence, or is marked as a hypothesis. AI never changes a finding, approves, closes or claims a fix: people decide."}
      />
      <Card>
        {list.loading && <Loading rows={6} />}
        {list.error && <ErrorPanel error={list.error} onRetry={list.reload} />}
        {list.data && list.data.length === 0 && (
          <EmptyState title="No AI recommendations yet">AI enrichment runs when a finding is recorded and the organisation&rsquo;s AI policy allows it.</EmptyState>
        )}
        {list.data && list.data.length > 0 && (
          <Table testId="recommendations-table">
            <thead>
              <tr>
                <th className={th}>Recommendation</th>
                <th className={th}>Model</th>
                <th className={th}>Statements</th>
                <th className={th}>Reviewed</th>
                <th className={th}>Signature</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((r) => {
                const stub = r.providerId.startsWith("stub");
                return (
                  <tr key={r.enrichmentId}>
                    <td className={td}>
                      <div className="flex items-center gap-1.5 font-medium text-slate-900">
                        <Sparkles className="h-4 w-4 text-violet-500" /> {r.label ?? label(r.capability)}
                      </div>
                      {r.subjectKind === "FINDING" ? (
                        <Link href={`/findings/${r.subjectId}`} className="text-xs text-indigo-700 hover:underline">
                          on a finding
                        </Link>
                      ) : (
                        <Link href={`/investigations/${r.subjectId}`} className="text-xs text-indigo-700 hover:underline">
                          on an investigation
                        </Link>
                      )}
                      <div className="text-xs text-slate-500">{fmtDateTime(r.createdAt)}</div>
                    </td>
                    <td className={td}>
                      {stub ? <Badge tone="slate">Deterministic test model</Badge> : <Badge tone="violet">{r.providerId} · {r.modelId}</Badge>}
                      <div className="mt-1 text-xs text-slate-500">
                        prompt {r.templateId} v{r.templateVersion}
                      </div>
                    </td>
                    <td className={`${td} text-sm`}>
                      {r.statementsValid} of {r.statementsTotal} kept
                      {r.statementsRejected > 0 && <div className="text-xs text-amber-800">{r.statementsRejected} rejected (no valid citation)</div>}
                    </td>
                    <td className={`${td} text-sm text-slate-600`}>{r.feedbackCount > 0 ? `${r.feedbackCount} review${r.feedbackCount > 1 ? "s" : ""}` : "Not yet"}</td>
                    <td className={td}>
                      <VerifyButton recordType="enrichment.enrichment" recordId={r.enrichmentId} />
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </Table>
        )}
      </Card>
    </>
  );
}
