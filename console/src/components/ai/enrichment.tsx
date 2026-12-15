"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { AlertTriangle, Clock, FileSearch, RefreshCw, Sparkles } from "lucide-react";
import { EntityLabel } from "@/components/entities";
import { EvidenceChip } from "@/components/investigation/panels";
import { Person, useSession } from "@/components/session";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, Field, FormError, Loading, Select, Textarea, cn } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime, label, shortId } from "@/lib/format";
import { useApi, useMutation } from "@/lib/hooks";
import type { Capability, CapabilityStatus, Enrichment, EnrichmentList, EnrichmentRequest, FactDetail, ResolvedAlias, Statement } from "@/lib/types";
import { TraceDrawer } from "@/components/ai/trace-drawer";

export const CAPABILITY_LABEL: Record<Capability, string> = {
  CONSEQUENCE_ANALYSIS: "Consequence analysis",
  SIMILAR_CASES: "Similar earlier cases",
  SCOPE_SUGGESTION: "Scope suggestions",
  DRAFT_NARRATIVE: "Draft closing narrative",
  DRAFT_ACTIONS: "Draft action descriptions",
  ASSURANCE_EXPLANATION: "Explanation of an assurance result",
};

const RATINGS = ["USEFUL_CORRECT", "USEFUL_WITH_ERRORS", "CORRECT_NOT_USEFUL", "NOT_USEFUL_INCORRECT"] as const;

/** Reads what the AI produced for a finding or investigation. */
export function useEnrichments(subjectKind: "FINDING" | "INVESTIGATION" | "ASSURANCE_RUN", subjectId: string | null) {
  return useApi<EnrichmentList>(subjectId ? `/enrichment/enrichments?subjectKind=${subjectKind}&subjectId=${subjectId}` : null);
}

export function capability(list: EnrichmentList | undefined, c: Capability): CapabilityStatus | undefined {
  return list?.capabilities.find((x) => x.capability === c);
}

/* ------------------------------------------------------------------ status */

const STATE_TONE: Record<string, "slate" | "sky" | "blue" | "green" | "amber" | "red" | "violet"> = {
  QUEUED: "sky",
  RUNNING: "blue",
  RETRY_SCHEDULED: "blue",
  COMPLETED: "green",
  COMPLETED_NO_CASES: "slate",
  SKIPPED_DISABLED: "slate",
  SKIPPED_POLICY: "slate",
  SKIPPED_BUDGET: "amber",
  SKIPPED_BUDGET_RESERVE: "amber",
  REJECTED: "red",
  FAILED: "red",
  DISCARDED_KILLED: "slate",
};

function stateText(r: EnrichmentRequest): string {
  switch (r.state) {
    case "QUEUED":
    case "RUNNING":
      return "Working";
    case "RETRY_SCHEDULED":
      return "Provider unavailable, retrying";
    case "COMPLETED":
      return "Completed";
    case "COMPLETED_NO_CASES":
      return r.reason === "NO_SCOPE_CANDIDATES" ? "Nothing to suggest" : "No similar cases";
    case "SKIPPED_DISABLED":
      return "AI switched off";
    case "SKIPPED_POLICY":
      return `Skipped by policy (${label(r.reason)})`;
    case "SKIPPED_BUDGET":
      return "Skipped: AI budget used up";
    case "SKIPPED_BUDGET_RESERVE":
      return "Skipped: AI budget nearly used";
    case "REJECTED":
      return "Output rejected by validation";
    case "FAILED":
      return `Failed (${label(r.reason)})`;
    case "DISCARDED_KILLED":
      return "Discarded: AI switched off meanwhile";
    default:
      return label(r.state);
  }
}

export function StatusChip({ request, testId }: { request?: EnrichmentRequest | null; testId?: string }) {
  if (!request) return <Badge tone="slate" testId={testId}>Not run</Badge>;
  return (
    <Badge tone={STATE_TONE[request.state] ?? "slate"} testId={testId} title={request.reason ? label(request.reason) : undefined}>
      {stateText(request)}
    </Badge>
  );
}

