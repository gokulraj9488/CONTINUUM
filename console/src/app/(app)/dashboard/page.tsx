"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { AlertTriangle, ClipboardList, FlaskConical, Clock, Hourglass, Plug, SearchCheck, ShieldAlert, ShieldCheck, Stamp } from "lucide-react";
import { BudgetNotice } from "@/components/ai/budget-notice";
import { Person, useSession } from "@/components/session";
import { Badge, Card, CardHeader, EmptyState, ErrorPanel, Loading, PageHeader, PriorityBadge, ResultBadge, StateBadge, Table, linkAction, td, th } from "@/components/ui";
import type { ApiError } from "@/lib/api";
import { fmtDateTime, label } from "@/lib/format";
import { useApi, useLoader } from "@/lib/hooks";
import type { FindingSummary } from "@/lib/types";
import type { ScenarioOverview } from "@/lib/scenario";
import { isPending, loadWork, openRequirements, overdueActions, uninvestigated, unverifiedClosures as closedUnverified, verificationCounts } from "@/lib/workqueue";

function Tile({ icon: Icon, title, value, hint, tone, testId }: { icon: typeof ClipboardList; title: string; value: string | number; hint: string; tone: string; testId: string }) {
  return (
    <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
      <div className="flex items-center justify-between">
        <div className="text-xs font-medium tracking-wide text-slate-500 uppercase">{title}</div>
        <div className={`rounded-lg p-2 ${tone}`}>
          <Icon className="h-4 w-4" />
        </div>
      </div>
      <div data-testid={testId} className="mt-3 text-3xl font-semibold tracking-tight text-slate-900">
        {value}
      </div>
      <div className="mt-1 text-xs text-slate-500">{hint}</div>
    </div>
  );
}

const NOT_LOADED = "could not be loaded";

