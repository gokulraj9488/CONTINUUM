"use client";

import { Plug } from "lucide-react";
import { PageHeader, Card, CardHeader, Table, th, td, Loading, EmptyState, ErrorPanel, Badge } from "@/components/ui";
import { useApi } from "@/lib/hooks";
import { label } from "@/lib/format";

type Source = { sourceId: string; key: string; displayName: string; kind: string; actorId: string; connectorVersion?: string; state: string };

export default function IntegrationsPage() {
  const sources = useApi<Source[]>("/integration/sources");
  const events = useApi<string[]>("/integration/events?limit=50");
  const rejections = useApi<string[]>("/integration/rejections?limit=50");
  return (
    <>
      <PageHeader
        title="Integrations"
        subtitle="The systems that send organisational change to CONTINUUM. Each is a source with its own identity, permissions and audited history; events are kept with their provenance."
      />
      <Card>
        <CardHeader title="Connected sources" />
        {sources.loading && <Loading rows={3} />}
        {sources.error && <ErrorPanel error={sources.error} onRetry={sources.reload} />}
        {sources.data && sources.data.length === 0 && (
          <EmptyState title="No sources connected">
            Connectors use the published connector contract (v1). Production connectors for HR, identity, cloud, ITSM, GRC and SIEM systems are not part of this release.
          </EmptyState>
        )}
        {sources.data && sources.data.length > 0 && (
          <Table testId="sources-table">
            <thead>
              <tr>
                <th className={th}>Source</th>
                <th className={th}>Kind</th>
                <th className={th}>Connector</th>
                <th className={th}>State</th>
              </tr>
            </thead>
            <tbody>
              {sources.data.map((s) => (
                <tr key={s.sourceId}>
                  <td className={td}>
                    <div className="flex items-center gap-2 font-medium text-slate-900">
                      <Plug className="h-4 w-4 text-slate-500" /> {s.displayName}
                    </div>
                    <div className="text-xs text-slate-500">{s.key}</div>
                  </td>
                  <td className={td}>{label(s.kind)}</td>
                  <td className={`${td} text-sm text-slate-600`}>{s.connectorVersion ?? "—"}</td>
                  <td className={td}>
                    <Badge tone={s.state === "ACTIVE" ? "green" : s.state === "DISABLED" ? "red" : "slate"}>{label(s.state)}</Badge>
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      <div className="mt-6 grid gap-6 md:grid-cols-2">
        <Card>
          <CardHeader title="Recent events" subtitle="Accepted change events (newest first)." />
          {events.error && <ErrorPanel error={events.error} onRetry={events.reload} />}
          {events.data && events.data.length === 0 && <EmptyState title="No events" />}
          <ul className="max-h-80 divide-y divide-slate-100 overflow-y-auto font-mono text-xs">
            {events.data?.map((e) => (
              <li key={e} className="px-5 py-2 text-slate-600">
                {e}
              </li>
            ))}
          </ul>
        </Card>
        <Card>
          <CardHeader title="Rejected events" subtitle="Events refused at the door (format, signature or contract)." />
          {rejections.error && <ErrorPanel error={rejections.error} onRetry={rejections.reload} />}
          {rejections.data && rejections.data.length === 0 && <EmptyState title="Nothing rejected" />}
          <ul className="max-h-80 divide-y divide-slate-100 overflow-y-auto text-xs">
            {rejections.data?.map((r, i) => (
              <li key={i} className="px-5 py-2 text-slate-600">
                {r}
              </li>
            ))}
          </ul>
        </Card>
      </div>
    </>
  );
}
