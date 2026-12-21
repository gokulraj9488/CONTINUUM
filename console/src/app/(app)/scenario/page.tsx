"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { BadgeCheck, Download, FlaskConical, History, Lock, Play, RotateCcw, Sparkles } from "lucide-react";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, Hash, JsonBlock, KeyValue, Loading, PageHeader, Table, Tabs, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime } from "@/lib/format";
import { useApi, useMutation } from "@/lib/hooks";
import { statusTone, subjectId, type ScenarioComparison, type ScenarioOverview, type ScenarioRunDetail, type ScenarioRunSummary, type ScenarioStage } from "@/lib/scenario";

type Mode = "explore" | "fresh";

/**
 * The end-to-end scenario. "Explore completed scenario" opens the organisation's original showcase
 * run, which nobody can change. "Run a fresh scenario" starts a separate run with its own synthetic
 * people and sources; it never touches the original. Every stage status shown here was evaluated by
 * the backend against persisted product data; the page only displays it.
 */
export default function ScenarioPage() {
  const overview = useApi<ScenarioOverview>("/scenario/runs");
  const [mode, setMode] = useState<Mode>("explore");
  const [selected, setSelected] = useState<string | null>(null);

  const o = overview.data;
  // While a run executes, refresh the list so its progress appears.
  useEffect(() => {
    if (!o?.running) return;
    const t = setInterval(overview.reload, 4000);
    return () => clearInterval(t);
  }, [o?.running, overview.reload]);

  if (overview.error) return <ErrorPanel error={overview.error} onRetry={overview.reload} />;
  if (!o) return <Loading rows={6} />;

  const fresh = o.runs.filter((r) => r.kind === "FRESH");
  const freshSelected = selected && fresh.some((r) => r.runId === selected) ? selected : (fresh[0]?.runId ?? null);

  return (
    <div data-testid="scenario-page">
      <PageHeader
        title="End-to-end scenario"
        subtitle="A terminated employee keeps privileged access. CONTINUUM detects it, an investigation is opened, the access is removed with approval, the removal is verified independently, and the record stays auditable and replayable."
      />
      <div className="mb-4 rounded-lg border border-amber-200 bg-amber-50 px-4 py-2.5 text-sm text-amber-900" data-testid="synthetic-notice">
        Synthetic data. Northwind and every person, account and source in this scenario are fictional. The HR system and identity provider are CONTINUUM&apos;s synthetic connectors.
      </div>

      {!o.showcaseTenant && (
        <Card>
          <EmptyState title="This organisation is not a showcase organisation">
            Scenario runs are available only in organisations the operator has designated for synthetic demonstrations. Your own records are unaffected.
          </EmptyState>
        </Card>
      )}

      {o.showcaseTenant && (
        <>
          <Tabs<Mode>
            value={mode}
            onChange={setMode}
            tabs={[
              { id: "explore", label: "Explore completed scenario" },
              { id: "fresh", label: "Run a fresh scenario", count: fresh.length },
            ]}
          />
          <div className="mt-4">
            {mode === "explore" &&
              (o.showcaseRunId ? (
                <RunView runId={o.showcaseRunId} showcaseRunId={o.showcaseRunId} canReplay={o.canStart} />
              ) : (
                <Prepare overview={o} onStarted={overview.reload} />
              ))}
            {mode === "fresh" && (
              <div className="space-y-4">
                <FreshStart overview={o} onStarted={(id) => { setSelected(id); overview.reload(); }} />
                {fresh.length > 0 && <RunList runs={fresh} selected={freshSelected} onSelect={setSelected} />}
                {freshSelected && <RunView key={freshSelected} runId={freshSelected} showcaseRunId={o.showcaseRunId} canReplay={o.canStart} />}
              </div>
            )}
          </div>
        </>
      )}
    </div>
  );
}

function Prepare({ overview, onStarted }: { overview: ScenarioOverview; onStarted: () => void }) {
  const m = useMutation();
  const running = overview.running || overview.runs.some((r) => r.kind === "SHOWCASE");
  return (
    <Card>
      <CardHeader title="The completed scenario has not been prepared yet" subtitle="An organisation administrator prepares it once. It runs every stage through the product and is then kept, unchangeable, for reviewers to explore." />
      <div className="flex items-center gap-3 p-5">
        <Button
          variant="primary"
          busy={m.busy}
          disabled={!overview.canStart || running}
          data-testid="scenario-prepare"
          onClick={async () => {
            const r = await m.run(() => api<ScenarioRunSummary>("/scenario/runs", { method: "POST", body: { label: "Completed scenario" } }), "Scenario started");
            if (r) onStarted();
          }}
        >
          <Play className="h-4 w-4" /> Prepare the completed scenario
        </Button>
        {running && <span className="text-sm text-slate-500">The scenario is being prepared. This page refreshes on its own.</span>}
        {!overview.canStart && !running && <span className="text-sm text-slate-500">Your role cannot start scenario runs.</span>}
      </div>
    </Card>
  );
}

