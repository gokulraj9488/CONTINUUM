"use client";

import { useState } from "react";
import type { ReactNode } from "react";
import { Plus } from "lucide-react";
import { useEntities } from "@/components/entities";
import { useSession } from "@/components/session";
import { Badge, Button, Dialog, Field, FormError, Input, Select, Textarea } from "@/components/ui";
import { api } from "@/lib/api";
import { isUuid, localToIso } from "@/lib/format";
import { useMutation } from "@/lib/hooks";
import type { ActionView, ApprovalRequest, Evidence, Investigation, RequirementView } from "@/lib/types";

type DialogProps = { open: boolean; onClose: () => void; onDone: () => void };

/** The shape every form here shares: submit, show the refusal in place, close and refresh on success. */
function useSubmit(onClose: () => void, onDone: () => void) {
  const m = useMutation();
  async function submit<R>(fn: () => Promise<R>, success: string): Promise<boolean> {
    const r = await m.run(fn, success);
    if (r === undefined) return false;
    onClose();
    onDone();
    return true;
  }
  return { ...m, submit };
}

function Actions({ busy, error, onClose, submitLabel, testId = "form-submit", disabled, destructive }: { busy: boolean; error: Parameters<typeof FormError>[0]["error"]; onClose: () => void; submitLabel: string; testId?: string; disabled?: boolean; destructive?: boolean }) {
  return (
    <div className="space-y-3">
      <FormError error={error} />
      <div className="flex justify-end gap-2">
        <Button type="button" variant="secondary" onClick={onClose}>
          Cancel
        </Button>
        <Button type="submit" variant={destructive ? "danger" : "primary"} busy={busy} disabled={disabled} data-testid={testId}>
          {submitLabel}
        </Button>
      </div>
    </div>
  );
}

function Form({ onSubmit, children }: { onSubmit: () => void; children: ReactNode }) {
  return (
    <form
      className="space-y-4"
      onSubmit={(e) => {
        e.preventDefault();
        onSubmit();
      }}
    >
      {children}
    </form>
  );
}

/* ------------------------------------------------------------------ people */

/**
 * Chooses a person. In the demonstration environment the sign-in file lists the people of the
 * tenant; with a token session the console cannot list people, so the person's identifier is typed.
 */
export function PersonPicker({ value, onChange, label, testId }: { value: string; onChange: (v: string) => void; label: string; testId: string }) {
  const s = useSession();
  const people = Object.entries(s.directory).filter(([, name]) => !name.startsWith("CONTINUUM"));
  if (people.length === 0) {
    return (
      <Field label={label} hint="The person's actor identifier">
        <Input data-testid={testId} value={value} onChange={(e) => onChange(e.target.value)} placeholder="00000000-0000-0000-0000-000000000000" />
      </Field>
    );
  }
  return (
    <Field label={label}>
      <Select data-testid={testId} value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">Choose a person…</option>
        {people.map(([id, name]) => (
          <option key={id} value={id}>
            {name}
          </option>
        ))}
      </Select>
    </Field>
  );
}

/* ------------------------------------------------------------------ evidence */

const EVIDENCE_TYPES = ["DOCUMENT", "SCREENSHOT", "CONNECTOR_SNAPSHOT", "LOG_EXTRACT", "ATTESTATION", "OTHER"];

/**
 * Evidence references cited by a claim or an attestation. A reference is registered first (it is
 * recorded, hashed when a fingerprint is given, and audited) and then cited by its identifier.
 */
