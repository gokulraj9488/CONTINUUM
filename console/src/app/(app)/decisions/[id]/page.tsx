"use client";

import { use, useState } from "react";
import Link from "next/link";
import { RotateCcw } from "lucide-react";
import { PageHeader, Card, CardHeader, KeyValue, Loading, ErrorPanel, Button, Badge, JsonBlock, FormError, Hash } from "@/components/ui";
import { Person } from "@/components/session";
import { VerificationBadge, SIGNATURE_MEANING, type Verification } from "@/components/trust";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";

type Decision = {
  decisionId: string;
  decisionType: string;
  subjectType: string;
  subjectId: string;
  recommendation: Record<string, unknown>;
  evidenceRefs: { evidenceId: string }[];
  context: Record<string, unknown>;
  model?: Record<string, unknown> | null;
  rules: { findingId: string; ruleKey: string; ruleVersion: string }[];
  policyVersion?: number;
  reviewerId?: string;
  disposition: string;
  rationaleRef?: Record<string, unknown> | null;
  decidedAt: string;
  snapshotDigest: string;
  signature?: Verification;
};

type Replay = { verdict: "INTACT" | "ALTERED"; checks: { check: string; result: string; detail: string }[]; statement: string };

export default function DecisionPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const d = useApi<Decision>(`/trust/decisions/${id}`);
  const replay = useMutation();
  const [result, setResult] = useState<Replay | null>(null);
  if (d.loading) return <Loading rows={6} />;
  if (d.error) return <ErrorPanel error={d.error} onRetry={d.reload} />;
  if (!d.data) return null;
  const x = d.data;
  const investigationId = typeof x.context.investigationId === "string" ? x.context.investigationId : null;
  return (
    <>
      <PageHeader
        title={label(x.decisionType)}
        subtitle={`Decided ${fmtDateTime(x.decidedAt)}`}
        actions={
          <Button
            variant="primary"
            busy={replay.busy}
            data-testid="replay-decision"
            onClick={async () => {
              const r = await replay.run(() => api<Replay>(`/trust/decisions/${id}/replay`, { method: "POST" }), "Replay finished");
              if (r) setResult(r);
            }}
          >
            <RotateCcw className="h-4 w-4" /> Replay
          </Button>
        }
      />
      <FormError error={replay.error} />
      {result && (
        <Card className="mb-6">
          <CardHeader
            title={
              <span className="flex items-center gap-2">
                Replay result
                <Badge tone={result.verdict === "INTACT" ? "green" : "red"} testId="replay-verdict">
                  {result.verdict === "INTACT" ? "Intact" : "Altered"}
                </Badge>
              </span>
            }
            subtitle={result.statement}
          />
          <ul className="divide-y divide-slate-100" data-testid="replay-checks">
            {result.checks.map((c, i) => (
              <li key={i} className="flex items-start justify-between gap-4 px-5 py-3 text-sm">
                <span className="font-medium text-slate-800">{c.check}</span>
                <span className="text-right">
                  <Badge tone={c.result === "PASS" ? "green" : c.result === "FAIL" ? "red" : "slate"}>{c.result}</Badge>
                  <span className="mt-1 block max-w-md text-xs text-slate-500">{c.detail}</span>
                </span>
              </li>
            ))}
          </ul>
        </Card>
      )}
      <div className="grid gap-6 lg:grid-cols-3">
        <Card className="lg:col-span-2">
          <CardHeader title="The decision" />
          <div className="grid gap-4 p-5 sm:grid-cols-2">
            <KeyValue label="Disposition">{label(x.disposition)}</KeyValue>
            <KeyValue label="Decided by">
              <Person id={x.reviewerId} />
            </KeyValue>
            <KeyValue label="Decided on">
              {x.subjectType}{" "}
              {investigationId && (
                <Link className="text-indigo-700 hover:underline" href={`/investigations/${investigationId}`}>
                  open the investigation
                </Link>
              )}
            </KeyValue>
            <KeyValue label="Tenant policy version">{x.policyVersion ?? "—"}</KeyValue>
            <KeyValue label="Written reason">{x.rationaleRef ? "Recorded with the decision (referenced, not copied)" : "None"}</KeyValue>
            <KeyValue label="Snapshot fingerprint">
              <Hash value={x.snapshotDigest} />
            </KeyValue>
          </div>
          <CardHeader title="What was recommended or decided upon" />
          <div className="p-5">
            <JsonBlock value={x.recommendation} />
          </div>
        </Card>
        <div className="space-y-6">
          <Card>
            <CardHeader title="Signature" />
            <div className="space-y-2 p-5 text-sm">
              {x.signature && <VerificationBadge v={x.signature} />}
              {x.signature?.kid && (
                <div className="text-xs text-slate-500">
                  Key {x.signature.kid} ({x.signature.keyStatus?.toLowerCase()})
                </div>
              )}
              <p className="text-xs text-slate-500">{SIGNATURE_MEANING}</p>
            </div>
          </Card>
          <Card>
            <CardHeader title="Provenance" />
            <div className="space-y-4 p-5 text-sm">
              {x.model && (
                <KeyValue label="Model">
                  {x.model.deterministicTestModel ? "Deterministic test model (not a hosted AI)" : `${String(x.model.providerId)} · ${String(x.model.modelId)}`}
                  <div className="text-xs text-slate-500">
                    Prompt template {String(x.model.templateId)} v{String(x.model.templateVersion)}
                  </div>
                </KeyValue>
              )}
              {typeof x.context.contentSha256 === "string" && (
                <KeyValue label="Context package">
                  <Hash value={x.context.contentSha256} />
                </KeyValue>
              )}
              <KeyValue label="Rules">{x.rules.length === 0 ? "—" : x.rules.map((r) => <div key={r.findingId}>{r.ruleKey} v{r.ruleVersion}</div>)}</KeyValue>
              <KeyValue label="Evidence cited">{x.evidenceRefs.length}</KeyValue>
            </div>
          </Card>
        </div>
      </div>
    </>
  );
}
