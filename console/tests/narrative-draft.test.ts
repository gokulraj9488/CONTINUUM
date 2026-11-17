import { describe, expect, it } from "vitest";
import { draftFromNarrative, draftRefusal } from "@/lib/narrative-draft";
import type { Enrichment, Statement } from "@/lib/types";

const narrative = (statements: Statement[]): Enrichment => ({
  enrichmentId: "e1234567-0000-0000-0000-000000000000",
  requestId: "r1",
  subjectKind: "INVESTIGATION",
  subjectId: "i1",
  subjectVersion: 1,
  capability: "DRAFT_NARRATIVE",
  label: "AI-generated, advisory",
  content: {
    schemaVersion: "1",
    capability: "DRAFT_NARRATIVE",
    statements,
    uncertainty: { unknowns: [], assumptions: [] },
    sections: [{ heading: "SUMMARY", statementIds: statements.map((s) => s.id) }],
    resolved: { A1: { type: "ACTION", id: "a9876543-1111-2222-3333-444444444444" } },
  },
  provenance: {
    invocationId: "inv",
    attempt: 1,
    provider: "stub",
    model: "stub-1",
    catalogueKey: "stub-a",
    templateId: "t",
    templateVersion: 1,
    packageSha256: "x",
    generatedAt: "2026-01-01T00:00:00Z",
  },
  staleness: { stale: false, reasons: [] },
  statementsTotal: statements.length,
  statementsValid: statements.length,
  statementsRejected: 0,
  createdAt: "2026-01-01T00:00:00Z",
  feedback: [],
});

const claim: Statement = { id: "s1", kind: "CLAIM", topic: "SUMMARY", text: "The account was disabled.", citations: ["A1"] };
const hypothesis: Statement = { id: "s2", kind: "HYPOTHESIS", topic: "OPEN_POINT", text: "The delay came from the sync job.", citations: [] };

describe("using an AI narrative as a closing-summary draft", () => {
  it("keeps the kind and the citations of every statement, under a provenance header", () => {
    const text = draftFromNarrative(narrative([claim, hypothesis]))!;
    expect(text).toContain("[AI-generated draft, advisory: stub/stub-1");
    expect(text).toContain("- [Supported] The account was disabled. (cites Action a9876543)");
    expect(text).toContain("- [Hypothesis, not established] The delay came from the sync job.");
  });

  it("refuses a draft made only of hypotheses", () => {
    const e = narrative([hypothesis]);
    expect(draftRefusal(e)).toMatch(/no supported statement/);
    expect(draftFromNarrative(e)).toBeNull();
  });

  it("refuses an empty draft and a claim without citations", () => {
    expect(draftFromNarrative(narrative([]))).toBeNull();
    expect(draftFromNarrative(narrative([{ ...claim, citations: [] }]))).toBeNull();
  });
});
