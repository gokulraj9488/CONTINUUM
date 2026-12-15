"use client";

import { useEffect, useState } from "react";
import { Plus, Sparkles } from "lucide-react";
import { EntityLabel } from "@/components/entities";
import { useSession } from "@/components/session";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, FormError, Loading } from "@/components/ui";
import { api } from "@/lib/api";
import { label } from "@/lib/format";
import { useMutation } from "@/lib/hooks";
import { draftFromNarrative, draftRefusal } from "@/lib/narrative-draft";
import type { Enrichment, Investigation } from "@/lib/types";
import { CAPABILITY_LABEL, Citation, ProvenanceLine, RatingControl, StatementRow, StatusChip, capability, useEnrichments } from "@/components/ai/enrichment";
import { TraceDrawer } from "@/components/ai/trace-drawer";

/**
 * Scope suggestions for an investigation: the AI suggests entities connected to the finding; a
 * person adds one to the scope with the ordinary investigation command, as themselves. Nothing is
 * added automatically.
 */
export function ScopeSuggestions({ inv, historical, onChange }: { inv: Investigation; historical: boolean; onChange: () => void }) {
  const s = useSession();
  const finding = inv.findingIds[0] ?? null;
  const list = useEnrichments("FINDING", finding);
  const add = useMutation();
  const [adding, setAdding] = useState<string | null>(null);
  if (!finding) return null;
  if (list.error) return <ErrorPanel error={list.error} onRetry={list.reload} />;
  if (!list.data) return <Loading rows={2} label="Loading scope suggestions" />;
  const st = capability(list.data, "SCOPE_SUGGESTION");
  const e = st?.latestEnrichment;
  const canAct = !historical && inv.state !== "CLOSED" && s.role !== "auditor_readonly";
  const byId = (id: string) => e?.content.statements.find((x) => x.id === id);
  return (
    <Card className="border-l-4 border-l-violet-400">
      <CardHeader
        title={
          <span className="inline-flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-violet-600" /> {CAPABILITY_LABEL.SCOPE_SUGGESTION}
            <Badge tone="violet">AI-generated, advisory</Badge>
          </span>
        }
        subtitle={e ? <ProvenanceLine e={e} /> : "Entities connected to the finding that you may want in the scope. You decide; nothing is added by itself."}
        actions={<StatusChip request={st?.latestRequest} testId="ai-status-SCOPE_SUGGESTION" />}
      />
      <div className="px-5 py-4">
        {add.error && <FormError error={add.error} />}
        {!e ? (
          <EmptyState title={st?.latestRequest ? "No suggestion available" : "No suggestions yet"} />
        ) : (
          <ul className="space-y-2" data-testid="scope-suggestions">
            {(e.content.suggestions ?? []).map((sg) => {
              const r = e.content.resolved[sg.entity];
              const inScope = r ? inv.scopeEntityIds.includes(r.id) : false;
              return (
                <li key={sg.entity} data-testid={`suggestion-${sg.entity}`} className="rounded-lg border border-slate-200 p-3 text-sm">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="font-medium text-slate-900">{r ? <EntityLabel id={r.id} /> : sg.entity}</div>
                    {inScope ? (
                      <Badge tone="green">In scope</Badge>
                    ) : canAct && r ? (
                      <Button
                        small
                        variant="primary"
                        data-testid={`add-scope-${sg.entity}`}
                        busy={adding === sg.entity}
                        onClick={async () => {
                          setAdding(sg.entity);
                          const ok = await add.run(
                            () => api(`/investigations/${inv.investigationId}/details`, { method: "POST", body: { scopeEntityIds: [...inv.scopeEntityIds, r.id], expectedVersion: inv.detailsVersion } }),
                            "Added to the scope (by you)",
                          );
                          setAdding(null);
                          if (ok) onChange();
                        }}
                      >
                        <Plus className="h-3.5 w-3.5" /> Add to scope
                      </Button>
                    ) : null}
                  </div>
                  <ul className="mt-2 space-y-1 text-xs text-slate-600">
                    {sg.statementIds.map((id) => {
                      const stt = byId(id);
                      return stt ? (
                        <li key={id} className="flex flex-wrap items-center gap-1.5">
                          <Badge tone={stt.kind === "CLAIM" ? "indigo" : "amber"}>{stt.kind === "CLAIM" ? "Claim" : "Hypothesis"}</Badge>
                          {stt.text}
                          {stt.citations.map((c) => (
                            <Citation key={c} alias={c} resolved={e.content.resolved} />
                          ))}
                        </li>
                      ) : null;
                    })}
                  </ul>
                </li>
              );
            })}
          </ul>
        )}
      </div>
    </Card>
  );
}

