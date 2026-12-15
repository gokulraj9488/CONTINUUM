"use client";

import { useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { EntityLink } from "@/components/entities";
import { GrcImport } from "@/components/memory/grc-import";
import { Button, Card, CardHeader, EmptyState, ErrorPanel, Field, Input, Loading, PageHeader, PriorityBadge, Table, td, th } from "@/components/ui";
import { fmtDateTime, isUuid, label } from "@/lib/format";
import { useApi } from "@/lib/hooks";
import type { FindingSummary } from "@/lib/types";

/**
 * Entry point to organisational memory. The API has no entity search, so the list shows what the
 * organisation's findings are about (real records, newest first); any entity can also be opened by
 * its identifier. Each entity page shows its facts now, as they were, or as they were known.
 */
export default function MemoryPage() {
  const router = useRouter();
  const [ref, setRef] = useState("");
  const findings = useApi<FindingSummary[]>("/intelligence/findings?limit=200");

  const subjects = new Map<string, FindingSummary[]>();
  for (const f of findings.data ?? []) {
    subjects.set(f.rootEntityId, [...(subjects.get(f.rootEntityId) ?? []), f]);
  }

  return (
    <div>
      <PageHeader
        title="Organisational memory"
        subtitle="People, accounts, assets, controls, obligations and risks, with every fact's source, validity period and history. Nothing is overwritten: corrections supersede earlier facts and both stay readable."
      />
      <Card className="mb-4">
        <CardHeader title="Open an entity" subtitle="Paste an entity identifier, for example from a finding, a trace or the audit history." />
        <form
          className="flex flex-wrap items-end gap-3 p-5"
          onSubmit={(e) => {
            e.preventDefault();
            if (isUuid(ref.trim())) router.push(`/memory/${ref.trim()}`);
          }}
        >
          <Field label="Entity identifier" htmlFor="entity-ref">
            <Input id="entity-ref" value={ref} onChange={(e) => setRef(e.target.value)} placeholder="00000000-0000-0000-0000-000000000000" className="w-96 font-mono" />
          </Field>
          <Button type="submit" variant="primary" disabled={!isUuid(ref.trim())}>
            Open
          </Button>
        </form>
      </Card>
      <GrcImport />
      <Card>
        <CardHeader title="Entities with findings" subtitle="The subjects of this organisation's findings, newest first." />
        {findings.error ? (
          <ErrorPanel error={findings.error} onRetry={findings.reload} />
        ) : !findings.data ? (
          <Loading rows={4} />
        ) : subjects.size === 0 ? (
          <EmptyState title="No findings yet">When the rule engine records a finding, its subject appears here.</EmptyState>
        ) : (
          <Table testId="memory-subjects">
            <thead>
              <tr>
                <th className={th}>Entity</th>
                <th className={th}>Findings</th>
                <th className={th}>Highest severity</th>
                <th className={th}>Latest</th>
              </tr>
            </thead>
            <tbody>
              {[...subjects.entries()].map(([id, fs]) => {
                const latest = fs.reduce((a, b) => (a.createdAt > b.createdAt ? a : b));
                const order = ["CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO"];
                const top = fs.map((f) => f.severity).sort((a, b) => order.indexOf(a) - order.indexOf(b))[0];
                return (
                  <tr key={id}>
                    <td className={td}>
                      <EntityLink id={id} />
                    </td>
                    <td className={td}>
                      {fs.map((f) => (
                        <Link key={f.findingId} href={`/findings/${f.findingId}`} className="mr-2 text-indigo-700 hover:underline">
                          {f.ruleKey}
                        </Link>
                      ))}
                    </td>
                    <td className={td}>
                      <PriorityBadge value={top} />
                    </td>
                    <td className={td}>
                      {fmtDateTime(latest.createdAt)} <span className="text-slate-500">· {label(latest.assessment)}</span>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </Table>
        )}
      </Card>
    </div>
  );
}
