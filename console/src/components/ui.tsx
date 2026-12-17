"use client";

import { cloneElement, isValidElement, useEffect, useId, useRef, useState } from "react";
import type { ButtonHTMLAttributes, InputHTMLAttributes, ReactElement, ReactNode, SelectHTMLAttributes, TextareaHTMLAttributes } from "react";
import {
  AlertTriangle,
  Ban,
  ChevronDown,
  CircleCheck,
  CircleDashed,
  CircleDot,
  CirclePlay,
  CircleX,
  Clock,
  History,
  Hourglass,
  Inbox,
  Loader2,
  Minus,
  OctagonAlert,
  ShieldCheck,
  ShieldQuestion,
  SignalHigh,
  SignalLow,
  SignalMedium,
  UserCheck,
  X,
} from "lucide-react";
import type { LucideIcon } from "lucide-react";
import type { ApiError } from "@/lib/api";
import { API_AWAY, apiReadiness } from "@/lib/api-readiness";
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

/* ------------------------------------------------------------------ badges and the semantic palette */

/*
 * One palette for every status in the product (post-audit UI pass). Each status has a tone, an icon
 * and a text label, so it never depends on colour alone. Severity uses warm tones (red, orange,
 * amber, slate); workflow progress uses cool tones; outcomes use green (verified), red (failed) and
 * slate (closed); "potentially outdated" uses amber with a history icon.
 */
type Tone = "slate" | "red" | "orange" | "amber" | "green" | "blue" | "indigo" | "violet" | "sky";

const TONES: Record<Tone, string> = {
  slate: "bg-slate-100 text-slate-700 ring-slate-300",
  red: "bg-red-50 text-red-800 ring-red-300",
  orange: "bg-orange-50 text-orange-800 ring-orange-300",
  amber: "bg-amber-50 text-amber-900 ring-amber-300",
  green: "bg-emerald-50 text-emerald-800 ring-emerald-300",
  blue: "bg-blue-50 text-blue-800 ring-blue-300",
  indigo: "bg-indigo-50 text-indigo-800 ring-indigo-300",
  violet: "bg-violet-50 text-violet-800 ring-violet-300",
  sky: "bg-sky-50 text-sky-800 ring-sky-300",
};

export function Badge({ tone = "slate", children, title, testId, icon: Icon }: { tone?: Tone; children: ReactNode; title?: string; testId?: string; icon?: LucideIcon }) {
  return (
    <span
      title={title}
      data-testid={testId}
      className={cn("inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-xs font-medium whitespace-nowrap ring-1 ring-inset", TONES[tone])}
    >
      {Icon && <Icon aria-hidden="true" className="h-3.5 w-3.5 shrink-0" />}
      {children}
    </span>
  );
}

type Semantic = { tone: Tone; icon: LucideIcon; text?: string };

/** Finding severity and investigation priority. Critical is the only solid badge. */
const SEVERITY: Record<string, Semantic> = {
  CRITICAL: { tone: "red", icon: OctagonAlert },
  HIGH: { tone: "orange", icon: SignalHigh },
  MEDIUM: { tone: "amber", icon: SignalMedium },
  LOW: { tone: "slate", icon: SignalLow },
};

export function SeverityBadge({ value, testId }: { value?: string; testId?: string }) {
  if (!value) return null;
  const s = SEVERITY[value] ?? { tone: "slate" as Tone, icon: Minus };
  if (value === "CRITICAL") {
    return (
      <span
        data-testid={testId}
        className="inline-flex items-center gap-1 rounded-full bg-red-600 px-2 py-0.5 text-xs font-semibold whitespace-nowrap text-white"
      >
        <OctagonAlert aria-hidden="true" className="h-3.5 w-3.5" />
        Critical
      </span>
    );
  }
  return (
    <Badge tone={s.tone} icon={s.icon} testId={testId}>
      {label(value)}
    </Badge>
  );
}

/** Kept for existing callers: priority and severity share one scale. */
export function PriorityBadge({ value }: { value?: string }) {
  return <SeverityBadge value={value} />;
}

/**
 * Workflow states of investigations, actions and findings. Labels are the product's own state names
 * (as in the API and the documentation); only the stale state is shown in plain words.
 */