function FreshStart({ overview, onStarted }: { overview: ScenarioOverview; onStarted: (runId: string) => void }) {
  const m = useMutation();
  return (
    <Card>
      <CardHeader
        title="Run a fresh scenario"
        subtitle="Starts a separate run with new synthetic people, accounts and sources. Events are ingested, the rules evaluate them, and a new finding and investigation are created. The completed scenario and every other organisation are unaffected."
      />
      <div className="flex flex-wrap items-center gap-3 p-5">
        <Button
          variant="primary"
          busy={m.busy}
          disabled={!overview.canStart || overview.running || !overview.prepared}
          data-testid="scenario-start-fresh"
          onClick={async () => {
            const r = await m.run(() => api<ScenarioRunSummary>("/scenario/runs", { method: "POST", body: { label: "Fresh run" } }), "Fresh run started");
            if (r) onStarted(r.runId);
          }}
        >
          <FlaskConical className="h-4 w-4" /> Start a fresh run
        </Button>
        {overview.running && <span className="text-sm text-slate-500">A run is in progress. One run executes at a time.</span>}
        {!overview.prepared && <span className="text-sm text-slate-500">Available once the completed scenario has been prepared.</span>}
        {!overview.canStart && <span className="text-sm text-slate-500">Your role cannot start scenario runs.</span>}
      </div>
    </Card>
  );
}

function RunList({ runs, selected, onSelect }: { runs: ScenarioRunSummary[]; selected: string | null; onSelect: (id: string) => void }) {
  return (
    <Card>
      <CardHeader title="Fresh runs" subtitle="Each is separate from the completed scenario and from each other." />
      <Table testId="scenario-fresh-runs">
        <thead>
          <tr>
            <th className={th}>Run</th>
            <th className={th}>Started</th>
            <th className={th}>Status</th>
            <th className={th}>Stages complete</th>
          </tr>
        </thead>
        <tbody>
          {runs.map((r) => (
            <tr key={r.runId} className={r.runId === selected ? "bg-indigo-50" : "cursor-pointer hover:bg-slate-50"} onClick={() => onSelect(r.runId)}>
              <td className={td}>#{r.runNo} {r.label}</td>
              <td className={td}>{fmtDateTime(r.requestedAt)}</td>
              <td className={td}><Badge tone={statusTone(r.status)}>{r.status}</Badge></td>
              <td className={td}>{r.stagesComplete} / {r.stagesTotal}</td>
            </tr>
          ))}
        </tbody>
      </Table>
    </Card>
  );
}

type View = "overview" | "timeline" | "evidence" | "ai" | "replay" | "report";

