import { describe, expect, it } from "vitest";
import { allowStart } from "@/lib/server/sandbox";

describe("starting demonstrations", () => {
  it("limits how many demonstrations one address starts per hour", () => {
    const address = `test-${Math.random()}`;
    for (let i = 0; i < 3; i++) expect(allowStart(address, 3)).toBe(true);
    expect(allowStart(address, 3)).toBe(false);
    // another address is not affected
    expect(allowStart(`${address}-other`, 3)).toBe(true);
  });
});