const STATE: Record<string, Semantic> = {
  PROPOSED: { tone: "slate", icon: CircleDashed },
  OPEN: { tone: "sky", icon: CircleDot },
  OPEN_ASSESSED: { tone: "sky", icon: CircleDot },
  INVESTIGATING: { tone: "blue", icon: CirclePlay },
  IN_PROGRESS: { tone: "blue", icon: CirclePlay },
  REQUESTED: { tone: "sky", icon: CircleDot },
  AWAITING_APPROVAL: { tone: "violet", icon: UserCheck },
  AWAITING_ACTION: { tone: "amber", icon: Clock },
  ACTION_CLAIMED: { tone: "amber", icon: Hourglass },
  COMPLETED_CLAIMED: { tone: "amber", icon: Hourglass, text: "Completed claimed" },
  AWAITING_VERIFICATION: { tone: "indigo", icon: ShieldQuestion },
  VERIFIED: { tone: "green", icon: ShieldCheck },
  VERIFICATION_FAILED: { tone: "red", icon: CircleX },
  CLOSED: { tone: "slate", icon: CircleCheck },
  WITHDRAWN: { tone: "slate", icon: Minus },
  NOT_OBSERVED: { tone: "slate", icon: CircleCheck },
  STALE_PENDING_REASSESSMENT: { tone: "amber", icon: History, text: "Potentially outdated" },
  OUTDATED: { tone: "amber", icon: History, text: "Potentially outdated" },
};

export function StateBadge({ value, testId }: { value?: string; testId?: string }) {
  if (!value) return null;
  const s = STATE[value] ?? { tone: "slate" as Tone, icon: CircleDot };
  return (
    <Badge tone={s.tone} icon={s.icon} testId={testId}>
      {s.text ?? label(value)}
    </Badge>
  );
}

/** Verification and approval results. */
const RESULT: Record<string, Semantic> = {
  VERIFIED: { tone: "green", icon: ShieldCheck },
  FAILED: { tone: "red", icon: CircleX },
  INCONCLUSIVE: { tone: "amber", icon: ShieldQuestion },
  APPROVED: { tone: "green", icon: CircleCheck },
  REJECTED: { tone: "red", icon: CircleX },
};

export function ResultBadge({ value, testId }: { value?: string | null; testId?: string }) {
  if (!value) {
    return (
      <Badge tone="slate" icon={CircleDashed} testId={testId}>
        Not yet verified
      </Badge>
    );
  }
  const r = RESULT[value] ?? { tone: "slate" as Tone, icon: CircleDot };
  return (
    <Badge tone={r.tone} icon={r.icon} testId={testId}>
      {label(value)}
    </Badge>
  );
}

/** "Potentially outdated": a conclusion or enrichment whose cited facts changed. */
export function OutdatedBadge({ testId, title }: { testId?: string; title?: string }) {
  return (
    <Badge tone="amber" icon={History} testId={testId} title={title}>
      Potentially outdated
    </Badge>
  );
}

/* ------------------------------------------------------------------ controls */

/*
 * Buttons. Primary: the one main action of a view (solid indigo). Secondary: other actions (white,
 * bordered). Tertiary: a light action inside text or a table (indigo text, no border, still a 36px
 * target with a hover background). Danger: the confirming button of a destructive or irreversible
 * action (solid red, inside a ConfirmDialog or a reason dialog); danger-subtle: the row-level button
 * that opens that confirmation. Ghost: icon-only or toolbar actions. Every variant has a visible keyboard focus
 * ring, a disabled look, and a busy state that keeps the label and adds a spinner.
 */
type ButtonVariant = "primary" | "secondary" | "tertiary" | "danger" | "danger-subtle" | "ghost";
type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & { variant?: ButtonVariant; busy?: boolean; small?: boolean };

const BUTTON: Record<ButtonVariant, string> = {
  primary: "bg-indigo-600 text-white shadow-sm hover:bg-indigo-700 active:bg-indigo-800 focus-visible:ring-indigo-500",
  secondary:
    "bg-white text-slate-800 shadow-sm ring-1 ring-inset ring-slate-300 hover:bg-slate-50 hover:ring-slate-400 active:bg-slate-100 focus-visible:ring-2 focus-visible:ring-indigo-500",
  tertiary: "text-indigo-700 hover:bg-indigo-50 hover:text-indigo-900 active:bg-indigo-100 focus-visible:ring-indigo-500",
  danger: "bg-red-600 text-white shadow-sm hover:bg-red-700 active:bg-red-800 focus-visible:ring-red-500",
  "danger-subtle": "bg-white text-red-700 shadow-sm ring-1 ring-inset ring-red-300 hover:bg-red-50 active:bg-red-100 focus-visible:ring-2 focus-visible:ring-red-500",
  ghost: "text-slate-600 hover:bg-slate-100 hover:text-slate-900 active:bg-slate-200 focus-visible:ring-indigo-500",
};