function RunView({ runId, showcaseRunId, canReplay }: { runId: string; showcaseRunId: string | null; canReplay: boolean }) {
  const detail = useApi<ScenarioRunDetail>(`/scenario/runs/${runId}`);
  const [view, setView] = useState<View>("overview");
  const status = detail.data?.run.status;
  useEffect(() => {
    if (status !== "RUNNING") return;
    const t = setInterval(detail.reload, 3000);
    return () => clearInterval(t);
  }, [status, detail.reload]);

  if (detail.error) return <ErrorPanel error={detail.error} onRetry={detail.reload} />;
  const d = detail.data;
  if (!d) return <Loading rows={6} />;
  const showcase = d.run.kind === "SHOWCASE";

  return (
    <div className="space-y-4" data-testid="scenario-run" data-kind={d.run.kind}>
      <Card>
        <div className="flex flex-wrap items-start justify-between gap-4 p-5">
          <div>
            <div className="flex items-center gap-2">
              {showcase ? (
                <Badge tone="indigo" icon={Lock} testId="scenario-kind">Completed scenario · original, read-only</Badge>
              ) : (
                <Badge tone="sky" icon={FlaskConical} testId="scenario-kind">Fresh run #{d.run.runNo} · separate from the original</Badge>
              )}
              <Badge tone={statusTone(d.run.status)} testId="scenario-status">{d.run.status}</Badge>
            </div>
            <div className="mt-2 text-sm text-slate-700">{d.run.summary ?? "The run is executing."}</div>
          </div>
          <div className="text-right">
            <div className="text-3xl font-semibold text-slate-900" data-testid="scenario-stages-complete">
              {d.run.stagesComplete}<span className="text-lg text-slate-400"> / {d.run.stagesTotal}</span>
            </div>
            <div className="text-xs text-slate-500">stages verified complete</div>
          </div>
        </div>
        <dl className="border-t border-slate-100 px-5 py-3">
          <KeyValue label="Started">{fmtDateTime(d.run.requestedAt)}</KeyValue>
          <KeyValue label="Dataset SHA-256"><Hash value={d.run.datasetHash} /></KeyValue>
        </dl>
      </Card>

      <Tabs<View>
        value={view}
        onChange={setView}
        tabs={[
          { id: "overview", label: "Stages" },
          { id: "timeline", label: "Execution timeline", count: d.history.length },
          { id: "evidence", label: "Evidence" },
          { id: "ai", label: "AI explanation" },
          { id: "replay", label: "Replay and compare", count: d.replays.length },
          { id: "report", label: "Report" },
        ]}
      />
      {view === "overview" && <Stages stages={d.stages} />}
      {view === "timeline" && <Timeline history={d.history} />}
      {view === "evidence" && <Evidence d={d} />}
      {view === "ai" && <AiPanel stage={d.stages.find((s) => s.stageNo === 2)} findingId={subjectId(d.subject, "findingId")} />}
      {view === "replay" && <Replay d={d} canReplay={canReplay} showcaseRunId={showcaseRunId} onDone={detail.reload} />}
      {view === "report" && <Report d={d} />}
    </div>
  );
}

function Stages({ stages }: { stages: ScenarioStage[] }) {
  const [open, setOpen] = useState<number | null>(null);
  const ordered = stages.filter((s) => s.stageNo > 0).sort((a, b) => a.stageNo - b.stageNo);
  if (ordered.length === 0) return <Card><EmptyState title="No stage has been evaluated yet" /></Card>;
  return (
    <Card>
      <CardHeader title="Acceptance stages" subtitle="A stage is COMPLETE only when its conditions were checked against the records the product stored. Open a stage to see what was checked." />
      <ol className="divide-y divide-slate-100" data-testid="scenario-stages">
        {ordered.map((s) => (
          <li key={s.stageNo} className="px-5 py-3">
            <button type="button" className="flex w-full items-start gap-3 text-left" onClick={() => setOpen(open === s.stageNo ? null : s.stageNo)}>
              <span className="mt-0.5 w-6 shrink-0 text-sm font-semibold text-slate-400">{s.stageNo}</span>
              <span className="flex-1">
                <span className="block text-sm font-medium text-slate-900">{s.title}</span>
                <span className="block text-sm text-slate-600">{s.summary}</span>
              </span>
              <Badge tone={statusTone(s.status)} testId={`stage-${s.key}`}>{s.status}</Badge>
            </button>
            {open === s.stageNo && s.detail && (
              <div className="mt-3 ml-9">
                <div className="mb-1 text-xs text-slate-500">Evaluated {fmtDateTime(s.recordedAt)}</div>
                <JsonBlock value={s.detail} />
              </div>
            )}
          </li>
        ))}
      </ol>
    </Card>
  );
}

function Timeline({ history }: { history: ScenarioStage[] }) {
  const rows = [...history].sort((a, b) => a.recordedAt.localeCompare(b.recordedAt));
  return (
    <Card>
      <CardHeader title="Execution timeline" subtitle="Every stage record in the order it was written. Records are never changed; a re-evaluation adds a new record." />
      <ol className="space-y-0 px-5 py-3" data-testid="scenario-timeline">
        {rows.map((s, i) => (
          <li key={`${s.stageNo}-${s.recordedAt}-${i}`} className="relative border-l border-slate-200 py-2 pl-5">
            <span className="absolute top-3 -left-1.5 h-3 w-3 rounded-full border-2 border-white bg-slate-300" />
            <div className="flex flex-wrap items-center gap-2 text-xs text-slate-500">
              <span>{fmtDateTime(s.recordedAt)}</span>
              <Badge tone={statusTone(s.status)}>{s.status}</Badge>
              <span className="font-medium text-slate-700">{s.stageNo === 0 ? "Run result" : `${s.stageNo}. ${s.title}`}</span>
            </div>
            <div className="mt-0.5 text-sm text-slate-600">{s.summary}</div>
          </li>
        ))}
      </ol>
    </Card>
  );
}

