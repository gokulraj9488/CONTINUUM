"use client";

import { useEffect, useMemo, useState } from "react";
import Link from "next/link";
import { CheckCircle2, Circle, Sparkles, UserRound, X } from "lucide-react";
import { useSession } from "@/components/session";
import { cn } from "@/components/ui";
import { useApi } from "@/lib/hooks";
import type { Investigation, Summary } from "@/lib/types";

type Step = {
  id: string;
  title: string;
  /** Who to act as for this step (a predefined person of the sandbox). */
  as: string;
  /** Where to go: built from the scenario's real identifiers. */
  href: (ids: Ids) => string;
  what: string;
  why: string;
};

type Ids = { alexInvestigation?: string; alexFinding?: string; parRun?: string; uarRun?: string; assuranceInvestigation?: string };
type RunSummary = { runId: string; controlFamily: string; startedAt: string };

const inv = (ids: Ids, tab = "overview") => (ids.alexInvestigation ? `/investigations/${ids.alexInvestigation}?tab=${tab}` : "/investigations");

/**
 * The guided scenario of the demonstration (docs/DEMO_GUIDE.md): the case of Alex Rivera, who left
 * the company while their privileged account stayed enabled. Each step names the person to act as,
 * where to go, what to look at and why it matters. Everything shown is the real application acting
 * on the visitor's own fictional organisation; the tour only points the way. Progress is kept in
 * this browser only.
 */
