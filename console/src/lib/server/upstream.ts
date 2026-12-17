/**
 * What went wrong when a server-side call from the console got no answer from the API. An answer
 * with an error status is not a failure in this sense: it is passed on as given.
 *
 *  - unreachable: no connection was made, so the API never saw the request.
 *  - timeout: the API did not answer within the limit. It may still be working, or have finished.
 *  - connection-lost: the connection broke after it was made. The request may have been carried out.
 *  - gateway: the hosting platform answered 502, 503 or 504 in the API's place, because the API is asleep,
 *    starting or restarting (see gatewayFailure).
 *
 * For a request that changes something, the last three leave the outcome unknown: it must be checked,
 * not simply sent again.
 */
export type UpstreamFailureKind = "unreachable" | "timeout" | "connection-lost" | "gateway";

export type UpstreamFailure = {
  kind: UpstreamFailureKind;
  status: number;
  code: string;
  detail: string;
  outcomeUnknown: boolean;
};

export type UpstreamCall = {
  method: string;
  /** The path called; identifiers are removed and the query dropped before it is logged. */
  path: string;
  timeoutMs: number;
  startedAt: number;
  /** Whether the call changes anything. By default, every method but GET does. */
  changes?: boolean;
  /** What is being called, and the prefix of its codes. */
  service?: { name: string; prefix: string };
};

const API = { name: "The CONTINUUM API", prefix: "BACKEND" };

/** Failures that happen before a connection exists. */
const NOT_CONNECTED = new Set([
  "ECONNREFUSED",
  "ENOTFOUND",
  "EAI_AGAIN",
  "EHOSTUNREACH",
  "ENETUNREACH",
  "UND_ERR_CONNECT_TIMEOUT",
]);

const ANSWER_TIMEOUTS = new Set(["UND_ERR_HEADERS_TIMEOUT", "UND_ERR_BODY_TIMEOUT"]);

function causeCode(e: unknown): string | undefined {
  let x: unknown = e;
  for (let depth = 0; depth < 4 && typeof x === "object" && x !== null; depth++) {
    const code = (x as { code?: unknown }).code;
    // A DOMException has a numeric code; only a system or client code is wanted.
    if (typeof code === "string" && /^[A-Z][A-Z0-9_]{2,40}$/.test(code)) return code;
    const several = (x as { errors?: unknown }).errors;
    x = (x as { cause?: unknown }).cause ?? (Array.isArray(several) ? several[0] : undefined);
  }
  return undefined;
}

function kindOf(e: unknown, code: string | undefined): UpstreamFailureKind {
  if ((e as { name?: unknown } | null)?.name === "TimeoutError") return "timeout";
  if (code && ANSWER_TIMEOUTS.has(code)) return "timeout";
  if (code && NOT_CONNECTED.has(code)) return "unreachable";
  return "connection-lost";
}

/** A path safe to log: fixed words stay, every identifier or token becomes ":id", no query. */
export function loggablePath(path: string): string {
  return path
    .split("?")[0]
    .split("/")
    .map((s) => (s === "" || /^(v\d{1,2}|[a-z]+(-[a-z]+)*)$/.test(s) ? s : ":id"))
    .join("/");
}

/**
 * Classifies a failed call and logs it. The log line holds the operation, the kind, the limit and
 * the time taken; never a header, a body, a cookie, a token or the error's own message.
 */
export function upstreamFailure(e: unknown, call: UpstreamCall): UpstreamFailure {
  const cause = causeCode(e);
  const kind = kindOf(e, cause);
  const { name, prefix } = call.service ?? API;
  const outcomeUnknown = kind !== "unreachable" && (call.changes ?? call.method !== "GET");
  const next = outcomeUnknown ? "The change may still have been made: check before trying again" : "Try again";
  const failure: UpstreamFailure =
    kind === "timeout"
      ? { kind, outcomeUnknown, status: 504, code: `${prefix}_TIMEOUT`, detail: `${name} did not answer in time. ${next}` }
      : kind === "unreachable"
        ? { kind, outcomeUnknown, status: 502, code: `${prefix}_UNAVAILABLE`, detail: `${name} cannot be reached` }
        : { kind, outcomeUnknown, status: 502, code: `${prefix}_CONNECTION_LOST`, detail: `The connection to ${name.replace(/^The /, "the ")} was lost. ${next}` };
  logFailure(failure, call, cause ? { cause } : {});
  return failure;
}

function logFailure(f: UpstreamFailure, call: UpstreamCall, extra: Record<string, unknown>): void {
  console.warn(
    JSON.stringify({
      event: "upstream_failure",
      operation: `${call.method} ${loggablePath(call.path)}`,
      kind: f.kind,
      code: f.code,
      ...extra,
      timeoutMs: call.timeoutMs,
      elapsedMs: Date.now() - call.startedAt,
      outcomeUnknown: f.outcomeUnknown,
    }),
  );
}

/**
 * A 502, 503 or 504 that the API did not write, or null. Every error of the API carries a code; an answer
 * without one comes from the hosting platform in front of it. It is neither a refusal nor the API's own
 * error, so it is reported as the API not being ready, and the platform's page is never passed on.
 */
export function gatewayFailure(status: number, body: unknown, call: UpstreamCall): UpstreamFailure | null {
  if (status < 502 || status > 504) return null;
  if (typeof (body as { code?: unknown } | null | undefined)?.code === "string") return null;
  const { name, prefix } = call.service ?? API;
  const outcomeUnknown = call.changes ?? call.method !== "GET";
  const next = outcomeUnknown ? "The change may still have been made: check before trying again" : "Try again when it is ready";
  const failure: UpstreamFailure = {
    kind: "gateway",
    outcomeUnknown,
    status,
    code: `${prefix}_NOT_READY`,
    detail: `${name} is not answering yet. It may be starting or restarting, which can take a few minutes. ${next}`,
  };
  logFailure(failure, call, { gatewayStatus: status });
  return failure;
}

/** The parsed body, or undefined when it is not JSON. */
export function parseJson(text: string | null): unknown {
  try {
    return text ? (JSON.parse(text) as unknown) : undefined;
  } catch {
    return undefined;
  }
}

/** The JSON body of a failure, in the API's error shape. */
export function failureBody(f: Pick<UpstreamFailure, "status" | "code" | "detail" | "outcomeUnknown">) {
  return { status: f.status, code: f.code, title: f.code, detail: f.detail, ...(f.outcomeUnknown ? { outcomeUnknown: true } : {}) };
}
