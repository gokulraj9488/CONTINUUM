import { describe, expect, it } from "vitest";
import { needsAuthenticator } from "@/lib/mfa-policy";

describe("roles that need an authenticator", () => {
  it("names the roles that approve, administer, attest or read raw data", () => {
    for (const r of ["ORGANISATION_OWNER", "ORGANISATION_ADMIN", "GRC_MANAGER", "INVESTIGATOR", "AUDITOR"]) expect(needsAuthenticator(r)).toBe(true);
  });
  it("does not force ordinary roles", () => {
    for (const r of ["RISK_ANALYST"]) expect(needsAuthenticator(r)).toBe(false);
  });
});