export function Button({ variant = "secondary", busy, small, className, children, disabled, ...rest }: ButtonProps) {
  return (
    <button
      {...rest}
      aria-busy={busy || undefined}
      disabled={disabled || busy}
      className={cn(
        "inline-flex items-center justify-center gap-1.5 rounded-lg font-medium transition-colors select-none",
        "focus-visible:ring-2 focus-visible:ring-offset-2 focus-visible:outline-none",
        "disabled:cursor-not-allowed disabled:opacity-50 disabled:shadow-none",
        small ? "min-h-8 px-2.5 py-1 text-xs" : "min-h-9 px-3.5 py-2 text-sm",
        BUTTON[variant],
        className,
      )}
    >
      {busy && <Loader2 aria-hidden="true" className="h-3.5 w-3.5 animate-spin" />}
      {children}
    </button>
  );
}

/** A navigation link that reads as an action: tertiary-button look, 32px target. */
export const linkAction =
  "inline-flex min-h-8 items-center gap-1 rounded-lg px-2.5 py-1 text-xs font-medium text-indigo-700 hover:bg-indigo-50 hover:text-indigo-900 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none";

const FIELD =
  "block w-full min-h-9 rounded-lg border-0 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm ring-1 ring-inset ring-slate-300 placeholder:text-slate-400 " +
  "hover:ring-slate-400 focus:ring-2 focus:ring-indigo-600 focus:outline-none " +
  "aria-[invalid=true]:ring-2 aria-[invalid=true]:ring-red-500 " +
  "disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-500";

/**
 * A labelled form field. The label is always tied to its control (WCAG 1.3.1, 4.1.2): when the single child has no id
 * and none is given, one is generated and set on the child; a hint is linked with aria-describedby.
 */
export function Field({ label: text, hint, children, htmlFor, required }: { label: string; hint?: string; children: ReactNode; htmlFor?: string; required?: boolean }) {
  const generated = useId();
  const hintId = `${generated}-hint`;
  let controlId = htmlFor;
  let control = children;
  if (isValidElement(children)) {
    const props = children.props as { id?: string; "aria-describedby"?: string };
    controlId = htmlFor ?? props.id ?? generated;
    const extra: { id?: string; "aria-describedby"?: string } = {};
    if (!props.id && !htmlFor) extra.id = controlId;
    if (hint && !props["aria-describedby"]) extra["aria-describedby"] = hintId;
    if (Object.keys(extra).length > 0) control = cloneElement(children as ReactElement<typeof extra>, extra);
  }
  return (
    <div>
      <label htmlFor={controlId} className="mb-1 block text-xs font-semibold text-slate-700">
        {text}
        {required && (
          <span aria-hidden="true" className="ml-0.5 text-red-600">
            *
          </span>
        )}
      </label>
      {control}
      {hint && (
        <p id={hintId} className="mt-1 text-xs text-slate-500">
          {hint}
        </p>
      )}
    </div>
  );
}

export function Input(props: InputHTMLAttributes<HTMLInputElement>) {
  return <input {...props} className={cn(FIELD, props.className)} />;
}

/** A native select (keyboard and screen-reader behaviour for free) with a visible chevron. */
export function Select({ className, ...props }: SelectHTMLAttributes<HTMLSelectElement>) {
  return (
    <div className={cn("relative", className)}>
      <select {...props} className={cn(FIELD, "cursor-pointer appearance-none pr-9")} />
      <ChevronDown aria-hidden="true" className="pointer-events-none absolute top-1/2 right-2.5 h-4 w-4 -translate-y-1/2 text-slate-500" />
    </div>
  );
}

export function Textarea(props: TextareaHTMLAttributes<HTMLTextAreaElement>) {
  return <textarea rows={3} {...props} className={cn(FIELD, props.className)} />;
}

