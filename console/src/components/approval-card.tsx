"use client";

import { useState } from "react";
import { CheckCircle2, XCircle } from "lucide-react";
import { EntityLabel } from "@/components/entities";
import { Person } from "@/components/session";
import { Badge, Button, FormError, Hash, JsonBlock, PriorityBadge, ResultBadge, Select, Textarea } from "@/components/ui";
import { api } from "@/lib/api";
import { fmtDateTime, label } from "@/lib/format";
import { useMutation } from "@/lib/hooks";
import type { ApprovalRequest } from "@/lib/types";

type Pkg = {
  title?: string;
  priority?: string;
  subject?: string;
  action?: { description?: string; impactClass?: string; assigneeId?: string; acceptanceCriteria?: string };
  scopeEntityIds?: string[];
  outcome?: { kind?: string; justification?: string; expiresAt?: string };
  requirement?: { requirementId?: string };
  justification?: string;
  expiresAt?: string;
};

/**
 * One approval request: the decision package exactly as it was fixed when the request was made,
 * its hash, and (while undecided) the form to decide. A decision quotes the hash of the package the
 * person is looking at; the system refuses it if the package is not that one.
 */
export function ApprovalCard({ approval, onDecided }: { approval: ApprovalRequest & { investigationTitle?: string }; onDecided: () => void }) {
  const pkg = approval.decisionPackage as Pkg;
  const [decision, setDecision] = useState<"APPROVED" | "REJECTED">("APPROVED");
  const [justification, setJustification] = useState("");
  const [showJson, setShowJson] = useState(false);
  const m = useMutation();
  const decided = !!approval.decision;

  async function submit() {
    const r = await m.run(
      () =>
        api<ApprovalRequest>(`/investigations/approval-requests/${approval.requestId}/decision`, {
          method: "POST",
          body: { decision, justification, packageHash: approval.packageHash },
        }),
      decision === "APPROVED" ? "Approved" : "Rejected",
    );
    if (r) onDecided();
  }

  return (
    <div data-testid={`approval-${approval.requestId}`} className="rounded-xl border border-slate-200 bg-white">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 px-5 py-3">
        <div className="flex items-center gap-2">
          <Badge tone="violet">{label(approval.subjectKind)}</Badge>
          <span className="text-sm font-medium text-slate-900">{approval.investigationTitle ?? pkg.title}</span>
        </div>
        {decided ? (
          <div className="flex items-center gap-2 text-sm" data-testid="approval-decision">
            <ResultBadge value={approval.decision} />
            <span className="text-slate-500">
              by <Person id={approval.approverId} /> · {fmtDateTime(approval.decidedAt)}
            </span>
          </div>
        ) : (
          <Badge tone="amber" testId="approval-pending">
            Waiting for a decision
          </Badge>
        )}
      </div>

      <div className="grid gap-4 px-5 py-4 text-sm md:grid-cols-2">
        <dl className="space-y-1.5">
          <div className="flex gap-2">
            <dt className="w-32 shrink-0 text-slate-500">Requested by</dt>
            <dd>
              <Person id={approval.requestedBy} /> · {fmtDateTime(approval.requestedAt)}
            </dd>
          </div>
          {pkg.priority && (
            <div className="flex gap-2">
              <dt className="w-32 shrink-0 text-slate-500">Priority</dt>
              <dd>
                <PriorityBadge value={pkg.priority} />
              </dd>
            </div>
          )}
          {pkg.action && (
            <>
              <div className="flex gap-2">
                <dt className="w-32 shrink-0 text-slate-500">Action</dt>
                <dd>{pkg.action.description}</dd>
              </div>
              <div className="flex gap-2">
                <dt className="w-32 shrink-0 text-slate-500">Impact</dt>
                <dd>
                  <PriorityBadge value={pkg.action.impactClass} />
                </dd>
              </div>
              <div className="flex gap-2">
                <dt className="w-32 shrink-0 text-slate-500">Assigned to</dt>
                <dd>
                  <Person id={pkg.action.assigneeId} />
                </dd>
              </div>
              <div className="flex gap-2">
                <dt className="w-32 shrink-0 text-slate-500">Done when</dt>
                <dd>{pkg.action.acceptanceCriteria ?? "—"}</dd>
              </div>
            </>
          )}
          {(pkg.justification || pkg.outcome?.justification) && (
            <div className="flex gap-2">
              <dt className="w-32 shrink-0 text-slate-500">Justification</dt>
              <dd>{pkg.justification ?? pkg.outcome?.justification}</dd>
            </div>
          )}
          {(pkg.expiresAt || pkg.outcome?.expiresAt) && (
            <div className="flex gap-2">
              <dt className="w-32 shrink-0 text-slate-500">Expires</dt>
              <dd data-testid="approval-expiry">{fmtDateTime(pkg.expiresAt ?? pkg.outcome?.expiresAt)}</dd>
            </div>
          )}
        </dl>
        <div className="space-y-1.5">
          <div className="text-xs font-medium text-slate-500 uppercase">In scope</div>
          <ul className="space-y-1">
            {(pkg.scopeEntityIds ?? []).map((e) => (
              <li key={e}>
                <EntityLabel id={e} />
              </li>
            ))}
          </ul>
          <div className="pt-2 text-xs font-medium text-slate-500 uppercase">Decision package fingerprint (SHA-256)</div>
          <Hash value={approval.packageHash} testId="package-hash" />
          <p className="text-xs text-slate-500">The package is fixed when the request is made and cannot be edited. Your decision is bound to this fingerprint.</p>
          <Button type="button" small variant="tertiary" aria-expanded={showJson} onClick={() => setShowJson((v) => !v)}>
            {showJson ? "Hide" : "Show"} the package as recorded
          </Button>
        </div>
      </div>
      {showJson && (
        <div className="px-5 pb-4">
          <JsonBlock value={approval.decisionPackage} />
        </div>
      )}

      {!decided && (
        <div className="space-y-3 border-t border-slate-100 bg-slate-50/60 px-5 py-4">
          <div className="grid gap-3 sm:grid-cols-[12rem_1fr]">
            <Select aria-label="Decision" data-testid="decision-select" value={decision} onChange={(e) => setDecision(e.target.value as "APPROVED" | "REJECTED")}>
              <option value="APPROVED">Approve</option>
              <option value="REJECTED">Reject</option>
            </Select>
            <Textarea aria-label="Justification" data-testid="decision-justification" rows={2} placeholder="Why (required; recorded with the decision)" required value={justification} onChange={(e) => setJustification(e.target.value)} />
          </div>
          <FormError error={m.error} />
          <div className="flex justify-end">
            <Button variant="primary" data-testid="decision-submit" busy={m.busy} disabled={!justification.trim()} onClick={submit}>
              {decision === "APPROVED" ? <CheckCircle2 className="h-4 w-4" /> : <XCircle className="h-4 w-4" />}
              Record decision
            </Button>
          </div>
        </div>
      )}
    </div>
  );
}
