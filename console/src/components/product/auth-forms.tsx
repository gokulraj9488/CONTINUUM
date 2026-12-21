"use client";
/* eslint-disable @next/next/no-location-assign-relative-destination --
   A full page load on purpose after every sign-in step: the session cookie changed, so the server must
   render the next page with the new session, and no client state of the previous one may survive. */

import { useEffect, useState, useSyncExternalStore } from "react";
import type { FormEvent, ReactNode } from "react";
import Link from "next/link";
import { Building2, KeyRound, LogIn, ShieldCheck, Smartphone } from "lucide-react";
import { ApiError } from "@/lib/api";
import { OUTCOME_UNKNOWN, createOrganisation } from "@/lib/organisation-create";
import { Button, Card, Field, FormError, Input } from "@/components/ui";
import type { ProductMembership } from "@/lib/types";

/** Calls the console's own sign-in routes (never the API directly). */
export async function auth<T>(path: string, body?: unknown, method: "GET" | "POST" = "POST"): Promise<T> {
  let res: Response;
  try {
    res = await fetch(`/api/auth/${path}`, {
      method,
      headers: method === "POST" ? { "Content-Type": "application/json", "X-Continuum-Console": "1" } : undefined,
      body: method === "POST" ? JSON.stringify(body ?? {}) : undefined,
      cache: "no-store",
    });
  } catch {
    throw new ApiError(0, { code: "NETWORK_ERROR", detail: "The console could not be reached. Check your connection and try again." });
  }
  const json = await res.json().catch(() => ({}));
  if (!res.ok) throw new ApiError(res.status, json);
  return json as T;
}

const MESSAGES: Record<string, string> = {
  INVALID_CREDENTIALS: "The e-mail address or password is not correct.",
  LOGIN_LOCKED: "Too many failed attempts. Wait a few minutes and try again.",
  EMAIL_NOT_VERIFIED: "Confirm your e-mail address first: open the link we sent you.",
  ACCOUNT_DISABLED: "This account is disabled. Contact your administrator.",
  MFA_CODE_INVALID: "That code is not valid. Use the current code from your authenticator, or a recovery code.",
  SESSION_INVALID: "Your sign-in has ended. Sign in again.",
  OIDC_NO_ACCOUNT: "There is no CONTINUUM account for that identity. Ask your administrator for an invitation.",
  OIDC_EMAIL_UNVERIFIED: "Your identity provider did not confirm your e-mail address.",
  OIDC_STATE_INVALID: "The single sign-on attempt expired or was not started here. Try again.",
  OIDC_DOMAIN_NOT_ALLOWED: "Your e-mail domain is not allowed for this sign-in.",
};

export function message(e: ApiError): string {
  return MESSAGES[e.code] ?? e.problem.detail ?? e.message;
}

function Frame({ title, subtitle, children, testId }: { title: string; subtitle?: ReactNode; children: ReactNode; testId?: string }) {
  return (
    <div className="flex min-h-screen items-center justify-center bg-slate-50 px-4 py-10" data-testid={testId}>
      <div className="w-full max-w-md">
        <div className="mb-6 flex items-center justify-center gap-2.5">
          <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-indigo-600 text-white">
            <ShieldCheck className="h-5 w-5" />
          </div>
          <span className="text-lg font-semibold tracking-wide text-slate-900">CONTINUUM</span>
        </div>
        <Card className="p-6 sm:p-8">
          <h1 className="text-xl font-semibold text-slate-900">{title}</h1>
          {subtitle && <p className="mt-1 text-sm text-slate-600">{subtitle}</p>}
          <div className="mt-6">{children}</div>
        </Card>
      </div>
    </div>
  );
}

function Problem({ error }: { error: ApiError | null }) {
  if (!error) return null;
  return (
    <div role="alert" data-testid="auth-error" className="mb-4 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
      {message(error)}
    </div>
  );
}

function useSubmit() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<ApiError | null>(null);
  async function run(fn: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try {
      await fn();
    } catch (e) {
      setError(e instanceof ApiError ? e : new ApiError(0, { code: "UNEXPECTED", detail: String(e) }));
    } finally {
      setBusy(false);
    }
  }
  return { busy, error, run };
}

