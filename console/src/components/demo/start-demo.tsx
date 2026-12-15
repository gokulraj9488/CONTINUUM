"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowRight, Loader2 } from "lucide-react";

/** Starts a fresh demonstration sandbox, or continues the visitor's current one. */
export function StartDemo({ inSandbox, accessCode = false }: { inSandbox: boolean; accessCode?: boolean }) {
  const router = useRouter();
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function start() {
    setBusy(true);
    setError(null);
    try {
      const res = await fetch("/api/demo/start", {
        method: "POST",
        headers: { "X-Continuum-Console": "1", "Content-Type": "application/json" },
        body: JSON.stringify(accessCode ? { accessCode: code } : {}),
      });
      if (!res.ok) {
        const p = (await res.json().catch(() => ({}))) as { detail?: string };
        setError(p.detail ?? "The demonstration could not be started. Please try again in a moment.");
        setBusy(false);
        return;
      }
      router.push("/dashboard?tour=1");
      router.refresh();
    } catch {
      setError("The demonstration could not be reached. Please try again in a moment.");
      setBusy(false);
    }
  }

  return (
    <div className="space-y-3">
      {accessCode && (
        <div>
          <label htmlFor="demo-access-code" className="block text-sm font-medium text-slate-800">
            Access code
          </label>
          <input
            id="demo-access-code"
            data-testid="demo-access-code"
            type="password"
            autoComplete="off"
            value={code}
            onChange={(e) => setCode(e.target.value)}
            className="mt-1 block w-64 rounded-lg border border-slate-300 px-3 py-2 text-sm focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none"
          />
          <p className="mt-1 text-xs text-slate-600">This demonstration is shared with invited people only; use the code you were given.</p>
        </div>
      )}
      <div className="flex flex-wrap gap-3">
        <button
          type="button"
          onClick={start}
          disabled={busy || (accessCode && !code)}
          aria-busy={busy || undefined}
          data-testid="start-demo"
          className="inline-flex min-h-11 items-center gap-2 rounded-lg bg-indigo-600 px-5 py-3 text-base font-semibold text-white shadow-sm hover:bg-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-2 focus-visible:outline-none disabled:opacity-60"
        >
          {busy ? <Loader2 className="h-5 w-5 animate-spin" aria-hidden="true" /> : null}
          {busy ? "Preparing your organisation…" : inSandbox ? "Start again with a fresh copy" : "Start the demo"}
          {!busy && <ArrowRight className="h-5 w-5" aria-hidden="true" />}
        </button>
        {inSandbox && !busy && (
          <a
            href="/dashboard?tour=1"
            data-testid="continue-demo"
            className="inline-flex min-h-11 items-center rounded-lg bg-white px-5 py-3 text-base font-medium text-slate-800 shadow-sm ring-1 ring-slate-300 ring-inset hover:bg-slate-50"
          >
            Continue my demonstration
          </a>
        )}
      </div>
      {busy && (
        <p className="text-sm text-slate-600" role="status">
          CONTINUUM is building your organisation through its real pipeline: people, accounts, rules, findings and two investigations. This usually takes a few seconds, and up to half a minute.
        </p>
      )}
      {error && (
        <p role="alert" className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-900" data-testid="start-demo-error">
          {error}
        </p>
      )}
    </div>
  );
}
