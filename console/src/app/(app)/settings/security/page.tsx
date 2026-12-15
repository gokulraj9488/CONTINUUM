"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { MonitorSmartphone, ShieldCheck } from "lucide-react";
import { PageHeader, Card, CardHeader, Badge, Button, Field, Input, FormError, Loading } from "@/components/ui";
import { useSession } from "@/components/session";
import { ApiError } from "@/lib/api";
import { auth, message } from "@/components/product/auth-forms";
import { fmtDateTime } from "@/lib/format";

type SessionInfo = { sessionId: string; authMethod: string; provider?: string; createdAt: string; lastSeenAt: string; expiresAt: string; current: boolean };

export default function SecuritySettingsPage() {
  const s = useSession();
  const [sessions, setSessions] = useState<SessionInfo[] | null>(null);
  const [error, setError] = useState<ApiError | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [pw, setPw] = useState({ currentPassword: "", newPassword: "" });
  const [mfaPassword, setMfaPassword] = useState("");
  const [tick, setTick] = useState(0);
  useEffect(() => {
    auth<SessionInfo[]>("sessions", undefined, "GET")
      .then(setSessions)
      .catch((e) => setError(e instanceof ApiError ? e : null));
  }, [tick]);
  async function run(fn: () => Promise<unknown>, ok: string) {
    setError(null);
    setNotice(null);
    try {
      await fn();
      setNotice(ok);
      setTick((t) => t + 1);
    } catch (e) {
      setError(e instanceof ApiError ? e : new ApiError(0, {}));
    }
  }
  return (
    <>
      <PageHeader title="Security and signing" subtitle="Your sign-in, your authenticator and your sessions. Records are signed by the platform; see the verification page for keys and signatures." />
      {error && (
        <div role="alert" className="mb-4 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {message(error)}
        </div>
      )}
      {notice && <div className="mb-4 rounded-lg border border-green-200 bg-green-50 px-3 py-2 text-sm text-green-800">{notice}</div>}
      <div className="grid gap-6 lg:grid-cols-2">
        <Card>
          <CardHeader title="Two-step verification" />
          <div className="space-y-3 p-5 text-sm">
            {s.product?.mfaEnabled ? (
              <>
                <Badge tone="green" icon={ShieldCheck}>
                  Authenticator enrolled
                </Badge>
                <form
                  className="space-y-2"
                  onSubmit={(e) => {
                    e.preventDefault();
                    run(() => auth("mfa/disable", { password: mfaPassword }), "Authenticator removed");
                  }}
                >
                  <Field label="Remove it (confirm with your password)" htmlFor="mfa-pw">
                    <Input id="mfa-pw" type="password" value={mfaPassword} onChange={(e) => setMfaPassword(e.target.value)} />
                  </Field>
                  <Button small>Remove the authenticator</Button>
                </form>
              </>
            ) : (
              <>
                <Badge tone="amber">Not enrolled</Badge>
                <p className="text-slate-600">An authenticator protects your account if your password is exposed.</p>
                <Link href="/login/mfa" className="text-indigo-700 hover:underline">
                  Set up an authenticator
                </Link>
              </>
            )}
          </div>
        </Card>
        <Card>
          <CardHeader title="Change your password" subtitle="Your other sessions end." />
          <form
            className="space-y-3 p-5"
            onSubmit={(e) => {
              e.preventDefault();
              run(() => auth("password/change", pw), "Password changed; your other sessions have ended");
              setPw({ currentPassword: "", newPassword: "" });
            }}
          >
            <Field label="Current password" htmlFor="cur">
              <Input id="cur" type="password" autoComplete="current-password" value={pw.currentPassword} onChange={(e) => setPw({ ...pw, currentPassword: e.target.value })} />
            </Field>
            <Field label="New password" htmlFor="new" hint="At least 12 characters">
              <Input id="new" type="password" autoComplete="new-password" minLength={12} value={pw.newPassword} onChange={(e) => setPw({ ...pw, newPassword: e.target.value })} />
            </Field>
            <Button variant="primary">Change the password</Button>
          </form>
        </Card>
        <Card className="lg:col-span-2">
          <CardHeader title="Your sessions" subtitle="Revoking a session signs that device out within 15 seconds." />
          {!sessions && !error && <Loading rows={2} />}
          <ul className="divide-y divide-slate-100" data-testid="sessions">
            {sessions?.map((x) => (
              <li key={x.sessionId} className="flex items-center justify-between gap-3 px-5 py-3 text-sm">
                <span className="flex items-center gap-3">
                  <MonitorSmartphone className="h-4 w-4 text-slate-500" />
                  <span>
                    <span className="block text-slate-900">
                      {x.authMethod === "OIDC" ? `Single sign-on (${x.provider})` : "Password"} {x.current && <Badge tone="indigo">this session</Badge>}
                    </span>
                    <span className="text-xs text-slate-500">
                      signed in {fmtDateTime(x.createdAt)} · last active {fmtDateTime(x.lastSeenAt)}
                    </span>
                  </span>
                </span>
                {!x.current && (
                  <Button small onClick={() => run(() => auth("sessions/revoke", { sessionId: x.sessionId }), "Session revoked")} data-testid="revoke-session">
                    Revoke
                  </Button>
                )}
              </li>
            ))}
          </ul>
        </Card>
      </div>
      <FormError error={null} />
    </>
  );
}
