"use client";

import { useState } from "react";
import { BadgeCheck } from "lucide-react";
import { PageHeader, Card, CardHeader, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Button, Field, Input, Select, FormError, Hash } from "@/components/ui";
import { VerificationBadge, VerifyButton, SIGNATURE_MEANING, type Verification } from "@/components/trust";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";

type Summary = { signedRecords: Record<string, number>; signableRecordTypes: string[]; decisionRecords: number; meaning: string };
type Sig = { recordType: string; recordId: string; kid: string; digest: string; signedAt: string };
type Key = { kid: string; algorithm: string; backend: string; status?: string; reason?: string; createdAt: string; statusAt?: string; publicKeyPem: string };

export default function VerificationPage() {
  const summary = useApi<Summary>("/trust/summary");
  const [type, setType] = useState("");
  const sigs = useApi<Sig[]>(`/trust/signatures?limit=100${type ? `&recordType=${type}` : ""}`);
  const keys = useApi<Key[]>("/trust/public-keys");
  const verify = useMutation();
  const [form, setForm] = useState({ recordType: "investigation.approval", recordId: "" });
  const [result, setResult] = useState<Verification | null>(null);
  return (
    <>
      <PageHeader title="Cryptographic verification" subtitle={SIGNATURE_MEANING} />
      <div className="grid gap-6 lg:grid-cols-3">
        <Card className="lg:col-span-2">
          <CardHeader title="Signed records" subtitle="Signed with ECDSA P-256 over a canonical form, as soon as they are written." />
          {summary.loading && <Loading rows={2} />}
          {summary.error && <ErrorPanel error={summary.error} onRetry={summary.reload} />}
          {summary.data && (
            <div className="flex flex-wrap gap-2 p-5" data-testid="signed-summary">
              {Object.entries(summary.data.signedRecords).length === 0 && <span className="text-sm text-slate-500">Nothing signed yet.</span>}
              {Object.entries(summary.data.signedRecords).map(([t, n]) => (
                <button key={t} onClick={() => setType(t === type ? "" : t)} className={`rounded-full px-3 py-1 text-xs ring-1 ${t === type ? "bg-indigo-600 text-white ring-indigo-600" : "bg-white text-slate-700 ring-slate-300"}`}>
                  {label(t.split(".")[1])} · {n}
                </button>
              ))}
            </div>
          )}
          {sigs.error && <ErrorPanel error={sigs.error} onRetry={sigs.reload} />}
          {sigs.data && sigs.data.length === 0 && <EmptyState title="No signatures in this view" />}
          {sigs.data && sigs.data.length > 0 && (
            <Table testId="signatures-table">
              <thead>
                <tr>
                  <th className={th}>Record</th>
                  <th className={th}>Fingerprint</th>
                  <th className={th}>Key</th>
                  <th className={th}>Signed</th>
                  <th className={th}></th>
                </tr>
              </thead>
              <tbody>
                {sigs.data.map((s) => (
                  <tr key={`${s.recordType}:${s.recordId}`}>
                    <td className={td}>
                      <div className="text-sm text-slate-800">{label(s.recordType.split(".")[1])}</div>
                      <div className="font-mono text-xs text-slate-500">{s.recordId}</div>
                    </td>
                    <td className={td}>
                      <Hash value={s.digest} />
                    </td>
                    <td className={`${td} text-xs text-slate-600`}>{s.kid}</td>
                    <td className={`${td} whitespace-nowrap text-slate-600`}>{fmtDateTime(s.signedAt)}</td>
                    <td className={td}>
                      <VerifyButton recordType={s.recordType} recordId={s.recordId} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </Table>
          )}
        </Card>
        <div className="space-y-6">
          <Card>
            <CardHeader title="Verify a record" />
            <form
              className="space-y-3 p-5"
              onSubmit={async (e) => {
                e.preventDefault();
                const r = await verify.run(() => api<Verification>("/trust/verify", { method: "POST", body: form }));
                if (r) setResult(r);
              }}
            >
              <Field label="Record type" htmlFor="rt">
                <Select id="rt" value={form.recordType} onChange={(e) => setForm({ ...form, recordType: e.target.value })}>
                  {(summary.data?.signableRecordTypes ?? ["investigation.approval"]).map((t) => (
                    <option key={t} value={t}>
                      {t}
                    </option>
                  ))}
                </Select>
              </Field>
              <Field label="Record identifier" htmlFor="rid">
                <Input id="rid" required value={form.recordId} onChange={(e) => setForm({ ...form, recordId: e.target.value.trim() })} data-testid="verify-id" />
              </Field>
              <Button variant="primary" busy={verify.busy}>
                <BadgeCheck className="h-4 w-4" /> Verify
              </Button>
              <FormError error={verify.error} />
              {result && (
                <div className="space-y-1 rounded-lg bg-slate-50 p-3 text-sm" data-testid="verify-result">
                  <VerificationBadge v={result} />
                  <p className="text-slate-700">{result.explanation}</p>
                  {result.kid && <p className="text-xs text-slate-500">Key {result.kid} ({result.keyStatus?.toLowerCase()})</p>}
                </div>
              )}
            </form>
          </Card>
          <Card>
            <CardHeader title="Signing keys" subtitle="Public keys; anyone may verify an exported signature with them." />
            {keys.error && <ErrorPanel error={keys.error} onRetry={keys.reload} />}
            <ul className="divide-y divide-slate-100" data-testid="signing-keys">
              {keys.data?.map((k) => (
                <li key={k.kid} className="px-5 py-3 text-sm">
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-mono text-xs">{k.kid}</span>
                    <Badge tone={k.status === "ACTIVE" ? "green" : k.status === "REVOKED" ? "red" : "slate"}>{label(k.status ?? "REGISTERED")}</Badge>
                  </div>
                  <div className="mt-1 text-xs text-slate-500">
                    {k.algorithm} · {k.backend === "AWS_KMS" ? "AWS KMS" : "local key store"} · since {fmtDateTime(k.createdAt)}
                    {k.reason ? ` · ${label(k.reason)}` : ""}
                  </div>
                </li>
              ))}
            </ul>
          </Card>
        </div>
      </div>
    </>
  );
}
