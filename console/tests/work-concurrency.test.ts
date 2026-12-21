import { describe, expect, it } from "vitest";
import { mapLimit } from "@/lib/workqueue";

describe("mapLimit", () => {
  it("never has more than the limit in flight and keeps the order of the items", async () => {
    let inFlight = 0;
    let peak = 0;
    const out = await mapLimit([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 3, async (n) => {
      inFlight++;
      peak = Math.max(peak, inFlight);
      await new Promise((r) => setTimeout(r, 5 * (11 - n)));
      inFlight--;
      return n * 2;
    });
    expect(out).toEqual([2, 4, 6, 8, 10, 12, 14, 16, 18, 20]);
    expect(peak).toBeLessThanOrEqual(3);
    expect(peak).toBeGreaterThan(1);
  });

  it("handles an empty list and a limit larger than the list", async () => {
    expect(await mapLimit([], 4, async (n: number) => n)).toEqual([]);
    expect(await mapLimit([1, 2], 10, async (n) => n + 1)).toEqual([2, 3]);
  });

  it("stops starting new work after the first failure and rethrows it", async () => {
    const started: number[] = [];
    await expect(
      mapLimit([1, 2, 3, 4, 5, 6], 1, async (n) => {
        started.push(n);
        if (n === 2) throw new Error("boom");
        return n;
      }),
    ).rejects.toThrow("boom");
    expect(started).toEqual([1, 2]);
  });

  it("stops starting work once a call fails because the page was left, and rethrows the abort", async () => {
    const ac = new AbortController();
    const started: number[] = [];
    const run = mapLimit([1, 2, 3, 4, 5, 6], 2, async (n) => {
      started.push(n);
      await new Promise<void>((resolve, reject) => {
        if (ac.signal.aborted) return reject(new DOMException("aborted", "AbortError"));
        ac.signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")));
        if (n > 2) resolve();
      });
      return n;
    });
    ac.abort();
    await expect(run).rejects.toMatchObject({ name: "AbortError" });
    expect(started).toEqual([1, 2]);
  });
});
