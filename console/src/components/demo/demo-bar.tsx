"use client";

import { useState } from "react";
import { Compass, LogOut, RotateCcw } from "lucide-react";
import { useSession } from "@/components/session";
import { ConfirmDialog, cn } from "@/components/ui";
import { leave } from "@/lib/api";
import { fmtDateTime } from "@/lib/format";

/**
 * The strip that marks a self-service demonstration: the fictional organisation, who the visitor is
 * acting as (one of the sandbox's predefined people, each with only their own permissions), the
 * guided tour, a fresh start, and the way out.
 */
export function DemoBar({ tourOpen, onToggleTour }: { tourOpen: boolean; onToggleTour: () => void }) {
  const s = useSession();
  const [switching, setSwitching] = useState(false);
  const [restart, setRestart] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const sb = s.sandbox;
  if (!sb) return null;

  async function switchTo(key: string) {
    // Choosing the person already acting changes nothing; do not reload the page for it.
    if (key === sb?.persona) return;
    setSwitching(true);
    setError(null);
    const res = await fetch("/api/demo/persona", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Continuum-Console": "1" },
      body: JSON.stringify({ persona: key }),
    });
    if (!res.ok) {
      const p = (await res.json().catch(() => ({}))) as { detail?: string };
      setError(p.detail ?? "Could not switch person");
      setSwitching(false);
      return;
    }
    // A full reload, so that every panel reads again as the new person.
    window.location.reload();
  }

  async function startAgain() {
    setBusy(true);
    const res = await fetch("/api/demo/start", { method: "POST", headers: { "X-Continuum-Console": "1" } });
    if (res.ok) {
      // A full reload: every panel must forget the previous organisation.
      // eslint-disable-next-line @next/next/no-location-assign-relative-destination
      window.location.assign("/dashboard?tour=1");
      return;
    }
    const p = (await res.json().catch(() => ({}))) as { detail?: string };
    setError(p.detail ?? "A fresh demonstration could not be started");
    setBusy(false);
    setRestart(false);
  }

  function exit() {
    // One navigation that clears the session and lands on the introduction.
    leave("/demo/exit");
  }

  return (
    <div data-testid="demo-bar" className="border-b border-amber-300 bg-amber-50 text-amber-950">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2 px-4 py-2 text-sm sm:px-6">
        <span className="rounded-md bg-amber-500 px-2 py-0.5 text-xs font-bold tracking-wider text-slate-900" data-testid="demo-badge">
          DEMO
        </span>
        <span className="min-w-0">
          <span className="font-medium">{sb.organisation}</span>
          <span className="hidden text-amber-800 sm:inline"> · fictional organisation · ends {fmtDateTime(sb.expiresAt)}</span>
        </span>
        <label className="flex items-center gap-2">
          <span className="text-xs font-semibold">Acting as</span>
          <select
            data-testid="persona-switch"
            value={sb.persona}
            disabled={switching}
            onChange={(e) => void switchTo(e.target.value)}
            className="min-h-8 max-w-[16rem] rounded-md border-0 bg-white py-1 pr-7 pl-2 text-sm text-slate-900 shadow-sm ring-1 ring-amber-300 ring-inset focus:ring-2 focus:ring-indigo-600 focus:outline-none"
          >
            {sb.personas.map((p) => (
              <option key={p.key} value={p.key}>
                {p.name}: {p.title}
              </option>
            ))}
          </select>
        </label>
        <div className="ml-auto flex flex-wrap items-center gap-1">
          <button
            type="button"
            onClick={onToggleTour}
            aria-expanded={tourOpen}
            data-testid="tour-toggle"
            className={cn(
              "inline-flex min-h-8 items-center gap-1.5 rounded-md px-2.5 py-1 text-xs font-semibold focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none",
              tourOpen ? "bg-indigo-600 text-white hover:bg-indigo-700" : "bg-white text-indigo-800 ring-1 ring-amber-300 hover:bg-indigo-50",
            )}
          >
            <Compass className="h-4 w-4" aria-hidden="true" /> Guided tour
          </button>
          <button
            type="button"
            onClick={() => setRestart(true)}
            data-testid="demo-restart"
            className="inline-flex min-h-8 items-center gap-1.5 rounded-md px-2.5 py-1 text-xs font-medium text-amber-950 hover:bg-amber-100 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none"
          >
            <RotateCcw className="h-4 w-4" aria-hidden="true" /> Start again
          </button>
          <button
            type="button"
            onClick={exit}
            data-testid="demo-exit"
            className="inline-flex min-h-8 items-center gap-1.5 rounded-md px-2.5 py-1 text-xs font-medium text-amber-950 hover:bg-amber-100 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none"
          >
            <LogOut className="h-4 w-4" aria-hidden="true" /> Exit demo
          </button>
        </div>
      </div>
      {error && (
        <div role="alert" className="border-t border-amber-200 px-4 py-1.5 text-xs text-red-800 sm:px-6">
          {error}
        </div>
      )}
      <ConfirmDialog
        open={restart}
        title="Start again with a fresh copy?"
        confirmLabel="Start again"
        busy={busy}
        onConfirm={() => void startAgain()}
        onClose={() => setRestart(false)}
      >
        You will get a new, untouched copy of the fictional organisation. What you did in this one is left behind and cannot be reopened.
      </ConfirmDialog>
    </div>
  );
}
