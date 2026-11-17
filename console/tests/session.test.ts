import { afterEach, describe, expect, it } from "vitest";
import { accessCodeMatches, accessCodeRequired, decodeCookie, encodeCookie, resolveSession, sessionSecret, subjectOf } from "@/lib/server/session";
import { label, localToIso, shortId } from "@/lib/format";

describe("the session cookie", () => {
  it("round-trips a demo person or a token", () => {
    expect(decodeCookie(encodeCookie({ p: "analyst" }))).toEqual({ p: "analyst" });
    expect(decodeCookie(encodeCookie({ t: "a.b.c" }))).toEqual({ t: "a.b.c" });
  });

  it("treats garbage as no session", async () => {
    expect(decodeCookie(undefined)).toBeNull();
    expect(decodeCookie("")).toBeNull();
    expect(decodeCookie("not base64 json")).toBeNull();
    expect(await resolveSession(undefined)).toBeNull();
    expect(await resolveSession("%%%")).toBeNull();
    expect(await resolveSession(encodeCookie({}))).toBeNull();
  });

  it("does not treat an incomplete demonstration cookie as a session", async () => {
    expect(await resolveSession(encodeCookie({ s: "sandbox" }))).toBeNull();
    expect(await resolveSession(encodeCookie({ s: "sandbox", p: "analyst" }))).toBeNull();
  });

  it("reads the subject of a pasted token for display only", () => {
    const payload = Buffer.from(JSON.stringify({ sub: "someone@example.test" })).toString("base64url");
    expect(subjectOf(`x.${payload}.y`)).toBe("someone@example.test");
    expect(subjectOf("garbage")).toBe("Signed-in user");
  });

  it("gives a pasted-token session no directory and no demonstration harness", async () => {
    const payload = Buffer.from(JSON.stringify({ sub: "s" })).toString("base64url");
    const s = await resolveSession(encodeCookie({ t: `x.${payload}.y` }));
    expect(s?.token).toBe(`x.${payload}.y`);
    expect(s?.info.demo).toBe(false);
    expect(s?.info.harness).toBe(false);
    expect(s?.info.directory).toEqual({});
  });
});

describe("hardening for access beyond the developer's machine", () => {
  const SECRET = "0123456789abcdef0123456789abcdef-test";
  afterEach(() => {
    delete process.env.CONSOLE_SESSION_SECRET;
    delete process.env.CONSOLE_DEMO_ACCESS_CODE;
  });

  it("signs the cookie when a session secret is set and refuses unsigned or altered cookies", () => {
    const unsigned = encodeCookie({ p: "admin" });
    process.env.CONSOLE_SESSION_SECRET = SECRET;
    expect(sessionSecret()).toBe(SECRET);
    const signed = encodeCookie({ p: "analyst" });
    expect(signed).toContain(".");
    expect(decodeCookie(signed)).toEqual({ p: "analyst" });
    expect(decodeCookie(unsigned)).toBeNull();
    const [payload, mac] = signed.split(".");
    const forged = Buffer.from(JSON.stringify({ p: "admin" })).toString("base64url");
    expect(decodeCookie(`${forged}.${mac}`)).toBeNull();
    expect(decodeCookie(`${payload}.x${mac.slice(1)}`)).toBeNull();
    process.env.CONSOLE_SESSION_SECRET = "too-short";
    expect(sessionSecret()).toBeNull();
  });

  it("checks the demo access code in constant time and never matches when none is configured", () => {
    expect(accessCodeRequired()).toBe(false);
    expect(accessCodeMatches("anything")).toBe(false);
    process.env.CONSOLE_DEMO_ACCESS_CODE = "violet-harbour-42";
    expect(accessCodeRequired()).toBe(true);
    expect(accessCodeMatches("violet-harbour-42")).toBe(true);
    expect(accessCodeMatches("violet-harbour-43")).toBe(false);
    expect(accessCodeMatches(undefined)).toBe(false);
  });
});

describe("display helpers", () => {
  it("humanises codes and identifiers", () => {
    expect(label("RESOLVED_VERIFIED")).toBe("Resolved verified");
    expect(label(undefined)).toBe("—");
    expect(shortId("123e4567-e89b-12d3-a456-426614174000")).toBe("123e4567");
  });

  it("converts a local date-time to an instant", () => {
    expect(localToIso("2026-03-10T17:00:00")).toMatch(/^2026-03-10T|^2026-03-1[01]T/);
  });
});