const noSubscription = () => () => undefined;

/**
 * A form that stays disabled until the page's scripts are running. Before that, the browser would submit it
 * natively: the page reloads, the typed values are lost, nothing reaches the server and no error is shown.
 */
export function AuthForm({ onSubmit, className, children, disabled = false }: { onSubmit: (e: FormEvent) => void; className?: string; children: ReactNode; disabled?: boolean }) {
  const ready = useSyncExternalStore(noSubscription, () => true, () => false);
  return (
    <form onSubmit={onSubmit}>
      <fieldset disabled={!ready || disabled} className={`min-w-0 ${className ?? ""}`}>
        {children}
      </fieldset>
    </form>
  );
}

// ------------------------------------------------------------------------------------- sign in

export function ProductLogin({ ssoError, selfSignup }: { ssoError?: string; selfSignup: boolean }) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [providers, setProviders] = useState<{ id: string; displayName: string }[]>([]);
  const [apiReady, setApiReady] = useState(false);
  const [apiWaitSeconds, setApiWaitSeconds] = useState(0);
  const { busy, error, run } = useSubmit();

  // Render Free services sleep when idle. Wake the API with safe GET readiness probes and do not
  // let users submit credentials until the backend is actually ready. Never retry a login POST.
  useEffect(() => {
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const startedAt = Date.now();

    async function pollReadiness() {
      try {
        const response = await fetch("/api/system/readiness", { cache: "no-store" });
        const result = (await response.json().catch(() => ({}))) as { status?: string };
        if (!cancelled && response.ok && result.status === "ready") {
          setApiReady(true);
          return;
        }
      } catch {
        // A cold or restarting API is expected to be temporarily unreachable.
      }
      if (!cancelled) {
        setApiWaitSeconds(Math.floor((Date.now() - startedAt) / 1000));
        timer = setTimeout(pollReadiness, 5_000);
      }
    }

    void pollReadiness();
    return () => {
      cancelled = true;
      if (timer) clearTimeout(timer);
    };
  }, []);

  useEffect(() => {
    if (!apiReady) return;
    auth<{ id: string; displayName: string }[]>("oidc/providers", undefined, "GET").then(setProviders).catch(() => setProviders([]));
  }, [apiReady]);
  function submit(e: FormEvent) {
    e.preventDefault();
    run(async () => {
      const r = await auth<{ mfaRequired: boolean; mfaEnrolmentRequired: boolean }>("login", { email, password });
      window.location.assign(r.mfaRequired || r.mfaEnrolmentRequired ? "/login/mfa" : "/select");
    });
  }
  return (
    <Frame title="Sign in" subtitle="Your CONTINUUM workspace" testId="product-login">
      {ssoError && <Problem error={new ApiError(401, { code: ssoError })} />}
      <Problem error={error} />
      {!apiReady && (
        <div role="status" aria-live="polite" data-testid="api-waking" className="mb-4 rounded-lg border border-amber-200 bg-amber-50 px-3 py-3 text-sm text-amber-900">
          <span className="font-medium">Waking up CONTINUUM services…</span>
          <span className="mt-1 block text-amber-800">
            {apiWaitSeconds >= 10
              ? "The backend is starting. This can take up to 90 seconds on the free hosting tier. Keep this page open; sign-in will become available automatically."
              : "Checking that the backend is ready before enabling sign-in."}
          </span>
        </div>
      )}
      {apiReady && (
        <p role="status" data-testid="api-ready" className="mb-4 text-xs text-emerald-700">
          Services ready
        </p>
      )}
      <AuthForm onSubmit={submit} className="space-y-4" disabled={!apiReady || busy}>
        <Field label="E-mail address" htmlFor="email" required>
          <Input id="email" type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} data-testid="login-email" />
        </Field>
        <Field label="Password" htmlFor="password" required>
          <Input id="password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} data-testid="login-password" />
        </Field>
        <Button variant="primary" busy={busy} className="w-full justify-center" data-testid="login-submit">
          <LogIn className="h-4 w-4" /> Sign in
        </Button>
      </AuthForm>
      {providers.length > 0 && (
        <div className="mt-6 space-y-2 border-t border-slate-100 pt-6">
          {providers.map((p) => (
            <a key={p.id} href={`/auth/start/${p.id}`} className="flex w-full items-center justify-center gap-2 rounded-lg border border-slate-300 px-4 py-2 text-sm font-medium text-slate-700 hover:bg-slate-50" data-testid={`sso-${p.id}`}>
              <KeyRound className="h-4 w-4" /> Continue with {p.displayName}
            </a>
          ))}
        </div>
      )}
      <div className="mt-6 flex justify-between text-sm">
        <Link href="/forgot-password" className="text-indigo-700 hover:underline">
          Forgot your password?
        </Link>
        {selfSignup && (
          <Link href="/register" className="text-indigo-700 hover:underline">
            Create an account
          </Link>
        )}
      </div>
    </Frame>
  );
}