const STEPS: Step[] = [
  {
    id: "hr",
    title: "HR recorded a termination",
    as: "analyst",
    href: (ids) => (ids.alexFinding ? `/findings/${ids.alexFinding}` : "/findings"),
    what: "On the finding, open Alex Rivera in memory: employment status TERMINATED, reported by the HR system, with when it became true and when CONTINUUM learned it.",
    why: "Every fact keeps its source and its time. That is what makes the later steps checkable.",
  },
  {
    id: "enabled",
    title: "The account is still enabled",
    as: "analyst",
    href: (ids) => (ids.alexFinding ? `/findings/${ids.alexFinding}` : "/findings"),
    what: "In “What the rule found”: the account arivera is still enabled, as reported by the identity provider, and the facts are fresh.",
    why: "Two systems disagree. Neither one alone would notice.",
  },
  {
    id: "finding",
    title: "CONTINUUM raised a finding",
    as: "analyst",
    href: () => "/findings",
    what: "Rule R-ACCESS-001 (access not revoked) produced a Critical finding. Severity comes from the rule, never from AI.",
    why: "Deterministic rules mean the same facts always give the same result, which an auditor can rely on.",
  },
  {
    id: "evidence",
    title: "Evidence and relationships",
    as: "analyst",
    href: (ids) => (ids.alexFinding ? `/findings/${ids.alexFinding}` : "/findings"),
    what: "Follow “Why”: person → account → payroll system → the controls that protect it → the risks and obligations involved.",
    why: "The finding explains itself with the organisation's own records, not with a score.",
  },
  {
    id: "ai",
    title: "AI consequence analysis (advisory)",
    as: "analyst",
    href: (ids) => (ids.alexFinding ? `/findings/${ids.alexFinding}` : "/findings"),
    what: "Read the violet AI panel. Every claim cites a recorded fact (open a citation); guesses are labelled Hypothesis. Open “Trace” to see exactly what was sent to the model.",
    why: "AI helps people think, but cannot change the finding, its severity or any decision.",
  },
  {
    id: "similar",
    title: "Similar cases and scope suggestions",
    as: "analyst",
    href: (ids) => inv(ids),
    what: "On the finding and the investigation: earlier cases of the same kind, and entities the AI suggests adding to the scope. A person decides; nothing is added by itself.",
    why: "Experience from earlier cases, without giving the AI the pen.",
  },
  {
    id: "approve",
    title: "A human approves the critical action",
    as: "approver",
    href: () => "/approvals",
    what: "Switch to Hannah Brooks (approver) and approve the request to disable Alex's privileged account. The decision is bound to a fixed, fingerprinted package.",
    why: "High-impact actions need an accountable person. The requester could not approve their own request.",
  },
  {
    id: "claim",
    title: "A claim that is not true yet",
    as: "iam",
    href: (ids) => inv(ids, "actions"),
    what: "Switch to Imran Qureshi (IAM administrator) and claim the action is complete, without disabling anything.",
    why: "A ticket marked “done” is only a claim. CONTINUUM records it as such.",
  },
  {
    id: "fail",
    title: "Independent verification catches it",
    as: "iam",
    href: (ids) => inv(ids, "verification"),
    what: "Within a few seconds, CONTINUUM reads the identity provider back: the account is still enabled. The verification fails and the action reopens.",
    why: "Nobody verifies their own claim. Here the evidence comes from the system of record.",
  },
  {
    id: "disable",
    title: "Really disable the account",
    as: "iam",
    href: () => "/harness",
    what: "Open the demo identity provider and disable arivera. This is the outside system, not CONTINUUM: nothing changes in CONTINUUM yet.",
    why: "It shows the difference between doing the work and recording it.",
  },
  {
    id: "verified",
    title: "Claim again: verified",
    as: "iam",
    href: (ids) => inv(ids, "actions"),
    what: "Claim the action again. The read-back now finds the account disabled, and the investigation becomes Verified.",
    why: "Only an independently verified outcome counts.",
  },
  {
    id: "close",
    title: "Close the investigation",
    as: "analyst",
    href: (ids) => inv(ids, "outcome"),
    what: "Switch back to Priya Raman and close as “resolved, verified”. You may start from the AI's draft narrative; its labels and citations stay visible, and you edit it.",
    why: "Closure is only possible after verification. Try closing earlier: the system refuses.",
  },
  {
    id: "recur",
    title: "The problem comes back",
    as: "iam",
    href: () => "/harness",
    what: "In the demo identity provider, enable arivera again. CONTINUUM detects the recurrence: a new finding linked to the earlier one, the earlier conclusion is flagged on the Outdated page, and the investigation closed as “resolved, verified” is reopened by rule, keeping its closure in the record.",
    why: "Resolved is not forever. CONTINUUM keeps watching.",
  },
  {
    id: "audit",
    title: "Look at it as an auditor",
    as: "auditor",
    href: () => "/audit",
    what: "Switch to Alicia Moreno (auditor): read everything, change nothing. The audit chain verifies, and the investigation can be exported as an evidentiary record.",
    why: "Every step above is attributed to a named person or system process.",
  },
  {
    id: "assure-claim",
    title: "An AI-written review claims everything passed",
    as: "analyst",
    href: () => "/assurance",
    what: "Open Assurance, then the Assessments tab: the privileged access review PAR-2026-Q4, produced by a fictional AI tool, concludes PASSED. It is labelled “Asserted · not verified”: a claim, not a fact.",
    why: "A report that says “all clear” proves nothing by itself. CONTINUUM does not take it on trust.",
  },
  {
    id: "assure-verdict",
    title: "CONTINUUM tests the claim against the data",
    as: "analyst",
    href: () => "/assurance",
    what: "Open the run (Runs tab). CONTINUUM imported the HR and identity exports itself and reconciled them: the verdict is “Not supported”, with the confirmed discrepancy (leaver Alex Rivera's enabled privileged account), the tests that ran, and the evidence each finding rests on.",
    why: "The verdict comes from deterministic tests over independently imported data. No AI is involved in it.",
  },
  {
    id: "assure-decision",
    title: "A person decides, and the decision is signed",
    as: "approver",
    href: () => "/assurance",
    what: "As Hannah Brooks, open the run and record Reject (or Qualify) with a reason. The decision is separate from the verdict, attributed to you, and cryptographically signed; the person who submitted the assessment cannot review it.",
    why: "The machine verdict and the human decision are kept apart and both preserved.",
  },
  {
    id: "assure-replay",
    title: "Reproduce it",
    as: "analyst",
    href: () => "/assurance",
    what: "On the run page, press Replay. CONTINUUM recomputes the result from the pinned inputs and test versions and reports whether it is the same (EQUIVALENT).",
    why: "An auditor can re-perform the test later and get the same answer, or see exactly what changed.",
  },
  {
    id: "uar-claim",
    title: "A second AI claim: access recertification",
    as: "analyst",
    href: () => "/assurance",
    what: "On the Assessments tab, open the user access recertification UAR-2026-Q4. A fictional AI tool says every account was reviewed, no leaver was certified, every revocation was carried out and reviewers were independent. Again it is only a claim.",
    why: "Reviewers' decisions are evidence too. CONTINUUM imported them separately (Populations tab, “Reviewer decisions”) so the claim can be tested against them.",
  },
  {
    id: "uar-tests",
    title: "Tests AR-01 to AR-07 judge the recertification",
    as: "analyst",
    href: (ids) => (ids.uarRun ? `/assurance/runs/${ids.uarRun}` : "/assurance"),
    what: "Open the recertification run. Seven deterministic tests ran over the HR, identity and decision data: an account was never reviewed (AR-03), a revocation was never carried out (AR-04), a reviewer reviewed their own access (AR-05) and a leaver who had already left before the decision, Morgan Ellis, was certified (AR-06). The verdict is “Not supported”. (Alex Rivera left after the decisions, so certifying Alex was correct when made; the privileged access review finds the live account instead.)",
    why: "Same engine, same rules as the privileged access review: a verdict from evidence, never from the report's own conclusion.",
  },
  {
    id: "investigate",
    title: "Open an investigation from a finding",
    as: "analyst",
    href: (ids) => (ids.parRun ? `/assurance/runs/${ids.parRun}` : "/assurance"),
    what: "On the privileged access review run, press Investigate next to the leaver finding. This opens (or returns) the persistent investigation linked to that finding. One was already opened for you.",
    why: "Findings are not dead ends: they become owned, tracked investigations, linked back to exactly the run and finding they came from.",
  },
  {
    id: "provenance",
    title: "See why, and where it came from",
    as: "analyst",
    href: (ids) => (ids.assuranceInvestigation ? `/assurance/investigations/${ids.assuranceInvestigation}` : "/assurance"),
    what: "The investigation page explains why it was opened, which finding and test it rests on, the run's verdict and currency, the human decisions and any reassessments. On the run page, finding evidence shows the imported snapshots it came from.",
    why: "Provenance: every statement points to stored evidence, and the explanation is assembled by rules, not guessed.",
  },
  {
    id: "explain-ai",
    title: "Ask AI to explain the result (advisory)",
    as: "analyst",
    href: (ids) => (ids.parRun ? `/assurance/runs/${ids.parRun}` : "/assurance"),
    what: "On the run page press “Explain this result (AI)”. The answer separates verified facts (each citing an item of the run), AI interpretation (labelled not verified) and suggestions for a person. Open Trace to see exactly what was sent.",
    why: "AI can only explain. It cannot change the verdict, a test, evidence or a decision, and if it is unavailable everything above still works.",
  },
  {
    id: "org-change",
    title: "A controlled organisational change",
    as: "analyst",
    href: () => "/harness",
    what: "Open the demonstration page and press “Publish revised HR export”. Synthetic HR now reports that Robin Chen has left, imported through the ordinary import as you.",
    why: "Real organisations change after an assessment. The question is whether anyone notices that an earlier conclusion rests on old data.",
  },
  {
    id: "stale",
    title: "CONTINUUM notices and explains",
    as: "analyst",
    href: (ids) => (ids.uarRun ? `/assurance/runs/${ids.uarRun}` : "/assurance"),
    what: "Open either run: “Currency and reassessment” now says stale, with the reason (a newer HR snapshot was imported after the run used its snapshot). The verdict and any signed decision are unchanged.",
    why: "Stale is not wrong and not a verdict: it says the result may no longer reflect the data that exists now.",
  },
  {
    id: "identity-change",
    title: "The administrator fixes it: a revised identity export",
    as: "analyst",
    href: () => "/harness",
    what: "On the demonstration page press “Publish revised identity export”. The synthetic identity provider now reports arivera as disabled. It is stored as a new version of the identity evidence (open Assurance, Evidence tab: version 2 beside version 1); the original export and every earlier run stay exactly as they were.",
    why: "Evidence is never overwritten. A revised export is a new, separately hashed version, so the old conclusion can still be reproduced and the new one can be tested.",
  },
  {
    id: "reassess",
    title: "A person starts the reassessment, and the result changes",
    as: "analyst",
    href: (ids) => (ids.parRun ? `/assurance/runs/${ids.parRun}` : "/assurance"),
    what: "On the privileged access review run enter a reason and press Start reassessment. A new run tests the latest evidence with the same deterministic tests: the critical finding about arivera is removed (PA-03 now passes). A lesser finding appears (PA-05): the AI review still declares one privileged account, and the revised data has none enabled. The verdict stays “Not supported”: the earlier claims were made about the earlier data. Back on the original run, the comparison shows both verdicts, the finding removed and the finding added, the evidence versions used (identity v1 to v2) and the tests whose result changed. The original run, its verdict and the approver's signed decision are untouched.",
    why: "Nothing happens by itself, and history is never overwritten: you can always see what was concluded, when, and what changed since.",
  },
  {
    id: "history",
    title: "Full history, and replay",
    as: "analyst",
    href: (ids) => (ids.parRun ? `/assurance/runs/${ids.parRun}` : "/assurance"),
    what: "On the original run press Replay again. It is still reproduced from its pinned inputs (EQUIVALENT) even though newer data exists. Open the investigation to see the run, its decisions and reassessments together.",
    why: "An auditor can re-perform any past result exactly, and see separately what the data says today.",
  },
];