/**
 * The draft closing narrative: produced only when a person asks, shown with its citations, and
 * copied into the close dialog only when the person chooses "Use as draft", where they edit and
 * submit it themselves.
 */
export function DraftNarrative({ inv, historical, onUseDraft }: { inv: Investigation; historical: boolean; onUseDraft: (text: string) => void }) {
  const s = useSession();
  const list = useEnrichments("INVESTIGATION", inv.investigationId);
  const request = useMutation();
  const [trace, setTrace] = useState(false);
  const st = capability(list.data, "DRAFT_NARRATIVE");
  const working = !!st?.latestRequest && ["QUEUED", "RUNNING", "RETRY_SCHEDULED"].includes(st.latestRequest.state);
  useEffect(() => {
    if (!working) return;
    const t = setInterval(() => list.reload(), 2000);
    return () => clearInterval(t);
  }, [working, list]);
  if (list.error) return <ErrorPanel error={list.error} onRetry={list.reload} />;
  if (!list.data) return <Loading rows={2} label="Loading the draft narrative" />;
  const e: Enrichment | null | undefined = st?.latestEnrichment;
  const canAct = !historical && s.role !== "auditor_readonly";
  const refusal = e ? draftRefusal(e) : null;
  return (
    <Card className="border-l-4 border-l-violet-400">
      <CardHeader
        title={
          <span className="inline-flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-violet-600" /> {CAPABILITY_LABEL.DRAFT_NARRATIVE}
            <Badge tone="violet">AI-generated, advisory</Badge>
          </span>
        }
        subtitle={e ? <ProvenanceLine e={e} /> : "A cited draft of the closing narrative, made only when you ask. You edit it before it is used."}
        actions={
          <>
            <StatusChip request={st?.latestRequest} testId="ai-status-DRAFT_NARRATIVE" />
            {e && (
              <Button small data-testid="view-trace-DRAFT_NARRATIVE" onClick={() => setTrace(true)}>
                Trace
              </Button>
            )}
            {canAct && !working && (
              <Button
                small
                data-testid="request-narrative"
                busy={request.busy}
                onClick={async () => {
                  const ok = await request.run(() => api("/enrichment/requests", { method: "POST", body: { subjectKind: "INVESTIGATION", subjectId: inv.investigationId, capability: "DRAFT_NARRATIVE" } }), "Draft requested");
                  if (ok) list.reload();
                }}
              >
                {e ? "Draft again" : "Draft closing narrative"}
              </Button>
            )}
          </>
        }
      />
      <div className="space-y-3 px-5 py-4">
        {request.error && <FormError error={request.error} />}
        {working && <Loading rows={2} label="Waiting for the model" />}
        {e && (
          <>
            {(e.content.sections ?? []).map((sec) => (
              <div key={sec.heading} data-testid={`section-${sec.heading}`}>
                <div className="mb-1 text-xs font-semibold tracking-wide text-slate-500 uppercase">{label(sec.heading)}</div>
                <ul className="space-y-2">
                  {sec.statementIds.map((id) => {
                    const stt = e.content.statements.find((x) => x.id === id);
                    return stt ? <StatementRow key={id} s={stt} resolved={e.content.resolved} compact /> : null;
                  })}
                </ul>
              </div>
            ))}
            {canAct && inv.state !== "CLOSED" && refusal && (
              <p className="rounded-lg bg-amber-50 px-3 py-2 text-sm text-amber-900" data-testid="draft-refused">
                {refusal}
              </p>
            )}
            {canAct && inv.state !== "CLOSED" && !refusal && (
              <div className="space-y-1">
                <Button
                  variant="primary"
                  small
                  data-testid="use-draft"
                  onClick={() => {
                    const draft = draftFromNarrative(e);
                    if (draft) onUseDraft(draft);
                  }}
                >
                  Use as draft of the closing summary
                </Button>
                <p className="text-xs text-slate-500">
                  The draft keeps each statement&apos;s label (supported or hypothesis) and its citations. You edit it and submit it as yourself.
                </p>
              </div>
            )}
            <div className="border-t border-slate-100 pt-3">
              <RatingControl e={e} onDone={list.reload} />
            </div>
          </>
        )}
        {!e && !working && <EmptyState title="No draft has been made" />}
      </div>
      {trace && e && <TraceDrawer enrichmentId={e.enrichmentId} onClose={() => setTrace(false)} />}
    </Card>
  );
}

