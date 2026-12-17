import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { API_AWAY, apiReadiness } from "@/lib/api-readiness";

describe("waiting for the API after it was away (MEM-06)", () => {
  const ready = vi.fn();
  const gaveUp = vi.fn();
  const probe = vi.fn();
  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal("fetch", probe);
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.resetAllMocks();
  });

  it("repeats the read once, when the probe says the API is ready", async () => {
    probe.mockResolvedValueOnce({ ok: false }).mockRejectedValueOnce(new Error("restarting")).mockResolvedValue({ ok: true });
    apiReadiness(ready, gaveUp);
    expect(probe).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(14_999);
    expect(ready).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(ready).toHaveBeenCalledTimes(1);
    expect(probe).toHaveBeenCalledTimes(3);
    expect(probe).toHaveBeenCalledWith("/api/system/readiness", { cache: "no-store" });
  });

  it("gives up after five minutes and says so", async () => {
    probe.mockResolvedValue({ ok: false });
    apiReadiness(ready, gaveUp);
    await vi.advanceTimersByTimeAsync(10 * 60_000);
    expect(gaveUp).toHaveBeenCalledTimes(1);
    expect(ready).not.toHaveBeenCalled();
  });

  it("stops when the panel is gone", async () => {
    probe.mockResolvedValue({ ok: true });
    apiReadiness(ready, gaveUp)();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(probe).not.toHaveBeenCalled();
  });

  it("is for an API that is away, not for a refusal, an error or a timeout", () => {
    expect([...API_AWAY].sort()).toEqual(["BACKEND_NOT_READY", "BACKEND_UNAVAILABLE"]);
  });
});