export function GuidedTour({ open, onClose }: { open: boolean; onClose: () => void }) {
  const s = useSession();
  const sb = s.sandbox;
  const storageKey = sb ? `continuum-tour-${sb.id}` : "continuum-tour";
  const [done, setDone] = useState<Record<string, boolean>>({});
  const [switching, setSwitching] = useState<string | null>(null);
  const list = useApi<Summary[]>(sb ? "/investigations?limit=50" : null);
  const alex = useMemo(() => list.data?.find((i) => i.title.includes("Alex Rivera")), [list.data]);
  const detail = useApi<Investigation>(alex ? `/investigations/${alex.investigationId}` : null);
  const assuranceInv = useMemo(() => list.data?.find((i) => i.title.startsWith("Leaver's privileged account")), [list.data]);
  const runs = useApi<RunSummary[]>(sb ? "/assurance/runs?limit=50" : null);
  const oldest = (family: string) =>
    (runs.data ?? [])
      .filter((r) => r.controlFamily === family)
      .sort((a, b) => a.startedAt.localeCompare(b.startedAt))[0]?.runId;
  const ids: Ids = {
    alexInvestigation: alex?.investigationId,
    alexFinding: detail.data?.findingIds[0],
    parRun: oldest("PRIVILEGED_ACCESS_REVIEW"),
    uarRun: oldest("USER_ACCESS_RECERTIFICATION"),
    assuranceInvestigation: assuranceInv?.investigationId,
  };

  useEffect(() => {
    let saved: Record<string, boolean> | null = null;
    try {
      const raw = window.localStorage.getItem(storageKey);
      if (raw) saved = JSON.parse(raw) as Record<string, boolean>;
    } catch {
      // progress is a convenience only
    }
    if (!saved) return;
    const restored = saved;
    const id = window.setTimeout(() => setDone(restored), 0);
    return () => window.clearTimeout(id);
  }, [storageKey]);

  function toggle(id: string) {
    const next = { ...done, [id]: !done[id] };
    setDone(next);
    try {
      window.localStorage.setItem(storageKey, JSON.stringify(next));
    } catch {
      // ignore
    }
  }

  async function actAs(key: string) {
    setSwitching(key);
    const res = await fetch("/api/demo/persona", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Continuum-Console": "1" },
      body: JSON.stringify({ persona: key }),
    });
    if (res.ok) window.location.reload();
    else setSwitching(null);
  }

  if (!sb || !open) return null;
  const count = STEPS.filter((x) => done[x.id]).length;
  const nameOf = (key: string) => sb.personas.find((p) => p.key === key)?.name ?? key;

  return (
    <aside
      data-testid="guided-tour"
      aria-label="Guided tour"
      className="fixed inset-x-0 bottom-0 z-30 max-h-[36vh] overflow-y-auto border-t border-slate-200 bg-white shadow-2xl md:left-60 lg:inset-x-auto lg:top-0 lg:right-0 lg:bottom-0 lg:max-h-none lg:w-80 lg:border-t-0 lg:border-l"
    >
      <div className="sticky top-0 z-10 flex items-start justify-between gap-3 border-b border-slate-100 bg-white px-5 py-4">
        <div>
          <h2 className="text-sm font-semibold text-slate-900">Guided tour: a leaver&apos;s account</h2>
          <p className="mt-0.5 text-xs text-slate-500">
            {count} of {STEPS.length} done · you are {s.name}
          </p>
        </div>
        <button
          type="button"
          aria-label="Hide the guided tour (reopen it from the demonstration bar)" title="Hide the tour. Reopen it from the demonstration bar."
          onClick={onClose}
          className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-800 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none"
        >
          <X className="h-4 w-4" />
        </button>
      </div>
      <div className="mx-5 mb-2 rounded-lg bg-slate-50 px-3 py-2 text-xs text-slate-700" data-testid="tour-legend">
        <strong>How to read what follows.</strong> A <em>claim</em> is what someone says. <em>Evidence</em> is data CONTINUUM imported and hashed itself. A <em>verdict</em> comes from deterministic tests over that evidence, never from AI. A <em>human decision</em> is a named person&apos;s separate, signed judgement. All data here is synthetic and fictional (Northwind Assurance); nothing is a real result or a certification.
      </div>
      <div className="px-5 py-3 text-xs text-slate-600">
        Alex Rivera left Northwind Assurance three days ago, but their privileged account still works. Follow the case from the first warning to a verified fix. Dana Whitfield&apos;s case shows the same journey already completed.
      </div>
      <ol className="space-y-2 px-3 pb-6">
        {STEPS.map((step, i) => {
          const isDone = !!done[step.id];
          const current = s.sandbox?.persona === step.as;
          return (
            <li key={step.id} data-testid={`tour-step-${step.id}`} className={cn("rounded-lg border p-3", isDone ? "border-emerald-200 bg-emerald-50/50" : "border-slate-200")}>
              <div className="flex items-start gap-2">
                <button
                  type="button"
                  onClick={() => toggle(step.id)}
                  aria-label={isDone ? `Mark step ${i + 1} as not done` : `Mark step ${i + 1} as done`}
                  aria-pressed={isDone}
                  className="mt-0.5 rounded focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:outline-none"
                >
                  {isDone ? <CheckCircle2 className="h-5 w-5 text-emerald-600" /> : <Circle className="h-5 w-5 text-slate-300" />}
                </button>
                <div className="min-w-0 flex-1">
                  <div className="text-sm font-semibold text-slate-900">
                    {i + 1}. {step.title}
                    {step.id === "ai" && <Sparkles className="ml-1 inline h-3.5 w-3.5 text-violet-600" aria-label="AI" />}
                  </div>
                  <p className="mt-1 text-xs text-slate-700">{step.what}</p>
                  <p className="mt-1 text-xs text-slate-500 italic">{step.why}</p>
                  <div className="mt-2 flex flex-wrap items-center gap-2">
                    {current ? (
                      <span className="inline-flex items-center gap-1 text-xs text-slate-500">
                        <UserRound className="h-3.5 w-3.5" aria-hidden="true" /> as {nameOf(step.as)}
                      </span>
                    ) : (
                      <button
                        type="button"
                        onClick={() => void actAs(step.as)}
                        disabled={switching !== null}
                        data-testid={`tour-act-as-${step.id}`}
                        className="inline-flex min-h-8 items-center gap-1 rounded-md bg-white px-2 py-1 text-xs font-medium text-slate-800 ring-1 ring-slate-300 ring-inset hover:bg-slate-50 disabled:opacity-50"
                      >
                        <UserRound className="h-3.5 w-3.5" aria-hidden="true" /> Act as {nameOf(step.as)}
                      </button>
                    )}
                    <Link
                      href={step.href(ids)}
                      data-testid={`tour-go-${step.id}`}
                      className="inline-flex min-h-8 items-center rounded-md bg-indigo-600 px-2.5 py-1 text-xs font-semibold text-white hover:bg-indigo-700"
                    >
                      Go there
                    </Link>
                  </div>
                </div>
              </div>
            </li>
          );
        })}
      </ol>
    </aside>
  );
}