export function EvidencePicker({ subjectEntityId, ids, onChange }: { subjectEntityId?: string; ids: string[]; onChange: (ids: string[]) => void }) {
  const [adding, setAdding] = useState(false);
  const [type, setType] = useState("SCREENSHOT");
  const [title, setTitle] = useState("");
  const [reference, setReference] = useState("");
  const [sha, setSha] = useState("");
  const [titles, setTitles] = useState<Record<string, string>>({});
  const m = useMutation();

  async function register() {
    const ev = await m.run(
      () =>
        api<Evidence>("/memory/evidence", {
          method: "POST",
          body: {
            evidenceType: type,
            title,
            sourceSystemKey: "operator-console",
            sourceReference: reference || undefined,
            declaredSha256: sha || undefined,
            capturedAt: new Date().toISOString(),
            retentionClass: "STANDARD",
            sensitivity: "MEDIUM",
            subjectEntityId,
          },
        }),
      "Evidence reference recorded",
    );
    if (ev) {
      onChange([...ids, ev.evidenceId]);
      setTitles((t) => ({ ...t, [ev.evidenceId]: title }));
      setAdding(false);
      setTitle("");
      setReference("");
      setSha("");
    }
  }

  return (
    <div className="rounded-lg border border-slate-200 p-3" data-testid="evidence-picker">
      <div className="mb-2 flex items-center justify-between">
        <div className="text-xs font-medium text-slate-700">Evidence cited ({ids.length})</div>
        {!adding && (
          <Button type="button" small onClick={() => setAdding(true)} data-testid="evidence-add">
            <Plus className="h-3.5 w-3.5" /> Add evidence reference
          </Button>
        )}
      </div>
      {ids.length === 0 && !adding && <p className="text-xs text-slate-500">None. A claim is an assertion; citing evidence lets a verifier check it.</p>}
      <ul className="space-y-1">
        {ids.map((id) => (
          <li key={id} className="flex items-center gap-2 text-sm">
            <Badge tone="blue">{titles[id] ?? "Evidence"}</Badge>
            <span className="font-mono text-xs text-slate-500">{id.slice(0, 8)}</span>
            <button type="button" className="ml-auto text-xs text-slate-400 hover:text-red-600" onClick={() => onChange(ids.filter((x) => x !== id))}>
              remove
            </button>
          </li>
        ))}
      </ul>
      {adding && (
        <div className="mt-3 space-y-3 rounded-lg bg-slate-50 p-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label="Kind">
              <Select data-testid="evidence-type" value={type} onChange={(e) => setType(e.target.value)}>
                {EVIDENCE_TYPES.map((t) => (
                  <option key={t}>{t}</option>
                ))}
              </Select>
            </Field>
            <Field label="Title">
              <Input data-testid="evidence-title" value={title} onChange={(e) => setTitle(e.target.value)} placeholder="Screenshot of the admin console" />
            </Field>
          </div>
          <Field label="Where it is kept" hint="A ticket number, a link or a document name">
            <Input data-testid="evidence-reference" value={reference} onChange={(e) => setReference(e.target.value)} />
          </Field>
          <Field label="SHA-256 of the file (optional)" hint="64 hexadecimal characters. When given, the reference is bound to that exact content.">
            <Input data-testid="evidence-sha" value={sha} onChange={(e) => setSha(e.target.value)} className="font-mono" />
          </Field>
          <FormError error={m.error} />
          <div className="flex justify-end gap-2">
            <Button type="button" variant="ghost" onClick={() => setAdding(false)}>
              Cancel
            </Button>
            <Button type="button" variant="primary" busy={m.busy} onClick={register} data-testid="evidence-save">
              Record reference
            </Button>
          </div>
        </div>
      )}
    </div>
  );
}

/* ------------------------------------------------------------------ investigation */

export function DetailsDialog({ inv, open, onClose, onDone }: DialogProps & { inv: Investigation }) {
  const [owner, setOwner] = useState(inv.ownerId);
  const [hypothesis, setHypothesis] = useState(inv.hypothesis ?? "");
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title="Change ownership or hypothesis">
      <Form onSubmit={() => f.submit(() => api(`/investigations/${inv.investigationId}/details`, { method: "POST", body: { ownerId: owner, hypothesis, expectedVersion: inv.detailsVersion } }), "Details updated")}>
        <PersonPicker label="Owner" value={owner} onChange={setOwner} testId="details-owner" />
        <Field label="Working hypothesis">
          <Textarea data-testid="details-hypothesis" value={hypothesis} onChange={(e) => setHypothesis(e.target.value)} />
        </Field>
        <p className="text-xs text-slate-500">Each change is kept as a new version; earlier versions stay in the history.</p>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Save" testId="details-submit" />
      </Form>
    </Dialog>
  );
}

