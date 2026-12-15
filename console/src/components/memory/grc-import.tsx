"use client";

import { useState } from "react";
import Link from "next/link";
import { Upload } from "lucide-react";
import { Badge, Button, Card, CardHeader, Field, FormError, Hash, Select, Table, td, th } from "@/components/ui";
import { api } from "@/lib/api";
import { label } from "@/lib/format";
import { useMutation } from "@/lib/hooks";

type ImportResult = {
  fileName: string;
  sha256: string;
  dryRun: boolean;
  evidenceId?: string | null;
  records: number;
  entitiesCreated: number;
  entitiesExisting: number;
  factsRecorded: number;
  factsUnchanged: number;
  items: { ref: string; type: string; entityId: string; existed: boolean; attributes: number; relationships: number }[];
};

const MAX_CHARS = 512 * 1024;

const EXAMPLE = `ref,type,identifier,title,description,satisfies,implements,mitigates
OBL-1,OBLIGATION,ISO27001-A.5.18,,,,,
POL-1,POLICY,,Access control policy,,OBL-1,,
CTL-1,CONTROL,AC-02,,Leavers' accounts are disabled within one day,,POL-1,RSK-1
RSK-1,RISK,,Unauthorised access by former staff,,,,`;

/**
 * FR-M-12: import obligations, policies, controls and risks from a CSV or JSON file. Every value is
 * recorded as an asserted fact by the person importing, citing the file (recorded as evidence by its name and
 * SHA-256) and the row. "Check" validates the whole file without writing anything.
 */
export function GrcImport() {
  const [fileName, setFileName] = useState("");
  const [content, setContent] = useState("");
  const [format, setFormat] = useState("CSV");
  const [tooLarge, setTooLarge] = useState(false);
  const [result, setResult] = useState<ImportResult | null>(null);
  const m = useMutation();

  async function choose(file: File | undefined) {
    setResult(null);
    if (!file) return;
    setFileName(file.name.replace(/[^A-Za-z0-9 ._()-]/g, "_").replace(/^[^A-Za-z0-9]+/, "").slice(0, 200) || "import.csv");
    setFormat(file.name.toLowerCase().endsWith(".json") ? "JSON" : "CSV");
    const text = await file.text();
    setTooLarge(text.length > MAX_CHARS);
    setContent(text);
  }

  async function send(dryRun: boolean) {
    const r = await m.run(() => api<ImportResult>("/memory/imports", { method: "POST", body: { fileName, format, content, dryRun } }), dryRun ? "The file is valid" : "File imported");
    if (r) setResult(r);
  }

  return (
    <Card className="mb-4">
      <CardHeader
        title="Import obligations, policies, controls and risks"
        subtitle="From a CSV or JSON file. Each value becomes an asserted fact by you, citing the file and its row; the file is kept as evidence, encrypted, with its name and SHA-256, and can be downloaded from Recorded evidence by people allowed to read evidence content. Importing the same file again changes nothing."
      />
      <div className="space-y-4 p-5">
        <div className="flex flex-wrap items-end gap-3">
          <Field label="File" htmlFor="grc-file">
            <input id="grc-file" data-testid="grc-file" type="file" accept=".csv,.json,text/csv,application/json" onChange={(e) => void choose(e.target.files?.[0])} className="text-sm" />
          </Field>
          <Field label="Format" htmlFor="grc-format">
            <Select id="grc-format" data-testid="grc-format" value={format} onChange={(e) => setFormat(e.target.value)} className="w-28">
              <option value="CSV">CSV</option>
              <option value="JSON">JSON</option>
            </Select>
          </Field>
          <Button data-testid="grc-check" disabled={!content || tooLarge} busy={m.busy} onClick={() => send(true)}>
            Check the file
          </Button>
          <Button variant="primary" data-testid="grc-import" disabled={!content || tooLarge} busy={m.busy} onClick={() => send(false)}>
            <Upload className="h-4 w-4" /> Import
          </Button>
        </div>
        {tooLarge && <p className="text-sm text-red-700">The file is larger than 512 KB; split it into smaller files.</p>}
        <details className="text-xs text-slate-600">
          <summary className="cursor-pointer">File layout</summary>
          <p className="mt-2">
            CSV: a header row with <code>ref</code> and <code>type</code> (OBLIGATION, POLICY, CONTROL or RISK), then attribute columns named as in memory (for example <code>identifier</code>, <code>title</code>, <code>description</code>, <code>status</code>), and relationship columns <code>satisfies</code> (policy → obligation), <code>implements</code> (control → policy) and <code>mitigates</code> (control → risk) holding refs separated by &quot;;&quot;.
            JSON: <code>{`{"records":[{"ref","type","attributes":{…},"relationships":{"implements":[…]}}]}`}</code>.
          </p>
          <pre className="mt-2 overflow-x-auto rounded bg-slate-50 p-2 font-mono">{EXAMPLE}</pre>
        </details>
        <FormError error={m.error} />
        {result && (
          <div data-testid="grc-result" className="space-y-3">
            <div className="flex flex-wrap items-center gap-2 text-sm">
              <Badge tone={result.dryRun ? "blue" : "green"}>{result.dryRun ? "Checked, nothing written" : "Imported"}</Badge>
              {result.records} records · {result.entitiesCreated} new · {result.entitiesExisting} already in memory
              {!result.dryRun && (
                <>
                  {" "}
                  · {result.factsRecorded} facts recorded · {result.factsUnchanged} unchanged
                </>
              )}
            </div>
            <div className="flex items-center gap-2 text-xs text-slate-600">
              File SHA-256: <Hash value={result.sha256} />
            </div>
            <Table testId="grc-items">
              <thead>
                <tr>
                  <th className={th}>Ref</th>
                  <th className={th}>Type</th>
                  <th className={th}>Values</th>
                  <th className={th}>In memory</th>
                </tr>
              </thead>
              <tbody>
                {result.items.map((i) => (
                  <tr key={i.ref}>
                    <td className={td}>{i.ref}</td>
                    <td className={td}>{label(i.type)}</td>
                    <td className={td}>
                      {i.attributes} attribute{i.attributes === 1 ? "" : "s"}, {i.relationships} relationship{i.relationships === 1 ? "" : "s"}
                    </td>
                    <td className={td}>
                      {result.dryRun && !i.existed ? (
                        <span className="text-slate-500">would be created</span>
                      ) : (
                        <Link href={`/memory/${i.entityId}`} className="text-indigo-700 hover:underline">
                          Open
                        </Link>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </div>
        )}
      </div>
    </Card>
  );
}
