"use client";

import { Fragment, useState } from "react";
import { ShieldCheck, ShieldX } from "lucide-react";
import { Person } from "@/components/session";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, Hash, Loading, PageHeader, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime } from "@/lib/format";
import { useApi, useMutation } from "@/lib/hooks";
import type { AuditRecord, AuditVerification } from "@/lib/types";

const OUTCOME_TONE: Record<string, "green" | "red" | "amber" | "slate"> = { SUCCESS: "green", DENIED: "red", REJECTED: "amber", FAILED: "red" };

export default function AuditPage() {
  const records = useApi<AuditRecord[]>("/audit/records?limit=1000");
  const [onlyInvestigation, setOnly] = useState(true);
  const [open, setOpen] = useState<string | null>(null);
  const [verification, setVerification] = useState<AuditVerification | null>(null);
  const verify = useMutation();

  const rows = (records.data ?? [])
    .filter((r) => !onlyInvestigation || r.commandType.startsWith("investigation.") || r.commandType.startsWith("verification."))
    .slice()
    .reverse();

  return (
    <div>
      <PageHeader title="Audit" subtitle="Every command is recorded once, in a tamper-evident chain: who did it, what it was, and whether it succeeded or was refused." />
      <Card className="mb-6">
        <CardHeader
          title="Chain integrity"
          subtitle="Recomputes the hash of every record and checks that each one points at the one before it."
          actions={
            <Button
              variant="primary"
              data-testid="verify-chain"
              busy={verify.busy}
              onClick={async () => {
                const r = await verify.run(() => api<AuditVerification>("/audit/verification", { method: "POST", body: {} }));
                if (r) setVerification(r);
              }}
            >
              Verify the chain
            </Button>
          }
        />
        {verification && (
          <div data-testid="chain-result" className={`flex items-start gap-3 px-5 py-4 text-sm ${verification.valid ? "text-emerald-800" : "text-red-800"}`}>
            {verification.valid ? <ShieldCheck className="h-5 w-5" /> : <ShieldX className="h-5 w-5" />}
            <div>
              <div className="font-medium">{verification.valid ? "The chain is intact" : "The chain is broken"}</div>
              <div className="text-slate-600">
                {verification.recordsChecked} records checked
                {verification.headSequence !== undefined ? `, head at #${verification.headSequence}` : ""}.
              </div>
              {verification.limitations?.map((l) => (
                <div key={l} className="text-xs text-slate-500">{l}</div>
              ))}
            </div>
          </div>
        )}
      </Card>

      <Card>
        <CardHeader
          title="Command history"
          actions={
            <label className="flex items-center gap-2 text-sm text-slate-600">
              <input type="checkbox" data-testid="only-investigation" checked={onlyInvestigation} onChange={(e) => setOnly(e.target.checked)} />
              Investigation commands only
            </label>
          }
        />
        {records.error ? (
          <ErrorPanel error={records.error} onRetry={records.reload} />
        ) : !records.data ? (
          <Loading rows={5} />
        ) : rows.length === 0 ? (
          <EmptyState title="No records to show" />
        ) : (
          <Table testId="audit-table">
            <thead>
              <tr>
                <th className={th}>#</th>
                <th className={th}>When</th>
                <th className={th}>Who</th>
                <th className={th}>Command</th>
                <th className={th}>Outcome</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <Fragment key={r.id}>
                  <tr className="cursor-pointer hover:bg-slate-50" onClick={() => setOpen(open === r.id ? null : r.id)}>
                    <td className={td}>{r.sequence}</td>
                    <td className={td}>{fmtDateTime(r.occurredAt)}</td>
                    <td className={td}>
                      <Person id={r.actorId} />
                    </td>
                    <td className={`${td} font-mono text-xs`}>{r.commandType}</td>
                    <td className={td}>
                      <Badge tone={OUTCOME_TONE[r.outcome] ?? "slate"}>{r.outcome}</Badge>
                    </td>
                  </tr>
                  {open === r.id && (
                    <tr>
                      <td colSpan={5} className="border-t border-slate-100 bg-slate-50/60 px-5 py-3 text-xs">
                        <div className="grid gap-2 md:grid-cols-2">
                          <div>
                            <div className="mb-1 font-medium text-slate-500 uppercase">Details</div>
                            <pre className="break-all whitespace-pre-wrap">{r.details ?? "—"}</pre>
                          </div>
                          <div className="space-y-1">
                            <div className="font-medium text-slate-500 uppercase">Record hash</div>
                            <Hash value={r.recordHash} />
                            <div className="font-medium text-slate-500 uppercase">Previous hash</div>
                            <Hash value={r.previousHash} />
                          </div>
                        </div>
                      </td>
                    </tr>
                  )}
                </Fragment>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
    </div>
  );
}
