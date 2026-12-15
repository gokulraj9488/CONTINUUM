"use client";

import { useState } from "react";
import Link from "next/link";
import { RotateCcw } from "lucide-react";
import { PageHeader, Card, CardHeader, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Button, FormError, Hash } from "@/components/ui";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";

type Rule = { ruleKey: string; version: number; hash: string; createdAt: string; state: string; document: { title?: string; description?: string; severity?: string } };
type Webhook = { subscriptionId: string; name?: string; url?: string; state?: string; events?: string[] };
type Run = { runId: string; kind: string; ruleKey: string; ruleVersion: number; report: Record<string, unknown> };

export default function ChangeIntelligencePage() {
  const rules = useApi<Rule[]>("/intelligence/rules");
  const hooks = useApi<Webhook[]>("/intelligence/webhooks");
  const replay = useMutation();
  const [runs, setRuns] = useState<Record<string, Run>>({});
  return (
    <>
      <PageHeader
        title="Change intelligence"
        subtitle="The deterministic rules that turn organisational change into findings. Every version is kept; re-running a version on its stored evaluations shows whether its conclusions still hold."
        actions={
          <Link href="/findings" className="text-sm text-indigo-700 hover:underline">
            See the findings
          </Link>
        }
      />
      <FormError error={replay.error} />
      <Card>
        <CardHeader title="Rules" />
        {rules.loading && <Loading rows={4} />}
        {rules.error && <ErrorPanel error={rules.error} onRetry={rules.reload} />}
        {rules.data && rules.data.length === 0 && <EmptyState title="No rules yet" />}
        {rules.data && rules.data.length > 0 && (
          <Table testId="rules-table">
            <thead>
              <tr>
                <th className={th}>Rule</th>
                <th className={th}>Version</th>
                <th className={th}>State</th>
                <th className={th}>Fingerprint</th>
                <th className={th}>Re-run</th>
              </tr>
            </thead>
            <tbody>
              {rules.data.map((r) => {
                const key = `${r.ruleKey}:${r.version}`;
                const run = runs[key];
                return (
                  <tr key={key}>
                    <td className={td}>
                      <div className="font-medium text-slate-900">{r.document?.title ?? r.ruleKey}</div>
                      <div className="text-xs text-slate-500">{r.ruleKey}</div>
                      {r.document?.description && <div className="mt-1 max-w-xl text-xs text-slate-600">{r.document.description}</div>}
                    </td>
                    <td className={td}>v{r.version}</td>
                    <td className={td}>
                      <Badge tone={r.state === "ACTIVE" ? "green" : "slate"}>{label(r.state)}</Badge>
                    </td>
                    <td className={td}>
                      <Hash value={r.hash} />
                      <div className="text-xs text-slate-500">{fmtDateTime(r.createdAt)}</div>
                    </td>
                    <td className={td}>
                      {run ? (
                        <div className="text-xs" data-testid="rule-replay-result">
                          <Badge tone={run.report.allIdentical ? "green" : "red"}>{run.report.allIdentical ? "Identical" : "Different"}</Badge>
                          <div className="mt-1 text-slate-500">
                            {String(run.report.evaluations ?? 0)} evaluations re-run, {String(run.report.different ?? 0)} different
                          </div>
                        </div>
                      ) : (
                        <Button
                          small
                          busy={replay.busy}
                          onClick={async () => {
                            const res = await replay.run(() =>
                              api<Run>("/intelligence/runs/replay", { method: "POST", body: { ruleKey: r.ruleKey, version: r.version } }),
                            );
                            if (res) setRuns((x) => ({ ...x, [key]: res }));
                          }}
                        >
                          <RotateCcw className="h-3.5 w-3.5" /> Re-run
                        </Button>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </Table>
        )}
      </Card>
      <Card className="mt-6">
        <CardHeader title="Notifications to other systems" subtitle="Signed webhooks that tell other systems about findings and, where a subscription asks for them, investigation updates." />
        {hooks.error && <ErrorPanel error={hooks.error} onRetry={hooks.reload} />}
        {hooks.data && hooks.data.length === 0 && <EmptyState title="No webhook subscriptions" />}
        <ul className="divide-y divide-slate-100">
          {hooks.data?.map((h) => (
            <li key={h.subscriptionId} className="flex justify-between gap-3 px-5 py-3 text-sm" data-testid="webhook-subscription">
              <span>
                <span className="font-medium text-slate-900">{h.name ?? h.subscriptionId}</span>
                {h.url && <span className="ml-2 text-xs text-slate-500">{h.url}</span>}
                <span className="ml-2 text-xs text-slate-500" data-testid="webhook-events">
                  {(h.events ?? ["FINDING"]).map((k) => (k === "INVESTIGATION" ? "Investigation updates" : "Findings")).join(", ")}
                </span>
              </span>
              <Badge>{label(h.state ?? "UNKNOWN")}</Badge>
            </li>
          ))}
        </ul>
      </Card>
    </>
  );
}
