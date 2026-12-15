"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { Badge, Button, Card, Dialog, EmptyState, ErrorPanel, Field, FormError, Hash, Input, Loading, PageHeader, Select, Table, Tabs, Textarea, td, th } from "@/components/ui";
import { ASSERTED_MEANING, ReviewStateBadge, VerdictBadge, fileToBase64 } from "@/components/assurance";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";
import { AssessmentViewer, EvidenceViewer } from "@/components/evidence-viewer";

type RunSummary = { runId: string; versionId: string; status: string; verdict?: string; startedAt: string; reviewState: string; registryVersion: string };
type Version = { controlFamily?: string; declaredCount: number; versionId: string; sourceRef: string; controlRef: string; versionNo: number; asOf: string; conclusion: string; claimCount: number; accountCount: number; submittedAt: string; assuranceStatus: string };
type Issue = { row?: number; code: string; detail: string; blocking: boolean };
type Snapshot = { snapshotId: string; kind: string; sourceSystem: string; asOf: string; rowsTotal: number; rowsAccepted: number; rowsRejected: number; blockingIssues: number; usableForAssurance: boolean; ingestedAt: string; issues: Issue[] };
type Evidence = { evidenceId: string; logicalRef: string; version: number; purpose: string; sizeBytes: number; sha256: string; sensitivity: string; retainUntil: string; legalHold: boolean; state: string; lastIntegrity?: string };

type TabId = "runs" | "assessments" | "populations" | "evidence";
type DialogId = "evidence" | "population" | "assessment" | "run" | null;

