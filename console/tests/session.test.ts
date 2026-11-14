import { describe, expect, it } from "vitest";
import { decodeCookie, encodeCookie, resolveSession, subjectOf } from "@/lib/server/session";
import { label, localToIso, shortId } from "@/lib/format";

describe("the session cookie", () => {
  it("round-trips a demo person or a token", () => {
    expect(decodeCookie(encodeCookie({ p: "analyst" }))).toEqual({ p: "analyst" });
    expect(decodeCookie(encodeCookie({ t: "a.b.c" }))).toEqual({ t: "a.b.c" });
  });

  it("treats garbage as no session", () => {
    expect(decodeCookie(undefined)).toBeNull();
    expect(decodeCookie("")).toBeNull();
    expect(decodeCookie("not base64 json")).toBeNull();
    expect(resolveSession(undefined)).toBeNull();
    expect(resolveSession("%%%")).toBeNull();
    expect(resolveSession(encodeCookie({}))).toBeNull();
  });

  it("reads the subject of a pasted token for display only", () => {
    const payload = Buffer.from(JSON.stringify({ sub: "someone@example.test" })).toString("base64url");
    expect(subjectOf(`x.${payload}.y`)).toBe("someone@example.test");
    expect(subjectOf("garbage")).toBe("Signed-in user");
  });

  it("gives a pasted-token session no directory and no demonstration harness", () => {
    const payload = Buffer.from(JSON.stringify({ sub: "s" })).toString("base64url");
    const s = resolveSession(encodeCookie({ t: `x.${payload}.y` }));
    expect(s?.token).toBe(`x.${payload}.y`);
    expect(s?.info.demo).toBe(false);
    expect(s?.info.harness).toBe(false);
    expect(s?.info.directory).toEqual({});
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
