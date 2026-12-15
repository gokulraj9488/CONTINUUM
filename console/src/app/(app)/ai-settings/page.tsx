"use client";

import { useState } from "react";
import { Save } from "lucide-react";
import { Badge, Button, Card, CardHeader, ErrorPanel, Field, FormError, Input, KeyValue, Loading, PageHeader, Select, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDate, fmtDateTime, label } from "@/lib/format";
import { useApi, useMutation } from "@/lib/hooks";
import type { AiBudgetView, AiCatalogue, AiPolicyDocument, AiPolicyView } from "@/lib/types";

const CAPABILITIES = ["CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION", "DRAFT_NARRATIVE", "DRAFT_ACTIONS", "ASSURANCE_EXPLANATION"] as const;

/**
 * The tenant's AI policy: the tenant kill switch, allowed providers, the model routed to for each
 * capability (primary, then fallbacks), capability switches and the monthly budget. A change is one
 * audited command of the tenant administrator; the backend refuses everyone else. Personal data is
 * always pseudonymised or redacted, and free text stays excluded unless the installation allows it:
 * those are shown, not editable here.
 */
export default function AiSettingsPage() {
  const policy = useApi<AiPolicyView>("/ai/policy");
  const budget = useApi<AiBudgetView>("/ai/budget");
  const catalogue = useApi<AiCatalogue>("/ai/catalogue");
  const [draft, setDraft] = useState<AiPolicyDocument | null>(null);
  const [draftVersion, setDraftVersion] = useState<number | null>(null);
  const save = useMutation();
  // The editable draft follows the loaded policy version (state derived from a changed input).
  if (policy.data && draftVersion !== policy.data.version) {
    setDraftVersion(policy.data.version);
    setDraft(structuredClone(policy.data.policy));
  }

  if (policy.error) {
    return (
      <div>
        <PageHeader title="AI settings" />
        <Card>
          <ErrorPanel error={policy.error} onRetry={policy.reload} />
        </Card>
      </div>
    );
  }
  if (!policy.data || !draft) {
    return (
      <Card>
        <Loading rows={5} label="Loading the AI policy" />
      </Card>
    );
  }
  const p = policy.data;
  const models = catalogue.data?.models ?? [];
  const providers = Array.from(new Set(models.map((m) => m.provider)));
  const keys = models.filter((m) => m.routable).map((m) => m.key);

  function setRoute(c: string, index: number, key: string) {
    setDraft((d) => {
      if (!d) return d;
      const route = [...(d.routes[c] ?? [])];
      if (key === "") route.splice(index, 1);
      else route[index] = key;
      return { ...d, routes: { ...d.routes, [c]: route.filter((k, i) => route.indexOf(k) === i) } };
    });
  }

  return (
    <div>
      <PageHeader title="AI settings" subtitle="What the AI may do for this tenant, which models it uses, and its monthly budget. Every change is audited." />
      {!p.globallyEnabled && (
        <div role="status" data-testid="ai-global-off" className="mb-6 rounded-lg border border-slate-200 bg-slate-50 px-4 py-2.5 text-sm text-slate-700">
          AI enrichment is switched off for this installation by the platform operator. The tenant policy is kept but has no effect until it is switched on.
        </div>
      )}
      <div className="grid gap-6 xl:grid-cols-3">
        <div className="space-y-6 xl:col-span-2">
          <Card>
            <CardHeader
              title="Tenant policy"
              subtitle={`Version ${p.version}${p.recordedAt ? `, changed ${fmtDateTime(p.recordedAt)}` : " (the built-in default)"}`}
              actions={
                <Button
                  variant="primary"
                  data-testid="policy-save"
                  busy={save.busy}
                  onClick={async () => {
                    const r = await save.run(() => api<AiPolicyView>("/ai/policy", { method: "POST", body: { expectedVersion: p.version, policy: draft } }), "AI policy saved");
                    if (r) {
                      policy.reload();
                      budget.reload();
                    }
                  }}
                >
                  <Save className="h-4 w-4" /> Save policy
                </Button>
              }
            />
            <div className="space-y-5 px-5 py-4 text-sm">
              <FormError error={save.error} />
              <label className="flex items-center gap-3">
                <input type="checkbox" data-testid="policy-enabled" checked={draft.enabled} onChange={(e) => setDraft({ ...draft, enabled: e.target.checked })} className="h-4 w-4" />
                <span>
                  <span className="font-medium text-slate-900">AI enrichment on for this tenant</span>
                  <span className="block text-xs text-slate-500">The tenant kill switch. Off: no context package is built and no provider is called. Findings and investigations are unaffected either way.</span>
                </span>
              </label>

              <div>
                <div className="mb-1 text-xs font-medium text-slate-700">Allowed providers</div>
                <div className="flex flex-wrap gap-3">
                  {providers.map((pr) => (
                    <label key={pr} className="flex items-center gap-2">
                      <input
                        type="checkbox"
                        data-testid={`provider-${pr}`}
                        checked={draft.allowedProviders.includes(pr)}
                        onChange={(e) => setDraft({ ...draft, allowedProviders: e.target.checked ? [...draft.allowedProviders, pr] : draft.allowedProviders.filter((x) => x !== pr) })}
                        className="h-4 w-4"
                      />
                      {pr}
                    </label>
                  ))}
                  {providers.length === 0 && <span className="text-xs text-slate-500">No model is configured in this installation.</span>}
                </div>
              </div>

              <div>
                <div className="mb-1 text-xs font-medium text-slate-700">Models per capability (first is primary, the rest are fallbacks)</div>
                <Table testId="routes">
                  <thead>
                    <tr>
                      <th className={th}>Capability</th>
                      <th className={th}>On</th>
                      <th className={th}>Primary</th>
                      <th className={th}>Fallback</th>
                    </tr>
                  </thead>
                  <tbody>
                    {CAPABILITIES.map((c) => (
                      <tr key={c}>
                        <td className={td}>{label(c)}</td>
                        <td className={td}>
                          <input
                            type="checkbox"
                            data-testid={`cap-${c}`}
                            checked={draft.capabilities[c]?.enabled ?? false}
                            onChange={(e) => setDraft({ ...draft, capabilities: { ...draft.capabilities, [c]: { ...(draft.capabilities[c] ?? { priority: 1 }), enabled: e.target.checked } } })}
                            className="h-4 w-4"
                          />
                        </td>
                        {[0, 1].map((i) => (
                          <td key={i} className={td}>
                            <Select data-testid={`route-${c}-${i}`} value={draft.routes[c]?.[i] ?? ""} onChange={(e) => setRoute(c, i, e.target.value)} aria-label={`${label(c)} model ${i + 1}`}>
                              <option value="">{i === 0 ? "— none —" : "— no fallback —"}</option>
                              {keys.map((k) => (
                                <option key={k} value={k}>
                                  {k}
                                </option>
                              ))}
                            </Select>
                          </td>
                        ))}
                      </tr>
                    ))}
                  </tbody>
                </Table>
              </div>

              <div className="grid gap-3 sm:grid-cols-3">
                <Field label="Monthly token cap">
                  <Input type="number" min={0} data-testid="budget-tokens" value={draft.budget.monthlyTokenCap} onChange={(e) => setDraft({ ...draft, budget: { ...draft.budget, monthlyTokenCap: Number(e.target.value) } })} />
                </Field>
                <Field label="Monthly cost cap (USD)">
                  <Input type="number" min={0} step="0.01" data-testid="budget-cost" value={draft.budget.monthlyCostCapUsd} onChange={(e) => setDraft({ ...draft, budget: { ...draft.budget, monthlyCostCapUsd: Number(e.target.value) } })} />
                </Field>
                <Field label="Warn at (% used)">
                  <Input type="number" min={1} max={100} data-testid="budget-soft" value={draft.budget.softThresholdPercent} onChange={(e) => setDraft({ ...draft, budget: { ...draft.budget, softThresholdPercent: Number(e.target.value) } })} />
                </Field>
              </div>

              <dl className="rounded-lg bg-slate-50 px-4 py-2">
                <KeyValue label="Personal data">
                  <span className="text-xs">
                    {Object.entries(draft.personalData)
                      .map(([k, v]) => `${label(k)}: ${v.toLowerCase()}`)
                      .join(" · ")}
                    . Real personal values are never sent to a model.
                  </span>
                </KeyValue>
                <KeyValue label="Free text">
                  <span className="text-xs">
                    Evidence text {draft.evidenceText.toLowerCase().replace("_", " ")}, human-entered text {draft.humanTextInContext.toLowerCase()}.
                    {p.freeTextInclusionPermitted ? "" : " This installation does not permit including free text."}
                  </span>
                </KeyValue>
              </dl>
            </div>
          </Card>

          <Card>
            <CardHeader title="Models available in this installation" subtitle="Configured by the platform operator; approved after an evaluation run. No keys are shown anywhere." />
            {catalogue.error ? (
              <ErrorPanel error={catalogue.error} onRetry={catalogue.reload} />
            ) : !catalogue.data ? (
              <Loading />
            ) : (
              <Table testId="catalogue">
                <thead>
                  <tr>
                    <th className={th}>Key</th>
                    <th className={th}>Provider</th>
                    <th className={th}>Model</th>
                    <th className={th}>Status</th>
                    <th className={th}>Provider status</th>
                    <th className={th}>Price per 1M tokens</th>
                  </tr>
                </thead>
                <tbody>
                  {models.map((m) => (
                    <tr key={m.key} data-testid={`model-${m.key}`}>
                      <td className={td}>{m.key}</td>
                      <td className={td}>{m.provider}</td>
                      <td className={td}>{m.modelId}</td>
                      <td className={td}>
                        <Badge tone={m.status === "APPROVED" ? "green" : m.status === "CANDIDATE" ? "amber" : "slate"}>{label(m.status)}</Badge>
                        {!m.routable && m.status === "CANDIDATE" && <span className="ml-1 text-xs text-slate-500">not routable until approved</span>}
                      </td>
                      <td className={td}>
                        {m.providerConfigured ? <Badge tone={m.circuit === "CLOSED" ? "green" : m.circuit === "OPEN" ? "red" : "amber"}>{m.circuit === "CLOSED" ? "Healthy" : m.circuit === "OPEN" ? "Failing (circuit open)" : "Recovering"}</Badge> : <Badge tone="slate">Not configured</Badge>}
                      </td>
                      <td className={td}>
                        {m.priceInputPerMtokUsd} in / {m.priceOutputPerMtokUsd} out
                      </td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </Card>
        </div>

        <div>
          <Card>
            <CardHeader title="Budget this month" subtitle={budget.data ? `${fmtDate(budget.data.period)} to ${fmtDate(budget.data.periodEnd)}` : undefined} />
            {budget.error ? (
              <ErrorPanel error={budget.error} onRetry={budget.reload} />
            ) : !budget.data ? (
              <Loading />
            ) : (
              <dl className="px-5 py-3" data-testid="budget">
                <KeyValue label="State">
                  <Badge tone={budget.data.state === "NORMAL" ? "green" : budget.data.state === "NEAR_LIMIT" ? "amber" : "red"} testId="budget-state">
                    {label(budget.data.state)}
                  </Badge>
                </KeyValue>
                <KeyValue label="Tokens">
                  <span data-testid="budget-tokens-used">
                    {budget.data.tokensUsed.toLocaleString()} of {budget.data.tokenCap.toLocaleString()}
                  </span>
                </KeyValue>
                <KeyValue label="Cost">
                  USD {budget.data.costUsd.toFixed(4)} of {budget.data.costCapUsd.toFixed(2)}
                </KeyValue>
                <KeyValue label="In flight">{budget.data.openReservations} reservation(s)</KeyValue>
                <KeyValue label="Charged conservatively">
                  <span title="Calls whose outcome could not be established are charged at their full reservation">{budget.data.conservativeCharges}</span>
                </KeyValue>
              </dl>
            )}
          </Card>
        </div>
      </div>
    </div>
  );
}
