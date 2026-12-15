import { describe, expect, it } from "vitest";
import { isUnavailable, roleKeys } from "@/lib/nav-access";

const AUDIT = { action: "audit.read", roles: ["tenant_admin", "auditor_readonly"], who: "an administrator or auditor" };

describe("persona-aware navigation", () => {
  it("marks audit unavailable to an analyst or approver, available to an auditor or administrator", () => {
    expect(isUnavailable(AUDIT, { sandboxRole: "analyst" })).toBe(true);
    expect(isUnavailable(AUDIT, { sandboxRole: "approver" })).toBe(true);
    expect(isUnavailable(AUDIT, { sandboxRole: "auditor_readonly" })).toBe(false);
    expect(isUnavailable(AUDIT, { sandboxRole: "tenant_admin" })).toBe(false);
  });
  it("reads a composite persona role", () => {
    expect(roleKeys("analyst + approver + risk_acceptor")).toEqual(["analyst", "approver", "risk_acceptor"]);
    expect(isUnavailable(AUDIT, { sandboxRole: "analyst + approver" })).toBe(true);
    expect(isUnavailable(AUDIT, { sandboxRole: "analyst + auditor_readonly" })).toBe(false);
  });
  it("uses the allowed actions of a product session, and never the role", () => {
    expect(isUnavailable(AUDIT, { productAllowedActions: ["assurance.run.read"] })).toBe(true);
    expect(isUnavailable(AUDIT, { productAllowedActions: ["audit.read"] })).toBe(false);
  });
  it("leaves an entry reachable when nothing is known, and entries with no requirement", () => {
    expect(isUnavailable(AUDIT, {})).toBe(false);
    expect(isUnavailable(undefined, { sandboxRole: "analyst" })).toBe(false);
  });
});
