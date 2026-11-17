"use client";

import { useState } from "react";
import Link from "next/link";
import { KeyRound, PlugZap } from "lucide-react";
import { PageHeader, Card, CardHeader, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Button, Input, FormError } from "@/components/ui";
import { useSession } from "@/components/session";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";

type Provider = { providerId: string; hosted: boolean; tenantCredential: boolean; fingerprint?: string; lastFour?: string; setAt?: string; approvedModels: string[] };
type Test = { providerId: string; modelId: string; ok: boolean; code: string; latencyMs: number; deterministicTestModel: boolean; note: string };
type Usage = { providerId: string; modelId: string; calls: number; lastCall: string };

const NAMES: Record<string, string> = { gemini: "Google Gemini", groq: "Groq", openai: "OpenAI", anthropic: "Anthropic Claude", ollama: "Ollama (self-hosted)", stub: "Deterministic test model" };

export default function AiProvidersPage() {
  const s = useSession();
  const canManage = s.product?.allowedActions.includes("ai.provider.manage") ?? false;
  const providers = useApi<Provider[]>("/ai/providers");
  const usage = useApi<Usage[]>("/ai/providers/usage");
  const m = useMutation();
  const [keys, setKeys] = useState<Record<string, string>>({});
  const [tests, setTests] = useState<Record<string, Test>>({});
  return (
    <>
      <PageHeader
        title="AI providers"
        subtitle="Which models may enrich findings, and with whose key. Keys are sealed at rest and never shown again; only approved models can be used; routing, budgets and per-capability switches are in the AI policy."
        actions={
          <Link href="/ai-settings" className="text-sm text-indigo-700 hover:underline">
            AI policy, routing and budget
          </Link>
        }
      />
      <FormError error={m.error} />
      <Card>
        {providers.loading && <Loading rows={4} />}
        {providers.error && <ErrorPanel error={providers.error} onRetry={providers.reload} />}
        {providers.data && providers.data.length === 0 && <EmptyState title="No provider is configured on this platform" />}
        {providers.data && providers.data.length > 0 && (
          <Table testId="providers-table">
            <thead>
              <tr>
                <th className={th}>Provider</th>
                <th className={th}>Approved models</th>
                <th className={th}>Organisation key</th>
                <th className={th}>Connectivity</th>
              </tr>
            </thead>
            <tbody>
              {providers.data.map((p) => (
                <tr key={p.providerId} data-testid={`provider-${p.providerId}`}>
                  <td className={td}>
                    <div className="font-medium text-slate-900">{NAMES[p.providerId] ?? p.providerId}</div>
                    <div className="text-xs text-slate-500">{p.hosted ? "hosted service" : "runs locally, no key"}</div>
                  </td>
                  <td className={`${td} text-xs text-slate-600`}>{p.approvedModels.length ? p.approvedModels.join(", ") : "none approved yet"}</td>
                  <td className={td}>
                    {!p.hosted ? (
                      "—"
                    ) : (
                      <div className="space-y-2">
                        {p.tenantCredential ? (
                          <div className="text-xs">
                            <Badge tone="green" icon={KeyRound}>
                              Key ending {p.lastFour}
                            </Badge>
                            <div className="mt-1 text-slate-500">set {p.setAt ? fmtDateTime(p.setAt) : ""}</div>
                          </div>
                        ) : (
                          <div className="text-xs text-slate-500">Uses the platform key, if one is configured</div>
                        )}
                        {canManage && (
                          <form
                            className="flex gap-2"
                            onSubmit={async (e) => {
                              e.preventDefault();
                              const r = await m.run(
                                () => api(`/ai/providers/${p.providerId}/credential`, { method: "PUT", body: { apiKey: keys[p.providerId] ?? "" } }),
                                p.tenantCredential ? "Key rotated" : "Key saved",
                              );
                              if (r) {
                                setKeys({ ...keys, [p.providerId]: "" });
                                providers.reload();
                              }
                            }}
                          >
                            <Input
                              type="password"
                              autoComplete="off"
                              placeholder={p.tenantCredential ? "New key (rotate)" : "API key"}
                              value={keys[p.providerId] ?? ""}
                              onChange={(e) => setKeys({ ...keys, [p.providerId]: e.target.value })}
                              aria-label={`API key for ${p.providerId}`}
                            />
                            <Button small busy={m.busy}>
                              Save
                            </Button>
                            {p.tenantCredential && (
                              <Button
                                small
                                type="button"
                                onClick={async () => {
                                  await m.run(() => api(`/ai/providers/${p.providerId}/credential/revoke`, { method: "POST" }), "Key revoked");
                                  providers.reload();
                                }}
                              >
                                Revoke
                              </Button>
                            )}
                          </form>
                        )}
                      </div>
                    )}
                  </td>
                  <td className={td}>
                    {tests[p.providerId] ? (
                      <div className="text-xs" data-testid="provider-test-result">
                        <Badge tone={tests[p.providerId].ok ? "green" : "red"}>{tests[p.providerId].ok ? "Reachable" : tests[p.providerId].code}</Badge>
                        <div className="mt-1 text-slate-500">{tests[p.providerId].note}</div>
                      </div>
                    ) : (
                      canManage && (
                        <Button
                          small
                          busy={m.busy}
                          data-testid="provider-test"
                          onClick={async () => {
                            const r = await m.run(() => api<Test>(`/ai/providers/${p.providerId}/test`, { method: "POST", body: {} }));
                            if (r) setTests({ ...tests, [p.providerId]: r });
                          }}
                        >
                          <PlugZap className="h-3.5 w-3.5" /> Test
                        </Button>
                      )
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      <Card className="mt-6">
        <CardHeader title="Usage, last 30 days" />
        {usage.error && <ErrorPanel error={usage.error} onRetry={usage.reload} />}
        {usage.data && usage.data.length === 0 && <EmptyState title="No model calls" />}
        <ul className="divide-y divide-slate-100 text-sm">
          {usage.data?.map((u) => (
            <li key={`${u.providerId}:${u.modelId}`} className="flex justify-between px-5 py-2">
              <span>
                {NAMES[u.providerId] ?? u.providerId} · {u.modelId}
              </span>
              <span className="text-slate-500">
                {u.calls} calls · last {fmtDateTime(u.lastCall)}
              </span>
            </li>
          ))}
        </ul>
      </Card>
    </>
  );
}