export default function AssurancePage() {
  const [tab, setTab] = useState<TabId>("runs");
  const [viewEvidence, setViewEvidence] = useState<string | null>(null);
  const [viewAssessment, setViewAssessment] = useState<string | null>(null);
  const [dialog, setDialog] = useState<DialogId>(null);
  const runs = useApi<RunSummary[]>("/assurance/runs?limit=100");
  const versions = useApi<Version[]>("/assurance/assessments?limit=100");
  const snapshots = useApi<Snapshot[]>("/assurance/snapshots?limit=100");
  const evidence = useApi<Evidence[]>("/assurance/evidence?limit=100");

  const refresh = () => {
    runs.reload();
    versions.reload();
    snapshots.reload();
    evidence.reload();
  };

  return (
    <>
      <PageHeader
        title="Independent assurance"
        subtitle="Test the claims of a privileged access review against independently imported HR and identity data. A submitted assessment is a claim; only a completed run tests it."
        actions={
          <>
            <Link href="/assurance/sources" className="text-sm text-indigo-700 hover:underline" data-testid="open-sources">Live sources</Link>
            <Button data-testid="open-evidence" onClick={() => setDialog("evidence")}>Upload evidence</Button>
            <Button data-testid="open-population" onClick={() => setDialog("population")}>Import population</Button>
            <Button data-testid="open-assessment" onClick={() => setDialog("assessment")}>Submit assessment</Button>
            <Button variant="primary" data-testid="open-run" onClick={() => setDialog("run")}>Run assurance</Button>
          </>
        }
      />
      <Tabs<TabId>
        tabs={[
          { id: "runs", label: "Runs", count: runs.data?.length },
          { id: "assessments", label: "Assessments", count: versions.data?.length },
          { id: "populations", label: "Populations", count: snapshots.data?.length },
          { id: "evidence", label: "Evidence", count: evidence.data?.length },
        ]}
        value={tab}
        onChange={setTab}
      />
      <Card className="mt-4">
        {tab === "runs" && (
          <>
            {runs.loading && <Loading rows={4} />}
            {runs.error && <ErrorPanel error={runs.error} onRetry={runs.reload} />}
            {runs.data && runs.data.length === 0 && <EmptyState title="No runs yet">Upload evidence, import both populations, submit an assessment, then run assurance.</EmptyState>}
            {runs.data && runs.data.length > 0 && (
              <Table testId="runs-table">
                <thead>
                  <tr>
                    <th className={th}>Run</th>
                    <th className={th}>Verdict (machine)</th>
                    <th className={th}>Review (human)</th>
                    <th className={th}>Tests</th>
                    <th className={th}>Started</th>
                  </tr>
                </thead>
                <tbody>
                  {runs.data.map((r) => (
                    <tr key={r.runId}>
                      <td className={td}>
                        <Link href={`/assurance/runs/${r.runId}`} className="font-medium text-indigo-700 hover:underline" data-testid="run-link">
                          {r.runId.slice(0, 8)}
                        </Link>
                      </td>
                      <td className={td}><VerdictBadge value={r.verdict} /></td>
                      <td className={td}><ReviewStateBadge value={r.reviewState} /></td>
                      <td className={`${td} text-xs text-slate-600`}>{r.registryVersion}</td>
                      <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(r.startedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </>
        )}
        {tab === "assessments" && (
          <>
            {versions.loading && <Loading rows={4} />}
            {versions.error && <ErrorPanel error={versions.error} onRetry={versions.reload} />}
            {versions.data && versions.data.length === 0 && <EmptyState title="No assessments submitted">{ASSERTED_MEANING}</EmptyState>}
            {versions.data && versions.data.length > 0 && (
              <Table testId="assessments-table">
                <thead>
                  <tr>
                    <th className={th}>Source reference</th>
                    <th className={th}>Version</th>
                    <th className={th}>Status</th>
                    <th className={th}>Producer’s conclusion</th>
                    <th className={th}>Claims and scope</th>
                    <th className={th}>As of</th>
                    <th className={th}><span className="sr-only">Open</span></th>
                  </tr>
                </thead>
                <tbody>
                  {versions.data.map((v) => (
                    <tr key={v.versionId}>
                      <td className={td}>{v.sourceRef}</td>
                      <td className={td}>v{v.versionNo}</td>
                      <td className={td}>
                        <Badge tone="amber" title={v.assuranceStatus} testId="asserted-badge">Asserted · not verified</Badge>
                      </td>
                      <td className={td}>{v.conclusion.toLowerCase()}</td>
                      <td className={td} data-testid="claims-and-scope">
                        {v.claimCount} claims
                        <span className="block text-xs text-slate-600">
                          {v.controlFamily === "USER_ACCESS_RECERTIFICATION"
                            ? `${v.declaredCount} accounts declared in scope`
                            : `${v.accountCount} privileged account${v.accountCount === 1 ? "" : "s"} reviewed`}
                        </span>
                      </td>
                      <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(v.asOf)}</td>
                      <td className={td}><Button small onClick={() => setViewAssessment(v.versionId)} data-testid={`view-assessment-${v.sourceRef}`} aria-label={`View the claims of ${v.sourceRef}`}>View claims</Button></td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </>
        )}
        {tab === "populations" && (
          <>
            {snapshots.loading && <Loading rows={4} />}
            {snapshots.error && <ErrorPanel error={snapshots.error} onRetry={snapshots.reload} />}
            {snapshots.data && snapshots.data.length === 0 && <EmptyState title="No populations imported">Import the HR and identity exports (CSV).</EmptyState>}
            {snapshots.data && snapshots.data.length > 0 && (
              <Table testId="snapshots-table">
                <thead>
                  <tr>
                    <th className={th}>Kind</th>
                    <th className={th}>As of</th>
                    <th className={th}>Rows</th>
                    <th className={th}>Validation</th>
                    <th className={th}>Imported</th>
                  </tr>
                </thead>
                <tbody>
                  {snapshots.data.map((s) => (
                    <tr key={s.snapshotId}>
                      <td className={td}>{s.kind}</td>
                      <td className={`${td} whitespace-nowrap`}>{fmtDateTime(s.asOf)}</td>
                      <td className={td}>{s.rowsAccepted} accepted of {s.rowsTotal}</td>
                      <td className={td}>
                        {s.usableForAssurance ? <Badge tone="green">Usable</Badge> : <Badge tone="red" title="Rejected or conflicting rows may hide records">Not usable: {s.blockingIssues} blocking issue(s)</Badge>}
                      </td>
                      <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(s.ingestedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </>
        )}
        {tab === "evidence" && (
          <>
            {evidence.loading && <Loading rows={4} />}
            {evidence.error && <ErrorPanel error={evidence.error} onRetry={evidence.reload} />}
            {evidence.data && evidence.data.length === 0 && <EmptyState title="No evidence stored">Evidence is hashed, encrypted and immutable once stored.</EmptyState>}
            {evidence.data && evidence.data.length > 0 && (
              <Table testId="evidence-table">
                <thead>
                  <tr>
                    <th className={th}>Reference</th>
                    <th className={th}>Purpose</th>
                    <th className={th}>SHA-256</th>
                    <th className={th}>State</th>
                    <th className={th}>Retained until</th>
                    <th className={th}><span className="sr-only">Open</span></th>
                  </tr>
                </thead>
                <tbody>
                  {evidence.data.map((e) => (
                    <tr key={e.evidenceId}>
                      <td className={td}>{e.logicalRef} <span className="text-xs text-slate-500">v{e.version}</span></td>
                      <td className={td}>{e.purpose.toLowerCase().replace(/_/g, " ")}</td>
                      <td className={td}><Hash value={e.sha256} /></td>
                      <td className={td}>
                        {e.state === "DELETED" ? <Badge tone="slate">Deleted (existence recorded)</Badge> : <Badge tone={e.lastIntegrity === "TAMPERED" || e.lastIntegrity === "UNREADABLE" ? "red" : "green"}>{e.lastIntegrity ? e.lastIntegrity.toLowerCase() : "stored"}</Badge>}
                        {e.legalHold && <Badge tone="amber">Legal hold</Badge>}
                      </td>
                      <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(e.retainUntil)}</td>
                      <td className={td}>
                        {e.state !== "DELETED" && (
                          <Button small onClick={() => setViewEvidence(e.evidenceId)} data-testid={`view-evidence-${e.logicalRef}-v${e.version}`} aria-label={`View content of ${e.logicalRef} version ${e.version}`}>View content</Button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </>
        )}
      </Card>
      <p className="mt-4 text-xs text-slate-500">{ASSERTED_MEANING}</p>
      <EvidenceViewer evidenceId={viewEvidence} onClose={() => setViewEvidence(null)} />
      <AssessmentViewer versionId={viewAssessment} onClose={() => setViewAssessment(null)} onOpenEvidence={(id) => { setViewAssessment(null); setViewEvidence(id); }} />

      <EvidenceDialog open={dialog === "evidence"} onClose={() => setDialog(null)} onDone={refresh} />
      <PopulationDialog open={dialog === "population"} onClose={() => setDialog(null)} onDone={refresh} />
      <AssessmentDialog open={dialog === "assessment"} onClose={() => setDialog(null)} onDone={refresh} />
      <RunDialog open={dialog === "run"} onClose={() => setDialog(null)} versions={versions.data ?? []} snapshots={snapshots.data ?? []} />
    </>
  );
}

// ------------------------------------------------------------------------------------ dialogs

type DialogProps = { open: boolean; onClose: () => void; onDone: () => void };

function EvidenceDialog({ open, onClose, onDone }: DialogProps) {
  const m = useMutation();
  const [ref, setRef] = useState("");
  const [purpose] = useState("ASSESSMENT_EVIDENCE");
  const [sensitivity, setSensitivity] = useState("MEDIUM");
  const [source, setSource] = useState("");
  const [file, setFile] = useState<File | null>(null);
  return (
    <Dialog open={open} title="Upload evidence" onClose={onClose}>
      <form
        className="space-y-4"
        onSubmit={async (e) => {
          e.preventDefault();
          if (!file) return;
          const r = await m.run(async () =>
            api("/assurance/evidence", {
              method: "POST",
              body: { logicalRef: ref, purpose, sourceSystem: source, contentType: file.type === "text/csv" ? "text/csv" : file.type === "application/json" ? "application/json" : "text/plain", sensitivity, contentBase64: await fileToBase64(file) },
            }),
          "Evidence stored, hashed and sealed");
          if (r) {
            onDone();
            onClose();
          }
        }}
      >
        <Field label="Reference" htmlFor="ev-ref" required hint="Cited by assessments (evidenceRefs)."><Input id="ev-ref" value={ref} onChange={(e) => setRef(e.target.value)} required maxLength={200} /></Field>
        <Field label="Source system" htmlFor="ev-src" required hint="Lower-case key, e.g. synthetic-grc"><Input id="ev-src" value={source} onChange={(e) => setSource(e.target.value)} required pattern="[a-z0-9][a-z0-9._:\-]{0,127}" /></Field>
        <Field label="Sensitivity" htmlFor="ev-sens">
          <Select id="ev-sens" value={sensitivity} onChange={(e) => setSensitivity(e.target.value)}>
            {["LOW", "MEDIUM", "HIGH", "RESTRICTED"].map((s) => <option key={s}>{s}</option>)}
          </Select>
        </Field>
        <Field label="File (text, CSV or JSON, up to 5 MB)" htmlFor="ev-file" required><Input id="ev-file" type="file" onChange={(e) => setFile(e.target.files?.[0] ?? null)} required /></Field>
        <FormError error={m.error} />
        <Button type="submit" variant="primary" busy={m.busy} data-testid="submit-evidence">Store evidence</Button>
      </form>
    </Dialog>
  );
}

function PopulationDialog({ open, onClose, onDone }: DialogProps) {
  const m = useMutation();
  const [kind, setKind] = useState("HR");
  const [ref, setRef] = useState("");
  const [source, setSource] = useState("");
  const [asOf, setAsOf] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [result, setResult] = useState<Snapshot | null>(null);
  return (
    <Dialog open={open} title="Import a population (CSV)" onClose={() => { setResult(null); onClose(); }} wide>
      <form
        className="space-y-4"
        onSubmit={async (e) => {
          e.preventDefault();
          if (!file) return;
          const r = await m.run(async () =>
            api<Snapshot>("/assurance/snapshots", {
              method: "POST",
              body: { kind, logicalRef: ref, sourceSystem: source, asOf: new Date(asOf).toISOString(), contentBase64: await fileToBase64(file) },
            }),
          "Population imported");
          if (r) {
            setResult(r);
            onDone();
          }
        }}
      >
        <div className="grid grid-cols-2 gap-4">
          <Field label="Kind" htmlFor="pop-kind"><Select id="pop-kind" value={kind} onChange={(e) => setKind(e.target.value)}><option value="HR">HR export</option><option value="IDENTITY">Identity export</option><option value="REVIEW_DECISION">Reviewer decisions (recertification)</option></Select></Field>
          <Field label="Data as of" htmlFor="pop-asof" required><Input id="pop-asof" type="date" value={asOf} onChange={(e) => setAsOf(e.target.value)} required /></Field>
          <Field label="Reference" htmlFor="pop-ref" required><Input id="pop-ref" value={ref} onChange={(e) => setRef(e.target.value)} required maxLength={200} /></Field>
          <Field label="Source system" htmlFor="pop-src" required><Input id="pop-src" value={source} onChange={(e) => setSource(e.target.value)} required pattern="[a-z0-9][a-z0-9._:\-]{0,127}" /></Field>
        </div>
        <Field label="CSV file" htmlFor="pop-file" required hint={kind === "HR" ? "employee_id, employment_status, start_date, end_date, source_record_id" : kind === "REVIEW_DECISION" ? "campaign_ref, provider, account_id, reviewer_ref, decision (CERTIFY/REVOKE/MODIFY), decided_at, source_record_id" : "provider, account_id, employee_ref, account_status, privileged, role, source_record_id"}>
          <Input id="pop-file" type="file" accept=".csv,text/csv" onChange={(e) => setFile(e.target.files?.[0] ?? null)} required />
        </Field>
        <FormError error={m.error} />
        <Button type="submit" variant="primary" busy={m.busy} data-testid="submit-population">Import</Button>
      </form>
      {result && (
        <div className="mt-5" data-testid="import-result">
          <p className="text-sm">
            {result.rowsAccepted} of {result.rowsTotal} rows accepted. {result.usableForAssurance ? <Badge tone="green">Usable</Badge> : <Badge tone="red">Not usable for assurance</Badge>}
          </p>
          {result.issues.length > 0 && (
            <div className="mt-3 max-h-64 overflow-y-auto">
              <Table testId="import-issues">
                <thead><tr><th className={th}>Row</th><th className={th}>Problem</th><th className={th}>Detail</th></tr></thead>
                <tbody>
                  {result.issues.map((i, n) => (
                    <tr key={n}>
                      <td className={td}>{i.row ?? "file"}</td>
                      <td className={td}><Badge tone={i.blocking ? "red" : "slate"}>{i.code.toLowerCase().replace(/_/g, " ")}</Badge></td>
                      <td className={`${td} text-xs`}>{i.detail}</td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            </div>
          )}
        </div>
      )}
    </Dialog>
  );
}

const EXAMPLE = `{
  "schemaVersion": "1",
  "controlFamily": "PRIVILEGED_ACCESS_REVIEW",
  "sourceSystem": "synthetic-grc",
  "sourceRef": "ASM-2026-Q3",
  "controlRef": "PAR-QUARTERLY",
  "asOf": "2026-09-30T00:00:00Z",
  "conclusion": "PASSED",
  "producedBy": { "kind": "HUMAN", "name": "IT Security" },
  "declaredPrivilegedAccountCount": 2,
  "claims": [
    { "key": "c1", "type": "NO_TERMINATED_HOLDERS", "statement": "No leaver holds privileged access" }
  ],
  "reviewedAccounts": [
    { "provider": "aws", "accountId": "root-e100", "outcome": "RETAINED" }
  ],
  "evidenceRefs": ["review-signoff"]
}`;

function AssessmentDialog({ open, onClose, onDone }: DialogProps) {
  const m = useMutation();
  const [text, setText] = useState(EXAMPLE);
  return (
    <Dialog open={open} title="Submit an assessment" onClose={onClose} wide>
      <form
        className="space-y-4"
        onSubmit={async (e) => {
          e.preventDefault();
          let body: unknown;
          try {
            body = JSON.parse(text);
          } catch {
            await m.run(async () => { throw new Error("The text is not valid JSON"); });
            return;
          }
          const r = await m.run(() => api("/assurance/assessments", { method: "POST", body }), "Assessment stored as an immutable version (claims asserted, not verified)");
          if (r) {
            onDone();
            onClose();
          }
        }}
      >
        <p className="text-xs text-slate-600">Structured JSON, schema version 1. Nothing is assumed: a missing field is an error. Every claim is recorded as asserted.</p>
        <Textarea value={text} onChange={(e) => setText(e.target.value)} rows={18} className="font-mono text-xs" aria-label="Assessment JSON" data-testid="assessment-json" />
        <FormError error={m.error} />
        <Button type="submit" variant="primary" busy={m.busy} data-testid="submit-assessment">Submit</Button>
      </form>
    </Dialog>
  );
}

function RunDialog({ open, onClose, versions, snapshots }: { open: boolean; onClose: () => void; versions: Version[]; snapshots: Snapshot[] }) {
  const m = useMutation();
  const router = useRouter();
  const [version, setVersion] = useState("");
  const [hr, setHr] = useState("");
  const [idn, setIdn] = useState("");
  const [dec, setDec] = useState("");
  const hrs = snapshots.filter((s) => s.kind === "HR");
  const ids = snapshots.filter((s) => s.kind === "IDENTITY");
  const decs = snapshots.filter((s) => s.kind === "REVIEW_DECISION");
  const needsDecisions = versions.find((v) => v.versionId === version)?.controlFamily === "USER_ACCESS_RECERTIFICATION";
  return (
    <Dialog open={open} title="Run assurance" onClose={onClose}>
      <form
        className="space-y-4"
        onSubmit={async (e) => {
          e.preventDefault();
          const r = await m.run(() => api<{ run: { runId: string } }>("/assurance/runs", { method: "POST", body: { versionId: version, hrSnapshotId: hr, identitySnapshotId: idn, ...(needsDecisions ? { decisionSnapshotId: dec } : {}) } }), "Run completed");
          if (r) router.push(`/assurance/runs/${r.run.runId}`);
        }}
      >
        <Field label="Assessment version" htmlFor="run-version" required>
          <Select id="run-version" value={version} onChange={(e) => setVersion(e.target.value)} required>
            <option value="">Select…</option>
            {versions.map((v) => <option key={v.versionId} value={v.versionId}>{v.sourceRef} v{v.versionNo}</option>)}
          </Select>
        </Field>
        <Field label="HR population" htmlFor="run-hr" required>
          <Select id="run-hr" value={hr} onChange={(e) => setHr(e.target.value)} required>
            <option value="">Select…</option>
            {hrs.map((s) => <option key={s.snapshotId} value={s.snapshotId}>{fmtDateTime(s.asOf)} · {s.rowsAccepted} rows{s.usableForAssurance ? "" : " (not usable)"}</option>)}
          </Select>
        </Field>
        <Field label="Identity population" htmlFor="run-id" required>
          <Select id="run-id" value={idn} onChange={(e) => setIdn(e.target.value)} required>
            <option value="">Select…</option>
            {ids.map((s) => <option key={s.snapshotId} value={s.snapshotId}>{fmtDateTime(s.asOf)} · {s.rowsAccepted} rows{s.usableForAssurance ? "" : " (not usable)"}</option>)}
          </Select>
        </Field>
        {needsDecisions && (
          <Field label="Reviewer decisions" htmlFor="run-dec" required hint="This assessment is a user access recertification: its reviewer decisions are tested too.">
            <Select id="run-dec" value={dec} onChange={(e) => setDec(e.target.value)} required data-testid="run-decisions">
              <option value="">Select…</option>
              {decs.map((s) => <option key={s.snapshotId} value={s.snapshotId}>{fmtDateTime(s.asOf)} · {s.rowsAccepted} rows{s.usableForAssurance ? "" : " (not usable)"}</option>)}
            </Select>
          </Field>
        )}
        <FormError error={m.error} />
        <Button type="submit" variant="primary" busy={m.busy} data-testid="submit-run">Run tests</Button>
      </form>
    </Dialog>
  );
}
