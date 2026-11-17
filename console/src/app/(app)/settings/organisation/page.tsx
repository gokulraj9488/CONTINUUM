"use client";

import { useEffect, useState } from "react";
import { PageHeader, Card, CardHeader, Loading, ErrorPanel, Button, Field, Input, Textarea, FormError, KeyValue } from "@/components/ui";
import { useSession } from "@/components/session";
import { api } from "@/lib/api";
import { useApi, useMutation } from "@/lib/hooks";
import { fmtDateTime } from "@/lib/format";

type Organisation = { tenantId: string; slug: string; name: string; profile: Record<string, string>; createdAt: string };
type Event = { occurredAt: string; userId?: string; eventType: string; detail: string };

const FIELDS: [string, string][] = [
  ["industry", "Industry"],
  ["country", "Country"],
  ["size", "Size"],
  ["website", "Website"],
  ["contactEmail", "Security contact e-mail"],
];

export default function OrganisationSettingsPage() {
  const s = useSession();
  const canManage = s.product?.allowedActions.includes("organisation.manage") ?? false;
  const org = useApi<Organisation>("/organisation");
  const events = useApi<Event[]>("/organisation/events?limit=50");
  const m = useMutation();
  const [form, setForm] = useState<{ name: string; profile: Record<string, string> }>({ name: "", profile: {} });
  useEffect(() => {
    if (org.data) {
      const id = window.setTimeout(() => setForm({ name: org.data!.name, profile: { ...(org.data!.profile ?? {}) } }), 0);
      return () => window.clearTimeout(id);
    }
  }, [org.data]);
  if (org.loading) return <Loading rows={5} />;
  if (org.error) return <ErrorPanel error={org.error} onRetry={org.reload} />;
  return (
    <>
      <PageHeader title="Organisation settings" subtitle="The organisation's profile. Its data stays isolated from every other organisation." />
      <div className="grid gap-6 lg:grid-cols-3">
        <Card className="lg:col-span-2">
          <CardHeader title="Profile" />
          <form
            className="space-y-4 p-5"
            onSubmit={async (e) => {
              e.preventDefault();
              const r = await m.run(() => api<Organisation>("/organisation", { method: "PUT", body: form }), "Saved");
              if (r) org.reload();
            }}
          >
            <Field label="Name" htmlFor="name" required>
              <Input id="name" required disabled={!canManage} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} data-testid="org-name-input" />
            </Field>
            {FIELDS.map(([k, t]) => (
              <Field key={k} label={t} htmlFor={k}>
                <Input id={k} disabled={!canManage} value={form.profile[k] ?? ""} onChange={(e) => setForm({ ...form, profile: { ...form.profile, [k]: e.target.value } })} />
              </Field>
            ))}
            <Field label="Description" htmlFor="description">
              <Textarea id="description" disabled={!canManage} value={form.profile.description ?? ""} onChange={(e) => setForm({ ...form, profile: { ...form.profile, description: e.target.value } })} />
            </Field>
            <FormError error={m.error} />
            {canManage && (
              <Button variant="primary" busy={m.busy} data-testid="org-save">
                Save
              </Button>
            )}
          </form>
        </Card>
        <div className="space-y-6">
          <Card>
            <CardHeader title="Identity" />
            <div className="space-y-3 p-5 text-sm">
              <KeyValue label="Identifier">{org.data?.slug}</KeyValue>
              <KeyValue label="Created">{org.data ? fmtDateTime(org.data.createdAt) : ""}</KeyValue>
            </div>
          </Card>
          <Card>
            <CardHeader title="Access history" subtitle="Membership and access changes." />
            {events.error && <ErrorPanel error={events.error} onRetry={events.reload} />}
            <ul className="max-h-96 divide-y divide-slate-100 overflow-y-auto text-xs">
              {events.data?.map((e, i) => (
                <li key={i} className="px-5 py-2">
                  <div className="font-medium text-slate-800">{e.eventType.replaceAll("_", " ").toLowerCase()}</div>
                  <div className="text-slate-500">{fmtDateTime(e.occurredAt)}</div>
                </li>
              ))}
            </ul>
          </Card>
        </div>
      </div>
    </>
  );
}
