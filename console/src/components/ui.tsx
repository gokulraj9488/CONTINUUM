"use client";

import { useEffect, useRef, useState } from "react";
import type { ButtonHTMLAttributes, InputHTMLAttributes, ReactNode, SelectHTMLAttributes, TextareaHTMLAttributes } from "react";
import { AlertTriangle, Ban, Inbox, Loader2, X } from "lucide-react";
import type { ApiError } from "@/lib/api";
import { label } from "@/lib/format";

export function cn(...parts: (string | false | null | undefined)[]): string {
  return parts.filter(Boolean).join(" ");
}

/* ------------------------------------------------------------------ surfaces */

export function Card({ children, className }: { children: ReactNode; className?: string }) {
  return <section className={cn("rounded-xl border border-slate-200 bg-white shadow-sm", className)}>{children}</section>;
}

export function CardHeader({ title, subtitle, actions }: { title: ReactNode; subtitle?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="flex items-start justify-between gap-4 border-b border-slate-100 px-5 py-3.5">
      <div>
        <h2 className="text-sm font-semibold tracking-tight text-slate-900">{title}</h2>
        {subtitle && <p className="mt-0.5 text-xs text-slate-500">{subtitle}</p>}
      </div>
      {actions && <div className="flex shrink-0 items-center gap-2">{actions}</div>}
    </div>
  );
}

export function PageHeader({ title, subtitle, actions }: { title: ReactNode; subtitle?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="mb-6 flex flex-wrap items-end justify-between gap-3">
      <div>
        <h1 className="text-xl font-semibold tracking-tight text-slate-900">{title}</h1>
        {subtitle && <p className="mt-1 text-sm text-slate-500">{subtitle}</p>}
      </div>
      {actions && <div className="flex items-center gap-2">{actions}</div>}
    </div>
  );
}

/* ------------------------------------------------------------------ badges */

type Tone = "slate" | "red" | "orange" | "amber" | "green" | "blue" | "indigo" | "violet" | "sky";

const TONES: Record<Tone, string> = {
  slate: "bg-slate-100 text-slate-700 ring-slate-200",
  red: "bg-red-50 text-red-700 ring-red-200",
  orange: "bg-orange-50 text-orange-700 ring-orange-200",
  amber: "bg-amber-50 text-amber-800 ring-amber-200",
  green: "bg-emerald-50 text-emerald-700 ring-emerald-200",
  blue: "bg-blue-50 text-blue-700 ring-blue-200",
  indigo: "bg-indigo-50 text-indigo-700 ring-indigo-200",
  violet: "bg-violet-50 text-violet-700 ring-violet-200",
  sky: "bg-sky-50 text-sky-700 ring-sky-200",
};

export function Badge({ tone = "slate", children, title, testId }: { tone?: Tone; children: ReactNode; title?: string; testId?: string }) {
  return (
    <span
      title={title}
      data-testid={testId}
      className={cn("inline-flex items-center rounded-full px-2 py-0.5 text-xs font-medium whitespace-nowrap ring-1 ring-inset", TONES[tone])}
    >
      {children}
    </span>
  );
}

const PRIORITY_TONE: Record<string, Tone> = { CRITICAL: "red", HIGH: "orange", MEDIUM: "amber", LOW: "slate" };
export function PriorityBadge({ value }: { value?: string }) {
  return value ? <Badge tone={PRIORITY_TONE[value] ?? "slate"}>{label(value)}</Badge> : null;
}

const STATE_TONE: Record<string, Tone> = {
  PROPOSED: "slate",
  OPEN: "sky",
  INVESTIGATING: "blue",
  AWAITING_APPROVAL: "violet",
  AWAITING_ACTION: "amber",
  ACTION_CLAIMED: "amber",
  AWAITING_VERIFICATION: "indigo",
  VERIFIED: "green",
  CLOSED: "slate",
  REQUESTED: "sky",
  IN_PROGRESS: "blue",
  COMPLETED_CLAIMED: "amber",
  VERIFICATION_FAILED: "red",
  WITHDRAWN: "slate",
};
export function StateBadge({ value, testId }: { value?: string; testId?: string }) {
  return value ? (
    <Badge tone={STATE_TONE[value] ?? "slate"} testId={testId}>
      {label(value)}
    </Badge>
  ) : null;
}

const RESULT_TONE: Record<string, Tone> = { VERIFIED: "green", FAILED: "red", INCONCLUSIVE: "amber", APPROVED: "green", REJECTED: "red" };
export function ResultBadge({ value, testId }: { value?: string | null; testId?: string }) {
  return value ? (
    <Badge tone={RESULT_TONE[value] ?? "slate"} testId={testId}>
      {label(value)}
    </Badge>
  ) : (
    <Badge tone="slate" testId={testId}>
      Not yet verified
    </Badge>
  );
}

