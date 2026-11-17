"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { ShieldCheck } from "lucide-react";
import { Badge, Button, Field, Input } from "@/components/ui";

type Persona = { key: string; name: string; title: string; role: string; tenant: string; actorId: string };

const TENANT_NAME: Record<string, string> = { A: "Northwind Assurance (working tenant)", B: "Another organisation (separate tenant)" };

export function LoginForm({ personas, expired, accessCode }: { personas: Persona[]; expired: boolean; accessCode: boolean }) {
  const router = useRouter();
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [token, setToken] = useState("");
  const [code, setCode] = useState("");

  async function signIn(body: { persona?: string; token?: string; accessCode?: string }, id: string) {
    setBusy(id);
    setError(null);
    try {
      const res = await fetch("/api/session", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Continuum-Console": "1" },
        body: JSON.stringify(body),
      });
      if (!res.ok) {
        const p = (await res.json().catch(() => ({}))) as { detail?: string; code?: string };
        setError(`${p.detail ?? "Sign-in failed"} (${p.code ?? res.status})`);
        return;
      }
      router.replace("/dashboard");
      router.refresh();
    } finally {
      setBusy(null);
    }
  }

  const tenants = Array.from(new Set(personas.map((p) => p.tenant)));

  return (
    <main className="flex min-h-screen items-center justify-center bg-slate-900 p-6">
      <div className="w-full max-w-2xl rounded-2xl bg-white p-8 shadow-2xl">
        <div className="mb-6 flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-lg bg-indigo-600 text-white">
            <ShieldCheck className="h-6 w-6" />
          </div>
          <div>
            <h1 className="text-lg font-semibold tracking-tight text-slate-900">CONTINUUM</h1>
            <p className="text-sm text-slate-500">Operator console: investigations and independent verification</p>
          </div>
        </div>

        {expired && (
          <div role="alert" className="mb-4 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
            Your session has ended. Sign in again.
          </div>
        )}
        {error && (
          <div role="alert" data-testid="login-error" className="mb-4 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-900">
            {error}
          </div>
        )}

        {personas.length > 0 && (
          <div>
            <div className="mb-3 flex items-center gap-2">
              <h2 className="text-sm font-semibold text-slate-900">Demonstration sign-in</h2>
              <Badge tone="amber">Synthetic identities</Badge>
            </div>
            <p className="mb-4 text-sm text-slate-500">
              Choose who you are. Each person holds one role and the system enforces what that role may do; try an action that role should not be allowed and the system will refuse it.
            </p>
            {accessCode && (
              <div className="mb-4 max-w-xs">
                <Field label="Access code" hint="Given to you with the link to this demonstration.">
                  <Input data-testid="access-code" type="password" autoComplete="off" value={code} onChange={(e) => setCode(e.target.value)} />
                </Field>
              </div>
            )}
            {tenants.map((t) => (
              <div key={t} className="mb-4">
                <div className="mb-2 text-xs font-medium tracking-wide text-slate-500 uppercase">{TENANT_NAME[t] ?? t}</div>
                <div className="grid gap-2 sm:grid-cols-2">
                  {personas
                    .filter((p) => p.tenant === t)
                    .map((p) => (
                      <button
                        key={p.key}
                        data-testid={`persona-${p.key}`}
                        disabled={busy !== null}
                        onClick={() => signIn(accessCode ? { persona: p.key, accessCode: code } : { persona: p.key }, p.key)}
                        className="rounded-lg border border-slate-200 p-3 text-left transition hover:border-indigo-400 hover:bg-indigo-50/40 disabled:opacity-60"
                      >
                        <div className="text-sm font-medium text-slate-900">{busy === p.key ? "Signing in…" : p.name}</div>
                        <div className="text-xs text-slate-500">{p.title}</div>
                        <div className="mt-1 font-mono text-[11px] text-slate-400">{p.role}</div>
                      </button>
                    ))}
                </div>
              </div>
            ))}
          </div>
        )}

        <details className="mt-2 rounded-lg border border-slate-200 p-4" open={personas.length === 0}>
          <summary className="cursor-pointer text-sm font-medium text-slate-800">Sign in with a bearer token</summary>
          <form
            className="mt-3 space-y-3"
            onSubmit={(e) => {
              e.preventDefault();
              void signIn({ token: token.trim() }, "token");
            }}
          >
            <Field label="Bearer token" hint="A token issued by the identity provider for this deployment. The backend checks it before the console accepts it.">
              <Input
                data-testid="token-input"
                autoComplete="off"
                value={token}
                onChange={(e) => setToken(e.target.value)}
                placeholder="eyJ…"
                spellCheck={false}
              />
            </Field>
            <Button type="submit" variant="primary" busy={busy === "token"} disabled={token.trim().length < 20} data-testid="token-submit">
              Sign in
            </Button>
          </form>
        </details>
      </div>
    </main>
  );
}
