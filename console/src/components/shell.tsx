"use client";

import { useEffect, useState } from "react";
import type { ReactNode } from "react";
import Link from "next/link";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { isUnavailable, type NavNeeds } from "@/lib/nav-access";
import { DemoBar } from "@/components/demo/demo-bar";
import { GuidedTour } from "@/components/demo/guided-tour";
import { BadgeCheck, Bell, Building2, ClipboardList, Clock, Database, FileCheck2, FlaskConical, GitBranch, KeyRound, LayoutDashboard, LogOut, Plug, Scale, ScrollText, SearchCheck, Settings2, ShieldCheck, Sparkles, Stamp, Users, Waypoints } from "lucide-react";
import { useSession } from "@/components/session";
import { Badge, cn } from "@/components/ui";
import { leave } from "@/lib/api";
import { useApi } from "@/lib/hooks";
import { fmtDateTime, label } from "@/lib/format";
import type { NotificationView } from "@/lib/types";

type NavItem = {
  href: string;
  label: string;
  icon: typeof LayoutDashboard;
  exact?: boolean;
  testId?: string;
  /** The permission the page needs and the roles the policy grants it to (the API still decides; this only avoids a dead end). */
  needs?: NavNeeds;
};

const WORKSPACE: NavItem[] = [
  { href: "/dashboard", label: "Dashboard", icon: LayoutDashboard, exact: true },
  { href: "/scenario", label: "End-to-end scenario", icon: FlaskConical, testId: "nav-scenario", needs: { action: "scenario.read", roles: ["tenant_admin", "analyst", "auditor_readonly", "integration_admin", "action_owner", "verifier", "approver", "risk_acceptor"], who: "scenario access (a showcase organisation)" } },
  { href: "/assurance", label: "Assurance", icon: Scale, testId: "nav-assurance" },
  { href: "/memory", label: "Memory", icon: Database },
  { href: "/evidence", label: "Recorded evidence", icon: FileCheck2, testId: "nav-evidence" },
  { href: "/change-intelligence", label: "Change intelligence", icon: GitBranch, testId: "nav-change" },
  { href: "/findings", label: "Findings", icon: SearchCheck },
  { href: "/investigations", label: "Investigations", icon: ClipboardList },
  { href: "/approvals", label: "Approvals", icon: Stamp },
  { href: "/recommendations", label: "AI recommendations", icon: Sparkles, testId: "nav-recommendations" },
  { href: "/decisions", label: "Decision records", icon: Waypoints, testId: "nav-decisions" },
  { href: "/verification", label: "Verification", icon: BadgeCheck },
  { href: "/integrations", label: "Integrations", icon: Plug, needs: { action: "integration.source.read", roles: ["tenant_admin", "auditor_readonly", "integration_admin"], who: "an administrator or auditor" } },
  { href: "/audit", label: "Audit", icon: ScrollText, needs: { action: "audit.read", roles: ["tenant_admin", "auditor_readonly"], who: "an administrator or auditor" } },
  { href: "/outdated", label: "Outdated", icon: Clock },
  { href: "/ai-settings", label: "AI settings", icon: Settings2, needs: { action: "ai.policy.read", roles: ["tenant_admin", "auditor_readonly"], who: "an administrator or auditor" } },
];

/** Organisation administration exists for product sign-ins only (never in the public demonstration). */
const SETTINGS: NavItem[] = [
  { href: "/settings/organisation", label: "Organisation", icon: Building2, testId: "nav-settings-organisation" },
  { href: "/settings/members", label: "Users and roles", icon: Users, testId: "nav-settings-members" },
  { href: "/settings/roles", label: "Roles and permissions", icon: ShieldCheck, testId: "nav-settings-roles" },
  { href: "/settings/ai-providers", label: "AI providers", icon: Sparkles, testId: "nav-settings-ai-providers" },
  { href: "/settings/security", label: "Security and signing", icon: KeyRound, testId: "nav-settings-security" },
];

