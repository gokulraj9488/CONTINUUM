"use client";

import { useState } from "react";
import type { ReactNode } from "react";
import { Plus } from "lucide-react";
import { useEntities } from "@/components/entities";
import { useSession } from "@/components/session";
import { Badge, Button, Dialog, Field, FormError, Input, Select, Textarea } from "@/components/ui";
import { api } from "@/lib/api";
import { isUuid, label, localToIso } from "@/lib/format";
import { MAX_RETAINED_BYTES, RETAINED_TYPES, fileToBase64 } from "@/lib/evidence-content";
import { useApi, useMutation } from "@/lib/hooks";
import type { ActionView, ApprovalRequest, Evidence, FindingSummary, Investigation, InvestigationTemplate, RequirementView } from "@/lib/types";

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
 * Evidence cited by a claim or an attestation, registered first and then cited by its identifier.
 * Either the file itself is attached (FR-M-11: CONTINUUM keeps it sealed and computes its SHA-256,
 * so the fingerprint is verified), or only a reference is recorded (where it is kept, with an
 * optional declared fingerprint that is never marked verified).
 */
export function EvidencePicker({ subjectEntityId, ids, onChange }: { subjectEntityId?: string; ids: string[]; onChange: (ids: string[]) => void }) {
  const [adding, setAdding] = useState(false);
  const [type, setType] = useState("SCREENSHOT");
  const [title, setTitle] = useState("");
  const [reference, setReference] = useState("");
  const [sha, setSha] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [titles, setTitles] = useState<Record<string, string>>({});
  const m = useMutation();
  const fileProblem = !file
    ? null
    : !RETAINED_TYPES[file.type]
      ? "Only PDF, PNG, JPEG, plain text, CSV or JSON files can be kept"
      : file.size > MAX_RETAINED_BYTES
        ? "The file is larger than 4 MiB"
        : null;

  async function register() {
    const common = {
      evidenceType: type,
      title,
      sourceSystemKey: "operator-console",
      sourceReference: reference || undefined,
      capturedAt: new Date().toISOString(),
      retentionClass: "STANDARD",
      sensitivity: "MEDIUM",
      subjectEntityId,
    };
    const ev = await m.run(
      async () =>
        file
          ? api<Evidence>("/memory/evidence/files", {
              method: "POST",
              body: { ...common, contentType: file.type, contentBase64: await fileToBase64(file) },
            })
          : api<Evidence>("/memory/evidence", { method: "POST", body: { ...common, declaredSha256: sha || undefined } }),
      file ? "Evidence file kept; its fingerprint was computed by CONTINUUM" : "Evidence reference recorded",
    );
    if (ev) {
      onChange([...ids, ev.evidenceId]);
      setTitles((t) => ({ ...t, [ev.evidenceId]: title }));
      setAdding(false);
      setTitle("");
      setReference("");
      setSha("");
      setFile(null);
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
            <button type="button" className="ml-auto text-xs text-slate-500 hover:text-red-600" onClick={() => onChange(ids.filter((x) => x !== id))}>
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
          <Field label="Attach the file (optional)" hint="PDF, PNG, JPEG, text, CSV or JSON, up to 4 MiB. CONTINUUM keeps it encrypted and computes its fingerprint, so a verifier can open exactly what you saw.">
            <Input data-testid="evidence-file" type="file" accept={Object.keys(RETAINED_TYPES).join(",")} onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
          </Field>
          {fileProblem && <p className="text-xs text-red-700" data-testid="evidence-file-problem">{fileProblem}</p>}
          <Field label="Where it is kept" hint="A ticket number, a link or a document name">
            <Input data-testid="evidence-reference" value={reference} onChange={(e) => setReference(e.target.value)} />
          </Field>
          {!file && (
            <Field label="SHA-256 of the file (optional)" hint="64 hexadecimal characters. Without the file, CONTINUUM records this fingerprint as declared and cannot check it.">
              <Input data-testid="evidence-sha" value={sha} onChange={(e) => setSha(e.target.value)} className="font-mono" />
            </Field>
          )}
          <FormError error={m.error} />
          <div className="flex justify-end gap-2">
            <Button type="button" variant="ghost" onClick={() => setAdding(false)}>
              Cancel
            </Button>
            <Button type="button" variant="primary" busy={m.busy} disabled={!!fileProblem} onClick={register} data-testid="evidence-save">
              {file ? "Keep the file" : "Record reference"}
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
  const [attestedBy, setAttestedBy] = useState("");
  const [externalReference, setExternalReference] = useState("");
  const f = useSubmit(onClose, onDone);
  const external = req.method === "EXTERNAL_ATTESTATION";
  const docCheck = req.method === "DOCUMENT_EVIDENCE";
  const title = external ? "Record an external attestation" : docCheck ? "Record a document check" : "Record an independent attestation";
  const body = external ? { result, statement, evidenceIds: evidence, attestedBy, externalReference } : { result, statement, evidenceIds: evidence };
  const externalMissing = external && (!attestedBy.trim() || !externalReference.trim());
  return (
    <Dialog open={open} onClose={onClose} title={title} wide>
      <Form onSubmit={() => f.submit(() => api(`/investigations/verification-requirements/${req.requirementId}/attestations`, { method: "POST", body }), "Verification result recorded")}>
        <div className="rounded-lg bg-slate-50 px-3 py-2 text-sm text-slate-700">
          {external
            ? "You record what a party outside the organisation attested, citing their attestation document. Upload the document itself (\"Keep the file\"): a reference to it is not accepted."
            : docCheck
              ? "You check a document and record whether it shows the requirement is met. Upload the document itself (\"Keep the file\"): a reference to it is not accepted."
              : "An attestation is a person's own check, not the claimant's."}{" "}
          Where the system can read the source back, this is accepted only with an approved exception.
        </div>
        {external && (
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label="Who attested (organisation or person)">
              <Input data-testid="attest-attested-by" value={attestedBy} maxLength={200} onChange={(e) => setAttestedBy(e.target.value)} />
            </Field>
            <Field label="Their reference">
              <Input data-testid="attest-external-reference" value={externalReference} maxLength={200} onChange={(e) => setExternalReference(e.target.value)} />
            </Field>
          </div>
        )}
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
        <p className="text-xs text-slate-500">{external || docCheck ? "Cite at least one document kept by CONTINUUM." : "An attestation must cite at least one piece of evidence."}</p>
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Record result" testId="attest-submit" disabled={!statement || evidence.length === 0 || externalMissing} />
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
  const [timingKind, setTimingKind] = useState("immediate");
  const [intervalDays, setIntervalDays] = useState("30");
  const [occurrences, setOccurrences] = useState("3");
  const [scheduledLocal, setScheduledLocal] = useState("");
  const f = useSubmit(onClose, onDone);

  const account = entityId || inv.scopeEntityIds.find((id) => entities[id]?.type?.includes("ACCOUNT")) || inv.scopeEntityIds[0] || "";
  const readback = method === "CONNECTOR_READBACK";
  const predicate = readback ? { entityId: account, sourceKey, sourceRef, attribute: "enabled", expected: false, maxAgeSeconds: 3600 } : { statement };
  const periodic = readback && timingKind === "periodic";
  const days = Number(intervalDays);
  const times = Number(occurrences);
  const periodicValid = Number.isInteger(days) && days >= 1 && days <= 366 && Number.isInteger(times) && times >= 1 && times <= 24;
  const scheduled = timingKind === "scheduled";
  const scheduledDate = scheduledLocal ? new Date(scheduledLocal) : null;
  const scheduledValid = scheduledDate !== null && !Number.isNaN(scheduledDate.getTime());
  const timing = periodic
    ? { kind: "periodic", intervalSeconds: days * 86400, occurrences: times }
    : scheduled && scheduledValid
      ? { kind: "scheduled", at: scheduledDate.toISOString() }
      : { kind: "immediate" };

  return (
    <Dialog open={open} onClose={onClose} title="Define how the action will be independently verified" wide>
      <Form onSubmit={() => f.submit(() => api(`/investigations/${inv.investigationId}/verification-requirements`, { method: "POST", body: { actionId: actionId || undefined, method, independenceRule: independence, predicate, timing, required: true } }), "Verification requirement defined")}>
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
              <option value="DOCUMENT_EVIDENCE">Document evidence, kept by CONTINUUM</option>
              <option value="EXTERNAL_ATTESTATION">External attestation (auditor, vendor)</option>
            </Select>
          </Field>
          <Field label="Independence">
            <Select data-testid="req-independence" value={independence} onChange={(e) => setIndependence(e.target.value)}>
              <option value="SOURCE_NOT_CLAIMANT">The verifier is not the claimant</option>
              <option value="SOURCE_IS_SYSTEM_OF_RECORD">The system of record is the source</option>
              <option value="TWO_PERSON">Two different people must attest (attestation methods)</option>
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
        <div className="grid gap-3 sm:grid-cols-3">
          <Field label="When to check" hint={readback ? "Periodic: checked now, then re-checked after a verified closure" : "A person can attest only from the set time"}>
            <Select data-testid="req-timing" value={timingKind} onChange={(e) => setTimingKind(e.target.value)}>
              <option value="immediate">{readback ? "Once, when the action is claimed" : "As soon as the action is claimed"}</option>
              <option value="scheduled">At a set time, not before</option>
              {readback && <option value="periodic">Now, and periodically after closure</option>}
            </Select>
          </Field>
          {periodic && (
            <>
              <Field label="Every (days)">
                <Input data-testid="req-interval-days" type="number" min={1} max={366} value={intervalDays} onChange={(e) => setIntervalDays(e.target.value)} />
              </Field>
              <Field label="Times">
                <Input data-testid="req-occurrences" type="number" min={1} max={24} value={occurrences} onChange={(e) => setOccurrences(e.target.value)} />
              </Field>
            </>
          )}
          {scheduled && (
            <Field label="Check at (your local time)">
              <Input data-testid="req-scheduled-at" type="datetime-local" value={scheduledLocal} onChange={(e) => setScheduledLocal(e.target.value)} />
            </Field>
          )}
        </div>
        {periodic && (
          <p className="text-xs text-slate-600">
            If a later check finds the account enabled again, the closed investigation is reopened by rule and its owner is notified. The closure stays in the history.
          </p>
        )}
        {scheduled && (
          <p className="text-xs text-slate-600">
            Nothing is checked before this time, so the investigation cannot be closed as resolved and verified until then. {readback ? "The source is read automatically at the set time (or when the action is claimed, if later)." : "An attestation before this time is refused."}
          </p>
        )}
        <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Define requirement" testId="req-submit" disabled={(readback ? !sourceRef || !sourceKey || !account || (periodic && !periodicValid) : !statement) || (scheduled && !scheduledValid)} />
      </Form>
    </Dialog>
  );
}

/* ------------------------------------------------------------------ templates (FR-I-14) */

export function ApplyTemplateDialog({ inv, open, onClose, onDone }: DialogProps & { inv: Investigation }) {
  const s = useSession();
  const list = useApi<InvestigationTemplate[]>("/investigation-templates");
  const entities = useEntities(inv.scopeEntityIds);
  const [templateId, setTemplateId] = useState("");
  const [assignee, setAssignee] = useState("");
  const [entityId, setEntityId] = useState("");
  const [sourceRef, setSourceRef] = useState("");
  const f = useSubmit(onClose, onDone);

  const templates = list.data ?? [];
  const chosen = templates.find((t) => t.templateId === templateId) ?? templates[0];
  const readsBack = !!chosen?.requirements.some((r) => r.method === "CONNECTOR_READBACK");
  const account = entityId || inv.scopeEntityIds.find((id) => entities[id]?.type?.includes("ACCOUNT")) || inv.scopeEntityIds[0] || "";

  return (
    <Dialog open={open} onClose={onClose} title="Apply an investigation template" wide>
      {list.error ? (
        <FormError error={list.error} />
      ) : templates.length === 0 ? (
        <p className="text-sm text-slate-600" data-testid="no-templates">
          {list.loading ? "Loading templates…" : "No template has been defined yet. An analyst or administrator can define one under Investigations → Templates."}
        </p>
      ) : (
        <Form
          onSubmit={() =>
            f.submit(
              () =>
                api(`/investigations/${inv.investigationId}/template-applications`, {
                  method: "POST",
                  body: { templateId: chosen!.templateId, assigneeId: assignee, entityId: readsBack ? account : undefined, sourceRef: readsBack ? sourceRef : undefined },
                }),
              "Template applied",
            )
          }
        >
          <p className="text-sm text-slate-600">
            The template&apos;s actions and verification requirements are created exactly as if you had requested them one by one. A high-impact action still needs an approver, and nothing is verified by applying a template.
          </p>
          <Field label="Template">
            <Select data-testid="template-choice" value={chosen?.templateId ?? ""} onChange={(e) => setTemplateId(e.target.value)}>
              {templates.map((t) => (
                <option key={t.templateId} value={t.templateId}>
                  {t.name} (v{t.version}){t.ruleKey ? ` · for ${t.ruleKey}` : ""}
                </option>
              ))}
            </Select>
          </Field>
          {chosen && (
            <div className="rounded-lg border border-slate-200 p-3 text-sm" data-testid="template-preview">
              {chosen.description && <p className="mb-2 text-slate-600">{chosen.description}</p>}
              {chosen.hypothesis && (
                <p className="mb-2 text-xs text-slate-600">
                  Hypothesis (used only if the investigation has none): <span className="text-slate-800">{chosen.hypothesis}</span>
                </p>
              )}
              <ul className="list-disc space-y-1 pl-5">
                {chosen.actions.map((a) => (
                  <li key={a.key}>
                    {a.description} <Badge tone={a.impactClass === "HIGH" || a.impactClass === "CRITICAL" ? "amber" : "slate"}>{label(a.impactClass)}</Badge>
                    {a.dueInDays ? <span className="text-xs text-slate-500"> · due in {a.dueInDays} day(s)</span> : null}
                    {chosen.requirements
                      .filter((r) => r.actionKey === a.key)
                      .map((r, i) => (
                        <div key={i} className="text-xs text-slate-500">
                          Verified by: {label(r.method)} ({label(r.independenceRule)}){r.timing?.kind === "periodic" ? ", then periodically after closure" : r.timing?.kind === "scheduled" ? `, at ${new Date(String(r.timing.at)).toLocaleString()}` : ""}
                        </div>
                      ))}
                  </li>
                ))}
              </ul>
            </div>
          )}
          <PersonPicker label="Assign the actions to" value={assignee} onChange={setAssignee} testId="template-assignee" />
          {readsBack && (
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="Account to read back">
                <Select data-testid="template-entity" value={account} onChange={(e) => setEntityId(e.target.value)}>
                  {inv.scopeEntityIds.map((id) => (
                    <option key={id} value={id}>
                      {entities[id]?.label ?? id.slice(0, 8)}
                      {entities[id]?.type ? ` (${entities[id].type.toLowerCase()})` : ""}
                    </option>
                  ))}
                </Select>
              </Field>
              <Field label="Account reference at the source" hint={s.harness ? "Listed on the Demo identity provider page" : "The account's identifier at the source system"}>
                <Input data-testid="template-source-ref" value={sourceRef} onChange={(e) => setSourceRef(e.target.value)} />
              </Field>
            </div>
          )}
          <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Apply template" testId="template-apply" disabled={!chosen || !assignee || (readsBack && (!account || !sourceRef))} />
        </Form>
      )}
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

/* ------------------------------------------------------------------ opening and linking (FR-I-01) */

/**
 * Opens an investigation without a finding (an audit observation, a tip-off). It follows the same
 * lifecycle and rules as one opened from a finding; findings can be linked to it afterwards.
 */
export function NewInvestigationDialog({ open, onClose, onCreated }: { open: boolean; onClose: () => void; onCreated: (id: string) => void }) {
  const [title, setTitle] = useState("");
  const [hypothesis, setHypothesis] = useState("");
  const [priority, setPriority] = useState("MEDIUM");
  const m = useMutation();
  async function submit() {
    const r = await m.run(() => api<Investigation>("/investigations", { method: "POST", body: { title, hypothesis: hypothesis || undefined, priority } }), "Investigation opened");
    if (r) {
      onClose();
      onCreated(r.investigationId);
    }
  }
  return (
    <Dialog open={open} onClose={onClose} title="Open an investigation without a finding">
      <Form onSubmit={() => void submit()}>
        <p className="text-sm text-slate-600">For something no rule has raised yet, such as an auditor&apos;s observation. You become its owner; you can link findings to it later.</p>
        <Field label="Title">
          <Input data-testid="new-inv-title" value={title} maxLength={200} onChange={(e) => setTitle(e.target.value)} />
        </Field>
        <Field label="Hypothesis (optional)">
          <Textarea data-testid="new-inv-hypothesis" value={hypothesis} onChange={(e) => setHypothesis(e.target.value)} />
        </Field>
        <Field label="Priority">
          <Select data-testid="new-inv-priority" value={priority} onChange={(e) => setPriority(e.target.value)}>
            {["LOW", "MEDIUM", "HIGH", "CRITICAL"].map((p) => (
              <option key={p} value={p}>
                {label(p)}
              </option>
            ))}
          </Select>
        </Field>
        <Actions busy={m.busy} error={m.error} onClose={onClose} submitLabel="Open investigation" testId="new-inv-submit" disabled={!title.trim()} />
      </Form>
    </Dialog>
  );
}

/** Links a further finding to this investigation. A finding belongs to at most one investigation. */
export function LinkFindingDialog({ inv, open, onClose, onDone }: DialogProps & { inv: Investigation }) {
  const findings = useApi<FindingSummary[]>("/intelligence/findings?limit=200");
  const [findingId, setFindingId] = useState("");
  const f = useSubmit(onClose, onDone);
  const choices = (findings.data ?? []).filter((x) => !inv.findingIds.includes(x.findingId));
  return (
    <Dialog open={open} onClose={onClose} title="Link a finding">
      {findings.error ? (
        <FormError error={findings.error} />
      ) : (
        <Form onSubmit={() => f.submit(() => api(`/investigations/${inv.investigationId}/findings`, { method: "POST", body: { findingId } }), "Finding linked")}>
          <p className="text-sm text-slate-600">A finding that already belongs to another investigation cannot be linked; the system refuses it.</p>
          <Field label="Finding">
            <Select data-testid="link-finding-choice" value={findingId} onChange={(e) => setFindingId(e.target.value)}>
              <option value="">{findings.loading ? "Loading findings…" : "Choose a finding…"}</option>
              {choices.map((x) => (
                <option key={x.findingId} value={x.findingId}>
                  {label(x.findingType)} · {label(x.severity)} · {x.findingId.slice(0, 8)}
                </option>
              ))}
            </Select>
          </Field>
          <Actions busy={f.busy} error={f.error} onClose={onClose} submitLabel="Link finding" testId="link-finding-submit" disabled={!findingId} />
        </Form>
      )}
    </Dialog>
  );
}