/* ------------------------------------------------------------------ citations */

function FactCitation({ alias, r }: { alias: string; r: ResolvedAlias }) {
  const [open, setOpen] = useState(false);
  const fact = useApi<FactDetail>(open ? `/memory/facts/${r.id}` : null);
  const value = fact.data?.fact.valueJson ? String(JSON.parse(fact.data.fact.valueJson)) : fact.data?.fact.objectEntityId ? undefined : "—";
  return (
    <span className="relative inline-block">
      <button
        type="button"
        data-testid={`cite-${alias}`}
        onClick={() => setOpen((o) => !o)}
        className="rounded bg-sky-50 px-1.5 py-0.5 font-mono text-[11px] text-sky-800 ring-1 ring-sky-200 ring-inset hover:bg-sky-100"
        title={`Fact ${r.predicate ?? ""} of ${r.entityId ? shortId(r.entityId) : "?"}`}
      >
        {alias}
      </button>
      {open && (
        <span data-testid={`cite-detail-${alias}`} className="absolute left-0 z-20 mt-1 block w-72 rounded-lg border border-slate-200 bg-white p-3 text-left text-xs shadow-xl">
          <span className="block font-medium text-slate-800">Fact: {label(r.predicate)}</span>
          {r.entityId && (
            <span className="mt-1 block">
              <EntityLabel id={r.entityId} />
            </span>
          )}
          {fact.error ? (
            <span className="mt-1 block text-amber-800">Your role cannot read this fact.</span>
          ) : fact.data ? (
            <span className="mt-1 block text-slate-600">
              {fact.data.fact.objectEntityId ? (
                <>
                  → <EntityLabel id={fact.data.fact.objectEntityId} />
                </>
              ) : (
                <>value {value}</>
              )}
              <br />
              {label(fact.data.fact.basis)} · {fact.data.fact.sourceSystemKey ?? "no source"} · valid from {fmtDateTime(fact.data.fact.validFrom)}
            </span>
          ) : (
            <span className="mt-1 block text-slate-500">…</span>
          )}
        </span>
      )}
    </span>
  );
}

export function Citation({ alias, resolved }: { alias: string; resolved: Record<string, ResolvedAlias> }) {
  const r = resolved[alias];
  if (!r) return <span className="font-mono text-[11px] text-slate-500">{alias}</span>;
  switch (r.type) {
    case "FACT":
      return <FactCitation alias={alias} r={r} />;
    case "ENTITY":
      return (
        <span className="inline-flex items-center gap-1 rounded bg-slate-50 px-1.5 py-0.5 text-[11px] ring-1 ring-slate-200 ring-inset" data-testid={`cite-${alias}`}>
          <span className="font-mono">{alias}</span> <EntityLabel id={r.id} />
        </span>
      );
    case "EVIDENCE":
      return (
        <span data-testid={`cite-${alias}`}>
          <EvidenceChip id={r.id} />
        </span>
      );
    case "FINDING":
      return (
        <Link href={`/findings/${r.id}`} data-testid={`cite-${alias}`} className="rounded bg-indigo-50 px-1.5 py-0.5 font-mono text-[11px] text-indigo-800 ring-1 ring-indigo-200 ring-inset hover:underline">
          {alias} finding {shortId(r.id)}
        </Link>
      );
    case "ASSURANCE_ITEM":
      return (
        <span className="rounded bg-emerald-50 px-1.5 py-0.5 font-mono text-[11px] text-emerald-900 ring-1 ring-emerald-200 ring-inset" title="An item of this assurance run" data-testid={`cite-${alias}`}>
          {alias} {(r.ref ?? "").replace(/:[0-9a-f-]{36}$/, "")}
        </span>
      );
    case "INVESTIGATION":
      return (
        <Link href={`/investigations/${r.id}`} data-testid={`cite-${alias}`} className="rounded bg-indigo-50 px-1.5 py-0.5 font-mono text-[11px] text-indigo-800 ring-1 ring-indigo-200 ring-inset hover:underline">
          {alias} investigation {shortId(r.id)}
        </Link>
      );
    default:
      return (
        <span className="rounded bg-slate-50 px-1.5 py-0.5 font-mono text-[11px] ring-1 ring-slate-200 ring-inset" title={`${label(r.type)} ${r.id}`} data-testid={`cite-${alias}`}>
          {alias} {label(r.type).toLowerCase()} {shortId(r.id)}
        </span>
      );
  }
}

