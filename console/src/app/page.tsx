import Link from "next/link";
import type { Metadata } from "next";
import {
  ArrowRight,
  BrainCircuit,
  CheckCircle2,
  Database,
  FileSearch,
  GitBranch,
  History,
  RefreshCcw,
  ShieldCheck,
  UserCheck,
} from "lucide-react";
import { publicDemoEnabled } from "@/lib/server/sandbox";

export const metadata: Metadata = {
  title: "CONTINUUM: organisational intelligence that follows through",
  description:
    "CONTINUUM understands how an organisation changes, identifies the consequences, and follows investigations until outcomes are independently verified.",
};

export const dynamic = "force-dynamic";

const CAPABILITIES = [
  {
    icon: Database,
    title: "Persistent organisational memory",
    points: [
      "Keeps the history of people, accounts, systems, controls and obligations, not just their latest state.",
      "Records where every fact came from and when it was true.",
      "Tells apart what was true at a moment from what the organisation knew at that moment.",
      "Notices when an earlier conclusion rests on facts that have since changed.",
    ],
  },
  {
    icon: FileSearch,
    title: "Continuous change intelligence",
    points: [
      "Detects meaningful changes in the information connected systems report.",
      "Evaluates each change against deterministic, versioned rules: the same facts always give the same finding.",
      "Adds bounded AI analysis of the possible consequences, as advice only.",
      "Every AI statement either cites a recorded fact or is labelled a hypothesis.",
    ],
  },
  {
    icon: ShieldCheck,
    title: "Investigation and verified outcomes",
    points: [
      "Turns a finding into an investigation with an owner, a scope and accountable decisions.",
      "Keeps apart what was requested, what someone claims was done, and what was independently verified.",
      "Requires approvals and separation of duties where they matter.",
      "Reopens attention when a resolved condition comes back.",
    ],
  },
];

const STORY = [
  { icon: UserCheck, text: "An employee leaves. The HR system records the termination." },
  { icon: GitBranch, text: "Their identity account is still enabled, and it still reaches a payroll system." },
  { icon: FileSearch, text: "CONTINUUM sees the discrepancy and raises a finding, with the evidence and the controls, risks and obligations involved." },
  { icon: BrainCircuit, text: "Bounded AI explains possible consequences, citing recorded facts and labelling its hypotheses." },
  { icon: ShieldCheck, text: "An analyst opens an investigation; a critical action needs an approver's decision." },
  { icon: CheckCircle2, text: "The administrator claims the account is disabled. CONTINUUM reads the identity provider back and checks." },
  { icon: History, text: "Only a verified outcome closes the case, and the full history stays auditable." },
  { icon: RefreshCcw, text: "If the account is enabled again later, CONTINUUM detects the recurrence and links it to the earlier case." },
];

