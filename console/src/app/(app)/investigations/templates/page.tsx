"use client";

import { useState } from "react";
import Link from "next/link";
import { ArrowLeft, Plus, Trash2 } from "lucide-react";
import { Person } from "@/components/session";
import { Badge, Button, Card, CardHeader, Dialog, EmptyState, ErrorPanel, Field, FormError, Input, KeyValue, Loading, PageHeader, Select, Textarea } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime, label } from "@/lib/format";
import { useApi, useMutation } from "@/lib/hooks";
import type { InvestigationTemplate, TemplateRequirementSpec } from "@/lib/types";

/** One action of the template being written, with how it will be verified. */
type Draft = {
  description: string;
  criteria: string;
  impact: string;
  dueInDays: string;
  verify: "readback" | "attestation" | "none";
  sourceKey: string;
  periodic: boolean;
  intervalDays: string;
  occurrences: string;
  statement: string;
};

const EMPTY: Draft = { description: "", criteria: "", impact: "MEDIUM", dueInDays: "", verify: "readback", sourceKey: "idp", periodic: false, intervalDays: "30", occurrences: "3", statement: "" };

/** The drafts a new version starts from: the template's current actions and their verification. */
function draftsOf(t?: InvestigationTemplate): Draft[] {
  if (!t) return [{ ...EMPTY }];
  return t.actions.map((a) => {
    const r = t.requirements.find((x) => x.actionKey === a.key);
    const periodic = r?.timing?.kind === "periodic";
    return {
      ...EMPTY,
      description: a.description,
      criteria: a.acceptanceCriteria,
      impact: a.impactClass,
      dueInDays: a.dueInDays ? String(a.dueInDays) : "",
      verify: !r ? "none" : r.method === "CONNECTOR_READBACK" ? "readback" : "attestation",
      sourceKey: String(r?.predicate.sourceKey ?? "idp"),
      statement: String(r?.predicate.statement ?? ""),
      periodic,
      intervalDays: periodic ? String(Number(r?.timing?.intervalSeconds) / 86400) : "30",
      occurrences: periodic ? String(r?.timing?.occurrences) : "3",
    };
  });
}

function verificationText(r: TemplateRequirementSpec): string {
  const how = r.method === "CONNECTOR_READBACK" ? `read back from ${String(r.predicate.sourceKey ?? "the source")} (account ${r.predicate.expected === false ? "disabled" : "enabled"})` : `${label(r.method).toLowerCase()}: ${String(r.predicate.statement ?? "")}`;
  const when = r.timing?.kind === "periodic" ? `, then every ${Number(r.timing.intervalSeconds) / 86400} day(s) after closure, ${String(r.timing.occurrences)} time(s)` : "";
  return `${how}${when} · ${label(r.independenceRule).toLowerCase()}`;
}

