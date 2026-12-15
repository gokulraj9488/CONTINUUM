"use client";

import Link from "next/link";
import { PageHeader, Card, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Hash } from "@/components/ui";
import { VerifyButton, SIGNATURE_MEANING } from "@/components/trust";
import { EvidenceDownload } from "@/components/evidence-download";
import { useApi } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";

type Evidence = {
  evidenceId: string;
  evidenceType: string;
  title?: string;
  sourceSystemKey?: string;
  sourceReference?: string;
  declaredContentHash?: string;
  hashVerified: boolean;
  storageStatus?: string;
  capturedAt: string;
  sensitivity?: string;
  subjectEntityId?: string;
  registeredAt: string;
  erased: boolean;
  contentType?: string;
  sizeBytes?: number;
};

export default function EvidencePage() {
  const list = useApi<Evidence[]>("/memory/evidence?limit=200");
  return (
    <>
      <PageHeader
        title="Evidence"
        subtitle="Every piece of evidence the organisation's memory holds: where it came from, its content fingerprint, and its signature."
      />
      <Card>
        {list.loading && <Loading rows={6} />}
        {list.error && <ErrorPanel error={list.error} onRetry={list.reload} />}
        {list.data && list.data.length === 0 && (
          <EmptyState title="Nothing recorded here yet">
            This list holds evidence that connectors and people register against the organisation&apos;s facts, claims and verification results. It does not include the HR, identity and decision exports imported for independent assurance: those are under <Link className="text-indigo-700 underline" href="/assurance">Assurance</Link>, in the Evidence tab.
          </EmptyState>
        )}
        {list.data && list.data.length > 0 && (
          <Table testId="evidence-table">
            <thead>
              <tr>
                <th className={th}>Evidence</th>
                <th className={th}>Source</th>
                <th className={th}>Content fingerprint</th>
                <th className={th}>Captured</th>
                <th className={th}>Signature</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((e) => (
                <tr key={e.evidenceId}>
                  <td className={td}>
                    <div className="font-medium text-slate-900">{e.erased ? <span className="text-slate-500">Erased</span> : (e.title ?? label(e.evidenceType))}</div>
                    <div className="mt-0.5 flex flex-wrap gap-1">
                      <Badge>{label(e.evidenceType)}</Badge>
                      {e.sensitivity && <Badge tone="amber">{label(e.sensitivity)}</Badge>}
                    </div>
                    {e.subjectEntityId && (
                      <Link href={`/memory/${e.subjectEntityId}`} className="mt-1 block text-xs text-indigo-700 hover:underline">
                        About this entity
                      </Link>
                    )}
                  </td>
                  <td className={`${td} text-sm text-slate-600`}>
                    {e.sourceSystemKey ?? "Recorded by a person"}
                    {e.sourceReference && <div className="text-xs text-slate-500">{e.sourceReference}</div>}
                  </td>
                  <td className={td}>
                    {e.declaredContentHash ? <Hash value={e.declaredContentHash} /> : "—"}
                    {e.storageStatus === "RETAINED" && !e.erased ? (
                      <div className="mt-1 flex flex-wrap items-center gap-2 text-xs text-emerald-800" data-testid="evidence-kept">
                        Kept by CONTINUUM; computed from the content
                        <EvidenceDownload evidenceId={e.evidenceId} />
                      </div>
                    ) : (
                      <div className="text-xs text-slate-500">{e.erased ? "erased" : e.declaredContentHash ? "reference only; declared, not checked" : "reference only"}</div>
                    )}
                  </td>
                  <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(e.capturedAt)}</td>
                  <td className={td}>
                    <VerifyButton recordType="memory.evidence" recordId={e.evidenceId} />
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      <p className="mt-4 text-xs text-slate-500">{SIGNATURE_MEANING}</p>
    </>
  );
}
