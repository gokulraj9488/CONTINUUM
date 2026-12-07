"use client";

import { BadgeCheck, CircleHelp, ShieldAlert, ShieldQuestion } from "lucide-react";
import { Badge } from "@/components/ui";

export const VERDICT_MEANING =
  "A verdict is CONTINUUM's deterministic result of testing the assessment's claims against independently ingested evidence. It is not a human decision: a reviewer records ACCEPT, REJECT or QUALIFY separately.";

export const ASSERTED_MEANING =
  "Imported assessments are claims made by their producer. They are not independently verified until a completed assurance run has tested them.";

const VERDICT_TONE: Record<string, "green" | "amber" | "red" | "slate"> = {
  SUPPORTED: "green",
  QUALIFIED: "amber",
  UNSUPPORTED: "red",
  INCONCLUSIVE: "slate",
};

const VERDICT_TEXT: Record<string, string> = {
  SUPPORTED: "Supported by the evidence",
  QUALIFIED: "Qualified",
  UNSUPPORTED: "Not supported",
  INCONCLUSIVE: "Inconclusive",
};

/** The machine verdict. Deliberately worded as a test result, never as an approval. */
export function VerdictBadge({ value, testId }: { value?: string | null; testId?: string }) {
  if (!value) return <Badge tone="slate">No verdict</Badge>;
  const Icon = value === "SUPPORTED" ? BadgeCheck : value === "INCONCLUSIVE" ? CircleHelp : value === "QUALIFIED" ? ShieldQuestion : ShieldAlert;
  return (
    <Badge tone={VERDICT_TONE[value] ?? "slate"} icon={Icon} title={VERDICT_MEANING} testId={testId ?? "verdict"}>
      {VERDICT_TEXT[value] ?? value}
    </Badge>
  );
}

const DISPOSITION_TONE: Record<string, "green" | "amber" | "red" | "slate"> = {
  ACCEPT: "green",
  QUALIFY: "amber",
  REJECT: "red",
  UNREVIEWED: "slate",
};

/** The human review state of a run. Separate from, and never merged with, the verdict. */
export function ReviewStateBadge({ value }: { value?: string | null }) {
  const v = value ?? "UNREVIEWED";
  return (
    <Badge tone={DISPOSITION_TONE[v] ?? "slate"} testId="review-state" title="The human review of the verdict">
      {v === "UNREVIEWED" ? "Not yet reviewed" : `Reviewer: ${v.toLowerCase()}`}
    </Badge>
  );
}

const CLASS_TONE: Record<string, "red" | "amber" | "slate" | "violet" | "orange"> = {
  CONFIRMED_DISCREPANCY: "red",
  CONTROL_FAILURE: "red",
  UNRESOLVED_RELATIONSHIP: "amber",
  DATA_QUALITY: "violet",
  EVIDENCE_LIMITATION: "slate",
  PROCESS_DEVIATION: "orange",
};

export function ClassificationBadge({ value }: { value: string }) {
  return <Badge tone={CLASS_TONE[value] ?? "slate"}>{value.toLowerCase().replace(/_/g, " ")}</Badge>;
}

const OUTCOME_TONE: Record<string, "green" | "red" | "slate" | "amber"> = {
  PASS: "green",
  FAIL: "red",
  INCONCLUSIVE: "slate",
  SUPPORTED: "green",
  CONTRADICTED: "red",
  INDETERMINATE: "slate",
  NOT_TESTABLE: "amber",
};

export function OutcomeBadge({ value }: { value: string }) {
  return <Badge tone={OUTCOME_TONE[value] ?? "slate"}>{value.toLowerCase().replace(/_/g, " ")}</Badge>;
}

/** Reads a chosen file as base64, preserving its exact bytes. */
export async function fileToBase64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}
