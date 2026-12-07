"use client";

import { useEffect, useState } from "react";
import { Sparkles } from "lucide-react";
import { useSession } from "@/components/session";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, FormError, Loading } from "@/components/ui";
import { api } from "@/lib/api";
import { useMutation } from "@/lib/hooks";
import { CAPABILITY_LABEL, ProvenanceLine, RatingControl, StatementRow, StatusChip, Uncertainty, capability, useEnrichments } from "@/components/ai/enrichment";
import { TraceDrawer } from "@/components/ai/trace-drawer";

/**
 * "Why did CONTINUUM produce this result?" The deterministic explanation is the run page itself
 * (verdict reasons, tests, findings, evidence). This panel adds an AI-written explanation, made
 * only when a person asks, in three clearly separated parts: what the stored results show (claims
 * that cite items of this run), what the AI infers (hypotheses), and what a human might do next
 * (suggestions, never actions). It cannot change the run, and if the AI is unavailable the page
 * above is unaffected.
 */
export function AssuranceExplanation({ runId }: { runId: string }) {
  const s = useSession();
  const list = useEnrichments("ASSURANCE_RUN", runId);
  const request = useMutation();
  const [trace, setTrace] = useState(false);
  const st = capability(list.data, "ASSURANCE_EXPLANATION");
  const working = !!st?.latestRequest && ["QUEUED", "RUNNING", "RETRY_SCHEDULED"].includes(st.latestRequest.state);
  useEffect(() => {
    if (!working) return;
    const t = setInterval(() => list.reload(), 2000);
    return () => clearInterval(t);
  }, [working, list]);
  const e = st?.latestEnrichment;
  const canAct = s.role !== "auditor_readonly";
  const statements = e?.content.statements ?? [];
  const facts = statements.filter((x) => x.kind === "CLAIM");
  const interpretation = statements.filter((x) => x.kind === "HYPOTHESIS" && x.topic !== "NEXT_STEP");
  const next = statements.filter((x) => x.kind === "HYPOTHESIS" && x.topic === "NEXT_STEP");
  return (
    <Card className="mt-4 border-l-4 border-l-violet-400" >
      <CardHeader
        title={
          <span className="inline-flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-violet-600" /> {CAPABILITY_LABEL.ASSURANCE_EXPLANATION}
            <Badge tone="violet">AI-generated, explanatory only</Badge>
          </span>
        }
        subtitle={e ? <ProvenanceLine e={e} /> : "An AI-written explanation of why this result was produced, made only when you ask. It cannot change the verdict, a test result, evidence or a decision."}
        actions={
          <>
            <StatusChip request={st?.latestRequest} testId="ai-status-ASSURANCE_EXPLANATION" />
            {e && <Button small data-testid="view-trace-ASSURANCE_EXPLANATION" onClick={() => setTrace(true)}>Trace</Button>}
            {canAct && !working && (
              <Button
                small
                data-testid="request-explanation"
                busy={request.busy}
                onClick={async () => {
                  const ok = await request.run(() => api("/enrichment/requests", { method: "POST", body: { subjectKind: "ASSURANCE_RUN", subjectId: runId, capability: "ASSURANCE_EXPLANATION" } }), "Explanation requested");
                  if (ok) list.reload();
                }}
              >
                {e ? "Explain again" : "Explain this result (AI)"}
              </Button>
            )}
          </>
        }
      />
      <div className="space-y-4 px-5 py-4" data-testid="assurance-explanation">
        {list.error && <ErrorPanel error={list.error} onRetry={list.reload} />}
        {!list.data && !list.error && <Loading rows={2} label="Loading the explanation" />}
        {request.error && <FormError error={request.error} />}
        {working && <Loading rows={2} label="Waiting for the model" />}
        {e && (
          <>
            <section data-testid="explain-facts">
              <h3 className="mb-1 text-xs font-semibold tracking-wide text-slate-500 uppercase">Verified facts: restated from the stored results, each citing the item it comes from</h3>
              <ul className="space-y-2">{facts.map((x) => <StatementRow key={x.id} s={x} resolved={e.content.resolved} />)}</ul>
            </section>
            {interpretation.length > 0 && (
              <section data-testid="explain-interpretation">
                <h3 className="mb-1 text-xs font-semibold tracking-wide text-slate-500 uppercase">AI interpretation: not verified</h3>
                <ul className="space-y-2">{interpretation.map((x) => <StatementRow key={x.id} s={x} resolved={e.content.resolved} />)}</ul>
              </section>
            )}
            {next.length > 0 && (
              <section data-testid="explain-next">
                <h3 className="mb-1 text-xs font-semibold tracking-wide text-slate-500 uppercase">For a person to decide: suggestions, never actions</h3>
                <ul className="space-y-2">{next.map((x) => <StatementRow key={x.id} s={x} resolved={e.content.resolved} />)}</ul>
              </section>
            )}
            <Uncertainty e={e} />
            <div className="border-t border-slate-100 pt-3"><RatingControl e={e} onDone={list.reload} /></div>
          </>
        )}
        {!e && !working && list.data && (
          <EmptyState title={st?.latestRequest ? "No explanation is available" : "No explanation has been requested"} />
        )}
        <p className="text-xs text-slate-500">The verdict, tests, findings and evidence above are produced by deterministic tests and are the only authority. This explanation is generated text about them.</p>
      </div>
      {trace && e && <TraceDrawer enrichmentId={e.enrichmentId} onClose={() => setTrace(false)} />}
    </Card>
  );
}
