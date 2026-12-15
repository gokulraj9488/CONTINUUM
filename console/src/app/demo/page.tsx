import Link from "next/link";
import type { Metadata } from "next";
import { cookies } from "next/headers";
import { notFound } from "next/navigation";
import { ArrowLeft, Building2, Lock, RotateCcw, ShieldCheck, Users } from "lucide-react";
import { COOKIE, accessCodeRequired, resolveSession } from "@/lib/server/session";
import { publicDemoEnabled } from "@/lib/server/sandbox";
import { StartDemo } from "@/components/demo/start-demo";

export const metadata: Metadata = { title: "CONTINUUM: interactive demonstration" };
export const dynamic = "force-dynamic";

export default async function DemoIntroduction() {
  const jar = await cookies();
  const session = await resolveSession(jar.get(COOKIE)?.value);
  const inSandbox = !!session?.info.sandbox;
  const enabled = publicDemoEnabled();
  // BUG-01: the full product has no demonstration. Without it this page does not exist, so nothing
  // describing a demonstration is shown to someone using the real product.
  if (!enabled) notFound();
  return (
    <div className="min-h-screen bg-slate-50 px-4 py-10 sm:py-16">
      <main className="mx-auto max-w-2xl">
        <Link href="/" className="inline-flex items-center gap-1.5 rounded-lg px-2 py-1 text-sm text-indigo-700 hover:bg-indigo-50" data-testid="back-to-introduction">
          <ArrowLeft className="h-4 w-4" aria-hidden="true" /> Back to the product introduction
        </Link>
        <div className="mt-6 rounded-2xl border border-slate-200 bg-white p-6 shadow-sm sm:p-8">
          <div className="flex items-center gap-2.5">
            <span className="flex h-9 w-9 items-center justify-center rounded-lg bg-indigo-600 text-white">
              <ShieldCheck className="h-5 w-5" aria-hidden="true" />
            </span>
            <span className="rounded-full bg-amber-100 px-2.5 py-0.5 text-xs font-semibold tracking-wide text-amber-900 uppercase">Demonstration</span>
          </div>
          <h1 className="mt-4 text-2xl font-semibold tracking-tight" data-testid="demo-intro-title">
            Before you start
          </h1>
          <p className="mt-2 text-slate-600">
            You are about to enter the real CONTINUUM application, running against a fictional organisation created just for you.
          </p>
          <ul className="mt-6 space-y-4 text-sm text-slate-700">
            <li className="flex gap-3">
              <Building2 className="mt-0.5 h-5 w-5 shrink-0 text-indigo-600" aria-hidden="true" />
              <span>
                <strong className="font-semibold text-slate-900">Northwind Assurance is fictional.</strong> Its people, accounts and systems are synthetic. No real company data is used.
              </span>
            </li>
            <li className="flex gap-3">
              <Users className="mt-0.5 h-5 w-5 shrink-0 text-indigo-600" aria-hidden="true" />
              <span>
                <strong className="font-semibold text-slate-900">The scenario:</strong> an employee has left, but their privileged account is still enabled. A guided tour takes you from the first warning to an independently verified fix, and shows what happens when the problem comes back.
              </span>
            </li>
            <li className="flex gap-3">
              <Lock className="mt-0.5 h-5 w-5 shrink-0 text-indigo-600" aria-hidden="true" />
              <span>
                <strong className="font-semibold text-slate-900">You can switch between predefined people</strong> (analyst, approver, IAM administrator, auditor and others). Each has only their own permissions, and the system enforces them exactly as it would for a real organisation.
              </span>
            </li>
            <li className="flex gap-3">
              <RotateCcw className="mt-0.5 h-5 w-5 shrink-0 text-indigo-600" aria-hidden="true" />
              <span>
                <strong className="font-semibold text-slate-900">Your demonstration is isolated.</strong> Nothing you do affects anyone else&apos;s, or any real organisation. You can start again with a fresh copy at any time. It ends after two hours.
              </span>
            </li>
          </ul>
          <div className="mt-8">
            <StartDemo inSandbox={inSandbox} accessCode={accessCodeRequired()} />
          </div>
        </div>
      </main>
    </div>
  );
}
