import { describe, expect, it } from "vitest";
import { statusTone, subjectId } from "@/lib/scenario";

describe("scenario helpers", () => {
  it("shows only a verified stage as green", () => {
    expect(statusTone("COMPLETE")).toBe("green");
    expect(statusTone("FAILED")).toBe("red");
    expect(statusTone("BLOCKED")).toBe("amber");
    expect(statusTone("INTERRUPTED")).toBe("amber");
    expect(statusTone("RUNNING")).toBe("blue");
    expect(statusTone("NOT_EVALUATED")).toBe("slate");
    expect(statusTone("anything else")).toBe("slate");
  });

  it("reads identifiers from the run's subject and nothing else", () => {
    const s = { findingId: "f-1", empty: "", count: 3 };
    expect(subjectId(s, "findingId")).toBe("f-1");
    expect(subjectId(s, "empty")).toBeNull();
    expect(subjectId(s, "count")).toBeNull();
    expect(subjectId(s, "missing")).toBeNull();
    expect(subjectId(null, "findingId")).toBeNull();
  });
});
