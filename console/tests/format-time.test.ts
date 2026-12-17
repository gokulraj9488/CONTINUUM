import { afterEach, describe, expect, it } from "vitest";
import { localToIso } from "@/lib/format";

/** What a person types in "As it was" and "As we knew it" is their own local time; the API takes UTC. */
describe("a chosen local time becomes the instant that is queried", () => {
  const before = process.env.TZ;
  afterEach(() => {
    if (before === undefined) delete process.env.TZ;
    else process.env.TZ = before;
  });
  it.each([
    ["Asia/Kolkata", "2026-12-17T21:10", "2026-12-17T15:40:00.000Z"],
    ["Asia/Kolkata", "2026-12-17T02:10", "2026-12-16T20:40:00.000Z"],
    ["UTC", "2026-12-17T21:10", "2026-12-17T21:10:00.000Z"],
    ["America/New_York", "2026-07-01T21:10", "2026-07-02T01:10:00.000Z"],
  ])("%s %s", (zone, local, iso) => {
    process.env.TZ = zone;
    expect(localToIso(local)).toBe(iso);
  });
});