function TemplateDialog({ open, onClose, onDone, base }: { open: boolean; onClose: () => void; onDone: () => void; base?: InvestigationTemplate }) {
  const [name, setName] = useState(base?.name ?? "");
  const [description, setDescription] = useState(base?.description ?? "");
  const [ruleKey, setRuleKey] = useState(base?.ruleKey ?? "R-ACCESS-001");
  const [hypothesis, setHypothesis] = useState(base?.hypothesis ?? "");
  const [drafts, setDrafts] = useState<Draft[]>(() => draftsOf(base));
  const m = useMutation();

  const set = (i: number, patch: Partial<Draft>) => setDrafts((ds) => ds.map((d, j) => (j === i ? { ...d, ...patch } : d)));
  const complete = name.trim() && drafts.every((d) => d.description.trim() && d.criteria.trim() && (d.verify !== "attestation" || d.statement.trim()) && (d.verify !== "readback" || d.sourceKey.trim()));

  async function submit() {
    const actions = drafts.map((d, i) => ({ key: `a${i + 1}`, description: d.description, acceptanceCriteria: d.criteria, impactClass: d.impact, dueInDays: d.dueInDays ? Number(d.dueInDays) : null }));
    const requirements = drafts.flatMap((d, i) =>
      d.verify === "none"
        ? []
        : [
            d.verify === "readback"
              ? {
                  actionKey: `a${i + 1}`,
                  method: "CONNECTOR_READBACK",
                  independenceRule: "SOURCE_NOT_CLAIMANT",
                  predicate: { sourceKey: d.sourceKey, attribute: "enabled", expected: false, maxAgeSeconds: 3600 },
                  timing: d.periodic ? { kind: "periodic", intervalSeconds: Number(d.intervalDays) * 86400, occurrences: Number(d.occurrences) } : { kind: "immediate" },
                  required: true,
                }
              : { actionKey: `a${i + 1}`, method: "INDEPENDENT_ATTESTATION", independenceRule: "SOURCE_NOT_CLAIMANT", predicate: { statement: d.statement }, required: true },
          ],
    );
    const body = { name, description: description || null, ruleKey: ruleKey || null, hypothesis: hypothesis || null, actions, requirements, expectedVersion: base?.version };
    const path = base ? `/investigation-templates/${base.templateId}/versions` : "/investigation-templates";
    const r = await m.run(() => api(path, { method: "POST", body }), base ? "New template version saved" : "Template defined");
    if (r !== undefined) {
      onClose();
      onDone();
    }
  }

  return (
    <Dialog open={open} onClose={onClose} title={base ? `New version of “${base.name}”` : "Define an investigation template"} wide>
      <form
        className="space-y-4"
        onSubmit={(e) => {
          e.preventDefault();
          void submit();
        }}
      >
        <p className="text-sm text-slate-600">
          A template is guidance for a recurring finding type. It holds no account: the account and its reference at the source are chosen when the template is applied. At most one action may be high or critical impact, because each needs its own approval.
        </p>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Name">
            <Input data-testid="tpl-name" value={name} onChange={(e) => setName(e.target.value)} />
          </Field>
          <Field label="For finding rule" hint="The rule whose findings this template answers (optional)">
            <Input data-testid="tpl-rule" value={ruleKey} onChange={(e) => setRuleKey(e.target.value)} />
          </Field>
        </div>
        <Field label="Description">
          <Textarea data-testid="tpl-description" value={description} onChange={(e) => setDescription(e.target.value)} />
        </Field>
        <Field label="Starting hypothesis" hint="Used only if the investigation has none">
          <Textarea data-testid="tpl-hypothesis" value={hypothesis} onChange={(e) => setHypothesis(e.target.value)} />
        </Field>
        {drafts.map((d, i) => (
          <div key={i} className="space-y-3 rounded-lg border border-slate-200 p-3" data-testid={`tpl-action-${i}`}>
            <div className="flex items-center justify-between">
              <div className="text-xs font-medium tracking-wide text-slate-500 uppercase">Action {i + 1}</div>
              {drafts.length > 1 && (
                <Button type="button" small variant="ghost" onClick={() => setDrafts((ds) => ds.filter((_, j) => j !== i))} aria-label={`Remove action ${i + 1}`}>
                  <Trash2 className="h-3.5 w-3.5" />
                </Button>
              )}
            </div>
            <Field label="What must be done">
              <Input data-testid={`tpl-action-desc-${i}`} value={d.description} onChange={(e) => set(i, { description: e.target.value })} />
            </Field>
            <Field label="Done when">
              <Input data-testid={`tpl-action-criteria-${i}`} value={d.criteria} onChange={(e) => set(i, { criteria: e.target.value })} />
            </Field>
            <div className="grid gap-3 sm:grid-cols-3">
              <Field label="Impact">
                <Select data-testid={`tpl-action-impact-${i}`} value={d.impact} onChange={(e) => set(i, { impact: e.target.value })}>
                  {["LOW", "MEDIUM", "HIGH", "CRITICAL"].map((x) => (
                    <option key={x} value={x}>
                      {label(x)}
                    </option>
                  ))}
                </Select>
              </Field>
              <Field label="Due in (days)">
                <Input type="number" min={1} max={366} value={d.dueInDays} onChange={(e) => set(i, { dueInDays: e.target.value })} />
              </Field>
              <Field label="Verified by">
                <Select data-testid={`tpl-action-verify-${i}`} value={d.verify} onChange={(e) => set(i, { verify: e.target.value as Draft["verify"] })}>
                  <option value="readback">Reading the source back</option>
                  <option value="attestation">An independent person</option>
                  <option value="none">Not verified by this template</option>
                </Select>
              </Field>
            </div>
            {d.verify === "readback" && (
              <div className="grid gap-3 sm:grid-cols-4">
                <Field label="Source system key">
                  <Input value={d.sourceKey} onChange={(e) => set(i, { sourceKey: e.target.value })} />
                </Field>
                <Field label="Re-check after closure">
                  <Select data-testid={`tpl-action-periodic-${i}`} value={d.periodic ? "yes" : "no"} onChange={(e) => set(i, { periodic: e.target.value === "yes" })}>
                    <option value="no">No</option>
                    <option value="yes">Yes, periodically</option>
                  </Select>
                </Field>
                {d.periodic && (
                  <>
                    <Field label="Every (days)">
                      <Input type="number" min={1} max={366} value={d.intervalDays} onChange={(e) => set(i, { intervalDays: e.target.value })} />
                    </Field>
                    <Field label="Times">
                      <Input type="number" min={1} max={24} value={d.occurrences} onChange={(e) => set(i, { occurrences: e.target.value })} />
                    </Field>
                  </>
                )}
              </div>
            )}
            {d.verify === "attestation" && (
              <Field label="What the independent person confirms">
                <Input value={d.statement} onChange={(e) => set(i, { statement: e.target.value })} />
              </Field>
            )}
          </div>
        ))}
        <Button type="button" small onClick={() => setDrafts((ds) => [...ds, { ...EMPTY }])} disabled={drafts.length >= 20}>
          <Plus className="h-3.5 w-3.5" /> Add an action
        </Button>
        <FormError error={m.error} />
        <div className="flex justify-end gap-2">
          <Button type="button" variant="secondary" onClick={onClose}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={m.busy} disabled={!complete} data-testid="tpl-submit">
            {base ? "Save new version" : "Define template"}
          </Button>
        </div>
      </form>
    </Dialog>
  );
}