// ------------------------------------------------------------------------------------ second factor

export function MfaStep({ stage }: { stage: "mfa" | "enrol" }) {
  const [code, setCode] = useState("");
  const [enrolment, setEnrolment] = useState<{ secretBase32: string; otpauthUri: string } | null>(null);
  const [recovery, setRecovery] = useState<string[] | null>(null);
  const { busy, error, run } = useSubmit();
  useEffect(() => {
    if (stage === "enrol") {
      auth<{ secretBase32: string; otpauthUri: string }>("mfa/enrol").then(setEnrolment).catch(() => setEnrolment(null));
    }
  }, [stage]);
  if (recovery) {
    return (
      <Frame title="Save your recovery codes" subtitle="Each code works once if you lose your authenticator. They are shown only now." testId="recovery-codes">
        <ul className="grid grid-cols-2 gap-2 rounded-lg bg-slate-50 p-4 font-mono text-sm">
          {recovery.map((c) => (
            <li key={c}>{c}</li>
          ))}
        </ul>
        <Button variant="primary" className="mt-6 w-full justify-center" onClick={() => window.location.assign("/select")} data-testid="recovery-continue">
          I have saved them
        </Button>
      </Frame>
    );
  }
  function submit(e: FormEvent) {
    e.preventDefault();
    run(async () => {
      if (stage === "enrol") {
        const r = await auth<{ recoveryCodes: string[] }>("mfa/confirm", { code: code.trim() });
        setRecovery(r.recoveryCodes);
      } else {
        await auth("mfa/verify", { code: code.trim() });
        window.location.assign("/select");
      }
    });
  }
  return (
    <Frame
      title={stage === "enrol" ? "Set up your authenticator" : "Two-step verification"}
      subtitle={stage === "enrol" ? "Your account requires an authenticator app (for example Microsoft Authenticator or Google Authenticator)." : "Enter the 6-digit code from your authenticator app, or a recovery code."}
      testId="mfa-step"
    >
      <Problem error={error} />
      {stage === "enrol" && enrolment && (
        <div className="mb-5 rounded-lg border border-slate-200 bg-slate-50 p-4 text-sm">
          <div className="flex items-center gap-2 font-medium text-slate-800">
            <Smartphone className="h-4 w-4" /> Add this key to your authenticator
          </div>
          <div className="mt-2 font-mono text-sm break-all text-slate-900" data-testid="mfa-secret">
            {enrolment.secretBase32}
          </div>
          <a href={enrolment.otpauthUri} className="mt-2 inline-block text-xs text-indigo-700 hover:underline">
            Open in an authenticator on this device
          </a>
        </div>
      )}
      <AuthForm onSubmit={submit} className="space-y-4">
        <Field label="Code" htmlFor="code" required>
          <Input id="code" inputMode="numeric" autoComplete="one-time-code" required value={code} onChange={(e) => setCode(e.target.value)} data-testid="mfa-code" />
        </Field>
        <Button variant="primary" busy={busy} className="w-full justify-center" data-testid="mfa-submit">
          {stage === "enrol" ? "Confirm and continue" : "Verify"}
        </Button>
      </AuthForm>
      <SignOutLink />
    </Frame>
  );
}

