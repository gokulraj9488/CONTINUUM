"use client";

import { createContext, useCallback, useContext, useMemo, useState } from "react";
import type { ReactNode } from "react";
import { CheckCircle2, ShieldAlert, X } from "lucide-react";
import type { ApiError } from "@/lib/api";

type Toast = { id: number; kind: "success" | "error"; title: string; detail?: string; code?: string };

type Notify = {
  success: (title: string) => void;
  error: (e: ApiError) => void;
};

const Ctx = createContext<Notify>({ success: () => {}, error: () => {} });

export function useNotify(): Notify {
  return useContext(Ctx);
}

let counter = 0;

/**
 * Notices. A refusal by the server (not permitted, rule broken, state conflict) stays on screen
 * until dismissed and shows the server's own code, so a forbidden action is visibly rejected.
 */
export function NotifyProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const dismiss = useCallback((id: number) => setToasts((t) => t.filter((x) => x.id !== id)), []);

  const value = useMemo<Notify>(
    () => ({
      success: (title) => {
        const id = ++counter;
        setToasts((t) => [...t, { id, kind: "success", title }]);
        setTimeout(() => dismiss(id), 5000);
      },
      error: (e) => {
        const id = ++counter;
        const forbidden = e.status === 403;
        setToasts((t) => [
          ...t,
          {
            id,
            kind: "error",
            title: forbidden ? "Not permitted" : e.status === 409 || e.status === 422 || e.status === 400 ? "Refused by the system" : "Something went wrong",
            detail: e.problem.detail ?? e.message,
            code: e.code,
          },
        ]);
      },
    }),
    [dismiss],
  );

  return (
    <Ctx.Provider value={value}>
      {children}
      <div className="pointer-events-none fixed right-4 bottom-4 z-50 flex w-96 max-w-[calc(100vw-2rem)] flex-col gap-2">
        {toasts.map((t) => (
          <div
            key={t.id}
            role={t.kind === "error" ? "alert" : "status"}
            data-testid={t.kind === "error" ? "toast-error" : "toast-success"}
            className={`pointer-events-auto flex gap-3 rounded-lg border p-3 shadow-lg ${
              t.kind === "error" ? "border-red-200 bg-red-50 text-red-900" : "border-emerald-200 bg-emerald-50 text-emerald-900"
            }`}
          >
            {t.kind === "error" ? <ShieldAlert className="mt-0.5 h-5 w-5 shrink-0" /> : <CheckCircle2 className="mt-0.5 h-5 w-5 shrink-0" />}
            <div className="min-w-0 flex-1 text-sm">
              <div className="font-semibold">{t.title}</div>
              {t.detail && <div className="mt-0.5 break-words">{t.detail}</div>}
              {t.code && <div className="mt-1 font-mono text-xs opacity-70">{t.code}</div>}
            </div>
            <button aria-label="Dismiss" onClick={() => dismiss(t.id)} className="h-5 w-5 shrink-0 opacity-60 hover:opacity-100">
              <X className="h-4 w-4" />
            </button>
          </div>
        ))}
      </div>
    </Ctx.Provider>
  );
}
