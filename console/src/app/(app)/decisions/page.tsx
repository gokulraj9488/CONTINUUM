"use client";

import Link from "next/link";
import { useState } from "react";
import { PageHeader, Card, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Tabs } from "@/components/ui";
import { Person } from "@/components/session";
import { useApi } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";
import { SIGNATURE_MEANING } from "@/components/trust";

type Decision = {
  decisionId: string;
  decisionType: string;
  subjectType: string;
  subjectId: string;
  disposition: string;
  reviewerId?: string;
  decidedAt: string;
  model?: { providerId?: string; modelId?: string; deterministicTestModel?: boolean } | null;
  rules: { ruleKey: string; ruleVersion: string }[];
};

const TYPES = [
  { id: "ALL", label: "All" },
  { id: "AI_RECOMMENDATION_REVIEW", label: "AI recommendation reviews" },
  { id: "APPROVAL_DECISION", label: "Approval decisions" },
  { id: "INVESTIGATION_OUTCOME", label: "Investigation outcomes" },
] as const;

type TypeId = (typeof TYPES)[number]["id"];

export default function DecisionsPage() {
  const [type, setType] = useState<TypeId>("ALL");
  const list = useApi<Decision[]>(`/trust/decisions?limit=200${type === "ALL" ? "" : `&type=${type}`}`);
  return (
    <>
      <PageHeader
        title="Decision records"
        subtitle="Each human decision that matters, with the recommendation, evidence, rules, model and policy it relied on. Every record is signed and can be replayed."
      />
      <Tabs<TypeId> tabs={TYPES.map((t) => ({ id: t.id, label: t.label }))} value={type} onChange={setType} />
      <Card className="mt-4">
        {list.loading && <Loading rows={5} />}
        {list.error && <ErrorPanel error={list.error} onRetry={list.reload} />}
        {list.data && list.data.length === 0 && (
          <EmptyState title="No decision records yet">
            A record is captured when someone reviews an AI recommendation, decides an approval or records an investigation outcome.
          </EmptyState>
        )}
        {list.data && list.data.length > 0 && (
          <Table testId="decisions-table">
            <thead>
              <tr>
                <th className={th}>Decision</th>
                <th className={th}>Disposition</th>
                <th className={th}>By</th>
                <th className={th}>Relied on</th>
                <th className={th}>When</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((d) => (
                <tr key={d.decisionId}>
                  <td className={td}>
                    <Link href={`/decisions/${d.decisionId}`} className="font-medium text-indigo-700 hover:underline" data-testid="decision-link">
                      {label(d.decisionType)}
                    </Link>
                  </td>
                  <td className={td}>
                    <Badge tone="indigo">{label(d.disposition)}</Badge>
                  </td>
                  <td className={td}>
                    <Person id={d.reviewerId} />
                  </td>
                  <td className={`${td} text-xs text-slate-600`}>
                    {d.rules.length > 0 && <div>{d.rules.map((r) => `${r.ruleKey} v${r.ruleVersion}`).join(", ")}</div>}
                    {d.model && <div>{d.model.deterministicTestModel ? "Deterministic test model" : `${d.model.providerId} · ${d.model.modelId}`}</div>}
                  </td>
                  <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(d.decidedAt)}</td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      <p className="mt-4 text-xs text-slate-500">{SIGNATURE_MEANING}</p>
    </>
  );
}