export function Shell({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const s = useSession();
  const NAV = s.product ? [...WORKSPACE, ...SETTINGS] : WORKSPACE;
  // Which pages the signed-in person's role cannot open (see lib/nav-access.ts: it grants nothing).
  const personaRole = s.sandbox?.personas.find((p) => p.key === s.sandbox?.persona)?.role ?? null;
  const unavailable = (n: NavItem): boolean =>
    isUnavailable(n.needs, { productAllowedActions: s.product ? (s.product.allowedActions ?? []) : null, sandboxRole: personaRole });
  const [open, setOpen] = useState(false);
  const notes = useApi<NotificationView[]>("/investigations/notifications?limit=20");
  const search = useSearchParams();
  const [tour, setTour] = useState(false);
  const tourKey = s.sandbox ? `continuum-tour-open-${s.sandbox.id}` : null;
  useEffect(() => {
    if (!tourKey) return;
    let stored: string | null = null;
    const fromLink = search.get("tour") === "1";
    try {
      stored = window.localStorage.getItem(tourKey);
      // Opened by the demo's start link: it stays open across pages until the visitor closes it.
      if (fromLink && stored === null) {
        window.localStorage.setItem(tourKey, "1");
        stored = "1";
      }
    } catch {
      // convenience only
    }
    const show = fromLink || stored === "1";
    const id = window.setTimeout(() => setTour(show), 0);
    return () => window.clearTimeout(id);
  }, [tourKey, search]);
  function toggleTour(next: boolean) {
    setTour(next);
    try {
      if (tourKey) window.localStorage.setItem(tourKey, next ? "1" : "0");
    } catch {
      // ignore
    }
  }

  async function signOut() {
    if (s.sandbox) {
      leave("/demo/exit");
      return;
    }
    if (s.product) {
      await fetch("/api/auth/logout", { method: "POST", headers: { "X-Continuum-Console": "1", "Content-Type": "application/json" }, body: "{}" });
      leave("/login");
      return;
    }
    await fetch("/api/session", { method: "DELETE", headers: { "X-Continuum-Console": "1" } });
    router.replace("/login");
    router.refresh();
  }

  return (
    <div className="flex min-h-screen">
      <aside className="hidden w-60 shrink-0 flex-col bg-slate-900 text-slate-300 md:flex">
        <div className="flex items-center gap-2.5 px-5 py-5">
          <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-indigo-500 text-white">
            <ShieldCheck className="h-5 w-5" />
          </div>
          <div className="text-sm font-semibold tracking-wide text-white">CONTINUUM</div>
        </div>
        <nav className="flex-1 space-y-0.5 overflow-y-auto px-3" aria-label="Main">
          {NAV.map((n, i) => {
            const active = n.exact ? pathname === n.href : pathname.startsWith(n.href);
            if (unavailable(n)) {
              return (
                <div
                  key={n.href}
                  data-testid={`${n.testId ?? `nav-${n.label.toLowerCase()}`}-unavailable`}
                  title={`Not available to your role. It needs ${n.needs!.who}.`}
                  className={cn("flex items-center gap-3 rounded-lg px-3 py-2 text-sm text-slate-400", i === WORKSPACE.length && "mt-4")}
                >
                  <n.icon className="h-4 w-4" aria-hidden="true" />
                  <span>
                    {n.label}
                    <span className="block text-[11px] leading-tight text-slate-400">needs {n.needs!.who}</span>
                  </span>
                </div>
              );
            }
            return (
              <Link
                key={n.href}
                href={n.href}
                data-testid={n.testId ?? `nav-${n.label.toLowerCase()}`}
                className={cn(
                  "flex items-center gap-3 rounded-lg px-3 py-2 text-sm",
                  i === WORKSPACE.length && "mt-4",
                  active ? "bg-slate-800 text-white" : "hover:bg-slate-800/60 hover:text-white",
                )}
              >
                <n.icon className="h-4 w-4" />
                {n.label}
              </Link>
            );
          })}
          {s.harness && (
            <Link
              href="/harness"
              data-testid="nav-harness"
              className={cn("mt-4 flex items-center gap-3 rounded-lg px-3 py-2 text-sm", pathname.startsWith("/harness") ? "bg-slate-800 text-white" : "hover:bg-slate-800/60 hover:text-white")}
            >
              <FlaskConical className="h-4 w-4" />
              Demo identity provider
            </Link>
          )}
        </nav>
        <div className="border-t border-slate-800 px-5 py-4 text-xs text-slate-400">
          {s.product ? "CONTINUUM workspace" : <>Synthetic data{s.demo ? " · demonstration environment" : ""}</>}
          {s.sandbox && (
            <Link href="/demo" className="mt-2 block text-slate-400 underline-offset-2 hover:text-white hover:underline">
              About this demonstration
            </Link>
          )}
        </div>
      </aside>

      <div className={cn("flex min-w-0 flex-1 flex-col", tour && s.sandbox && "pb-[36vh] lg:pr-80 lg:pb-0")}>
        {s.sandbox && <DemoBar tourOpen={tour} onToggleTour={() => toggleTour(!tour)} />}
        <header className="flex items-center justify-between gap-4 border-b border-slate-200 bg-white px-4 py-3 sm:px-6">
          <nav className="-mx-1 flex min-w-0 gap-1 overflow-x-auto md:hidden" aria-label="Main (compact)">
            {NAV.filter((n) => !unavailable(n)).map((n) => (
              <Link key={n.href} href={n.href} className="shrink-0 rounded px-2 py-1.5 text-xs whitespace-nowrap text-slate-600 hover:bg-slate-100">
                {n.label}
              </Link>
            ))}
            {s.harness && (
              <Link href="/harness" className="shrink-0 rounded px-2 py-1.5 text-xs whitespace-nowrap text-slate-600 hover:bg-slate-100">
                Demo IdP
              </Link>
            )}
          </nav>
          <div className="hidden text-sm text-slate-500 md:block">
            {s.tenant ? (
              <>
                Organisation <span className="font-medium text-slate-800" data-testid="current-organisation">{s.tenant === "A" ? "Northwind Assurance" : s.tenant === "B" ? "Another organisation" : s.tenant}</span>
                {s.product && s.product.memberships.filter((m) => m.status === "ACTIVE").length > 1 && (
                  <Link href="/select" className="ml-2 text-xs text-indigo-700 hover:underline" data-testid="switch-organisation">
                    Switch
                  </Link>
                )}
              </>
            ) : (
              "Signed in with a token"
            )}
          </div>
          <div className="flex items-center gap-4">
            <div className="relative">
              <button
                aria-label="Notifications"
                data-testid="notifications-button"
                onClick={() => {
                  setOpen((o) => !o);
                  notes.reload();
                }}
                className="relative rounded-lg p-2 text-slate-500 hover:bg-slate-100"
              >
                <Bell className="h-5 w-5" />
                {notes.data && notes.data.length > 0 && (
                  <span data-testid="notifications-count" className="absolute -top-0.5 -right-0.5 flex h-4 min-w-4 items-center justify-center rounded-full bg-red-600 px-1 text-[10px] font-semibold text-white">
                    {notes.data.length}
                  </span>
                )}
              </button>
              {open && (
                <div data-testid="notifications-panel" className="absolute right-0 z-30 mt-2 w-96 max-w-[90vw] rounded-xl border border-slate-200 bg-white shadow-xl">
                  <div className="border-b border-slate-100 px-4 py-2.5 text-sm font-semibold">Notifications for you</div>
                  {notes.error && <div className="p-4 text-sm text-red-700">{notes.error.problem.detail ?? notes.error.message}</div>}
                  {notes.data && notes.data.length === 0 && <div className="p-4 text-sm text-slate-500">Nothing needs your attention.</div>}
                  <ul className="max-h-80 divide-y divide-slate-100 overflow-y-auto">
                    {notes.data?.map((n) => (
                      <li key={n.seq} className="px-4 py-3 text-sm">
                        <Link href={`/investigations/${n.investigationId}`} onClick={() => setOpen(false)} className="font-medium text-indigo-700 hover:underline">
                          {label(n.kind)}
                        </Link>
                        <div className="text-xs text-slate-500">{fmtDateTime(n.createdAt)}</div>
                        {typeof n.detail.reason === "string" && <div className="mt-0.5 text-xs text-slate-600">{label(n.detail.reason)}</div>}
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </div>
            <div className="text-right leading-tight" data-testid="whoami">
              <div className="text-sm font-medium text-slate-900">{s.name}</div>
              <div className="text-xs text-slate-500">{s.title ?? "Bearer token"}</div>
            </div>
            {s.role && <Badge tone="indigo">{s.role}</Badge>}
            <button aria-label="Sign out" data-testid="sign-out" onClick={signOut} className="rounded-lg p-2 text-slate-500 hover:bg-slate-100">
              <LogOut className="h-5 w-5" />
            </button>
          </div>
        </header>
        <main className="mx-auto w-full max-w-7xl flex-1 px-4 py-6 sm:px-6 sm:py-8">{children}</main>
      </div>
      {s.sandbox && <GuidedTour open={tour} onClose={() => toggleTour(false)} />}
    </div>
  );
}
