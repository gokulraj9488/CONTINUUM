import http from "node:http";
import type { AddressInfo } from "node:net";
import { NextRequest } from "next/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { COOKIE, encodeCookie } from "@/lib/server/session";

/**
 * The console's own routes against a real HTTP server standing in for the API. Every limit runs at
 * a hundredth of its length, so the reported failure (an answer after 20.49 s) takes 205 ms here.
 */
const SCALE = 100;
const SESSION = "session-token-that-must-never-be-logged-0123456789";

type Handler = (path: string, res: http.ServerResponse) => void;
let handler: Handler;
let received: string[];
let server: http.Server;
let limits: number[];
let log: ReturnType<typeof vi.spyOn>;

const json = (res: http.ServerResponse, status: number, body: unknown) => {
  res.writeHead(status, { "Content-Type": "application/json" });
  res.end(JSON.stringify(body));
};

beforeEach(async () => {
  received = [];
  limits = [];
  server = http.createServer((req, res) => {
    received.push(`${req.method} ${req.url}`);
    handler(req.url ?? "", res);
  });
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  vi.stubEnv("CONSOLE_API_BASE_URL", `http://127.0.0.1:${(server.address() as AddressInfo).port}`);
  vi.stubEnv("CONSOLE_PRODUCT", "on");
  vi.stubEnv("CONSOLE_IDENTITY_KEY", "identity-key-that-must-never-be-logged");
  const real = AbortSignal.timeout.bind(AbortSignal);
  vi.spyOn(AbortSignal, "timeout").mockImplementation((ms) => {
    limits.push(ms);
    return real(Math.ceil(ms / SCALE));
  });
  log = vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(async () => {
  vi.restoreAllMocks();
  vi.unstubAllEnvs();
  server.closeAllConnections();
  await new Promise((r) => server.close(r));
});

const headers = { cookie: `${COOKIE}=${encodeCookie({ u: SESSION })}`, "x-continuum-console": "1", "content-type": "application/json" };

async function createOrganisation() {
  const { POST } = await import("@/app/api/auth/[...op]/route");
  const request = new NextRequest("https://console.test/api/auth/organisations", { method: "POST", headers, body: JSON.stringify({ name: "Northwind Holdings", slug: "northwind" }) });
  return POST(request, { params: Promise.resolve({ op: ["organisations"] }) });
}

async function backendGet(path: string) {
  const { GET } = await import("@/app/api/backend/[...path]/route");
  return GET(new NextRequest(`https://console.test/api/backend/${path}`, { headers }), { params: Promise.resolve({ path: path.split("/") }) });
}

describe("creating an organisation through the console", () => {
  it("accepts an answer that takes longer than the 20 s that used to fail", async () => {
    handler = (_p, res) => void setTimeout(() => json(res, 201, { membershipId: "m-1" }), 20_490 / SCALE);
    const res = await createOrganisation();
    expect(res.status).toBe(201);
    expect(await res.json()).toEqual({ membershipId: "m-1" });
    expect(res.headers.get("set-cookie")).toContain(COOKIE);
    expect(limits).toEqual([90_000]);
    expect(log).not.toHaveBeenCalled();
  });

  it("reports a genuine timeout as one, of unknown outcome, and sends the request only once", async () => {
    handler = () => undefined;
    const res = await createOrganisation();
    expect(res.status).toBe(504);
    const body = await res.json();
    expect(body).toMatchObject({ code: "BACKEND_TIMEOUT", outcomeUnknown: true });
    expect(body.detail).not.toContain("cannot be reached");
    expect(received).toEqual(["POST /api/v1/identity/organisations"]);
    const line = String(log.mock.calls[0][0]);
    expect(JSON.parse(line)).toMatchObject({ operation: "POST /api/v1/identity/organisations", kind: "timeout", timeoutMs: 90_000 });
    expect(line).not.toMatch(/must-never-be-logged|northwind/i);
  });

  it("says the API cannot be reached only when it cannot", async () => {
    server.closeAllConnections();
    await new Promise((r) => server.close(r));
    const res = await createOrganisation();
    expect(res.status).toBe(502);
    const body = await res.json();
    expect(body.code).toBe("BACKEND_UNAVAILABLE");
    expect(body.outcomeUnknown).toBeUndefined();
  });

  it("passes an error answer on unchanged", async () => {
    handler = (_p, res) => json(res, 409, { code: "SLUG_TAKEN", detail: "This identifier is already used" });
    const res = await createOrganisation();
    expect(res.status).toBe(409);
    expect(await res.json()).toMatchObject({ code: "SLUG_TAKEN", detail: "This identifier is already used" });
    expect(log).not.toHaveBeenCalled();
  });
});

describe("other calls", () => {
  it("keep their own limits", async () => {
    handler = (_p, res) => json(res, 200, { memberships: [] });
    const { GET } = await import("@/app/api/auth/[...op]/route");
    await GET(new NextRequest("https://console.test/api/auth/session", { headers }), { params: Promise.resolve({ op: ["session"] }) });
    expect(limits).toEqual([20_000]);
  });

  it("do not sign a person out because the API is slow", async () => {
    handler = () => undefined;
    const res = await backendGet("api/v1/investigations");
    expect(res.status).toBe(504);
    expect((await res.json()).code).toBe("BACKEND_TIMEOUT");
  });

  it("still end a session the API refuses", async () => {
    handler = (_p, res) => json(res, 401, { code: "SESSION_INVALID" });
    const res = await backendGet("api/v1/investigations");
    expect(res.status).toBe(401);
    expect((await res.json()).code).toBe("NOT_SIGNED_IN");
  });

  it("report a slow API call as a timeout once the session is known", async () => {
    const membership = { membershipId: "m-1", tenantId: "t", slug: "s", organisationName: "S", productRole: "ORGANISATION_OWNER", status: "ACTIVE" };
    handler = (path, res) => {
      if (path.endsWith("/identity/session")) json(res, 200, { userId: "u", email: "e", displayName: "D", platformAdmin: false, mfaEnabled: true, mfaRequired: true, mfaSatisfied: true, memberships: [membership] });
      else if (path.endsWith("/identity/token")) json(res, 200, { accessToken: "a.b.c", expiresAt: new Date(Date.now() + 300_000).toISOString() });
      else if (path.endsWith("/organisation/me")) json(res, 200, { actorId: "a", productRole: null, allowedActions: [] });
      else if (path.endsWith("/organisation/members")) json(res, 200, []);
      // The investigations call itself is never answered.
    };
    const res = await backendGet("api/v1/investigations");
    expect(res.status).toBe(504);
    expect(await res.json()).toMatchObject({ code: "BACKEND_TIMEOUT" });
    expect(received.at(-1)).toBe("GET /api/v1/investigations");
  });
});

describe("the session endpoint without a session (BUG-02)", () => {
  it("answers 401, not 400, and does not call the API", async () => {
    handler = (_p, res) => json(res, 200, { memberships: [] });
    const calls = limits.length;
    const { GET } = await import("@/app/api/auth/[...op]/route");
    const res = await GET(
      new NextRequest("https://console.test/api/auth/session", { headers: { "x-continuum-console": "1" } }),
      { params: Promise.resolve({ op: ["session"] }) },
    );
    expect(res.status).toBe(401);
    expect((await res.json()).code).toBe("SESSION_INVALID");
    expect(limits.length).toBe(calls);
  });
});