function EvidenceLink({ href, label: text, id }: { href: string; label: string; id: string | null }) {
  if (!id) return <KeyValue label={text}><span className="text-slate-400">not produced</span></KeyValue>;
  return (
    <KeyValue label={text}>
      <Link href={href} className="text-indigo-700 hover:underline" data-testid={`evidence-${text.toLowerCase().replace(/\s+/g, "-")}`}>
        Open in CONTINUUM
      </Link>{" "}
      <span className="font-mono text-xs text-slate-400">{id}</span>
    </KeyValue>
  );
}

function Evidence({ d }: { d: ScenarioRunDetail }) {
  const s = d.subject;
  const person = subjectId(s, "personId");
  const finding = subjectId(s, "findingId");
  const inv = subjectId(s, "investigationId");
  const account = subjectId(s, "accountId");
  return (
    <div className="grid gap-4 lg:grid-cols-2">
      <Card>
        <CardHeader title="Records in the product" subtitle="Each link opens the real record, read with your own permissions." />
        <dl className="px-5 py-3">
          <EvidenceLink label="Employee" href={`/memory/${person}`} id={person} />
          <EvidenceLink label="Privileged account" href={`/memory/${account}`} id={account} />
          <EvidenceLink label="Finding" href={`/findings/${finding}`} id={finding} />
          <EvidenceLink label="Investigation" href={`/investigations/${inv}`} id={inv} />
          <EvidenceLink label="Audit chain" href="/audit" id={subjectId(s, "correlationId")} />
          <EvidenceLink label="Integration events" href="/integrations" id={subjectId(s, "idpSourceKey")} />
        </dl>
      </Card>
      <Card>
        <CardHeader title="Synthetic dataset" subtitle="The exact input of this run. Its SHA-256 is recorded with the run." />
        <div className="p-5"><JsonBlock value={d.dataset} /></div>
      </Card>
    </div>
  );
}

function AiPanel({ stage, findingId }: { stage?: ScenarioStage; findingId: string | null }) {
  if (!stage) return <Card><EmptyState title="The AI stage has not been evaluated yet" /></Card>;
  const det = (stage.detail ?? {}) as Record<string, unknown>;
  return (
    <Card>
      <CardHeader
        title={<span className="inline-flex items-center gap-2"><Sparkles className="h-4 w-4 text-violet-600" /> AI explanation</span>}
        subtitle="Advisory only. The AI never sets severity, assessment or any decision; statements without a valid citation are rejected."
        actions={<Badge tone={statusTone(stage.status)} testId="ai-stage-status">{stage.status}</Badge>}
      />
      <div className="space-y-3 p-5">
        <p className="text-sm text-slate-700">{stage.summary}</p>
        {typeof det.provider === "string" && (
          <dl>
            <KeyValue label="Provider">{String(det.provider)} · {String(det.model ?? "")}</KeyValue>
            <KeyValue label="Statements">{String(det.statementsValid ?? 0)} kept, {String(det.statementsRejected ?? 0)} rejected</KeyValue>
            <KeyValue label="Context SHA-256"><Hash value={typeof det.contextPackageSha256 === "string" ? det.contextPackageSha256 : null} /></KeyValue>
            <KeyValue label="Finding after AI">{String(det.findingSeverityAfterEnrichment ?? "")} · {String(det.findingAssessmentAfterEnrichment ?? "")}</KeyValue>
          </dl>
        )}
        {det.content != null && <JsonBlock value={det.content} />}
        {findingId && (
          <Link href={`/findings/${findingId}`} className="text-sm text-indigo-700 hover:underline">
            See the explanation beside the finding
          </Link>
        )}
      </div>
    </Card>
  );
}

