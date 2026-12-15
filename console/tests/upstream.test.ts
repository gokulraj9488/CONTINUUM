import http from "node:http";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it, vi } from "vitest";
import { loggablePath, upstreamFailure } from "@/lib/server/upstream";

const servers: http.Server[] = [];
async function listen(handler: http.RequestListener): Promise<string> {
  const server = http.createServer(handler);
  servers.push(server);
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  return `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
}
afterEach(() => {
  vi.restoreAllMocks();
  for (const s of servers.splice(0)) {
    s.closeAllConnections();
    s.close();
  }
});

async function failureOf(url: string, method = "POST") {
  const log = vi.spyOn(console, "warn").mockImplementation(() => undefined);
  const startedAt = Date.now();
  const error = await fetch(url, { method, signal: AbortSignal.timeout(300) }).then(
    () => null,
    (e: unknown) => e,
  );
  expect(error).not.toBeNull();
  const failure = upstreamFailure(error, { method, path: new URL(url).pathname, timeoutMs: 300, startedAt });
  return { failure, line: String(log.mock.calls[0][0]) };
}

describe("a call that got no answer", () => {
  it("is a timeout when the API is there but slow, and a change is then of unknown outcome", async () => {
    const url = await listen(() => undefined);
    const { failure, line } = await failureOf(`${url}/api/v1/identity/organisations`);
    expect(failure).toMatchObject({ kind: "timeout", status: 504, code: "BACKEND_TIMEOUT", outcomeUnknown: true });
    expect(failure.detail).not.toContain("cannot be reached");
    expect(JSON.parse(line)).toMatchObject({ event: "upstream_failure", operation: "POST /api/v1/identity/organisations", kind: "timeout", timeoutMs: 300 });
    expect(JSON.parse(line).elapsedMs).toBeGreaterThanOrEqual(250);
  });

  it("is a timeout without an unknown outcome when the call only reads", async () => {
    const url = await listen(() => undefined);
    const { failure } = await failureOf(`${url}/api/v1/investigations`, "GET");
    expect(failure).toMatchObject({ kind: "timeout", outcomeUnknown: false });
    expect(failure.detail).not.toContain("change");
  });

  it("is unreachable only when no connection was made, and then nothing was changed", async () => {
    const url = await listen(() => undefined);
    const server = servers.splice(0)[0];
    await new Promise((r) => server.close(r));
    const { failure } = await failureOf(url);
    expect(failure).toMatchObject({ kind: "unreachable", status: 502, code: "BACKEND_UNAVAILABLE", outcomeUnknown: false });
    expect(failure.detail).toBe("The CONTINUUM API cannot be reached");
  });

  it("is a lost connection when it breaks after the request was received", async () => {
    const url = await listen((req) => req.socket.destroy());
    const { failure } = await failureOf(url);
    expect(failure).toMatchObject({ kind: "connection-lost", status: 502, code: "BACKEND_CONNECTION_LOST", outcomeUnknown: true });
  });
});

describe("what is logged about a failed call", () => {
  it("never includes identifiers, tokens, queries or the error's own message", () => {
    const log = vi.spyOn(console, "warn").mockImplementation(() => undefined);
    const error = new TypeError("fetch failed for secret-token-value", { cause: { code: "ECONNRESET", message: "secret-cause" } });
    upstreamFailure(error, { method: "POST", path: "/api/v1/identity/sessions/123e4567-e89b-12d3-a456-426614174000/revoke?token=secret-query", timeoutMs: 1, startedAt: Date.now() });
    const line = String(log.mock.calls[0][0]);
    expect(line).not.toMatch(/secret|123e4567/);
    expect(JSON.parse(line)).toMatchObject({ operation: "POST /api/v1/identity/sessions/:id/revoke", cause: "ECONNRESET" });
  });

  it("keeps fixed path words and replaces everything else", () => {
    expect(loggablePath("/api/v1/investigation-templates/T3mplate_9/x")).toBe("/api/v1/investigation-templates/:id/x");
    expect(loggablePath("/api/v1/memory/subjects/someone@example.test")).toBe("/api/v1/memory/subjects/:id");
  });
});