function SignOutLink() {
  return (
    <button
      className="mt-6 text-sm text-slate-500 hover:underline"
      onClick={async () => {
        await auth("logout").catch(() => undefined);
        window.location.assign("/login");
      }}
    >
      Sign out
    </button>
  );
}

// --------------------------------------------------------------------------- organisation choice

export function OrganisationSelect({ memberships, platformAdmin, name }: { memberships: ProductMembership[]; platformAdmin: boolean; name: string }) {
  const { busy, error, run } = useSubmit();
  const [orgName, setOrgName] = useState("");
  const [slug, setSlug] = useState("");
  const [checking, setChecking] = useState(false);
  const [unresolved, setUnresolved] = useState<string | null>(null);
  const [archiveTenant, setArchiveTenant] = useState("");
  const [archiveConfirm, setArchiveConfirm] = useState("");
  const [archiveReason, setArchiveReason] = useState("");
  const active = memberships.filter((m) => m.status === "ACTIVE");
  return (
    <Frame title={`Welcome, ${name}`} subtitle={active.length ? "Choose the organisation to work in." : "You are not a member of an organisation yet."} testId="organisation-select">
      <Problem error={error} />
      <ul className="space-y-2">
        {memberships.map((m) => (
          <li key={m.membershipId}>
            <button
              disabled={m.status !== "ACTIVE" || busy}
              onClick={() =>
                run(async () => {
                  await auth("organisation", { membershipId: m.membershipId });
                  window.location.assign("/dashboard");
                })
              }
              data-testid={`choose-${m.slug}`}
              className="flex w-full items-center justify-between rounded-lg border border-slate-200 px-4 py-3 text-left hover:border-indigo-300 hover:bg-indigo-50/40 disabled:opacity-50"
            >
              <span className="flex items-center gap-3">
                <Building2 className="h-4 w-4 text-slate-500" />
                <span>
                  <span className="block text-sm font-medium text-slate-900">{m.organisationName}</span>
                  <span className="block text-xs text-slate-500">{m.productRole.replaceAll("_", " ").toLowerCase()}</span>
                </span>
              </span>
              {m.status !== "ACTIVE" && <span className="text-xs text-amber-800">{m.status.toLowerCase()}</span>}
            </button>
          </li>
        ))}
      </ul>
      {platformAdmin && (
        <AuthForm
          className="mt-6 space-y-3 border-t border-slate-100 pt-6"
          onSubmit={(e) => {
            e.preventDefault();
            run(async () => {
              try {
                await createOrganisation(
                  { name: orgName, slug },
                  { call: auth, unresolved: unresolved === slug, onChecking: () => setChecking(true) },
                );
              } catch (err) {
                if (err instanceof ApiError && err.code === OUTCOME_UNKNOWN) setUnresolved(slug);
                throw err;
              } finally {
                setChecking(false);
              }
              window.location.assign("/dashboard");
            });
          }}
        >
          <div className="text-sm font-medium text-slate-800">Create an organisation (platform administrator)</div>
          <Field label="Name" htmlFor="org-name" required>
            <Input id="org-name" required value={orgName} onChange={(e) => setOrgName(e.target.value)} data-testid="org-name" />
          </Field>
          <Field label="Identifier" htmlFor="org-slug" hint="Lower-case letters, digits and hyphens" required>
            <Input id="org-slug" required pattern="[a-z0-9][a-z0-9-]{1,62}" value={slug} onChange={(e) => setSlug(e.target.value)} data-testid="org-slug" />
          </Field>
          {checking && (
            <p role="status" className="text-sm text-slate-600" data-testid="org-checking">
              This is taking longer than usual. Checking whether the organisation was created; please keep this page open.
            </p>
          )}
          <Button variant="primary" busy={busy} data-testid="org-create">
            Create
          </Button>
        </AuthForm>
      )}
      {platformAdmin && memberships.length > 0 && (
        <AuthForm
          className="mt-6 space-y-3 border-t border-slate-100 pt-6"
          onSubmit={(e) => {
            e.preventDefault();
            const target = memberships.find((m) => m.tenantId === archiveTenant);
            if (!target) return;
            run(async () => {
              await auth("organisations/archive", {
                tenantId: target.tenantId,
                slug: target.slug,
                confirmSlug: archiveConfirm,
                reason: archiveReason,
              });
              window.location.assign("/select");
            });
          }}
        >
          <div className="text-sm font-medium text-slate-800">Archive an organisation (platform administrator)</div>
          <p className="text-xs text-slate-500">
            Removes it from this list and stops sign-in to it. Nothing is deleted and it can be restored. Only organisations the operator has designated can be archived.
          </p>
          <Field label="Organisation" htmlFor="archive-org" required>
            <select id="archive-org" required value={archiveTenant} onChange={(e) => setArchiveTenant(e.target.value)} data-testid="archive-org" className="w-full rounded-md border border-slate-300 px-3 py-2 text-sm">
              <option value="">Choose…</option>
              {memberships.map((m) => (
                <option key={m.tenantId} value={m.tenantId}>
                  {m.organisationName} ({m.slug})
                </option>
              ))}
            </select>
          </Field>
          <Field label="Type its identifier to confirm" htmlFor="archive-confirm" required>
            <Input id="archive-confirm" required value={archiveConfirm} onChange={(e) => setArchiveConfirm(e.target.value)} data-testid="archive-confirm" />
          </Field>
          <Field label="Reason" htmlFor="archive-reason" required>
            <Input id="archive-reason" required maxLength={300} value={archiveReason} onChange={(e) => setArchiveReason(e.target.value)} data-testid="archive-reason" />
          </Field>
          <Button variant="secondary" busy={busy} data-testid="archive-submit">
            Archive
          </Button>
        </AuthForm>
      )}
      <SignOutLink />
    </Frame>
  );
}

