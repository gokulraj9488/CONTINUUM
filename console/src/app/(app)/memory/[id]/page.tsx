"use client";

import { useState } from "react";
import Link from "next/link";
import { useParams } from "next/navigation";
import { ArrowLeft, History } from "lucide-react";
import { EntityLabel, EntityLink } from "@/components/entities";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, Field, Input, KeyValue, Loading, PageHeader, Select, Table, td, th } from "@/components/ui";
import { fmtDateTime, label, localToIso, shortId } from "@/lib/format";
import { useApi } from "@/lib/hooks";
import type { EntityRecord, FactDetail, FactView, PointInTimeView, ResolvedEntry } from "@/lib/types";

type Mode = PointInTimeView["mode"];

const MODES: { id: Mode; text: string; help: string }[] = [
  { id: "CURRENT", text: "Now", help: "What is true now, as known now." },
  { id: "WORLD_AT", text: "As it was", help: "What was true at the chosen time, using everything known today (including corrections learned later)." },
  { id: "KNEW_AT", text: "As we knew it", help: "What the system believed at the chosen time about that time: what an auditor means by 'what did you know then'." },
];

function value(f: FactView): string {
  if (f.erased) return "[erased]";
  if (f.valueJson == null) return "—";
  try {
    const v = JSON.parse(f.valueJson) as unknown;
    return typeof v === "string" ? v : JSON.stringify(v);
  } catch {
    return f.valueJson;
  }
}

function Period({ f }: { f: FactView }) {
  return (
    <span className="text-xs text-slate-500">
      {f.validFrom ? fmtDateTime(f.validFrom) : "always"} → {f.validTo ? fmtDateTime(f.validTo) : "open"}
    </span>
  );
}

/** Provenance of one fact, loaded when the person opens it. */
function FactProvenance({ id }: { id: string }) {
  const d = useApi<FactDetail>(`/memory/facts/${id}`);
  if (d.error) return <ErrorPanel error={d.error} onRetry={d.reload} />;
  if (!d.data) return <Loading rows={2} />;
  const f = d.data.fact;
  return (
    <div className="grid gap-3 bg-slate-50 p-4 text-sm md:grid-cols-2" data-testid="fact-provenance">
      <div className="space-y-1.5">
        <KeyValue label="Fact">{shortId(f.factId)}</KeyValue>
        <KeyValue label="Basis">{label(f.basis)} · {label(f.confidence)}</KeyValue>
        <KeyValue label="Source">{f.sourceSystemKey ?? "recorded by a person"}{f.sourceRecordRef ? ` · ${f.sourceRecordRef}` : ""}</KeyValue>
        <KeyValue label="Recorded">{fmtDateTime(f.recordedAt)}{f.actorType ? ` by a ${label(f.actorType).toLowerCase()} actor` : ""}</KeyValue>
        <KeyValue label="Valid"><Period f={f} /></KeyValue>
      </div>
      <div className="space-y-1.5">
        <KeyValue label="Evidence">{d.data.evidenceIds.length ? d.data.evidenceIds.map(shortId).join(", ") : "none attached"}</KeyValue>
        <KeyValue label="Depends on">{d.data.dependsOn.length ? d.data.dependsOn.map(shortId).join(", ") : "nothing"}</KeyValue>
        <KeyValue label="Supersessions">
          {d.data.supersessions?.length
            ? d.data.supersessions.map((s) => (
                <div key={s.supersessionId}>
                  {s.supersededFactId === f.factId ? "superseded by " : "supersedes "}
                  {shortId(s.supersededFactId === f.factId ? s.supersedingFactId : s.supersededFactId)} · {label(s.reason)} · {fmtDateTime(s.recordedAt)}
                </div>
              ))
            : "none"}
        </KeyValue>
        <KeyValue label="Conflicts">
          {d.data.conflicts?.length ? d.data.conflicts.map((c) => <div key={c.conflictId}>{label(c.kind)} with {shortId(c.existingFactId === f.factId ? c.newFactId : c.existingFactId)}</div>) : "none"}
        </KeyValue>
      </div>
    </div>
  );
}

function FactRow({ f, entry, open, onToggle }: { f: FactView; entry?: ResolvedEntry; open: boolean; onToggle: () => void }) {
  return (
    <>
      <tr className="cursor-pointer hover:bg-slate-50" onClick={onToggle} data-testid="memory-fact">
        <td className={td}>
          <span className="font-medium">{label(f.predicate)}</span>
        </td>
        <td className={td}>{f.objectEntityId ? <EntityLink id={f.objectEntityId} /> : <span className="break-all">{value(f)}</span>}</td>
        <td className={td}>
          <Period f={f} />
        </td>
        <td className={td}>
          <Badge tone={f.basis === "OBSERVED" ? "blue" : f.basis === "ASSERTED" ? "slate" : "amber"}>{label(f.basis)}</Badge>
        </td>
        <td className={td}>{f.sourceSystemKey ?? "person"}</td>
        <td className={td}>
          {entry?.status === "DISPUTED" ? (
            <Badge tone="red" title={`${entry.competing.length} competing facts`}>Disputed</Badge>
          ) : entry && entry.corroborating.length > 0 ? (
            <Badge tone="green">Corroborated ×{entry.corroborating.length}</Badge>
          ) : null}
        </td>
      </tr>
      {open && (
        <tr>
          <td colSpan={6} className="p-0">
            <FactProvenance id={f.factId} />
          </td>
        </tr>
      )}
    </>
  );
}