export function RequestActionDialog({ inv, open, onClose, onDone }: DialogProps & { inv: Investigation }) {
  const [description, setDescription] = useState("");
  const [assignee, setAssignee] = useState("");
  const [criteria, setCriteria] = useState("");
  const [impact, setImpact] = useState("MEDIUM");
  const [due, setDue] = useState("");
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title="Request a remediation action">
      <Form
        onSubmit={() =>
          f.submit(
            () =>
              api(`/investigations/${inv.investigationId}/actions`, {
                method: "POST",
                body: { description, assigneeId: assignee, acceptanceCriteria: criteria, impactClass: impact, dueAt: due ? localToIso(due) : undefined },
              }),
            "Action requested",
          )
        }
      >
        <Field label="What must be done">
          <Textarea data-testid="action-description" value={description} onChange={(e) => setDescription(e.target.value)} placeholder="Disable the identity-provider account of …" />
        </Field>
        <PersonPicker label="Assigned to" value={assignee} onChange={setAssignee} testId="action-assignee" />
        <Field label="Done when (required)" hint="The condition a verifier will check">
          <Input data-testid="action-criteria" value={criteria} onChange={(e) => setCriteria(e.target.value)} placeholder="The identity provider reports the account as disabled" />
        </Field>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Impact" hint="High and critical actions need an approval first">
            <Select data-testid="action-impact" value={impact} onChange={(e) => setImpact(e.target.value)}>
              {["LOW", "MEDIUM", "HIGH", "CRITICAL"].map((i) => (
                <option key={i}>{i}</option>
              ))}
            </Select>
          </Field>
          <Field label="Due (optional)">
            <Input type="datetime-local" value={due} onChange={(e) => setDue(e.target.value)} />
          </Field>
        </div>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Request action" testId="action-submit" disabled={!description || !assignee || !criteria} />
      </Form>
    </Dialog>
  );
}

export function ReasonDialog({ open, onClose, onDone, title, path, success, submitLabel, hint, testId, destructive }: DialogProps & { title: string; path: string; success: string; submitLabel: string; hint?: string; testId: string; destructive?: boolean }) {
  const [reason, setReason] = useState("");
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title={title}>
      <Form onSubmit={() => f.submit(() => api(path, { method: "POST", body: { reason } }), success)}>
        <Field label="Reason" hint={hint} required>
          <Textarea data-testid={`${testId}-reason`} value={reason} onChange={(e) => setReason(e.target.value)} required aria-required="true" />
        </Field>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel={submitLabel} testId={`${testId}-submit`} destructive={destructive} />
      </Form>
    </Dialog>
  );
}

/* ------------------------------------------------------------------ claims, verification */

export function ClaimDialog({ inv, action, open, onClose, onDone }: DialogProps & { inv: Investigation; action: ActionView }) {
  const [statement, setStatement] = useState("");
  const [evidence, setEvidence] = useState<string[]>([]);
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title="Claim that the action is complete" wide>
      <Form onSubmit={() => f.submit(() => api(`/investigations/actions/${action.actionId}/claims`, { method: "POST", body: { statement, evidenceIds: evidence } }), "Claim recorded; verification has been scheduled")}>
        <div className="rounded-lg bg-amber-50 px-3 py-2 text-sm text-amber-900">
          A claim is your statement that the work is done. It is recorded as an assertion and changes nothing in organisational memory: someone else, or the system reading the source back, must verify it.
        </div>
        <div className="text-sm text-slate-700">{action.description}</div>
        <Field label="What you did">
          <Textarea data-testid="claim-statement" value={statement} onChange={(e) => setStatement(e.target.value)} placeholder="Disabled the account in the administration console" />
        </Field>
        <EvidencePicker subjectEntityId={inv.scopeEntityIds[0]} ids={evidence} onChange={setEvidence} />
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Record claim" testId="claim-submit" disabled={!statement} />
      </Form>
    </Dialog>
  );
}

export function AttestDialog({ inv, req, open, onClose, onDone }: DialogProps & { inv: Investigation; req: RequirementView }) {
  const [result, setResult] = useState("VERIFIED");
  const [statement, setStatement] = useState("");
  const [evidence, setEvidence] = useState<string[]>([]);
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title="Record an independent attestation" wide>
      <Form onSubmit={() => f.submit(() => api(`/investigations/verification-requirements/${req.requirementId}/attestations`, { method: "POST", body: { result, statement, evidenceIds: evidence } }), "Attestation recorded")}>
        <div className="rounded-lg bg-slate-50 px-3 py-2 text-sm text-slate-700">
          An attestation is a person&apos;s own check, not the claimant&apos;s. Where the system can read the source back, an attestation is accepted only with an approved exception.
        </div>
        <Field label="Your finding">
          <Select data-testid="attest-result" value={result} onChange={(e) => setResult(e.target.value)}>
            <option value="VERIFIED">The requirement is met</option>
            <option value="FAILED">The requirement is not met</option>
          </Select>
        </Field>
        <Field label="What you checked">
          <Textarea data-testid="attest-statement" value={statement} onChange={(e) => setStatement(e.target.value)} />
        </Field>
        <EvidencePicker subjectEntityId={inv.scopeEntityIds[0]} ids={evidence} onChange={setEvidence} />
        <p className="text-xs text-slate-500">An attestation must cite at least one piece of evidence.</p>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Record attestation" testId="attest-submit" disabled={!statement || evidence.length === 0} />
      </Form>
    </Dialog>
  );
}