/**
 * FR-I-12: drafted action descriptions. Made only when a person asks, labelled as AI-generated, each
 * proposal shown with its citations. Nothing is created from it: a person requests each action
 * themselves (with "Request an action"), after editing the text.
 */
export function DraftActions({ inv, historical }: { inv: Investigation; historical: boolean }) {
  const s = useSession();
  const list = useEnrichments("INVESTIGATION", inv.investigationId);
  const request = useMutation();
  const [trace, setTrace] = useState(false);
  const st = capability(list.data, "DRAFT_ACTIONS");
  const working = !!st?.latestRequest && ["QUEUED", "RUNNING", "RETRY_SCHEDULED"].includes(st.latestRequest.state);
  useEffect(() => {
    if (!working) return;
    const t = setInterval(() => list.reload(), 2000);
    return () => clearInterval(t);
  }, [working, list]);
  if (list.error) return <ErrorPanel error={list.error} onRetry={list.reload} />;
  if (!list.data) return <Loading rows={2} label="Loading the drafted actions" />;
  if (!st) return null; // the capability is not offered (for example AI is off for the organisation)
  const e: Enrichment | null | undefined = st.latestEnrichment;
  const canAct = !historical && s.role !== "auditor_readonly";
  return (
    <Card className="border-l-4 border-l-violet-400">
      <CardHeader
        title={
          <span className="inline-flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-violet-600" /> {CAPABILITY_LABEL.DRAFT_ACTIONS}
            <Badge tone="violet">AI-generated, advisory</Badge>
          </span>
        }
        subtitle={e ? <ProvenanceLine e={e} /> : "Cited proposals for remediation actions, made only when you ask. Nothing is created: you request each action yourself."}
        actions={
          <>
            <StatusChip request={st.latestRequest} testId="ai-status-DRAFT_ACTIONS" />
            {e && (
              <Button small data-testid="view-trace-DRAFT_ACTIONS" onClick={() => setTrace(true)}>
                Trace
              </Button>
            )}
            {canAct && !working && (
              <Button
                small
                data-testid="request-draft-actions"
                busy={request.busy}
                onClick={async () => {
                  const ok = await request.run(() => api("/enrichment/requests", { method: "POST", body: { subjectKind: "INVESTIGATION", subjectId: inv.investigationId, capability: "DRAFT_ACTIONS" } }), "Draft requested");
                  if (ok) list.reload();
                }}
              >
                {e ? "Draft again" : "Draft action descriptions"}
              </Button>
            )}
          </>
        }
      />
      <div className="space-y-3 px-5 py-4">
        {request.error && <FormError error={request.error} />}
        {working && <Loading rows={2} label="Waiting for the model" />}
        {e && (
          <>
            <ul className="space-y-2" data-testid="draft-actions">
              {e.content.statements.map((stt) => (
                <StatementRow key={stt.id} s={stt} resolved={e.content.resolved} compact />
              ))}
            </ul>
            <p className="text-xs text-slate-500">A draft is never an action. Use &quot;Request an action&quot; to create one, in your own words, as yourself.</p>
            <div className="border-t border-slate-100 pt-3">
              <RatingControl e={e} onDone={list.reload} />
            </div>
          </>
        )}
        {!e && !working && <EmptyState title="No actions have been drafted" />}
      </div>
      {trace && e && <TraceDrawer enrichmentId={e.enrichmentId} onClose={() => setTrace(false)} />}
    </Card>
  );
}
