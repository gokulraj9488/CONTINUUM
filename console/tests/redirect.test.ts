import { describe, expect, it } from "vitest";
import { redirectTo } from "@/lib/server/redirect";

describe("redirectTo (stays on the visitor's public origin behind a TLS proxy)", () => {
  it("emits a relative Location, never an absolute internal address", () => {
    const r = redirectTo("/", 303);
    expect(r.status).toBe(303);
    expect(r.headers.get("location")).toBe("/");
  });

  it("keeps the query string of a same-origin path", () => {
    expect(redirectTo("/login?sso=denied").headers.get("location")).toBe("/login?sso=denied");
  });

  it("refuses anything that could leave the origin", () => {
    for (const bad of ["https://evil.example/", "//evil.example", "evil", "javascript:alert(1)", ""]) {
      expect(() => redirectTo(bad)).toThrow();
    }
  });
});