export function ExceptionDialog({ inv, req, open, onClose, onDone }: DialogProps & { inv: Investigation; req: RequirementView }) {
  const [justification, setJustification] = useState("");
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title="Ask an approver to allow an attestation">
      <Form onSubmit={() => f.submit(() => api<ApprovalRequest>(`/investigations/${inv.investigationId}/verification-exceptions`, { method: "POST", body: { requirementId: req.requirementId, justification } }), "Exception requested")}>
        <p className="text-sm text-slate-600">This requirement can be read back from the source, so a person may attest only if an approver agrees why that is necessary.</p>
        <Field label="Justification">
          <Textarea data-testid="exception-justification" value={justification} onChange={(e) => setJustification(e.target.value)} />
        </Field>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Request exception" testId="exception-submit" disabled={!justification} />
      </Form>
    </Dialog>
  );
}

export function DefineRequirementDialog({ inv, open, onClose, onDone }: DialogProps & { inv: Investigation }) {
  const s = useSession();
  const live = inv.actions.filter((a) => a.state !== "WITHDRAWN");
  const entities = useEntities(inv.scopeEntityIds);
  const [actionId, setActionId] = useState(live[0]?.actionId ?? "");
  const [method, setMethod] = useState("CONNECTOR_READBACK");
  const [independence, setIndependence] = useState("SOURCE_NOT_CLAIMANT");
  const [entityId, setEntityId] = useState("");
  const [sourceKey, setSourceKey] = useState("idp");
  const [sourceRef, setSourceRef] = useState("");
  const [statement, setStatement] = useState("");
  const f = useSubmit(onClose, onDone);

  const account = entityId || inv.scopeEntityIds.find((id) => entities[id]?.type?.includes("ACCOUNT")) || inv.scopeEntityIds[0] || "";
  const readback = method === "CONNECTOR_READBACK";
  const predicate = readback ? { entityId: account, sourceKey, sourceRef, attribute: "enabled", expected: false, maxAgeSeconds: 3600 } : { statement };

  return (
    <Dialog open={open} onClose={onClose} title="Define how the action will be independently verified" wide>
      <Form onSubmit={() => f.submit(() => api(`/investigations/${inv.investigationId}/verification-requirements`, { method: "POST", body: { actionId: actionId || undefined, method, independenceRule: independence, predicate, required: true } }), "Verification requirement defined")}>
        <Field label="For which action">
          <Select data-testid="req-action" value={actionId} onChange={(e) => setActionId(e.target.value)}>
            {live.map((a) => (
              <option key={a.actionId} value={a.actionId}>
                {a.description}
              </option>
            ))}
          </Select>
        </Field>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="Method">
            <Select data-testid="req-method" value={method} onChange={(e) => setMethod(e.target.value)}>
              <option value="CONNECTOR_READBACK">Read the source system back</option>
              <option value="INDEPENDENT_ATTESTATION">Independent attestation by a person</option>
              <option value="DOCUMENT_EVIDENCE">Document evidence</option>
            </Select>
          </Field>
          <Field label="Independence">
            <Select data-testid="req-independence" value={independence} onChange={(e) => setIndependence(e.target.value)}>
              <option value="SOURCE_NOT_CLAIMANT">The verifier is not the claimant</option>
              <option value="SOURCE_IS_SYSTEM_OF_RECORD">The system of record is the source</option>
              <option value="NONE">No independence rule</option>
            </Select>
          </Field>
        </div>
        {readback ? (
          <div className="space-y-3 rounded-lg border border-slate-200 p-3">
            <div className="text-xs font-medium text-slate-700">The account must be reported as disabled by the source system</div>
            <Field label="Account">
              <Select data-testid="req-entity" value={account} onChange={(e) => setEntityId(e.target.value)}>
                {inv.scopeEntityIds.map((id) => (
                  <option key={id} value={id}>
                    {entities[id]?.label ?? id.slice(0, 8)}
                    {entities[id]?.type ? ` (${entities[id].type.toLowerCase()})` : ""}
                  </option>
                ))}
              </Select>
            </Field>
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="Source system key">
                <Input data-testid="req-source-key" value={sourceKey} onChange={(e) => setSourceKey(e.target.value)} />
              </Field>
              <Field
                label="Account reference at the source"
                hint={s.harness ? "Listed on the Demo identity provider page" : "The account's identifier at the source system"}
              >
                <Input data-testid="req-source-ref" value={sourceRef} onChange={(e) => setSourceRef(e.target.value)} />
              </Field>
            </div>
          </div>
        ) : (
          <Field label="What must be true">
            <Textarea data-testid="req-statement" value={statement} onChange={(e) => setStatement(e.target.value)} />
          </Field>
        )}
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Define requirement" testId="req-submit" disabled={readback ? !sourceRef || !sourceKey || !account : !statement} />
      </Form>
    </Dialog>
  );
}