// ------------------------------------------------------------------------------------ invitations

export function InvitationAccept({ token, signedIn }: { token: string; signedIn: boolean }) {
  const [preview, setPreview] = useState<{ organisationName: string; email: string; productRole: string; accountExists: boolean } | null>(null);
  const [name, setName] = useState("");
  const [password, setPassword] = useState("");
  const { busy, error, run } = useSubmit();
  const [loadError, setLoadError] = useState<ApiError | null>(null);
  useEffect(() => {
    auth<{ organisationName: string; email: string; productRole: string; accountExists: boolean }>("invitation/preview", { token })
      .then(setPreview)
      .catch((e) => setLoadError(e instanceof ApiError ? e : null));
  }, [token]);
  if (loadError) {
    return (
      <Frame title="Invitation" testId="invitation">
        <Problem error={loadError} />
        <Link href="/login" className="text-sm text-indigo-700 hover:underline">
          Go to sign-in
        </Link>
      </Frame>
    );
  }
  if (!preview) return <Frame title="Invitation">Loading…</Frame>;
  return (
    <Frame title={`Join ${preview.organisationName}`} subtitle={`You are invited as ${preview.productRole} (${preview.email}).`} testId="invitation">
      <Problem error={error} />
      {preview.accountExists ? (
        signedIn ? (
          <Button
            variant="primary"
            busy={busy}
            className="w-full justify-center"
            data-testid="invitation-accept"
            onClick={() =>
              run(async () => {
                await auth("invitation/accept", { token });
                window.location.assign("/dashboard");
              })
            }
          >
            Accept and open the organisation
          </Button>
        ) : (
          <p className="text-sm text-slate-700">
            You already have an account. <Link href={`/login?next=${encodeURIComponent(`/invite?token=${token}`)}`} className="text-indigo-700 hover:underline">Sign in</Link> as {preview.email}, then open this invitation again.
          </p>
        )
      ) : (
        <AuthForm
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            run(async () => {
              await auth("invitation/register", { token, password, displayName: name });
              window.location.assign("/select");
            });
          }}
        >
          <Field label="Your name" htmlFor="name" required>
            <Input id="name" required value={name} onChange={(e) => setName(e.target.value)} data-testid="invitation-name" />
          </Field>
          <Field label="Choose a password" htmlFor="pw" hint="At least 12 characters; avoid common phrases" required>
            <Input id="pw" type="password" autoComplete="new-password" required minLength={12} value={password} onChange={(e) => setPassword(e.target.value)} data-testid="invitation-password" />
          </Field>
          <Button variant="primary" busy={busy} className="w-full justify-center" data-testid="invitation-register">
            Create my account and join
          </Button>
        </AuthForm>
      )}
    </Frame>
  );
}

