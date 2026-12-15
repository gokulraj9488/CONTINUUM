"use client";

import { Suspense, useState } from "react";
import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { ArrowLeft, Check, Clock } from "lucide-react";
import { ActionsPanel, ApprovalsPanel, AuditPanel, OutcomePanel, OverviewPanel, TimelinePanel, VerificationPanel } from "@/components/investigation/panels";
import type { PanelCtx } from "@/components/investigation/panels";
import { Person } from "@/components/session";
import { Badge, Button, Card, ErrorPanel, Field, Input, Loading, PriorityBadge, StateBadge, Tabs, cn } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime, label, localToIso, STATE_ORDER } from "@/lib/format";
import { useApi, useLoader, useMutation } from "@/lib/hooks";
import type { ApprovalRequest, EventView, Investigation } from "@/lib/types";
import { approvalIdsOf } from "@/lib/workqueue";

type TabId = "overview" | "actions" | "verification" | "approvals" | "outcome" | "timeline" | "audit";
const TAB_IDS: TabId[] = ["overview", "actions", "verification", "approvals", "outcome", "timeline", "audit"];

/** The lifecycle bar. A step is ticked only if the investigation really passed through it. */
function Progress({ inv, events }: { inv: Investigation; events: EventView[] }) {
  const idx = STATE_ORDER.indexOf(inv.state as (typeof STATE_ORDER)[number]);
  const visited = new Set(events.filter((e) => e.kind === "STATE_CHANGED").map((e) => String(e.payload.to)));
  return (
    <ol className="flex flex-wrap gap-1.5" data-testid="progress" aria-label="Lifecycle">
      {STATE_ORDER.map((s, i) => {
        const done = !(i === idx) && visited.has(s);
        const current = i === idx;
        return (
          <li
            key={s}
            aria-current={current ? "step" : undefined}
            className={cn(
              "flex items-center gap-1 rounded-full px-2.5 py-1 text-xs font-medium ring-1 ring-inset",
              current ? "bg-indigo-600 text-white ring-indigo-600" : done ? "bg-indigo-50 text-indigo-700 ring-indigo-200" : "bg-white text-slate-500 ring-slate-200",
            )}
          >
            {done && <Check className="h-3 w-3" />}
            {label(s)}
          </li>
        );
      })}
    </ol>
  );
}

