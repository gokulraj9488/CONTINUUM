"use client";

import { useState } from "react";
import { ShieldCheck } from "lucide-react";
import { PageHeader, Card, CardHeader, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Button, Field, Input, Select, FormError } from "@/components/ui";
import { useSession } from "@/components/session";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";

/**
 * FR-A-02: per-tenant roles and permissions. Administrators define custom roles from the actions the
 * product already offers and grant or revoke permissions of the built-in human roles. Every change is
 * a new, audited policy version. The backend refuses anything that would grant an AI or system
 * action, weaken separation of duties, or lock administrators out.
 */
type RoleView = { role: string; custom: boolean; allowed: string[]; denied: string[] };
type ChangeView = { changeId: number; policyVersion: number; role: string; action: string; change: "GRANT" | "REVOKE"; reason: string; recordedAt: string; recordedBy: string };
type PolicyView = { version: number; roles: RoleView[]; delegableActions: string[]; lockedForTenantAdmin: string[]; changes: ChangeView[] };

const CUSTOM = /^custom_[a-z][a-z0-9_]{2,39}$/;

export default function RolesPage() {
  const s = useSession();
  const canManage = s.product?.allowedActions.includes("platform.policy.manage") ?? false;
  const policy = useApi<PolicyView>("/platform/policy");
  const m = useMutation();
  const [form, setForm] = useState({ change: "GRANT" as "GRANT" | "REVOKE", role: "", newRole: "", action: "", reason: "" });

  const role = form.role === "__new" ? form.newRole.trim() : form.role;
  const roleValid = form.role === "__new" ? CUSTOM.test(role) : role.length > 0;
  const ready = roleValid && form.action.length > 0 && form.reason.trim().length > 0;

  return (
    <>
      <PageHeader
        title="Roles and permissions"
        subtitle="Define custom roles from the actions CONTINUUM already has, and grant or revoke permissions of the built-in roles. Every change is a new, audited policy version. AI and system actions can never be granted, separation of duties always applies, and administrators cannot lock themselves out."
      />
      <FormError error={m.error} />
      {policy.loading && <Loading rows={5} />}
      {policy.error && <ErrorPanel error={policy.error} onRetry={policy.reload} />}
      {policy.data && (
        <>
          <Card>
            <CardHeader title={`Roles (policy version ${policy.data.version})`} subtitle="Allowed actions per role. Denials always win over grants." />
            {policy.data.roles.length === 0 ? (
              <EmptyState title="No roles" />
            ) : (
              <Table testId="roles-table">
                <thead>
                  <tr>
                    <th className={th}>Role</th>
                    <th className={th}>Allowed actions</th>
                  </tr>
                </thead>
                <tbody>
                  {policy.data.roles.map((r) => (
                    <tr key={r.role} data-testid={`role-${r.role}`}>
                      <td className={`${td} whitespace-nowrap`}>
                        <div className="font-medium text-slate-900">{label(r.role)}</div>
                        {r.custom && <Badge tone="violet">Custom</Badge>}
                      </td>
                      <td className={`${td} text-xs text-slate-600`}>{r.allowed.join(", ") || "none"}</td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            )}
          </Card>

          {canManage && (
            <div className="mt-6 grid gap-6 lg:grid-cols-2">
              <Card>
                <CardHeader title="Change a permission" subtitle="A reason is required and is kept with the change." />
                <form
                  className="space-y-3 p-5"
                  data-testid="policy-change-form"
                  onSubmit={async (e) => {
                    e.preventDefault();
                    const item = { role, action: form.action };
                    const ok = await m.run(
                      () =>
                        api("/platform/policy/changes", {
                          method: "POST",
                          body: { reason: form.reason.trim(), grant: form.change === "GRANT" ? [item] : [], revoke: form.change === "REVOKE" ? [item] : [] },
                        }),
                      form.change === "GRANT" ? "Permission granted" : "Permission revoked",
                    );
                    if (ok) {
                      setForm({ ...form, action: "", reason: "" });
                      policy.reload();
                    }
                  }}
                >
                  <Field label="Change" htmlFor="pc-change">
                    <Select id="pc-change" value={form.change} onChange={(e) => setForm({ ...form, change: e.target.value as "GRANT" | "REVOKE" })} data-testid="policy-change-kind">
                      <option value="GRANT">Grant</option>
                      <option value="REVOKE">Revoke</option>
                    </Select>
                  </Field>
                  <Field label="Role" htmlFor="pc-role">
                    <Select id="pc-role" value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value })} data-testid="policy-change-role">
                      <option value="">Choose a role</option>
                      {policy.data.roles.map((r) => (
                        <option key={r.role} value={r.role}>
                          {label(r.role)}
                        </option>
                      ))}
                      {form.change === "GRANT" && <option value="__new">New custom role…</option>}
                    </Select>
                  </Field>
                  {form.role === "__new" && (
                    <Field label="Custom role name" htmlFor="pc-new" hint="custom_ followed by 3 to 40 lower-case letters, digits or underscores, e.g. custom_access_reviewer">
                      <Input id="pc-new" value={form.newRole} onChange={(e) => setForm({ ...form, newRole: e.target.value })} data-testid="policy-change-new-role" />
                    </Field>
                  )}
                  <Field label="Action" htmlFor="pc-action">
                    <Select id="pc-action" value={form.action} onChange={(e) => setForm({ ...form, action: e.target.value })} data-testid="policy-change-action">
                      <option value="">Choose an action</option>
                      {policy.data.delegableActions.map((a) => (
                        <option key={a} value={a}>
                          {a}
                        </option>
                      ))}
                    </Select>
                  </Field>
                  <Field label="Reason" htmlFor="pc-reason" required>
                    <Input id="pc-reason" maxLength={300} value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} data-testid="policy-change-reason" />
                  </Field>
                  <Button variant="primary" type="submit" busy={m.busy} disabled={!ready} data-testid="policy-change-submit">
                    <ShieldCheck className="h-4 w-4" /> Record the change
                  </Button>
                  <p className="text-xs text-slate-500">Administrators always keep: {policy.data.lockedForTenantAdmin.join(", ")}.</p>
                </form>
              </Card>
              <Card>
                <CardHeader title="Change history" subtitle="Append-only; also in the audit trail." />
                {policy.data.changes.length === 0 ? (
                  <EmptyState title="No changes yet">The organisation uses the product defaults.</EmptyState>
                ) : (
                  <Table testId="policy-changes">
                    <thead>
                      <tr>
                        <th className={th}>When</th>
                        <th className={th}>Change</th>
                        <th className={th}>Reason</th>
                      </tr>
                    </thead>
                    <tbody>
                      {policy.data.changes.map((c) => (
                        <tr key={c.changeId}>
                          <td className={`${td} whitespace-nowrap text-xs`}>{fmtDateTime(c.recordedAt)}</td>
                          <td className={`${td} text-xs`}>
                            <Badge tone={c.change === "GRANT" ? "green" : "amber"}>{c.change === "GRANT" ? "Granted" : "Revoked"}</Badge> {c.action} for {label(c.role)} (v{c.policyVersion})
                          </td>
                          <td className={`${td} text-xs text-slate-600`}>{c.reason}</td>
                        </tr>
                      ))}
                    </tbody>
                  </Table>
                )}
              </Card>
            </div>
          )}
        </>
      )}
    </>
  );
}