export default function Landing() {
  const demo = publicDemoEnabled();
  return (
    <div className="min-h-screen bg-white text-slate-900">
      <header className="border-b border-slate-200 bg-white">
        <div className="mx-auto flex max-w-6xl items-center justify-between gap-4 px-4 py-4 sm:px-6">
          <Link href="/" className="flex items-center gap-2.5" aria-label="CONTINUUM home">
            <span className="flex h-8 w-8 items-center justify-center rounded-lg bg-indigo-600 text-white">
              <ShieldCheck className="h-5 w-5" aria-hidden="true" />
            </span>
            <span className="text-sm font-semibold tracking-wide">CONTINUUM</span>
          </Link>
          <nav className="flex items-center gap-2 text-sm" aria-label="Site">
            <a href="#how" className="hidden rounded-lg px-3 py-2 text-slate-600 hover:bg-slate-100 sm:inline-flex">
              How it works
            </a>
            <Link href="/login" className="rounded-lg px-3 py-2 whitespace-nowrap text-slate-600 hover:bg-slate-100" data-testid="landing-sign-in">
              Sign in
            </Link>
            {demo && (
              <Link href="/demo" className="inline-flex min-h-9 items-center rounded-lg bg-indigo-600 px-3.5 py-2 font-medium whitespace-nowrap text-white shadow-sm hover:bg-indigo-700">
                Explore the demo
              </Link>
            )}
          </nav>
        </div>
      </header>

      <main>
        <section className="bg-gradient-to-b from-slate-50 to-white">
          <div className="mx-auto max-w-6xl px-4 py-16 sm:px-6 sm:py-24">
            <p className="text-sm font-semibold tracking-wide text-indigo-700 uppercase">Governance, risk and compliance</p>
            <h1 className="mt-3 max-w-3xl text-3xl leading-tight font-semibold tracking-tight sm:text-5xl" data-testid="landing-title">
              Know what changed in your organisation, what it means, and whether it was really fixed.
            </h1>
            <p className="mt-5 max-w-2xl text-lg text-slate-600">
              CONTINUUM is a persistent organisational intelligence layer. It understands how an organisation changes, identifies the consequences of those changes, and follows investigations through until outcomes are independently verified.
            </p>
            <div className="mt-8 flex flex-wrap gap-3">
              {demo && (
                <Link
                  href="/demo"
                  data-testid="explore-demo"
                  className="inline-flex min-h-11 items-center gap-2 rounded-lg bg-indigo-600 px-5 py-3 text-base font-semibold text-white shadow-sm hover:bg-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-2 focus-visible:outline-none"
                >
                  Explore the interactive demo <ArrowRight className="h-5 w-5" aria-hidden="true" />
                </Link>
              )}
              <a href="#how" className="inline-flex min-h-11 items-center rounded-lg bg-white px-5 py-3 text-base font-medium text-slate-800 shadow-sm ring-1 ring-slate-300 ring-inset hover:bg-slate-50">
                See how it works
              </a>
            </div>
            {demo && <p className="mt-4 text-sm text-slate-500">No sign-up. The demonstration uses a fictional organisation and synthetic data.</p>}
          </div>
        </section>

        <section className="border-t border-slate-100" aria-labelledby="problem">
          <div className="mx-auto grid max-w-6xl gap-10 px-4 py-16 sm:px-6 lg:grid-cols-2">
            <div>
              <h2 id="problem" className="text-2xl font-semibold tracking-tight">The problem</h2>
              <p className="mt-4 text-slate-600">
                Organisations change every day: people join and leave, accounts are created, systems change hands, controls are adjusted. The information about those changes is spread across HR systems, identity providers, ticketing tools and spreadsheets.
              </p>
              <p className="mt-3 text-slate-600">
                When the pieces disagree, for example when HR says someone has left but their account still works, the risk is real and easy to miss. And when someone says it is fixed, nobody checks whether it actually was.
              </p>
            </div>
            <div className="rounded-xl border border-slate-200 bg-slate-50 p-6">
              <h3 className="font-semibold">Why existing tools and AI agents are not enough</h3>
              <ul className="mt-4 space-y-3 text-sm text-slate-700">
                <li className="flex gap-3"><span aria-hidden="true" className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-indigo-500" />Each system sees only its own slice and its own present state. None remembers how things were, or what was known when a decision was made.</li>
                <li className="flex gap-3"><span aria-hidden="true" className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-indigo-500" />Tickets record that someone said the work was done, not that it was done.</li>
                <li className="flex gap-3"><span aria-hidden="true" className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-indigo-500" />AI agents that act on their own cannot be audited like a control, may state guesses as facts, and forget the case once the conversation ends.</li>
              </ul>
              <p className="mt-4 text-sm text-slate-700">
                CONTINUUM keeps the memory, applies deterministic rules, uses AI only as cited advice, and closes a case only when an independent check confirms the outcome.
              </p>
            </div>
          </div>
        </section>

        <section className="border-t border-slate-100 bg-slate-50" aria-labelledby="capabilities">
          <div className="mx-auto max-w-6xl px-4 py-16 sm:px-6">
            <h2 id="capabilities" className="text-2xl font-semibold tracking-tight">Three capabilities</h2>
            <div className="mt-8 grid gap-6 md:grid-cols-3">
              {CAPABILITIES.map((c) => (
                <article key={c.title} className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
                  <span className="flex h-10 w-10 items-center justify-center rounded-lg bg-indigo-50 text-indigo-700">
                    <c.icon className="h-5 w-5" aria-hidden="true" />
                  </span>
                  <h3 className="mt-4 font-semibold">{c.title}</h3>
                  <ul className="mt-3 space-y-2 text-sm text-slate-600">
                    {c.points.map((p) => (
                      <li key={p} className="flex gap-2">
                        <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-emerald-600" aria-hidden="true" />
                        <span>{p}</span>
                      </li>
                    ))}
                  </ul>
                </article>
              ))}
            </div>
          </div>
        </section>

        <section id="how" className="border-t border-slate-100" aria-labelledby="example">
          <div className="mx-auto max-w-6xl px-4 py-16 sm:px-6">
            <h2 id="example" className="text-2xl font-semibold tracking-tight">A simple example: an employee leaves</h2>
            <ol className="mt-8 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
              {STORY.map((s, i) => (
                <li key={s.text} className="rounded-xl border border-slate-200 bg-white p-5">
                  <div className="flex items-center gap-2 text-sm font-semibold text-indigo-700">
                    <span className="flex h-6 w-6 items-center justify-center rounded-full bg-indigo-50 text-xs">{i + 1}</span>
                    <s.icon className="h-4 w-4" aria-hidden="true" />
                  </div>
                  <p className="mt-3 text-sm text-slate-700">{s.text}</p>
                </li>
              ))}
            </ol>
          </div>
        </section>

        <section className="border-t border-slate-100 bg-slate-50" aria-labelledby="explore">
          <div className="mx-auto grid max-w-6xl gap-10 px-4 py-16 sm:px-6 lg:grid-cols-[3fr_2fr]">
            <div>
              <h2 id="explore" className="text-2xl font-semibold tracking-tight">What you can explore</h2>
              <p className="mt-4 text-slate-600">
                The interactive demonstration is the real application, running against a fictional organisation of your own. A guided tour walks you through the case of a leaver whose privileged account was never disabled. You act as the analyst, the approver, the IAM administrator and the auditor in turn, and see the system enforce who may do what.
              </p>
              <ul className="mt-5 grid gap-2 text-sm text-slate-700 sm:grid-cols-2">
                {[
                  "Organisational memory and its history",
                  "Findings with their evidence paths",
                  "AI analysis with citations and hypotheses",
                  "Investigations, approvals and claims",
                  "Independent verification, failed and successful",
                  "Recurrence and outdated conclusions",
                  "The tamper-evident audit trail",
                  "Separation of duties in action",
                ].map((x) => (
                  <li key={x} className="flex gap-2">
                    <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-emerald-600" aria-hidden="true" />
                    {x}
                  </li>
                ))}
              </ul>
              {demo && (
                <Link href="/demo" className="mt-8 inline-flex min-h-11 items-center gap-2 rounded-lg bg-indigo-600 px-5 py-3 font-semibold text-white shadow-sm hover:bg-indigo-700">
                  Explore the interactive demo <ArrowRight className="h-5 w-5" aria-hidden="true" />
                </Link>
              )}
            </div>
            <aside className="rounded-xl border border-amber-200 bg-amber-50 p-6 text-sm text-amber-950" aria-label="About the demonstration">
              <h3 className="font-semibold">What is real and what is synthetic</h3>
              <ul className="mt-3 list-disc space-y-2 pl-5">
                <li>The application, its rules, its workflow, its security and its audit trail are the real product.</li>
                <li>The organisation, its people and its systems are fictional. The HR system and the identity provider are synthetic connectors that speak the same interface a real connector would.</li>
                <li>The AI analysis in the demonstration is produced by a deterministic test model, not a commercial AI provider.</li>
                <li>Connectors for real HR and identity systems, and sign-in through an organisation&apos;s own identity provider, are not built yet. CONTINUUM is not production-ready.</li>
              </ul>
            </aside>
          </div>
        </section>
      </main>

      <footer className="border-t border-slate-200">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-6 text-xs text-slate-500 sm:px-6">
          <span>CONTINUUM · demonstration build</span>
          <span>Fictional organisation and synthetic data only</span>
        </div>
      </footer>
    </div>
  );
}