/** A labelled checkbox with a 36px row target. */
export function Checkbox({ label: text, hint, ...props }: InputHTMLAttributes<HTMLInputElement> & { label: ReactNode; hint?: string }) {
  return (
    <label className="flex min-h-9 cursor-pointer items-start gap-2.5 rounded-lg py-1.5 text-sm text-slate-800 has-[:disabled]:cursor-not-allowed has-[:disabled]:opacity-60">
      <input type="checkbox" {...props} className={cn("mt-0.5 h-4 w-4 shrink-0 rounded border-slate-400", props.className)} />
      <span>
        {text}
        {hint && <span className="block text-xs text-slate-500">{hint}</span>}
      </span>
    </label>
  );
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
/**
 * Shown while the API is asleep, starting or restarting. The error stays visible; this only asks the
 * readiness probe every five seconds and repeats the read once the API is ready. Reads only: a change is
 * never sent again by itself.
 */
function WaitForApi({ onReady }: { onReady: () => void }) {
  const [gaveUp, setGaveUp] = useState(false);
  const ready = useRef(onReady);
  useEffect(() => {
    ready.current = onReady;
  });
  useEffect(() => apiReadiness(() => ready.current(), () => setGaveUp(true)), []);
  return (
    <p role="status" data-testid="waiting-for-api" className="mt-2">
      {gaveUp ? "It is still not ready after five minutes. Try again, or tell your administrator." : "Waiting for it to be ready. This will load by itself."}
    </p>
  );
}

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
        <div className="mt-1 font-mono text-xs opacity-85">
          {error.code}
          {error.problem.correlationId ? ` · ${error.problem.correlationId}` : ""}
        </div>
        {onRetry && API_AWAY.has(error.code) && <WaitForApi onReady={onRetry} />}
        {onRetry && !forbidden && (
          <Button small className="mt-2" onClick={onRetry}>
            Try again
          </Button>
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
      <div className="font-mono text-xs opacity-85">{error.code}</div>
    </div>
  );
}

/* ------------------------------------------------------------------ dialog, tabs, misc */

export function Dialog({ open, title, onClose, children, wide }: { open: boolean; title: string; onClose: () => void; children: ReactNode; wide?: boolean }) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const opener = document.activeElement as HTMLElement | null;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
      // Keep Tab inside the dialog.
      if (e.key === "Tab" && ref.current) {
        const items = ref.current.querySelectorAll<HTMLElement>("button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex='-1'])");
        if (items.length === 0) return;
        const first = items[0];
        const last = items[items.length - 1];
        if (e.shiftKey && document.activeElement === first) {
          e.preventDefault();
          last.focus();
        } else if (!e.shiftKey && document.activeElement === last) {
          e.preventDefault();
          first.focus();
        }
      }
    };
    window.addEventListener("keydown", onKey);
    ref.current?.focus();
    return () => {
      window.removeEventListener("keydown", onKey);
      opener?.focus?.();
    };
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
          <button
            type="button"
            aria-label="Close"
            onClick={onClose}
            className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-800 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="p-5">{children}</div>
      </div>
    </div>
  );
}

/** Asks before a destructive or irreversible action; the confirming button names the action. */
export function ConfirmDialog({
  open,
  title,
  children,
  confirmLabel,
  busy,
  onConfirm,
  onClose,
}: {
  open: boolean;
  title: string;
  children: ReactNode;
  confirmLabel: string;
  busy?: boolean;
  onConfirm: () => void;
  onClose: () => void;
}) {
  return (
    <Dialog open={open} title={title} onClose={onClose}>
      <div className="flex gap-3 text-sm text-slate-700">
        <AlertTriangle aria-hidden="true" className="mt-0.5 h-5 w-5 shrink-0 text-red-600" />
        <div>{children}</div>
      </div>
      <div className="mt-5 flex justify-end gap-2">
        <Button onClick={onClose}>Cancel</Button>
        <Button variant="danger" busy={busy} onClick={onConfirm} data-testid="confirm-action">
          {confirmLabel}
        </Button>
      </div>
    </Dialog>
  );
}

export function Tabs<T extends string>({ tabs, value, onChange }: { tabs: { id: T; label: string; count?: number }[]; value: T; onChange: (t: T) => void }) {
  return (
    <div
      role="tablist"
      className="flex gap-1 overflow-x-auto border-b border-slate-200"
      onKeyDown={(e) => {
        if (e.key !== "ArrowRight" && e.key !== "ArrowLeft") return;
        const i = tabs.findIndex((t) => t.id === value);
        const next = tabs[(i + (e.key === "ArrowRight" ? 1 : tabs.length - 1)) % tabs.length];
        onChange(next.id);
        (e.currentTarget.querySelector(`[data-testid="tab-${next.id}"]`) as HTMLElement | null)?.focus();
      }}
    >
      {tabs.map((t) => (
        <button
          key={t.id}
          type="button"
          role="tab"
          aria-selected={value === t.id}
          tabIndex={value === t.id ? 0 : -1}
          data-testid={`tab-${t.id}`}
          onClick={() => onChange(t.id)}
          className={cn(
            "-mb-px min-h-10 rounded-t-lg border-b-2 px-3.5 py-2.5 text-sm font-medium whitespace-nowrap transition-colors focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none focus-visible:ring-inset",
            value === t.id ? "border-indigo-600 bg-indigo-50/60 text-indigo-800" : "border-transparent text-slate-600 hover:border-slate-300 hover:bg-slate-50 hover:text-slate-900",
          )}
        >
          {t.label}
          {t.count !== undefined && (
            <span className={cn("ml-1.5 rounded-full px-1.5 py-0.5 text-xs", value === t.id ? "bg-indigo-100 text-indigo-800" : "bg-slate-100 text-slate-600")}>{t.count}</span>
          )}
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