// --------------------------------------------------------------- password, registration, e-mail

export function ForgotPassword() {
  const [email, setEmail] = useState("");
  const [sent, setSent] = useState(false);
  const { busy, error, run } = useSubmit();
  return (
    <Frame title="Reset your password" subtitle="If an account uses this address and e-mail is configured, a reset link is sent to it." testId="forgot-password">
      <Problem error={error} />
      {sent ? (
        <p className="text-sm text-slate-700" data-testid="forgot-sent">
          If the address has an account, a link is on its way. If your organisation has no e-mail configured, ask your administrator to reset your access.
        </p>
      ) : (
        <AuthForm
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            run(async () => {
              await auth("password/forgot", { email });
              setSent(true);
            });
          }}
        >
          <Field label="E-mail address" htmlFor="email" required>
            <Input id="email" type="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
          </Field>
          <Button variant="primary" busy={busy}>
            Send the link
          </Button>
        </AuthForm>
      )}
      <Link href="/login" className="mt-6 block text-sm text-indigo-700 hover:underline">
        Back to sign-in
      </Link>
    </Frame>
  );
}

export function ResetPassword({ token }: { token: string }) {
  const [password, setPassword] = useState("");
  const [done, setDone] = useState(false);
  const { busy, error, run } = useSubmit();
  return (
    <Frame title="Choose a new password" subtitle="Every session of your account will end." testId="reset-password">
      <Problem error={error} />
      {done ? (
        <Link href="/login" className="text-sm text-indigo-700 hover:underline">
          Your password is changed. Sign in.
        </Link>
      ) : (
        <AuthForm
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            run(async () => {
              await auth("password/reset", { token, newPassword: password });
              setDone(true);
            });
          }}
        >
          <Field label="New password" htmlFor="pw" hint="At least 12 characters" required>
            <Input id="pw" type="password" autoComplete="new-password" required minLength={12} value={password} onChange={(e) => setPassword(e.target.value)} />
          </Field>
          <Button variant="primary" busy={busy}>
            Set the password
          </Button>
        </AuthForm>
      )}
    </Frame>
  );
}

export function Register() {
  const [form, setForm] = useState({ email: "", password: "", displayName: "" });
  const [sent, setSent] = useState(false);
  const { busy, error, run } = useSubmit();
  return (
    <Frame title="Create an account" subtitle="We send a link to confirm your e-mail address." testId="register">
      <Problem error={error} />
      {sent ? (
        <p className="text-sm text-slate-700">Check your e-mail and open the confirmation link.</p>
      ) : (
        <AuthForm
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            run(async () => {
              await auth("register", form);
              setSent(true);
            });
          }}
        >
          <Field label="Your name" htmlFor="n" required>
            <Input id="n" required value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} />
          </Field>
          <Field label="E-mail address" htmlFor="e" required>
            <Input id="e" type="email" required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
          </Field>
          <Field label="Password" htmlFor="p" hint="At least 12 characters" required>
            <Input id="p" type="password" autoComplete="new-password" minLength={12} required value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} />
          </Field>
          <Button variant="primary" busy={busy}>
            Create the account
          </Button>
        </AuthForm>
      )}
    </Frame>
  );
}

export function VerifyEmail({ token }: { token: string }) {
  const [state, setState] = useState<"working" | "done" | ApiError>("working");
  useEffect(() => {
    auth("email/verify", { token })
      .then(() => setState("done"))
      .catch((e) => setState(e instanceof ApiError ? e : new ApiError(0, {})));
  }, [token]);
  return (
    <Frame title="Confirm your e-mail address" testId="verify-email">
      {state === "working" && "Confirming…"}
      {state === "done" && (
        <Link href="/login" className="text-sm text-indigo-700 hover:underline">
          Your address is confirmed. Sign in.
        </Link>
      )}
      {state instanceof ApiError && <Problem error={state} />}
    </Frame>
  );
}

export { FormError };