function FactTable({ rows, testId }: { rows: { f: FactView; entry?: ResolvedEntry }[]; testId: string }) {
  const [open, setOpen] = useState<string | null>(null);
  return (
    <Table testId={testId}>
      <thead>
        <tr>
          <th className={th}>Predicate</th>
          <th className={th}>Value or related entity</th>
          <th className={th}>Valid</th>
          <th className={th}>Basis</th>
          <th className={th}>Source</th>
          <th className={th}>Status</th>
        </tr>
      </thead>
      <tbody>
        {rows.map(({ f, entry }) => (
          <FactRow key={f.factId} f={f} entry={entry} open={open === f.factId} onToggle={() => setOpen(open === f.factId ? null : f.factId)} />
        ))}
      </tbody>
    </Table>
  );
}

export default function MemoryEntityPage() {
  const { id } = useParams<{ id: string }>();
  const [mode, setMode] = useState<Mode>("CURRENT");
  const [at, setAt] = useState("");
  const [direction, setDirection] = useState<"OUTGOING" | "INCOMING">("OUTGOING");
  const [applied, setApplied] = useState<{ mode: Mode; at: string }>({ mode: "CURRENT", at: "" });

  const entity = useApi<EntityRecord>(`/memory/entities/${id}`);
  const q = new URLSearchParams({ mode: applied.mode, direction });
  if (applied.mode !== "CURRENT" && applied.at) {
    const iso = localToIso(applied.at);
    q.set("validAt", iso);
    q.set("knownAt", iso);
  }
  const view = useApi<PointInTimeView>(applied.mode !== "CURRENT" && !applied.at ? null : `/memory/entities/${id}/facts?${q.toString()}`);

  const rows = (view.data?.entries ?? []).flatMap((e) => {
    const shown = e.effective ? [e.effective] : e.competing;
    return shown.map((f) => ({ f, entry: e }));
  });

  return (
    <div>
      <Link href="/memory" className="mb-3 inline-flex items-center gap-1 text-sm text-slate-500 hover:text-slate-700">
        <ArrowLeft className="h-4 w-4" /> Organisational memory
      </Link>
      <PageHeader
        title={<EntityLabel id={id} />}
        subtitle={entity.data ? `${label(entity.data.type)} · first recorded ${fmtDateTime(entity.data.createdAt)}` : "Entity"}
      />
      {entity.error && <ErrorPanel error={entity.error} onRetry={entity.reload} />}

      <Card className="mb-4">
        <CardHeader title="Point in time" subtitle="Memory is bitemporal: when something was true and when the system learned it are kept apart, and nothing is overwritten." />
        <div className="flex flex-wrap items-end gap-3 p-5">
          <Field label="View" htmlFor="pit-mode">
            <Select id="pit-mode" value={mode} onChange={(e) => setMode(e.target.value as Mode)} data-testid="pit-mode">
              {MODES.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.text}
                </option>
              ))}
            </Select>
          </Field>
          {mode !== "CURRENT" && (
            <Field label="At" htmlFor="pit-at">
              <Input id="pit-at" type="datetime-local" value={at} onChange={(e) => setAt(e.target.value)} data-testid="pit-at" />
            </Field>
          )}
          <Field label="Relationships" htmlFor="pit-dir">
            <Select id="pit-dir" value={direction} onChange={(e) => setDirection(e.target.value as "OUTGOING" | "INCOMING")}>
              <option value="OUTGOING">From this entity</option>
              <option value="INCOMING">To this entity</option>
            </Select>
          </Field>
          <Button variant="primary" disabled={mode !== "CURRENT" && !at} onClick={() => setApplied({ mode, at })} data-testid="pit-apply">
            <History className="h-4 w-4" /> Show
          </Button>
          <p className="basis-full text-xs text-slate-500">{MODES.find((m) => m.id === mode)?.help}</p>
        </div>
      </Card>

      <Card className="mb-4">
        <CardHeader
          title={applied.mode === "CURRENT" ? "Facts now" : `Facts ${applied.mode === "KNEW_AT" ? "as known" : "as true"} at ${fmtDateTime(localToIso(applied.at))}`}
          subtitle="Open a fact to see where it came from, what supersedes it and what depends on it."
        />
        {view.error ? (
          <ErrorPanel error={view.error} onRetry={view.reload} />
        ) : !view.data ? (
          <Loading rows={4} />
        ) : rows.length === 0 ? (
          <EmptyState title="No facts at this point in time">{direction === "INCOMING" ? "Nothing refers to this entity then." : "Nothing was recorded about this entity then."}</EmptyState>
        ) : (
          <FactTable rows={rows} testId="memory-facts" />
        )}
      </Card>

      {view.data && view.data.supersededFacts.length > 0 && (
        <Card className="mb-4">
          <CardHeader title="Superseded" subtitle="Facts replaced by later information. They stay in memory; conclusions that relied on them are flagged as potentially outdated." />
          <FactTable rows={view.data.supersededFacts.map((f) => ({ f }))} testId="memory-superseded" />
        </Card>
      )}
      {view.data && view.data.learnedLaterFacts.length > 0 && (
        <Card className="mb-4">
          <CardHeader title="Learned later" subtitle="True at the chosen time, but recorded only afterwards: not part of what the system knew then." />
          <FactTable rows={view.data.learnedLaterFacts.map((f) => ({ f }))} testId="memory-learned-later" />
        </Card>
      )}
    </div>
  );
}