/* ------------------------------------------------------------------ controls */

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & { variant?: "primary" | "secondary" | "danger" | "ghost"; busy?: boolean; small?: boolean };

export function Button({ variant = "secondary", busy, small, className, children, disabled, ...rest }: ButtonProps) {
  const styles = {
    primary: "bg-indigo-600 text-white hover:bg-indigo-500 focus-visible:outline-indigo-600 disabled:bg-indigo-300",
    secondary: "bg-white text-slate-800 ring-1 ring-inset ring-slate-300 hover:bg-slate-50 disabled:text-slate-400",
    danger: "bg-white text-red-700 ring-1 ring-inset ring-red-300 hover:bg-red-50 disabled:text-red-300",
    ghost: "text-slate-600 hover:bg-slate-100 disabled:text-slate-300",
  }[variant];
  return (
    <button
      {...rest}
      disabled={disabled || busy}
      className={cn(
        "inline-flex items-center justify-center gap-1.5 rounded-lg font-medium transition focus-visible:outline-2 focus-visible:outline-offset-2 disabled:cursor-not-allowed",
        small ? "px-2.5 py-1 text-xs" : "px-3.5 py-2 text-sm",
        styles,
        className,
      )}
    >
      {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
      {children}
    </button>
  );
}

const FIELD = "block w-full rounded-lg border-0 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm ring-1 ring-inset ring-slate-300 placeholder:text-slate-400 focus:ring-2 focus:ring-indigo-600 disabled:bg-slate-50";

export function Field({ label: text, hint, children, htmlFor }: { label: string; hint?: string; children: ReactNode; htmlFor?: string }) {
  return (
    <div>
      <label htmlFor={htmlFor} className="mb-1 block text-xs font-medium text-slate-700">
        {text}
      </label>
      {children}
      {hint && <p className="mt-1 text-xs text-slate-500">{hint}</p>}
    </div>
  );
}

export function Input(props: InputHTMLAttributes<HTMLInputElement>) {
  return <input {...props} className={cn(FIELD, props.className)} />;
}
export function Select(props: SelectHTMLAttributes<HTMLSelectElement>) {
  return <select {...props} className={cn(FIELD, props.className)} />;
}
export function Textarea(props: TextareaHTMLAttributes<HTMLTextAreaElement>) {
  return <textarea rows={3} {...props} className={cn(FIELD, props.className)} />;
}

/* ------------------------------------------------------------------ states */

export function Loading({ rows = 3, label: text = "Loading" }: { rows?: number; label?: string }) {
  return (
    <div role="status" aria-label={text} data-testid="loading" className="space-y-3 p-5">
      {Array.from({ length: rows }).map((_, i) => (
        <div key={i} className="h-4 animate-pulse rounded bg-slate-100" style={{ width: `${90 - i * 12}%` }} />
      ))}
      <span className="sr-only">{text}</span>
    </div>
  );
}

export function EmptyState({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div data-testid="empty-state" className="flex flex-col items-center gap-2 px-6 py-12 text-center">
      <Inbox className="h-8 w-8 text-slate-300" />
      <div className="text-sm font-medium text-slate-700">{title}</div>
      {children && <div className="max-w-md text-sm text-slate-500">{children}</div>}
    </div>
  );
}

/** A refusal or failure from the server, shown as given. 403 is presented as "not permitted". */
export function ErrorPanel({ error, onRetry }: { error: ApiError; onRetry?: () => void }) {
  const forbidden = error.status === 403;
  const missing = error.status === 404;
  return (
    <div
      role="alert"
      data-testid={forbidden ? "forbidden-panel" : "error-panel"}
      className={cn("m-5 flex gap-3 rounded-lg border p-4 text-sm", forbidden ? "border-amber-200 bg-amber-50 text-amber-900" : "border-red-200 bg-red-50 text-red-900")}
    >
      {forbidden ? <Ban className="mt-0.5 h-5 w-5 shrink-0" /> : <AlertTriangle className="mt-0.5 h-5 w-5 shrink-0" />}
      <div className="min-w-0 flex-1">
        <div className="font-semibold">
          {forbidden ? "You are not permitted to see this" : missing ? "Not found" : error.status === 0 ? "The console could not reach its server" : "This could not be loaded"}
        </div>
        <div className="mt-0.5 break-words">{error.problem.detail ?? error.message}</div>
        {error.problem.violations && error.problem.violations.length > 0 && (
          <ul className="mt-1 list-disc pl-5">
            {error.problem.violations.map((v) => (
              <li key={v}>{v}</li>
            ))}
          </ul>
        )}
        <div className="mt-1 font-mono text-xs opacity-70">
          {error.code}
          {error.problem.correlationId ? ` · ${error.problem.correlationId}` : ""}
        </div>
        {onRetry && !forbidden && (
          <button onClick={onRetry} className="mt-2 text-xs font-medium underline">
            Try again
          </button>
        )}
      </div>
    </div>
  );
}

/** Inline refusal inside a form. */
export function FormError({ error }: { error: ApiError | null }) {
  if (!error) return null;
  return (
    <div role="alert" data-testid="form-error" className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-900">
      <div className="font-medium">{error.status === 403 ? "Not permitted" : "Refused"}: {error.problem.detail ?? error.message}</div>
      <div className="font-mono text-xs opacity-70">{error.code}</div>
    </div>
  );
}

/* ------------------------------------------------------------------ dialog, tabs, misc */

export function Dialog({ open, title, onClose, children, wide }: { open: boolean; title: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    window.addEventListener("keydown", onKey);
    ref.current?.focus();
    return () => window.removeEventListener("keydown", onKey);
  }, [open, onClose]);
  if (!open) return null;
  return (
    <div className="fixed inset-0 z-40 flex items-start justify-center overflow-y-auto bg-slate-900/40 p-4 pt-[8vh]">
      <div
        ref={ref}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-label={title}
        data-testid="dialog"
        className={cn("w-full rounded-xl bg-white shadow-xl outline-none", wide ? "max-w-3xl" : "max-w-lg")}
      >
        <div className="flex items-center justify-between border-b border-slate-100 px-5 py-3.5">
          <h2 className="text-sm font-semibold text-slate-900">{title}</h2>
          <button aria-label="Close" onClick={onClose} className="rounded p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-700">
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="p-5">{children}</div>
      </div>
    </div>
  );
}