export default function TemplatesPage() {
  const [showRetired, setShowRetired] = useState(false);
  const list = useApi<InvestigationTemplate[]>(`/investigation-templates?includeRetired=${showRetired}`);
  const [defining, setDefining] = useState(false);
  const [revising, setRevising] = useState<InvestigationTemplate | null>(null);
  const retire = useMutation();

  async function retireTemplate(t: InvestigationTemplate) {
    const body = { name: t.name, description: t.description, ruleKey: t.ruleKey, hypothesis: t.hypothesis, actions: t.actions, requirements: t.requirements, retired: true, expectedVersion: t.version };
    const r = await retire.run(() => api(`/investigation-templates/${t.templateId}/versions`, { method: "POST", body }), "Template retired");
    if (r !== undefined) list.reload();
  }

  return (
    <div>
      <Link href="/investigations" className="mb-4 inline-flex items-center gap-1 text-sm text-indigo-700 hover:underline">
        <ArrowLeft className="h-4 w-4" /> Investigations
      </Link>
      <PageHeader
        title="Investigation templates"
        subtitle="Standard actions and verification for recurring finding types. Applying a template creates ordinary actions and requirements under the usual rules; it verifies and closes nothing."
        actions={
          <div className="flex items-center gap-2">
            <label className="flex items-center gap-1.5 text-sm text-slate-600">
              <input type="checkbox" checked={showRetired} onChange={(e) => setShowRetired(e.target.checked)} /> Show retired
            </label>
            <Button variant="primary" data-testid="define-template" onClick={() => setDefining(true)}>
              <Plus className="h-4 w-4" /> Define a template
            </Button>
          </div>
        }
      />
      {list.error ? (
        <Card>
          <ErrorPanel error={list.error} onRetry={list.reload} />
        </Card>
      ) : !list.data ? (
        <Card>
          <Loading rows={3} />
        </Card>
      ) : list.data.length === 0 ? (
        <Card>
          <EmptyState title="No templates yet">Define one for a finding type your team handles repeatedly, such as a leaver who still has an enabled account.</EmptyState>
        </Card>
      ) : (
        <div className="space-y-4" data-testid="templates">
          {list.data.map((t) => (
            <Card key={t.templateId}>
              <div data-testid={`template-${t.templateId}`}>
                <CardHeader
                  title={
                    <span className="flex items-center gap-2">
                      {t.name} <Badge tone="slate">v{t.version}</Badge>
                      {t.retired && <Badge tone="amber">Retired</Badge>}
                    </span>
                  }
                  subtitle={
                    <>
                      {t.ruleKey ? <>For findings of {t.ruleKey} · </> : null}
                      Last changed {fmtDateTime(t.recordedAt)} by <Person id={t.recordedBy} />
                    </>
                  }
                  actions={
                    !t.retired && (
                      <div className="flex gap-2">
                        <Button small onClick={() => setRevising(t)} data-testid="revise-template">
                          New version
                        </Button>
                        <Button small variant="ghost" busy={retire.busy} onClick={() => retireTemplate(t)} data-testid="retire-template">
                          Retire
                        </Button>
                      </div>
                    )
                  }
                />
                <dl className="px-5 py-3">
                  {t.description && <KeyValue label="Description">{t.description}</KeyValue>}
                  {t.hypothesis && <KeyValue label="Starting hypothesis">{t.hypothesis}</KeyValue>}
                  <KeyValue label="Actions">
                    <ul className="list-disc space-y-1 pl-5">
                      {t.actions.map((a) => (
                        <li key={a.key}>
                          {a.description} <Badge tone={a.impactClass === "HIGH" || a.impactClass === "CRITICAL" ? "amber" : "slate"}>{label(a.impactClass)}</Badge>
                          {a.dueInDays ? <span className="text-xs text-slate-500"> · due in {a.dueInDays} day(s)</span> : null}
                          <div className="text-xs text-slate-500">Done when: {a.acceptanceCriteria}</div>
                          {t.requirements
                            .filter((r) => r.actionKey === a.key)
                            .map((r, i) => (
                              <div key={i} className="text-xs text-slate-500">
                                Verified by {verificationText(r)}
                              </div>
                            ))}
                        </li>
                      ))}
                    </ul>
                  </KeyValue>
                </dl>
              </div>
            </Card>
          ))}
        </div>
      )}
      <FormError error={retire.error} />
      {defining && <TemplateDialog open onClose={() => setDefining(false)} onDone={list.reload} />}
      {revising && <TemplateDialog open base={revising} onClose={() => setRevising(null)} onDone={list.reload} />}
    </div>
  );
}