function Replay({ d, canReplay, showcaseRunId, onDone }: { d: ScenarioRunDetail; canReplay: boolean; showcaseRunId: string | null; onDone: () => void }) {
  const m = useMutation();
  const [compareWith, setCompareWith] = useState<string | null>(null);
  const finished = d.run.status !== "RUNNING" && d.run.status !== "INTERRUPTED";
  const other = d.run.kind === "FRESH" ? showcaseRunId : null;
  const cmp = useApi<ScenarioComparison>(compareWith ? `/scenario/compare?a=${compareWith}&b=${d.run.runId}` : null);
  return (
    <div className="space-y-4">
      <Card>
        <CardHeader
          title={<span className="inline-flex items-center gap-2"><RotateCcw className="h-4 w-4" /> Safe replay</span>}
          subtitle="Re-runs the detection rule over the recorded events and re-checks every stage. No live record is changed; the replay result is stored and hashed."
          actions={
            <Button
              variant="primary"
              small
              busy={m.busy}
              disabled={!canReplay || !finished}
              data-testid="scenario-replay"
              onClick={async () => {
                const r = await m.run(() => api(`/scenario/runs/${d.run.runId}/replay`, { method: "POST" }), "Replay recorded");
                if (r) onDone();
              }}
            >
              Replay this run
            </Button>
          }
        />
        {d.replays.length === 0 ? (
          <EmptyState title="No replay yet">{canReplay ? "Replay the run to check that every stage reproduces." : "Your role cannot start a replay; earlier replays appear here."}</EmptyState>
        ) : (
          <ul className="divide-y divide-slate-100" data-testid="scenario-replays">
            {d.replays.map((r) => (
              <li key={r.replayId} className="px-5 py-3">
                <div className="flex flex-wrap items-center gap-2 text-sm">
                  <History className="h-4 w-4 text-slate-400" />
                  <span>{fmtDateTime(r.requestedAt)}</span>
                  <Badge tone={r.result.allStagesReproduced ? "green" : "amber"}>{r.result.allStagesReproduced ? "Every stage reproduced" : "Some stages differ"}</Badge>
                  <Badge tone="slate">Live data changed: {r.result.liveDataChanged ? "yes" : "no"}</Badge>
                  <Hash value={r.resultHash} />
                </div>
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {r.result.stages.map((s) => (
                    <Badge key={s.stageNo} tone={s.reproduced ? "green" : "amber"} title={`${s.key}: ${s.originalStatus} → ${s.replayStatus}`}>
                      {s.stageNo}
                    </Badge>
                  ))}
                </div>
              </li>
            ))}
          </ul>
        )}
      </Card>
      {other && (
        <Card>
          <CardHeader
            title="Compare with the completed scenario"
            actions={<Button small onClick={() => setCompareWith(other)} data-testid="scenario-compare">Compare</Button>}
          />
          {cmp.error && <ErrorPanel error={cmp.error} />}
          {cmp.data && (
            <div className="p-5">
              <p className="mb-3 text-sm text-slate-600">{cmp.data.stageDifferences === 0 ? "Both runs achieved the same result at every stage." : `${cmp.data.stageDifferences} stage(s) differ.`} {cmp.data.note}</p>
              <Table testId="scenario-comparison">
                <thead><tr><th className={th}>Stage</th><th className={th}>Completed scenario</th><th className={th}>This run</th></tr></thead>
                <tbody>
                  {cmp.data.stages.map((s) => (
                    <tr key={s.stageNo}>
                      <td className={td}>{s.stageNo}. {s.title}</td>
                      <td className={td}><Badge tone={statusTone(s.a)}>{s.a}</Badge></td>
                      <td className={td}><Badge tone={statusTone(s.b)}>{s.b}</Badge></td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            </div>
          )}
        </Card>
      )}
    </div>
  );
}

function Report({ d }: { d: ScenarioRunDetail }) {
  const m = useMutation();
  const [hash, setHash] = useState<string | null>(null);
  const inv = subjectId(d.subject, "investigationId");
  async function download() {
    const r = await m.run(() => api<{ reportSha256: string }>(`/scenario/runs/${d.run.runId}/report`), "Report ready");
    if (!r) return;
    setHash(r.reportSha256);
    const url = URL.createObjectURL(new Blob([JSON.stringify(r, null, 2)], { type: "application/json" }));
    const a = document.createElement("a");
    a.href = url;
    a.download = `continuum-scenario-run-${d.run.runNo}.json`;
    a.click();
    URL.revokeObjectURL(url);
  }
  return (
    <Card>
      <CardHeader
        title={<span className="inline-flex items-center gap-2"><BadgeCheck className="h-4 w-4 text-emerald-600" /> Final evidence report</span>}
        subtitle="The run, its dataset, every stage and its history, the replays and the record identifiers in one JSON document with its own SHA-256, plus the stated limitations."
      />
      <div className="space-y-3 p-5">
        <Button variant="primary" busy={m.busy} onClick={download} data-testid="scenario-report-download">
          <Download className="h-4 w-4" /> Download the report (JSON)
        </Button>
        {hash && <div className="text-sm text-slate-600">Report SHA-256: <Hash value={hash} testId="scenario-report-hash" /></div>}
        {inv && (
          <p className="text-sm text-slate-600">
            The investigation&apos;s own evidence pack (JSON and PDF) is exported from{" "}
            <Link href={`/investigations/${inv}`} className="text-indigo-700 hover:underline">the investigation</Link>.
          </p>
        )}
      </div>
    </Card>
  );
}
