/** The end-to-end scenario API (product module `scenario`, enabled per deployment). */

export type ScenarioStatus = "RUNNING" | "COMPLETE" | "FAILED" | "BLOCKED" | "PENDING" | "INTERRUPTED" | "NOT_EVALUATED";

export type ScenarioStage = {
  stageNo: number;
  key: string;
  title: string;
  status: ScenarioStatus;
  summary: string;
  detail: Record<string, unknown> | null;
  recordedAt: string;
};

export type ScenarioRunSummary = {
  runId: string;
  runNo: number;
  kind: "SHOWCASE" | "FRESH";
  label: string;
  requestedAt: string;
  datasetHash: string;
  status: ScenarioStatus;
  summary: string | null;
  stagesComplete: number;
  stagesTotal: number;
};

export type ScenarioReplay = {
  replayId: string;
  requestedAt: string;
  resultHash: string;
  result: {
    allStagesReproduced: boolean;
    liveDataChanged: boolean;
    stages: { stageNo: number; key: string; originalStatus: string; replayStatus: string; reproduced: boolean; summary: string }[];
    ruleReplay?: Record<string, unknown>;
  };
};

export type ScenarioRunDetail = {
  run: ScenarioRunSummary;
  dataset: Record<string, unknown>;
  stages: ScenarioStage[];
  history: ScenarioStage[];
  replays: ScenarioReplay[];
  subject: Record<string, unknown> | null;
};

export type ScenarioOverview = {
  showcaseTenant: boolean;
  prepared: boolean;
  canStart: boolean;
  running: boolean;
  showcaseRunId: string | null;
  runs: ScenarioRunSummary[];
};

export type ScenarioComparison = {
  stageDifferences: number;
  note: string;
  stages: { stageNo: number; title: string; a: string; b: string; same: boolean }[];
};

/** Badge tone for a stage or run status. */
export function statusTone(s: string): "green" | "red" | "amber" | "blue" | "slate" {
  switch (s) {
    case "COMPLETE":
      return "green";
    case "FAILED":
      return "red";
    case "BLOCKED":
    case "INTERRUPTED":
      return "amber";
    case "RUNNING":
    case "PENDING":
      return "blue";
    default:
      return "slate";
  }
}

/** A string identifier from the run's subject, or null. */
export function subjectId(subject: Record<string, unknown> | null | undefined, key: string): string | null {
  const v = subject?.[key];
  return typeof v === "string" && v.length > 0 ? v : null;
}