export default function Dashboard() {
  const s = useSession();
  const work = useLoader("work", (signal) => loadWork(signal));
  // "Now" for the due-date check is fixed when the page opens, so a render never changes the count.
  const [now] = useState(() => Date.now());
  const findings = useApi<FindingSummary[]>("/intelligence/findings?limit=200");
  // FR-A-04: outdated conclusions and connector health. Each is read with the person's own rights;
  // where the role cannot read it the tile says so instead of showing a number.
  const stale = useApi<unknown[]>("/memory/conclusions/stale?limit=200");
  const sources = useApi<{ state: string }[]>("/integration/sources");
  const rejections = useApi<unknown[]>("/integration/rejections?limit=50");
  // In an organisation designated for the synthetic end-to-end scenario, the completed scenario is
  // the landing experience: the first dashboard visit of a browser session opens it. Elsewhere the
  // request is refused or absent and nothing changes.
  const scenario = useApi<ScenarioOverview>("/scenario/runs");
  const scenarioReady = !!(scenario.data?.showcaseTenant && scenario.data.showcaseRunId);
  const router = useRouter();
  useEffect(() => {
    if (!scenarioReady || typeof window === "undefined") return;
    if (window.sessionStorage.getItem("continuum.scenario.landed")) return;
    window.sessionStorage.setItem("continuum.scenario.landed", "1");
    router.replace("/scenario");
  }, [scenarioReady, router]);

  // What could not be loaded is unknown. It is never shown as zero or as "nothing is waiting".
  const known = (value: number) => (work.data ? value : work.error ? "n/a" : "…");
  const knownHint = (hint: string) => (work.data || !work.error ? hint : NOT_LOADED);
  const refusedHint = (e: ApiError, refused: string) => (e.status === 403 ? refused : NOT_LOADED);
  const details = work.data?.details ?? [];
  const open = details.filter((d) => d.state !== "CLOSED");
  const pending = (work.data?.approvals ?? []).filter(isPending);
  const reqs = openRequirements(details);
  const counts = verificationCounts(reqs);
  const waiting = findings.data && work.data ? uninvestigated(findings.data, details) : null;
  const unverifiedClosures = closedUnverified(details);
  const overdue = overdueActions(details, now);
  const activeSources = (sources.data ?? []).filter((x) => x.state === "ACTIVE").length;
  const byState = Object.entries(
    open.reduce<Record<string, number>>((m, d) => {
      m[d.state] = (m[d.state] ?? 0) + 1;
      return m;
    }, {}),
  );

  return (
    <div>
      <PageHeader title="Dashboard" subtitle={`Welcome, ${s.name}. This is what needs attention in your organisation.`} />
      <BudgetNotice />
      {scenarioReady && (
        <Link href="/scenario" data-testid="scenario-banner" className="mb-6 flex items-center gap-3 rounded-xl border border-indigo-200 bg-indigo-50 px-5 py-4 text-sm text-indigo-900 hover:bg-indigo-100">
          <FlaskConical className="h-5 w-5 shrink-0" />
          <span>
            <span className="block font-medium">Explore the completed end-to-end scenario</span>
            <span className="block text-indigo-800">Synthetic Northwind data: detection, investigation, approved remediation, independent verification, replay and the evidence report.</span>
          </span>
        </Link>
      )}

      {work.error && (
        <Card className="mb-6">
          <ErrorPanel error={work.error} onRetry={work.reload} />
        </Card>
      )}

      <div className="mb-6 grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Tile icon={ClipboardList} title="Open investigations" value={known(open.length)} hint={knownHint(`${details.length - open.length} closed`)} tone="bg-blue-50 text-blue-700" testId="tile-open" />
        <Tile icon={Stamp} title="Pending approvals" value={known(pending.length)} hint={knownHint("waiting for a decision")} tone="bg-violet-50 text-violet-700" testId="tile-approvals" />
        <Tile
          icon={ShieldCheck}
          title="Verification needs attention"
          value={known(counts.FAILED + counts.INCONCLUSIVE)}
          hint={knownHint(`${counts.VERIFIED} verified · ${counts.PENDING} not yet run`)}
          tone="bg-red-50 text-red-700"
          testId="tile-verification"
        />
        <Tile
          icon={SearchCheck}
          title="Findings not yet investigated"
          value={findings.error || (work.error && !work.data) ? "n/a" : waiting ? waiting.length : "…"}
          hint={findings.error ? refusedHint(findings.error, "you do not have access to findings") : knownHint("in the finding queue")}
          tone="bg-amber-50 text-amber-800"
          testId="tile-findings"
        />
      </div>

      <div className="mb-6 grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Tile
          icon={ShieldAlert}
          title="Closed without verification"
          value={known(unverifiedClosures.length)}
          hint={knownHint("risk accepted, false positive, duplicate or not applicable")}
          tone="bg-slate-100 text-slate-700"
          testId="tile-unverified-closures"
        />
        <Tile
          icon={Hourglass}
          title="Actions past their due date"
          value={known(overdue.length)}
          hint={knownHint("in open investigations, not yet verified")}
          tone="bg-orange-50 text-orange-700"
          testId="tile-overdue"
        />
        <Tile
          icon={Clock}
          title="Outdated conclusions"
          value={stale.error ? "n/a" : stale.data ? stale.data.length : "…"}
          hint={stale.error ? refusedHint(stale.error, "your role cannot read conclusions") : "a fact they relied on has changed"}
          tone="bg-amber-50 text-amber-800"
          testId="tile-stale"
        />
        <Tile
          icon={Plug}
          title="Connector health"
          value={sources.error ? "n/a" : sources.data ? `${activeSources} of ${sources.data.length}` : "…"}
          hint={sources.error ? refusedHint(sources.error, "administrators and auditors only") : rejections.data ? `sources active · ${rejections.data.length} recent rejected event${rejections.data.length === 1 ? "" : "s"}` : "sources active"}
          tone="bg-emerald-50 text-emerald-700"
          testId="tile-connectors"
        />
      </div>

      <div className="grid gap-6 xl:grid-cols-3">
        <div className="space-y-6 xl:col-span-2">
          <Card>
            <CardHeader title="Pending approvals" subtitle="Decisions waiting for an approver or risk acceptor" actions={<Link href="/approvals" className={linkAction}>Open inbox</Link>} />
            {work.loading && !work.data ? (
              <Loading />
            ) : !work.data ? (
              <EmptyState title="Not loaded">This could not be read, so it is not known whether anything is waiting. Try again above.</EmptyState>
            ) : pending.length === 0 ? (
              <EmptyState title="No approvals are waiting">When a high-impact action or a risk acceptance needs a decision it appears here.</EmptyState>
            ) : (
              <Table testId="dash-approvals">
                <thead>
                  <tr>
                    <th className={th}>Request</th>
                    <th className={th}>Investigation</th>
                    <th className={th}>Requested by</th>
                    <th className={th}>When</th>
                  </tr>
                </thead>
                <tbody>
                  {pending.map((a) => (
                    <tr key={a.requestId}>
                      <td className={td}>
                        <Badge tone="violet">{label(a.subjectKind)}</Badge>
                      </td>
                      <td className={td}>
                        <Link href={`/investigations/${a.investigationId}?tab=approvals`} className="font-medium text-indigo-700 hover:underline">
                          {a.investigationTitle}
                        </Link>
                      </td>
                      <td className={td}>
                        <Person id={a.requestedBy} />
                      </td>
                      <td className={td}>{fmtDateTime(a.requestedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </Card>

          <Card>
            <CardHeader title="Verification status" subtitle="Independent verification of the actions in open investigations" />
            {work.loading && !work.data ? (
              <Loading />
            ) : !work.data ? (
              <EmptyState title="Not loaded">This could not be read, so it is not known whether anything is waiting. Try again above.</EmptyState>
            ) : reqs.length === 0 ? (
              <EmptyState title="Nothing is waiting to be verified">Requirements appear here once an investigation defines how an action will be independently verified.</EmptyState>
            ) : (
              <Table testId="dash-verification">
                <thead>
                  <tr>
                    <th className={th}>Investigation</th>
                    <th className={th}>Method</th>
                    <th className={th}>Latest result</th>
                    <th className={th}>Attempts</th>
                  </tr>
                </thead>
                <tbody>
                  {reqs.map((r) => (
                    <tr key={r.requirementId}>
                      <td className={td}>
                        <Link href={`/investigations/${r.investigationId}?tab=verification`} className="font-medium text-indigo-700 hover:underline">
                          {r.investigationTitle}
                        </Link>
                      </td>
                      <td className={td}>{label(r.method)}</td>
                      <td className={td}>
                        <ResultBadge value={r.latestResult} />
                      </td>
                      <td className={td}>{r.attempts}</td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </Card>
        </div>

        <div className="space-y-6">
          <Card>
            <CardHeader title="Investigations by state" subtitle="Open investigations only" />
            {work.loading && !work.data ? (
              <Loading rows={2} />
            ) : !work.data ? (
              <EmptyState title="Not loaded">This could not be read, so it is not known whether anything is waiting. Try again above.</EmptyState>
            ) : byState.length === 0 ? (
              <EmptyState title="No open investigations" />
            ) : (
              <ul className="divide-y divide-slate-100" data-testid="dash-by-state">
                {byState.map(([state, n]) => (
                  <li key={state} className="flex items-center justify-between px-5 py-3 text-sm">
                    <StateBadge value={state} />
                    <span className="font-medium">{n}</span>
                  </li>
                ))}
              </ul>
            )}
          </Card>

          <Card>
            <CardHeader title="Finding queue" subtitle="Findings waiting for someone to take them up" actions={<Link href="/findings" className={linkAction}>All findings</Link>} />
            {findings.error ? (
              <ErrorPanel error={findings.error} onRetry={findings.reload} />
            ) : !waiting ? (
              <Loading rows={2} />
            ) : waiting.length === 0 ? (
              <EmptyState title="The queue is clear" />
            ) : (
              <ul className="divide-y divide-slate-100" data-testid="dash-findings">
                {waiting.slice(0, 5).map((f) => (
                  <li key={f.findingId} className="flex items-center justify-between gap-3 px-5 py-3 text-sm">
                    <div className="min-w-0">
                      <div className="truncate font-medium text-slate-800">{label(f.findingType)}</div>
                      <div className="text-xs text-slate-500">{f.ruleKey} · {fmtDateTime(f.createdAt)}</div>
                    </div>
                    <PriorityBadge value={f.severity} />
                  </li>
                ))}
              </ul>
            )}
          </Card>

          {counts.FAILED + counts.INCONCLUSIVE > 0 && (
            <div className="flex gap-3 rounded-xl border border-red-200 bg-red-50 p-4 text-sm text-red-900">
              <AlertTriangle className="h-5 w-5 shrink-0" />
              <div>
                {counts.FAILED} failed and {counts.INCONCLUSIVE} inconclusive verification{counts.FAILED + counts.INCONCLUSIVE === 1 ? "" : "s"} in open investigations.
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
