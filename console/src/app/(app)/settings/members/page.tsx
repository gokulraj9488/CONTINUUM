"use client";

import { useState } from "react";
import { UserPlus, Copy } from "lucide-react";
import { PageHeader, Card, CardHeader, Table, th, td, Loading, EmptyState, ErrorPanel, Badge, Button, Field, Input, Select, FormError, ConfirmDialog, Dialog, Checkbox } from "@/components/ui";
import { useSession } from "@/components/session";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";
import { needsAuthenticator } from "@/lib/mfa-policy";

type Member = {
  membershipId: string;
  userId: string;
  email: string;
  displayName: string;
  productRole: string;
  productRoleLabel: string;
  status: string;
  policyRoles: string[];
  you: boolean;
  actorId: string;
};
type PolicyRoles = { roles: { role: string; custom: boolean }[] };
type Invitation = { id: string; email: string; productRole: string; createdAt: string; expiresAt: string; status: string; acceptUrl?: string; emailed: boolean };

const ROLES = [
  ["ORGANISATION_OWNER", "Organisation owner"],
  ["ORGANISATION_ADMIN", "Organisation administrator"],
  ["GRC_MANAGER", "GRC manager"],
  ["RISK_ANALYST", "Risk analyst"],
  ["INVESTIGATOR", "Investigator"],
  ["AUDITOR", "Auditor (read-only)"],
] as const;