export function Tabs<T extends string>({ tabs, value, onChange }: { tabs: { id: T; label: string; count?: number }[]; value: T; onChange: (t: T) => void }) {
  return (
    <div role="tablist" className="flex gap-1 overflow-x-auto border-b border-slate-200">
      {tabs.map((t) => (
        <button
          key={t.id}
          role="tab"
          aria-selected={value === t.id}
          data-testid={`tab-${t.id}`}
          onClick={() => onChange(t.id)}
          className={cn(
            "-mb-px border-b-2 px-3.5 py-2.5 text-sm font-medium whitespace-nowrap",
            value === t.id ? "border-indigo-600 text-indigo-700" : "border-transparent text-slate-500 hover:text-slate-800",
          )}
        >
          {t.label}
          {t.count !== undefined && <span className="ml-1.5 rounded-full bg-slate-100 px-1.5 py-0.5 text-xs text-slate-600">{t.count}</span>}
        </button>
      ))}
    </div>
  );
}

export function KeyValue({ label: text, children }: { label: string; children: ReactNode }) {
  return (
    <div className="grid grid-cols-[9rem_1fr] gap-2 py-1.5 text-sm">
      <dt className="text-slate-500">{text}</dt>
      <dd className="min-w-0 text-slate-900">{children}</dd>
    </div>
  );
}

export function Hash({ value, testId }: { value?: string | null; testId?: string }) {
  const [copied, setCopied] = useState(false);
  if (!value) return <span>—</span>;
  return (
    <button
      type="button"
      title="Copy"
      data-testid={testId}
      onClick={() => {
        void navigator.clipboard?.writeText(value).then(() => setCopied(true));
        setTimeout(() => setCopied(false), 1500);
      }}
      className="max-w-full cursor-pointer truncate rounded bg-slate-100 px-1.5 py-0.5 font-mono text-xs text-slate-700 hover:bg-slate-200"
    >
      {copied ? "copied" : value}
    </button>
  );
}

export function JsonBlock({ value }: { value: unknown }) {
  return (
    <pre className="max-h-72 overflow-auto rounded-lg bg-slate-900 p-3 font-mono text-xs leading-relaxed text-slate-100">{JSON.stringify(value, null, 2)}</pre>
  );
}

export function Table({ children, testId }: { children: ReactNode; testId?: string }) {
  return (
    <div className="overflow-x-auto">
      <table data-testid={testId} className="w-full text-left text-sm">
        {children}
      </table>
    </div>
  );
}
export const th = "px-5 py-2.5 text-xs font-medium uppercase tracking-wide text-slate-500 bg-slate-50 whitespace-nowrap";
export const td = "px-5 py-3 align-top border-t border-slate-100";