/* ------------------------------------------------------------------ statements */

export function StatementRow({ s, resolved, compact }: { s: Statement; resolved: Record<string, ResolvedAlias>; compact?: boolean }) {
  const hypothesis = s.kind === "HYPOTHESIS";
  return (
    <li
      data-testid={`statement-${s.id}`}
      data-kind={s.kind}
      className={cn("rounded-lg border px-3 py-2 text-sm", hypothesis ? "border-dashed border-amber-300 bg-amber-50/40" : "border-slate-200 bg-white")}
    >
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone={hypothesis ? "amber" : "indigo"}>{hypothesis ? "Hypothesis" : "Claim"}</Badge>
        {!compact && <span className="text-xs text-slate-500">{label(s.topic)}</span>}
        <span className="ml-auto font-mono text-[11px] text-slate-500">{s.id}</span>
      </div>
      <p className="mt-1 text-slate-800">{s.text}</p>
      {s.citations.length > 0 ? (
        <div className="mt-1.5 flex flex-wrap items-center gap-1.5 text-xs text-slate-500">
          cites
          {s.citations.map((c) => (
            <Citation key={c} alias={c} resolved={resolved} />
          ))}
        </div>
      ) : (
        <div className="mt-1.5 text-xs text-amber-800">No citation: this is the model&apos;s hypothesis, not a supported claim.</div>
      )}
    </li>
  );
}

