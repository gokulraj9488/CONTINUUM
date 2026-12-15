"use client";

import { useMemo } from "react";
import { ShieldCheck } from "lucide-react";
import { Badge, Dialog, ErrorPanel, Hash, KeyValue, Loading } from "@/components/ui";
import { useApi } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";

type EvidenceMeta = {
  evidenceId: string;
  logicalRef: string;
  version: number;
  purpose: string;
  sourceSystem?: string;
  contentType?: string;
  sizeBytes: number;
  sha256: string;
  sensitivity?: string;
  ingestedAt?: string;
  retainUntil?: string;
  legalHold?: boolean;
  state?: string;
};
type Content = { evidence: EvidenceMeta; contentBase64: string };

const SHOW_CHARS = 200_000;

function decode(b64: string): string {
  const bin = atob(b64);
  const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0));
  return new TextDecoder("utf-8", { fatal: false }).decode(bytes);
}

/**
 * A read-only view of preserved evidence. The bytes come from the backend's audited content
 * endpoint, which opens them only after re-verifying the stored SHA-256 and checks the caller's
 * permission and tenant itself; this screen cannot edit, replace or delete anything. A refusal or
 * an unavailable item is shown as it is, never hidden or replaced with other data.
 */
export function EvidenceViewer({ evidenceId, onClose }: { evidenceId: string | null; onClose: () => void }) {
  const c = useApi<Content>(evidenceId ? `/assurance/evidence/${evidenceId}/content` : null);
  const text = useMemo(() => (c.data ? decode(c.data.contentBase64) : ""), [c.data]);
  const e = c.data?.evidence;
  return (
    <Dialog open={!!evidenceId} title="Preserved evidence (read-only)" onClose={onClose} wide>
      <div data-testid="evidence-viewer" className="space-y-3">
        {c.loading && !c.data && <Loading rows={4} />}
        {c.error && (
          <div data-testid="evidence-viewer-error">
            <ErrorPanel error={c.error} onRetry={c.reload} />
            <p className="mt-2 text-xs text-slate-600">
              {c.error.status === 403
                ? "Your role may not open evidence content. Nothing was shown and the attempt is recorded."
                : c.error.status === 409 || c.error.status === 422
                  ? "The stored content could not be verified against its recorded hash, so it is not shown."
                  : c.error.status === 404
                    ? "This item is no longer available (it may have been deleted; the fact that it existed is retained)."
                    : "The content could not be read."}
            </p>
          </div>
        )}
        {e && (
          <>
            <div className="flex flex-wrap items-center gap-2 text-sm">
              <span className="font-medium text-slate-900">{e.logicalRef}</span>
              <span className="text-xs text-slate-600">version {e.version}</span>
              <Badge tone="green" icon={ShieldCheck} testId="evidence-hash-verified">Hash re-verified before opening</Badge>
            </div>
            <dl>
              <KeyValue label="Purpose">{e.purpose.toLowerCase().replace(/_/g, " ")}</KeyValue>
              <KeyValue label="Source system">{e.sourceSystem ?? "not recorded"}</KeyValue>
              <KeyValue label="Content type">{e.contentType ?? "unknown"}</KeyValue>
              <KeyValue label="Size">{e.sizeBytes} bytes</KeyValue>
              <KeyValue label="Ingested">{e.ingestedAt ? fmtDateTime(e.ingestedAt) : "not recorded"}</KeyValue>
              <KeyValue label="SHA-256"><Hash value={e.sha256} testId="evidence-viewer-hash" /></KeyValue>
            </dl>
            <div>
              <h3 className="mb-1 text-xs font-semibold text-slate-800">Content as stored</h3>
              <pre data-testid="evidence-content" tabIndex={0} aria-label="Evidence content" className="max-h-96 overflow-auto rounded border border-slate-200 bg-slate-50 p-3 text-xs whitespace-pre text-slate-800">
                {text.slice(0, SHOW_CHARS)}
              </pre>
              {text.length > SHOW_CHARS && <p className="mt-1 text-xs text-slate-600">Showing the first {SHOW_CHARS.toLocaleString()} characters of {text.length.toLocaleString()}.</p>}
            </div>
            <p className="text-xs text-slate-600">
              Opening evidence is recorded in the audit trail. This view cannot change, replace or delete it: preserved evidence is immutable, and a revised export is stored as a new version.
            </p>
          </>
        )}
      </div>
    </Dialog>
  );
}

