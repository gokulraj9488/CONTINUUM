"use client";

import { useState } from "react";
import { Badge, Button, Card, CardHeader, ErrorPanel, Field, FormError, Input, Loading, PageHeader, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";

type Source = { scheduleIntervalHours?: number; scheduleState?: string; nextDueAt?: string; sourceKey: string; enabledByDeployment: boolean; configuration?: { directoryId: string; clientId: string; secretRef: string }; health: string; lastSuccessAt?: string; lastFailureAt?: string; lastFailureClass?: string; consecutiveFailures: number; note?: string };
type Fetch = { triggerKind?: string; fetchId: string; status: string; failureClass?: string; message?: string; pages: number; users: number; roles: number; attempts: number; snapshotId?: string; snapshotUsable?: boolean; startedAt: string };

export default function SourcesPage() {
  const sources = useApi<Source[]>("/assurance/sources");
  const fetches = useApi<Fetch[]>("/assurance/sources/entra-id/fetches");
  const save = useMutation();
  const sync = useMutation();
  const sched = useMutation();
  const [directoryId, setDirectoryId] = useState("");
  const [clientId, setClientId] = useState("");
  const [secretRef, setSecretRef] = useState("");
  const entra = sources.data?.find((s) => s.sourceKey === "entra-id");
  return (
    <>
      <PageHeader title="Live sources" subtitle="Read-only directory sources. A sync imports a complete population or fails; a partial sync is never usable as evidence." />
      {sources.error ? <ErrorPanel error={sources.error} onRetry={sources.reload} /> : !sources.data ? <Loading rows={3} /> : (
        <Card>
          <CardHeader title="Microsoft Entra ID" subtitle="The secret is referenced by name and resolved on the server; it is never shown or logged." />
          <div className="space-y-3 px-5 py-4" data-testid="entra-status">
            <div className="flex flex-wrap items-center gap-2">
              <Badge tone={entra?.configuration ? "green" : "slate"}>{entra?.configuration ? "configured" : "not configured"}</Badge>
              {entra && <Badge tone={entra.health === "HEALTHY" ? "green" : "amber"} testId="source-health">{entra.health.toLowerCase().replace(/_/g, " ")}</Badge>}
              {entra && !entra.enabledByDeployment && <Badge tone="slate">disabled by this deployment</Badge>}
            </div>
            {entra?.note && <p className="text-xs text-slate-500">{entra.note}</p>}
            {entra?.lastFailureClass && <p className="text-sm text-red-700" data-testid="last-failure">Last failure: {entra.lastFailureClass.toLowerCase().replace(/_/g, " ")}</p>}
            <form
              className="space-y-2"
              onSubmit={async (e) => {
                e.preventDefault();
                await save.run(() => api("/assurance/sources/entra-id", { method: "PUT", body: { directoryId, clientId, secretRef } }), "Source saved");
                sources.reload();
              }}
            >
              <Field label="Directory (tenant) id" htmlFor="entra-directory" required><Input id="entra-directory" value={directoryId} onChange={(e) => setDirectoryId(e.target.value)} required maxLength={36} data-testid="entra-directory" /></Field>
              <Field label="Client id" htmlFor="entra-client" required><Input id="entra-client" value={clientId} onChange={(e) => setClientId(e.target.value)} required maxLength={36} data-testid="entra-client" /></Field>
              <Field label="Secret reference" htmlFor="entra-secret" required hint="The name of a server-side secret, not the secret itself."><Input id="entra-secret" value={secretRef} onChange={(e) => setSecretRef(e.target.value)} required maxLength={100} data-testid="entra-secret" /></Field>
              <FormError error={save.error} />
              <Button type="submit" busy={save.busy} data-testid="save-source">Save</Button>
            </form>
            <div className="rounded-lg bg-slate-50 p-3" data-testid="entra-schedule">
              <div className="flex flex-wrap items-center gap-3">
                <Field label="Automatic sync" htmlFor="entra-interval" hint="Off by default. Runs as the system, read-only, and records every run below.">
                  <select
                    id="entra-interval"
                    data-testid="entra-interval"
                    className="rounded-md border border-slate-300 px-2 py-1.5 text-sm"
                    value={String(entra?.scheduleIntervalHours ?? 0)}
                    disabled={!entra?.configuration || sched.busy}
                    onChange={async (e) => {
                      await sched.run(() => api("/assurance/sources/entra-id/schedule", { method: "PUT", body: { intervalHours: Number(e.target.value) } }), "Schedule saved");
                      sources.reload();
                    }}
                  >
                    <option value="0">Off</option>
                    <option value="1">Every hour</option>
                    <option value="6">Every 6 hours</option>
                    <option value="12">Every 12 hours</option>
                    <option value="24">Every 24 hours</option>
                  </select>
                </Field>
                {entra?.scheduleState && entra.scheduleState !== "OFF" && (
                  <span className="text-xs text-slate-600" data-testid="entra-schedule-state">
                    {entra.scheduleState === "PAUSED"
                      ? "Paused after repeated failures. Save the schedule again, or sync by hand, to resume."
                      : entra.scheduleState === "NOT_CONFIGURED"
                        ? "Configure the directory first."
                        : entra.nextDueAt
                          ? `Next run ${fmtDateTime(entra.nextDueAt)}`
                          : "Due now"}
                  </span>
                )}
              </div>
              <FormError error={sched.error} />
            </div>
            <FormError error={sync.error} />
            <Button variant="primary" busy={sync.busy} data-testid="sync-entra" onClick={async () => { await sync.run(() => api("/assurance/sources/entra-id/sync", { method: "POST" }), "Sync finished"); sources.reload(); fetches.reload(); }}>Sync now</Button>
          </div>
        </Card>
      )}
      <Card className="mt-4">
        <CardHeader title="Fetch log" />
        <Table testId="fetch-log">
          <thead><tr><th className={th}>When</th><th className={th}>Status</th><th className={th}>Started by</th><th className={th}>Pages</th><th className={th}>Users</th><th className={th}>Usable as evidence</th><th className={th}>Failure</th></tr></thead>
          <tbody>
            {(fetches.data ?? []).map((f) => (
              <tr key={f.fetchId}>
                <td className={td}>{fmtDateTime(f.startedAt)}</td>
                <td className={td}>{f.status.toLowerCase()}</td>
                <td className={td}>{f.triggerKind === "SCHEDULED" ? "schedule" : "a person"}</td>
                <td className={td}>{f.pages}</td>
                <td className={td}>{f.users}</td>
                <td className={td}>{f.snapshotId ? (f.snapshotUsable ? "yes" : "no") : "n/a"}</td>
                <td className={td}>{f.failureClass ? f.failureClass.toLowerCase().replace(/_/g, " ") : ""}</td>
              </tr>
            ))}
          </tbody>
        </Table>
      </Card>
    </>
  );
}