/* ------------------------------------------------------------------ outcomes */

const CLOSE_KINDS = ["RESOLVED_VERIFIED", "FALSE_POSITIVE", "DUPLICATE", "SUPERSEDED", "NOT_APPLICABLE"];

export function CloseDialog({ inv, open, onClose, onDone, initialKind = "RESOLVED_VERIFIED", initialSummary = "" }: DialogProps & { inv: Investigation; initialKind?: string; initialSummary?: string }) {
  const [kind, setKind] = useState(initialKind);
  const [summary, setSummary] = useState(initialSummary);
  const [reference, setReference] = useState("");
  const f = useSubmit(onClose, onDone);
  const needsRef = kind === "DUPLICATE" || kind === "SUPERSEDED";
  return (
    <Dialog open={open} onClose={onClose} title="Close the investigation">
      <Form
        onSubmit={() =>
          f.submit(() => api(`/investigations/${inv.investigationId}/outcomes`, { method: "POST", body: { kind, summary, referenceId: needsRef && isUuid(reference) ? reference : undefined } }), "Investigation closed")
        }
      >
        <Field label="Outcome" hint="Resolved needs every required verification to be verified; the system checks this and refuses otherwise. A risk acceptance is proposed separately.">
          <Select data-testid="close-kind" value={kind} onChange={(e) => setKind(e.target.value)}>
            {CLOSE_KINDS.map((k) => (
              <option key={k} value={k}>
                {k.replace(/_/g, " ").toLowerCase()}
              </option>
            ))}
          </Select>
        </Field>
        <Field label="Closing summary" hint={initialSummary ? "Started from the AI draft. Edit it: what you submit is your statement, not the model's." : undefined}>
          <Textarea data-testid="close-summary" rows={initialSummary ? 8 : 3} value={summary} onChange={(e) => setSummary(e.target.value)} />
        </Field>
        {needsRef && (
          <Field label="The other investigation" hint="Its identifier">
            <Input value={reference} onChange={(e) => setReference(e.target.value)} />
          </Field>
        )}
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Close investigation" testId="close-submit" disabled={!summary} />
      </Form>
    </Dialog>
  );
}

export function RiskDialog({ inv, open, onClose, onDone }: DialogProps & { inv: Investigation }) {
  const [justification, setJustification] = useState("");
  const [expires, setExpires] = useState("");
  const f = useSubmit(onClose, onDone);
  return (
    <Dialog open={open} onClose={onClose} title="Propose accepting the risk">
      <Form onSubmit={() => f.submit(() => api<ApprovalRequest>(`/investigations/${inv.investigationId}/risk-acceptance-proposals`, { method: "POST", body: { justification, expiresAt: localToIso(expires) } }), "Risk acceptance proposed; a risk acceptor must decide")}>
        <p className="text-sm text-slate-600">
          Use this when the issue will not be remediated. A risk acceptor other than the owner decides. When the acceptance expires the investigation reopens automatically.
        </p>
        <Field label="Justification">
          <Textarea data-testid="risk-justification" value={justification} onChange={(e) => setJustification(e.target.value)} />
        </Field>
        <Field label="Accepted until">
          <Input type="datetime-local" step={1} data-testid="risk-expires" value={expires} onChange={(e) => setExpires(e.target.value)} />
        </Field>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Propose" testId="risk-submit" disabled={!justification || !expires} />
      </Form>
    </Dialog>
  );
}