type Claim = { key: string; type: string; statement?: string; value?: number | null; basis: string };
type Version = {
  versionId: string;
  versionNo: number;
  sourceRef: string;
  sourceSystem: string;
  controlRef: string;
  controlFamily?: string;
  conclusion: string;
  asOf: string;
  producedBy?: Record<string, unknown>;
  contentHash: string;
  submittedAt: string;
  assuranceStatus: string;
  independentlyVerified: boolean;
  declaredCount: number;
  claims: Claim[];
  evidence: { logicalRef: string; evidenceId?: string }[];
  accounts: { provider: string; accountId: string; outcome: string }[];
};

/**
 * The submitted assessment exactly as it was stored: who produced it, what it concludes, every claim
 * and every account it says it reviewed, with its content hash. It is a claim, shown as one; nothing
 * on this screen has been verified, and only a completed run tests it. Read-only.
 */
export function AssessmentViewer({ versionId, onClose, onOpenEvidence }: { versionId: string | null; onClose: () => void; onOpenEvidence: (id: string) => void }) {
  const v = useApi<Version>(versionId ? `/assurance/assessments/${versionId}` : null);
  const d = v.data;
  return (
    <Dialog open={!!versionId} title="Submitted assessment (a claim, read-only)" onClose={onClose} wide>
      <div data-testid="assessment-viewer" className="space-y-3">
        {v.loading && !d && <Loading rows={4} />}
        {v.error && <ErrorPanel error={v.error} onRetry={v.reload} />}
        {d && (
          <>
            <div className="flex flex-wrap items-center gap-2 text-sm">
              <span className="font-medium text-slate-900">{d.sourceRef}</span>
              <span className="text-xs text-slate-600">v{d.versionNo} · {d.controlRef}</span>
              <Badge tone="amber">Asserted · not verified</Badge>
            </div>
            <dl>
              <KeyValue label="Produced by">{String(d.producedBy?.name ?? "unknown")} ({String(d.producedBy?.kind ?? "unknown").toLowerCase()})</KeyValue>
              <KeyValue label="Producer’s conclusion">{d.conclusion.toLowerCase()}</KeyValue>
              <KeyValue label="Source system">{d.sourceSystem}</KeyValue>
              <KeyValue label="As of">{fmtDateTime(d.asOf)}</KeyValue>
              <KeyValue label="Content hash"><Hash value={d.contentHash} testId="assessment-hash" /></KeyValue>
            </dl>
            <div>
              <h3 className="mb-1 text-xs font-semibold text-slate-800">Claims made ({d.claims.length})</h3>
              <ul className="space-y-1 text-xs text-slate-800" data-testid="assessment-claims">
                {d.claims.map((c) => (
                  <li key={c.key}><span className="font-mono">{c.key}</span> {c.statement ?? c.type}{c.value != null ? ` (${c.value})` : ""} <span className="text-slate-600">· {c.type}</span></li>
                ))}
              </ul>
            </div>
            {d.accounts.length > 0 && (
              <div>
                <h3 className="mb-1 text-xs font-semibold text-slate-800">Accounts it says it reviewed ({d.accounts.length})</h3>
                <ul className="text-xs text-slate-800">{d.accounts.map((a, i) => <li key={i}>{a.provider} / {a.accountId}: {a.outcome.toLowerCase()}</li>)}</ul>
              </div>
            )}
            {d.evidence.length > 0 && (
              <div>
                <h3 className="mb-1 text-xs font-semibold text-slate-800">Evidence it cites</h3>
                <ul className="text-xs text-slate-800">
                  {d.evidence.map((e, i) => (
                    <li key={i} className="flex items-center gap-2">
                      {e.logicalRef}
                      {e.evidenceId && <button type="button" className="text-indigo-700 underline" onClick={() => onOpenEvidence(e.evidenceId!)}>View content</button>}
                    </li>
                  ))}
                </ul>
              </div>
            )}
            <p className="text-xs text-slate-600">This is what the producer asserted. CONTINUUM has not verified any of it; the run tests the claims against independently imported data.</p>
          </>
        )}
      </div>
    </Dialog>
  );
}
