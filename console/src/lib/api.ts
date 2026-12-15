import type { ApiProblem } from "@/lib/types";

/** For an answer without a description. 502 to 504 come from a proxy in between: the outcome is not known. */
function fallback(status: number): string {
  return status >= 502 && status <= 504
    ? `CONTINUUM did not answer (${status}). It may be busy. Check whether your change was made before you try again.`
    : `Request failed (${status})`;
}

/** A refusal or failure from the backend (or from the console's own proxy), exactly as reported. */
export class ApiError extends Error {
  readonly status: number;
  readonly problem: ApiProblem;

  constructor(status: number, problem: ApiProblem) {
    super(problem.detail ?? problem.title ?? fallback(status));
    this.status = status;
    this.problem = problem;
  }

  get code(): string {
    return this.problem.code ?? `HTTP_${this.status}`;
  }
}

export const V1 = "/api/backend/api/v1";

/** Set when the person deliberately leaves (sign-out, exit demo): an ended session is then expected. */
let leaving = false;
export function leave(to: string): void {
  leaving = true;
  // A full page load on purpose: it drops every piece of client state held for the session.
  window.location.assign(to);
}

type Options = { method?: "GET" | "POST" | "PUT"; body?: unknown; signal?: AbortSignal };

/** One call to the CONTINUUM REST API through the console's proxy. `path` starts after /api/v1. */
export async function api<T>(path: string, opts: Options = {}): Promise<T> {
  const method = opts.method ?? "GET";
  let res: Response;
  try {
    res = await fetch(`${V1}${path}`, {
      method,
      headers: {
        Accept: "application/json",
        ...(method === "POST" || method === "PUT"
          ? { "Content-Type": "application/json", "X-Continuum-Console": "1" }
          : {}),
      },
      body: method === "POST" || method === "PUT" ? JSON.stringify(opts.body ?? {}) : undefined,
      signal: opts.signal,
      cache: "no-store",
    });
  } catch (e) {
    if (e instanceof DOMException && e.name === "AbortError") throw e;
    throw new ApiError(0, {
      code: "NETWORK_ERROR",
      title: "Network error",
      detail: "The console could not reach its server.",
    });
  }
  const text = await res.text();
  let json: unknown = undefined;
  if (text) {
    try {
      json = JSON.parse(text);
    } catch {
      json = undefined;
    }
  }
  if (!res.ok) {
    if (res.status === 401 && typeof window !== "undefined" && !window.location.pathname.startsWith("/login") && !leaving) {
      // A full page load on purpose: it drops every piece of client state held for the ended session.
      // eslint-disable-next-line @next/next/no-location-assign-relative-destination
      window.location.href = "/login?expired=1";
    }
    throw new ApiError(res.status, (json as ApiProblem | undefined) ?? { status: res.status, title: res.statusText });
  }
  return json as T;
}

/** Calls to the demonstration harness (the synthetic identity provider), demo sign-ins only. */
export async function harness<T>(path: string, method: "GET" | "POST" = "GET"): Promise<T> {
  const res = await fetch(`/api/harness${path}`, {
    method,
    headers: method === "POST" ? { "X-Continuum-Console": "1" } : undefined,
    cache: "no-store",
  });
  const json = await res.json().catch(() => undefined);
  if (!res.ok) throw new ApiError(res.status, (json as ApiProblem | undefined) ?? { status: res.status });
  return json as T;
}
