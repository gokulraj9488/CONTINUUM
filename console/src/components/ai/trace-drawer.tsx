"use client";

import { useState } from "react";
import { Badge, Dialog, ErrorPanel, Hash, JsonBlock, KeyValue, Loading, Tabs, Table, td, th } from "@/components/ui";
import { fmtDateTime, label } from "@/lib/format";
import { useApi } from "@/lib/hooks";
import type { Trace } from "@/lib/types";

type TraceTab = "summary" | "attempts" | "package" | "validation" | "raw";

/**
 * The explainability trace of one enrichment (FR-E-01): the context package exactly as it was sent
 * (already pseudonymised), what was never sent (the redaction report), how the model was chosen,
 * what validation kept and rejected, what it cost, and every attempt. The raw model output is shown
 * only to roles the backend allows (auditors).
 */
export function TraceDrawer({ enrichmentId, onClose }: { enrichmentId: string; onClose: () => void }) {
  const t = useApi<Trace>(`/enrichment/enrichments/${enrichmentId}/trace`);
  const [tab, setTab] = useState<TraceTab>("summary");
  return (
    <Dialog open title="Explainability trace" onClose={onClose} wide>
      {t.error ? (
        <ErrorPanel error={t.error} onRetry={t.reload} />
      ) : !t.data ? (
        <Loading rows={4} label="Loading the trace" />
      ) : (
        <div data-testid="trace">
          <Tabs<TraceTab>
            value={tab}
            onChange={setTab}
            tabs={[
              { id: "summary", label: "Summary" },
              { id: "attempts", label: "Attempts", count: t.data.invocations.length },
              { id: "package", label: "Context package" },
              { id: "validation", label: "Validation" },
              ...(t.data.rawOutputVisible ? [{ id: "raw" as const, label: "Raw output" }] : []),
            ]}
          />
          <div className="mt-4 max-h-[60vh] overflow-y-auto">
            {tab === "summary" && <Summary t={t.data} />}
            {tab === "attempts" && <Attempts t={t.data} />}
            {tab === "package" && (
              <div className="space-y-3">
                <p className="text-xs text-slate-500">
                  Exactly what the model received, after pseudonymisation. Internal identifiers and the alias map were never sent; free text from outside systems appears only inside items marked untrusted.
                </p>
                <JsonBlock value={t.data.modelView} />
                <div className="text-xs font-medium text-slate-700">What was removed or replaced (counts only)</div>
                <JsonBlock value={t.data.redactionReport} />
                {t.data.truncation.length > 0 && (
                  <>
                    <div className="text-xs font-medium text-slate-700">Truncation</div>
                    <JsonBlock value={t.data.truncation} />
                  </>
                )}
              </div>
            )}
            {tab === "validation" && (
              <div className="space-y-3">
                {t.data.invocations.map((i) => (
                  <div key={i.invocationId}>
                    <div className="mb-1 text-xs font-medium text-slate-700">
                      Attempt {i.attempt} · {i.provider} {i.model} · {label(i.outcome)}
                    </div>
                    {i.validationReport ? <JsonBlock value={i.validationReport} /> : <div className="text-xs text-slate-500">No output to validate.</div>}
                  </div>
                ))}
              </div>
            )}
            {tab === "raw" && (
              <div className="space-y-3">
                <p className="text-xs text-slate-500">The model&apos;s output as received, before validation. Rejected statements are never shown to analysts; auditors see everything.</p>
                {t.data.invocations.map((i) => (
                  <div key={i.invocationId}>
                    <div className="mb-1 text-xs font-medium text-slate-700">Attempt {i.attempt}</div>
                    <pre data-testid={`raw-output-${i.attempt}`} className="max-h-72 overflow-auto rounded-lg bg-slate-900 p-3 font-mono text-xs leading-relaxed text-slate-100">
                      {i.rawOutput ?? "(no output recorded)"}
                    </pre>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}
    </Dialog>
  );
}

function Summary({ t }: { t: Trace }) {
  const last = t.invocations[t.invocations.length - 1];
  return (
    <dl data-testid="trace-summary">
      <KeyValue label="Capability">{label(t.capability)}</KeyValue>
      <KeyValue label="Package">
        <span className="text-xs">
          {t.packageSchema} · {t.retrievalVersion} · {t.packageSizeChars.toLocaleString()} characters · built {fmtDateTime(t.builtAt)} (as known at that moment)
        </span>
      </KeyValue>
      <KeyValue label="Package hash">
        <Hash value={t.packageSha256} testId="package-hash" />
      </KeyValue>
      {last && (
        <>
          <KeyValue label="Provider and model">
            <span data-testid="trace-model">
              {last.provider} · {last.model}
              {last.reportedModelVersion && last.reportedModelVersion !== last.model ? ` (reported ${last.reportedModelVersion})` : ""}
            </span>
          </KeyValue>
          <KeyValue label="Template">
            <span data-testid="trace-template">
              {last.templateId} v{last.templateVersion}
            </span>{" "}
            <Hash value={last.templateSha256} />
          </KeyValue>
          <KeyValue label="Request hash">
            <Hash value={last.renderedRequestSha256} />
          </KeyValue>
          <KeyValue label="Routing">
            <ul className="text-xs" data-testid="trace-routing">
              {last.routing.candidates.map((c) => (
                <li key={c.catalogueKey}>
                  {c.catalogueKey}
                  {c.provider ? ` (${c.provider} ${c.model})` : ""}: <Badge tone={c.decision === "ROUTED" ? "green" : "slate"}>{label(c.decision)}</Badge>
                </li>
              ))}
            </ul>
          </KeyValue>
          <KeyValue label="Outcome">
            <span data-testid="trace-outcome">
              {label(last.outcome)}
              {last.failureCode ? ` · ${label(last.failureCode)}` : ""}
              {last.outcomeCertainty === "UNKNOWN" ? " · outcome could not be established" : ""}
            </span>
          </KeyValue>
          <KeyValue label="Usage">
            <span data-testid="trace-usage">
              {last.inputTokens ?? "—"} in / {last.outputTokens ?? "—"} out tokens ({label(last.usageBasis).toLowerCase()}) · USD {last.costUsd?.toFixed(6) ?? "—"} · {last.latencyMs ?? "—"} ms
            </span>
          </KeyValue>
        </>
      )}
    </dl>
  );
}

function Attempts({ t }: { t: Trace }) {
  return (
    <Table testId="trace-attempts">
      <thead>
        <tr>
          <th className={th}>Attempt</th>
          <th className={th}>Round</th>
          <th className={th}>Provider · model</th>
          <th className={th}>Started</th>
          <th className={th}>Outcome</th>
          <th className={th}>Failure</th>
          <th className={th}>Tokens</th>
          <th className={th}>Cost USD</th>
          <th className={th}>Latency</th>
          <th className={th}>Notes</th>
        </tr>
      </thead>
      <tbody>
        {t.invocations.map((i) => (
          <tr key={i.invocationId}>
            <td className={td}>{i.attempt}</td>
            <td className={td}>{i.round}</td>
            <td className={td}>
              {i.provider} · {i.model}
            </td>
            <td className={td}>{fmtDateTime(i.startedAt)}</td>
            <td className={td}>
              <Badge tone={i.outcome === "ACCEPTED" ? "green" : i.outcome ? "red" : "blue"}>{i.outcome ? label(i.outcome) : "In progress"}</Badge>
            </td>
            <td className={td}>{i.failureCode ? label(i.failureCode) : "—"}</td>
            <td className={td}>
              {i.inputTokens ?? "—"} / {i.outputTokens ?? "—"}
            </td>
            <td className={td}>{i.costUsd?.toFixed(6) ?? "—"}</td>
            <td className={td}>{i.latencyMs != null ? `${i.latencyMs} ms` : "—"}</td>
            <td className={td}>
              {i.duplicateCallRisk && <Badge tone="amber">Duplicate-call risk</Badge>}
              {i.usageBasis === "ESTIMATED_CONSERVATIVE" && <Badge tone="amber">Charged at reservation</Badge>}
            </td>
          </tr>
        ))}
      </tbody>
    </Table>
  );
}