function Detail() {
  const { id } = useParams<{ id: string }>();
  const search = useSearchParams();
  const initial = search.get("tab");
  const [tab, setTab] = useState<TabId>(TAB_IDS.includes(initial as TabId) ? (initial as TabId) : "overview");
  const [asOfInput, setAsOfInput] = useState("");
  const [asOf, setAsOf] = useState<string | null>(null);
  const [refreshN, setRefreshN] = useState(0);
  const start = useMutation();

  const q = asOf ? `?asOf=${encodeURIComponent(asOf)}` : "";
  const detail = useApi<Investigation>(`/investigations/${id}${q}`);
  const timeline = useApi<EventView[]>(`/investigations/${id}/timeline${q}`);

  const ids = detail.data && timeline.data ? approvalIdsOf(detail.data, timeline.data) : null;
  const approvals = useLoader<ApprovalRequest[]>(ids ? `approvals:${id}:${asOf ?? "now"}:${ids.join("|")}:${refreshN}` : null, (signal) =>
    Promise.all((ids ?? []).map((rid) => api<ApprovalRequest>(`/investigations/approval-requests/${rid}`, { signal }))),
  );

  function refresh() {
    setRefreshN((n) => n + 1);
    detail.reload();
    timeline.reload();
  }

  if (detail.error) {
    return (
      <div>
        <Link href="/investigations" className="mb-4 inline-flex items-center gap-1 text-sm text-indigo-700 hover:underline">
          <ArrowLeft className="h-4 w-4" /> Investigations
        </Link>
        <Card>
          <ErrorPanel error={detail.error} onRetry={detail.reload} />
        </Card>
      </div>
    );
  }
  if (!detail.data) {
    return (
      <Card>
        <Loading rows={5} label="Loading the investigation" />
      </Card>
    );
  }

  const inv = detail.data;
  const decided = (approvals.data ?? []).filter((a) => a.decision).length;
  const ctx: PanelCtx = {
    inv,
    events: timeline.data ?? [],
    approvals: asOf ? (approvals.data ?? []).filter((a) => new Date(a.requestedAt) <= new Date(asOf)) : (approvals.data ?? []),
    historical: asOf !== null,
    refresh,
  };

  return (
    <div>
      <Link href="/investigations" className="mb-4 inline-flex items-center gap-1 text-sm text-indigo-700 hover:underline">
        <ArrowLeft className="h-4 w-4" /> Investigations
      </Link>

      <div className="mb-4 flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 data-testid="investigation-title" className="text-xl font-semibold tracking-tight text-slate-900">
            {inv.title}
          </h1>
          <div className="mt-2 flex flex-wrap items-center gap-2 text-sm text-slate-500">
            <StateBadge value={inv.state} testId="investigation-state" />
            <PriorityBadge value={inv.priority} />
            {inv.outcome && <Badge tone={inv.outcome === "RESOLVED_VERIFIED" ? "green" : "amber"}>{label(inv.outcome)}</Badge>}
            <span>
              Owner <Person id={inv.ownerId} />
            </span>
            <span>· opened {fmtDateTime(inv.createdAt)}</span>
          </div>
        </div>
        {!asOf && inv.state === "OPEN" && (
          <Button
            variant="primary"
            data-testid="start-investigation"
            busy={start.busy}
            onClick={async () => {
              const r = await start.run(() => api(`/investigations/${id}/start`, { method: "POST", body: {} }), "Investigation started");
              if (r) refresh();
            }}
          >
            Start investigating
          </Button>
        )}
      </div>

      <Card className="mb-4">
        <div className="space-y-3 px-5 py-4">
          <Progress inv={inv} events={timeline.data ?? []} />
          <div className="flex flex-wrap items-end gap-3 border-t border-slate-100 pt-3">
            <Field label="View the investigation as it was at" hint="Shows the state, actions and verification recorded at or before that moment">
              <Input type="datetime-local" step={1} data-testid="asof-input" value={asOfInput} onChange={(e) => setAsOfInput(e.target.value)} className="w-64" />
            </Field>
            <Button data-testid="asof-apply" disabled={!asOfInput} onClick={() => setAsOf(localToIso(asOfInput))}>
              <Clock className="h-4 w-4" /> View
            </Button>
            {asOf && (
              <Button
                variant="ghost"
                data-testid="asof-clear"
                onClick={() => {
                  setAsOf(null);
                  setAsOfInput("");
                }}
              >
                Back to now
              </Button>
            )}
          </div>
        </div>
      </Card>

      {asOf && (
        <div role="status" data-testid="asof-banner" className="mb-4 flex items-center gap-2 rounded-lg border border-blue-200 bg-blue-50 px-4 py-2.5 text-sm text-blue-900">
          <Clock className="h-4 w-4" />
          Historical view as at {fmtDateTime(asOf)}. This is read-only; nothing recorded after that moment is shown.
        </div>
      )}

      <Tabs
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "overview", label: "Overview" },
          { id: "actions", label: "Actions and claims", count: inv.actions.length },
          { id: "verification", label: "Verification", count: inv.requirements.length },
          { id: "approvals", label: "Approvals", count: ids ? ids.length : undefined },
          { id: "outcome", label: "Outcome" },
          { id: "timeline", label: "Timeline", count: timeline.data?.length },
          { id: "audit", label: "Audit and export" },
        ]}
      />
      <div className="mt-5" data-testid={`panel-${tab}`}>
        {tab === "overview" && <OverviewPanel ctx={ctx} />}
        {tab === "actions" && <ActionsPanel ctx={ctx} />}
        {tab === "verification" && <VerificationPanel ctx={ctx} />}
        {tab === "approvals" && (approvals.loading && !approvals.data ? <Card><Loading /></Card> : <ApprovalsPanel ctx={ctx} />)}
        {tab === "outcome" && <OutcomePanel ctx={ctx} />}
        {tab === "timeline" && <TimelinePanel ctx={ctx} />}
        {tab === "audit" && <AuditPanel ctx={ctx} />}
      </div>
      <div className="sr-only" data-testid="decided-count">{decided}</div>
    </div>
  );
}

export default function InvestigationPage() {
  return (
    <Suspense fallback={<Loading rows={4} />}>
      <Detail />
    </Suspense>
  );
}
