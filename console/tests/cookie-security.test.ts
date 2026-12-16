import { afterEach, describe, expect, it } from "vitest";
import { cookieSecure } from "@/lib/server/cookie-security";

const req = (protocol: string, forwarded?: string) => ({
  nextUrl: { protocol },
  headers: { get: (n: string) => (n === "x-forwarded-proto" ? (forwarded ?? null) : null) },
});

describe("cookieSecure", () => {
  const saved = process.env.CONSOLE_PUBLIC_BASE_URL;
  afterEach(() => {
    if (saved === undefined) delete process.env.CONSOLE_PUBLIC_BASE_URL;
    else process.env.CONSOLE_PUBLIC_BASE_URL = saved;
  });

  it("is off for plain HTTP with no signal (developer machine)", () => {
    delete process.env.CONSOLE_PUBLIC_BASE_URL;
    expect(cookieSecure(req("http:"))).toBe(false);
  });
  it("is on when the request is HTTPS", () => {
    expect(cookieSecure(req("https:"))).toBe(true);
  });
  it("is on when the proxy says it terminated TLS", () => {
    delete process.env.CONSOLE_PUBLIC_BASE_URL;
    expect(cookieSecure(req("http:", "https"))).toBe(true);
    expect(cookieSecure(req("http:", "https, http"))).toBe(true);
    expect(cookieSecure(req("http:", "http"))).toBe(false);
  });
  it("is on whenever the configured public address is HTTPS, whatever the proxy forwards", () => {
    process.env.CONSOLE_PUBLIC_BASE_URL = "https://continuum-console.onrender.com";
    expect(cookieSecure(req("http:"))).toBe(true);
  });
  it("is not turned on by an http public address", () => {
    process.env.CONSOLE_PUBLIC_BASE_URL = "http://localhost:3100";
    expect(cookieSecure(req("http:"))).toBe(false);
  });
});
