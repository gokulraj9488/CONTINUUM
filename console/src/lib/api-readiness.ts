/** The codes that mean the API did not answer because it is asleep, starting or restarting. */
export const API_AWAY: ReadonlySet<string> = new Set(["BACKEND_NOT_READY", "BACKEND_UNAVAILABLE"]);

const EVERY_MS = 5_000;
const LIMIT_MS = 5 * 60_000;

/**
 * Asks the console's readiness probe every five seconds and calls `onReady` once when the API is ready, or
 * `onGiveUp` after five minutes. The first question comes after one interval, so a read that keeps failing
 * is repeated at most once per interval. Returns the function that stops it.
 */
export function apiReadiness(onReady: () => void, onGiveUp: () => void): () => void {
  let stopped = false;
  let timer: ReturnType<typeof setTimeout>;
  const startedAt = Date.now();
  async function ask() {
    let ready = false;
    try {
      ready = (await fetch("/api/system/readiness", { cache: "no-store" })).ok;
    } catch {
      // The console itself may be restarting: ask again.
    }
    if (stopped) return;
    if (ready) onReady();
    else if (Date.now() - startedAt >= LIMIT_MS) onGiveUp();
    else timer = setTimeout(ask, EVERY_MS);
  }
  timer = setTimeout(ask, EVERY_MS);
  return () => {
    stopped = true;
    clearTimeout(timer);
  };
}
