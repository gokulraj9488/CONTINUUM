"use client";

import { useState } from "react";
import { Badge, Button, Card, CardHeader, ErrorPanel, Field, FormError, Input, Loading, PageHeader, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";

type Source = { sourceKey: string; enabledByDeployment: boolean; configuration?: { directoryId: string; clientId: string; secretRef: string }; health: string; lastSuccessAt?: string; lastFailureAt?: string; lastFailureClass?: string; consecutiveFailures: number; note?: string };
type Fetch = { fetchId: string; status: string; failureClass?: string; message?: string; pages: number; users: number; roles: number; attempts: number; snapshotId?: string; snapshotUsable?: boolean; startedAt: string };

export default function SourcesPage() {
  const sources = useApi<Source[]>("/assurance/sources");
  const fetches = useApi<Fetch[]>("/assurance/sources/entra-id/fetches");
  const save = useMutation();
  const sync = useMutation();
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
              {entra && <Badge tone={entra.health === "HEALTHY" ? "green" : "amber"} data-testid="source-health">{entra.health.toLowerCase().replace(/_/g, " ")}</Badge>}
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
            <FormError error={sync.error} />
            <Button variant="primary" busy={sync.busy} data-testid="sync-entra" onClick={async () => { await sync.run(() => api("/assurance/sources/entra-id/sync", { method: "POST" }), "Sync finished"); sources.reload(); fetches.reload(); }}>Sync now</Button>
          </div>
        </Card>
      )}
      <Card className="mt-4">
        <CardHeader title="Fetch log" />
        <Table testId="fetch-log">
          <thead><tr><th className={th}>When</th><th className={th}>Status</th><th className={th}>Pages</th><th className={th}>Users</th><th className={th}>Usable as evidence</th><th className={th}>Failure</th></tr></thead>
          <tbody>
            {(fetches.data ?? []).map((f) => (
              <tr key={f.fetchId}>
                <td className={td}>{fmtDateTime(f.startedAt)}</td>
                <td className={td}>{f.status.toLowerCase()}</td>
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