export default function MembersPage() {
  const s = useSession();
  const canManage = s.product?.allowedActions.includes("organisation.member.manage") ?? false;
  const members = useApi<Member[]>("/organisation/members");
  const invitations = useApi<Invitation[]>(canManage ? "/organisation/invitations" : null);
  const m = useMutation();
  const [invite, setInvite] = useState({ email: "", role: "RISK_ANALYST" });
  const [created, setCreated] = useState<Invitation | null>(null);
  const [confirm, setConfirm] = useState<{ member: Member; action: "suspend" | "remove" } | null>(null);
  // FR-A-02: custom roles defined under Roles and permissions, assigned here with a reason.
  const canEditPolicy = s.product?.allowedActions.includes("platform.policy.read") ?? false;
  const policy = useApi<PolicyRoles>(canManage && canEditPolicy ? "/platform/policy" : null);
  const customRoles = (policy.data?.roles ?? []).filter((r) => r.custom).map((r) => r.role);
  const [assign, setAssign] = useState<{ member: Member; roles: string[]; reason: string } | null>(null);

  async function act(path: string, body: unknown, ok: string) {
    // Most of these answer 204 (no body): success is the absence of an error.
    const done = await m.run(async () => {
      await api(path, { method: "POST", body });
      return true;
    }, ok);
    if (done) members.reload();
  }

  return (
    <>
      <PageHeader
        title="Users and roles"
        subtitle="Each product role is a fixed bundle of permissions; separation of duties always applies (nobody approves their own request). Removing a role or suspending a member keeps the full history. Every role except Risk analyst (owner, administrator, GRC manager, investigator, auditor, and any custom role with approval, administration, attestation or raw-data permissions) requires an authenticator app."
      />
      <FormError error={m.error} />
      <Card>
        <CardHeader title="Members" />
        {members.loading && <Loading rows={4} />}
        {members.error && <ErrorPanel error={members.error} onRetry={members.reload} />}
        {members.data && members.data.length === 0 && <EmptyState title="No members" />}
        {members.data && members.data.length > 0 && (
          <Table testId="members-table">
            <thead>
              <tr>
                <th className={th}>Person</th>
                <th className={th}>Product role</th>
                <th className={th}>Permissions</th>
                <th className={th}>Status</th>
                {canManage && <th className={th}></th>}
              </tr>
            </thead>
            <tbody>
              {members.data.map((x) => (
                <tr key={x.membershipId} data-testid={`member-${x.email}`}>
                  <td className={td}>
                    <div className="font-medium text-slate-900">
                      {x.displayName} {x.you && <span className="text-xs text-slate-500">(you)</span>}
                    </div>
                    <div className="text-xs text-slate-500">{x.email}</div>
                  </td>
                  <td className={td}>
                    {canManage && !x.you && x.status !== "REMOVED" ? (
                      <Select
                        aria-label={`Role of ${x.displayName}`}
                        value={x.productRole}
                        data-testid="member-role"
                        onChange={(e) => act(`/organisation/members/${x.membershipId}/role`, { role: e.target.value }, "Role changed")}
                      >
                        {ROLES.map(([v, t]) => (
                          <option key={v} value={v}>
                            {t}
                          </option>
                        ))}
                      </Select>
                    ) : (
                      x.productRoleLabel
                    )}
                  </td>
                  <td className={`${td} text-xs text-slate-500`}>
                    {x.policyRoles.map(label).join(", ") || "none"}
                    {canManage && customRoles.length > 0 && x.status === "ACTIVE" && (
                      <div className="mt-1">
                        <Button
                          small
                          data-testid="member-custom-roles"
                          onClick={() => setAssign({ member: x, roles: x.policyRoles.filter((r) => r.startsWith("custom_")), reason: "" })}
                        >
                          Custom roles
                        </Button>
                      </div>
                    )}
                  </td>
                  <td className={td}>
                    <Badge tone={x.status === "ACTIVE" ? "green" : x.status === "SUSPENDED" ? "amber" : "slate"} testId="member-status">
                      {label(x.status)}
                    </Badge>
                  </td>
                  {canManage && (
                    <td className={`${td} whitespace-nowrap`}>
                      {!x.you && x.status === "ACTIVE" && (
                        <Button small onClick={() => setConfirm({ member: x, action: "suspend" })} data-testid="member-suspend">
                          Suspend
                        </Button>
                      )}
                      {!x.you && x.status === "SUSPENDED" && (
                        <Button small onClick={() => act(`/organisation/members/${x.membershipId}/reactivate`, {}, "Member reactivated")} data-testid="member-reactivate">
                          Reactivate
                        </Button>
                      )}
                      {!x.you && x.status !== "REMOVED" && (
                        <Button small className="ml-2" onClick={() => setConfirm({ member: x, action: "remove" })}>
                          Remove
                        </Button>
                      )}
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>

      {canManage && (
        <div className="mt-6 grid gap-6 lg:grid-cols-2">
          <Card>
            <CardHeader title="Invite a person" subtitle="The invitation is valid for 7 days. Without e-mail delivery, share the link yourself." />
            <form
              className="space-y-3 p-5"
              onSubmit={async (e) => {
                e.preventDefault();
                const r = await m.run(() => api<Invitation>("/organisation/invitations", { method: "POST", body: invite }), "Invitation created");
                if (r) {
                  setCreated(r);
                  invitations.reload();
                  setInvite({ email: "", role: invite.role });
                }
              }}
            >
              <Field label="E-mail address" htmlFor="inv-email" required>
                <Input id="inv-email" type="email" required value={invite.email} onChange={(e) => setInvite({ ...invite, email: e.target.value })} data-testid="invite-email" />
              </Field>
              <Field label="Product role" htmlFor="inv-role">
                <Select id="inv-role" value={invite.role} onChange={(e) => setInvite({ ...invite, role: e.target.value })} data-testid="invite-role">
                  {ROLES.filter(([v]) => v !== "ORGANISATION_OWNER").map(([v, t]) => (
                    <option key={v} value={v}>
                      {t}
                      {needsAuthenticator(v) ? " (needs an authenticator)" : ""}
                    </option>
                  ))}
                </Select>
              </Field>
              <Button variant="primary" busy={m.busy} data-testid="invite-submit">
                <UserPlus className="h-4 w-4" /> Invite
              </Button>
              {created?.acceptUrl && (
                <div className="rounded-lg bg-slate-50 p-3 text-xs" data-testid="invite-link-box">
                  <div className="mb-1 font-medium text-slate-700">{created.emailed ? "Sent by e-mail. The link is also here:" : "E-mail is not configured. Share this link with the person:"}</div>
                  <div className="flex items-center gap-2">
                    <code className="block flex-1 break-all" data-testid="invite-link">
                      {created.acceptUrl}
                    </code>
                    <button type="button" aria-label="Copy the link" onClick={() => navigator.clipboard?.writeText(created.acceptUrl ?? "")}>
                      <Copy className="h-4 w-4 text-slate-500" />
                    </button>
                  </div>
                </div>
              )}
            </form>
          </Card>
          <Card>
            <CardHeader title="Invitations" />
            {invitations.error && <ErrorPanel error={invitations.error} onRetry={invitations.reload} />}
            {invitations.data && invitations.data.length === 0 && <EmptyState title="No invitations" />}
            <ul className="divide-y divide-slate-100">
              {invitations.data?.map((i) => (
                <li key={i.id} className="flex items-center justify-between gap-3 px-5 py-3 text-sm">
                  <span>
                    <span className="block text-slate-900">{i.email}</span>
                    <span className="text-xs text-slate-500">
                      {label(i.productRole)} · until {fmtDateTime(i.expiresAt)}
                    </span>
                  </span>
                  <span className="flex items-center gap-2">
                    <Badge tone={i.status === "PENDING" ? "blue" : i.status === "ACCEPTED" ? "green" : "slate"}>{label(i.status)}</Badge>
                    {i.status === "PENDING" && (
                      <Button
                        small
                        onClick={async () => {
                          await m.run(() => api(`/organisation/invitations/${i.id}/revoke`, { method: "POST" }), "Invitation revoked");
                          invitations.reload();
                        }}
                      >
                        Revoke
                      </Button>
                    )}
                  </span>
                </li>
              ))}
            </ul>
          </Card>
        </div>
      )}
      <ConfirmDialog
        open={!!confirm}
        title={confirm?.action === "remove" ? "Remove this member?" : "Suspend this member?"}
        confirmLabel={confirm?.action === "remove" ? "Remove" : "Suspend"}
        onClose={() => setConfirm(null)}
        onConfirm={async () => {
          if (!confirm) return;
          const c = confirm;
          setConfirm(null);
          await act(`/organisation/members/${c.member.membershipId}/${c.action}`, { reason: c.action === "remove" ? "removed by an administrator" : "suspended by an administrator" }, c.action === "remove" ? "Member removed" : "Member suspended");
        }}
      >
        {confirm?.action === "remove"
          ? `${confirm?.member.displayName} loses every role in this organisation. Their history stays.`
          : `${confirm?.member.displayName} loses access at once, until reactivated.`}
      </ConfirmDialog>
      <Dialog open={assign !== null} title={`Custom roles of ${assign?.member.displayName ?? ""}`} onClose={() => setAssign(null)}>
        {assign && (
          <form
            className="space-y-3"
            data-testid="custom-roles-form"
            onSubmit={async (e) => {
              e.preventDefault();
              const ok = await m.run(
                () => api(`/platform/actors/${assign.member.actorId}/custom-roles`, { method: "PUT", body: { customRoles: assign.roles, reason: assign.reason.trim() } }),
                "Custom roles saved",
              );
              if (ok) {
                setAssign(null);
                members.reload();
              }
            }}
          >
            {customRoles.map((r) => (
              <Checkbox
                key={r}
                label={label(r)}
                checked={assign.roles.includes(r)}
                onChange={(e) => setAssign({ ...assign, roles: e.target.checked ? [...assign.roles, r] : assign.roles.filter((x) => x !== r) })}
                data-testid={`custom-role-${r}`}
              />
            ))}
            <Field label="Reason" htmlFor="cr-reason" required>
              <Input id="cr-reason" maxLength={300} value={assign.reason} onChange={(e) => setAssign({ ...assign, reason: e.target.value })} data-testid="custom-roles-reason" />
            </Field>
            <Button variant="primary" type="submit" busy={m.busy} disabled={assign.reason.trim().length === 0} data-testid="custom-roles-save">
              Save
            </Button>
          </form>
        )}
      </Dialog>
    </>
  );
}