export function Uncertainty({ e }: { e: Enrichment }) {
  const u = e.content.uncertainty;
  if (u.unknowns.length === 0 && u.assumptions.length === 0) return null;
  return (
    <div className="rounded-lg bg-slate-50 px-3 py-2 text-xs text-slate-600" data-testid="uncertainty">
      {u.unknowns.length > 0 && (
        <div>
          <span className="font-medium text-slate-700">Unknown:</span>
          <ul className="ml-4 list-disc">
            {u.unknowns.map((x, i) => (
              <li key={i}>{x}</li>
            ))}
          </ul>
        </div>
      )}
      {u.assumptions.length > 0 && (
        <div className="mt-1">
          <span className="font-medium text-slate-700">Assumed:</span>
          <ul className="ml-4 list-disc">
            {u.assumptions.map((x, i) => (
              <li key={i}>{x}</li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}

export function ProvenanceLine({ e }: { e: Enrichment }) {
  const p = e.provenance;
  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-slate-500" data-testid="provenance">
      <span>
        {p.provider} · {p.model}
        {p.reportedModelVersion && p.reportedModelVersion !== p.model ? ` (${p.reportedModelVersion})` : ""}
      </span>
      <span>template {p.templateId} v{p.templateVersion}</span>
      <span>{fmtDateTime(p.generatedAt)}</span>
      <span title={`${e.statementsValid} of ${e.statementsTotal} statements passed citation validation`}>
        {e.statementsValid}/{e.statementsTotal} statements kept
      </span>
      {e.staleness.stale && (
        <Badge tone="amber" testId="stale-badge" title={e.staleness.reasons.map(label).join(", ")}>
          <Clock className="mr-1 h-3 w-3" /> Potentially outdated
        </Badge>
      )}
    </div>
  );
}

/* ------------------------------------------------------------------ rating */

export function RatingControl({ e, onDone }: { e: Enrichment; onDone: () => void }) {
  const s = useSession();
  const m = useMutation();
  const [rating, setRating] = useState<string>("USEFUL_CORRECT");
  const [statementId, setStatementId] = useState<string>("");
  const [correction, setCorrection] = useState("");
  if (s.role === "auditor_readonly") {
    return (
      <div className="text-xs text-slate-500" data-testid="rating-readonly">
        {e.feedback.length === 0 ? "No ratings recorded." : `${e.feedback.length} rating(s) recorded.`} Auditors read; they do not rate.
      </div>
    );
  }
  return (
    <form
      data-testid="rating-form"
      className="space-y-2"
      onSubmit={async (ev) => {
        ev.preventDefault();
        const r = await m.run(
          () => api(`/enrichment/enrichments/${e.enrichmentId}/feedback`, { method: "POST", body: { statementId: statementId || undefined, rating, correctionText: correction || undefined } }),
          "Rating recorded",
        );
        if (r) {
          setCorrection("");
          onDone();
        }
      }}
    >
      <div className="text-xs font-semibold tracking-wide text-slate-600 uppercase">Rate this analysis</div>
      <div className="grid items-end gap-2 sm:grid-cols-[1fr_1fr_auto]">
        <Field label="What you are rating" htmlFor={`rating-statement-${e.enrichmentId}`}>
        <Select id={`rating-statement-${e.enrichmentId}`} data-testid="rating-statement" value={statementId} onChange={(ev) => setStatementId(ev.target.value)}>
          <option value="">Whole analysis</option>
          {e.content.statements.map((st) => (
            <option key={st.id} value={st.id}>
              {st.id} · {label(st.topic)}
            </option>
          ))}
        </Select>
        </Field>
        <Field label="Your rating" htmlFor={`rating-value-${e.enrichmentId}`}>
        <Select id={`rating-value-${e.enrichmentId}`} data-testid="rating-value" value={rating} onChange={(ev) => setRating(ev.target.value)}>
          {RATINGS.map((r) => (
            <option key={r} value={r}>
              {label(r)}
            </option>
          ))}
        </Select>
        </Field>
        <Button type="submit" variant="secondary" data-testid="rating-submit" busy={m.busy}>
          Record rating
        </Button>
      </div>
      <Field label="Correction (optional)" htmlFor={`rating-correction-${e.enrichmentId}`} hint="What is wrong or missing. Kept as your own statement; it never retrains a model.">
        <Textarea id={`rating-correction-${e.enrichmentId}`} data-testid="rating-correction" rows={2} value={correction} onChange={(ev) => setCorrection(ev.target.value)} />
      </Field>
      <FormError error={m.error} />
      {e.feedback.length > 0 && (
        <ul className="text-xs text-slate-500" data-testid="feedback-list">
          {e.feedback.map((f) => (
            <li key={f.feedbackId}>
              <Person id={f.raterId} /> rated {f.statementId ?? "the analysis"} {label(f.rating).toLowerCase()} · {fmtDateTime(f.ratedAt)}
              {f.correctionText ? ` · “${f.correctionText}”` : ""}
            </li>
          ))}
        </ul>
      )}
    </form>
  );
}

/* ------------------------------------------------------------------ one capability */

export function EnrichmentCard({
  status,
  subjectKind,
  subjectId,
  onChange,
  compact,
}: {
  status: CapabilityStatus;
  subjectKind: "FINDING" | "INVESTIGATION";
  subjectId: string;
  onChange: () => void;
  compact?: boolean;
}) {
  const s = useSession();
  const [trace, setTrace] = useState(false);
  const rerun = useMutation();
  const e = status.latestEnrichment;
  const r = status.latestRequest;
  const working = r && ["QUEUED", "RUNNING", "RETRY_SCHEDULED"].includes(r.state);
  const canRequest = s.role !== "auditor_readonly" && !working;
  return (
    <Card className="border-l-4 border-l-violet-400">
      <CardHeader
        title={
          <span className="inline-flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-violet-600" />
            {CAPABILITY_LABEL[status.capability]}
            <Badge tone="violet" testId={`ai-label-${status.capability}`}>AI-generated, advisory</Badge>
          </span>
        }
        subtitle={e ? <ProvenanceLine e={e} /> : undefined}
        actions={
          <>
            <StatusChip request={r} testId={`ai-status-${status.capability}`} />
            {e && (
              <Button small data-testid={`view-trace-${status.capability}`} onClick={() => setTrace(true)}>
                <FileSearch className="h-3.5 w-3.5" /> Trace
              </Button>
            )}
            {canRequest && (
              <Button
                small
                data-testid={`rerun-${status.capability}`}
                busy={rerun.busy}
                onClick={async () => {
                  const ok = await rerun.run(() => api("/enrichment/requests", { method: "POST", body: { subjectKind, subjectId, capability: status.capability } }), "Requested; the result appears when the model has answered");
                  if (ok) onChange();
                }}
              >
                <RefreshCw className="h-3.5 w-3.5" /> {e ? "Run again" : "Run"}
              </Button>
            )}
          </>
        }
      />
      <div className="space-y-3 px-5 py-4">
        {rerun.error && <FormError error={rerun.error} />}
        {!e && working && <Loading rows={2} label="Waiting for the model" />}
        {!e && !working && (
          <EmptyState title={r ? stateText(r) : "Not produced yet"}>
            {r?.state === "SKIPPED_DISABLED" ? "AI is switched off for this tenant or installation. A tenant administrator can switch it on in AI settings." : "The AI adds advisory, cited statements. It never changes the finding, its severity or any decision."}
          </EmptyState>
        )}
        {e && (
          <>
            {e.content.comparisons && e.content.comparisons.length > 0 && (
              <div className="flex flex-wrap gap-2 text-xs text-slate-600" data-testid="comparisons">
                Earlier cases compared:
                {e.content.comparisons.map((c) => (
                  <Citation key={c.case} alias={c.case} resolved={e.content.resolved} />
                ))}
              </div>
            )}
            <ul className="space-y-2" data-testid={`statements-${status.capability}`}>
              {e.content.statements.map((st) => (
                <StatementRow key={st.id} s={st} resolved={e.content.resolved} compact={compact} />
              ))}
            </ul>
            <Uncertainty e={e} />
            {!compact && (
              <div className="border-t border-slate-100 pt-3">
                <RatingControl e={e} onDone={onChange} />
              </div>
            )}
          </>
        )}
      </div>
      {trace && e && <TraceDrawer enrichmentId={e.enrichmentId} onClose={() => setTrace(false)} />}
    </Card>
  );
}

/* ------------------------------------------------------------------ the panel of a finding */

export function AiBanner({ list }: { list: EnrichmentList }) {
  if (list.ai.globallyEnabled && list.ai.tenantEnabled) return null;
  return (
    <div role="status" data-testid="ai-off-banner" className="flex items-center gap-2 rounded-lg border border-slate-200 bg-slate-50 px-4 py-2.5 text-sm text-slate-700">
      <AlertTriangle className="h-4 w-4 text-slate-500" />
      {list.ai.globallyEnabled ? "AI enrichment is switched off for this tenant." : "AI enrichment is switched off for this installation."} Findings, rules and investigations work exactly as before.
    </div>
  );
}

export function FindingAiPanel({ findingId, capabilities, compact }: { findingId: string; capabilities?: Capability[]; compact?: boolean }) {
  const list = useEnrichments("FINDING", findingId);
  const working = (list.data?.capabilities ?? []).some((c) => c.latestRequest && ["QUEUED", "RUNNING", "RETRY_SCHEDULED"].includes(c.latestRequest.state));
  useEffect(() => {
    if (!working) return;
    const t = setInterval(() => list.reload(), 2000);
    return () => clearInterval(t);
  }, [working, list]);
  if (list.error) return <ErrorPanel error={list.error} onRetry={list.reload} />;
  if (!list.data) return <Loading rows={3} label="Loading AI enrichment" />;
  const wanted = capabilities ?? ["CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION"];
  return (
    <div className="space-y-4" data-testid="ai-panel">
      <AiBanner list={list.data} />
      {wanted.map((c) => {
        const st = capability(list.data, c);
        return st ? <EnrichmentCard key={c} status={st} subjectKind="FINDING" subjectId={findingId} onChange={list.reload} compact={compact} /> : null;
      })}
    </div>
  );
}
