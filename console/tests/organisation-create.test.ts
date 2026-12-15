import { describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api";
import { OUTCOME_UNKNOWN, createOrganisation, type Call } from "@/lib/organisation-create";

const timeout = () => new ApiError(504, { status: 504, code: "BACKEND_TIMEOUT", outcomeUnknown: true });
const member = (slug: string, status = "ACTIVE") => ({ membershipId: `m-${slug}`, tenantId: "t", slug, organisationName: slug, productRole: "ORGANISATION_OWNER", status });

/** A console whose creation answers as given, and whose session lists `slugs()` at each reading. */
function fake(create: () => unknown, slugs: (reading: number) => string[] | Error) {
  const sent: string[] = [];
  let readings = 0;
  const call = vi.fn(async (path: string, body?: unknown) => {
    sent.push(path === "organisation" ? `select ${(body as { membershipId: string }).membershipId}` : path);
    if (path === "organisations") {
      const r = create();
      if (r instanceof Error) throw r;
      return r;
    }
    if (path === "session") {
      const r = slugs(++readings);
      if (r instanceof Error) throw r;
      return { memberships: r.map((s) => member(s)) };
    }
    return {};
  });
  return { call: call as unknown as Call, sent, creations: () => sent.filter((s) => s === "organisations").length };
}

const input = { name: "Northwind Holdings", slug: "northwind" };
const fast = { sleep: async () => undefined };

describe("creating an organisation", () => {
  it("does nothing more when the API answers", async () => {
    const f = fake(() => ({ membershipId: "m" }), () => []);
    await expect(createOrganisation(input, { call: f.call, ...fast })).resolves.toBe("created");
    expect(f.sent).toEqual(["organisations"]);
  });

  it("recognises an organisation whose answer was lost, without sending the request again", async () => {
    const f = fake(timeout, (n) => (n < 3 ? [] : ["northwind"]));
    const onChecking = vi.fn();
    await expect(createOrganisation(input, { call: f.call, onChecking, ...fast })).resolves.toBe("found");
    expect(f.sent).toEqual(["organisations", "session", "session", "session", "select m-northwind"]);
    expect(onChecking).toHaveBeenCalledOnce();
  });

  it("keeps looking while the API is slow or away", async () => {
    const f = fake(timeout, (n) => (n < 3 ? timeout() : ["northwind"]));
    await expect(createOrganisation(input, { call: f.call, ...fast })).resolves.toBe("found");
    expect(f.creations()).toBe(1);
  });

  it("says the outcome is unknown after a genuine timeout, and never resends on its own", async () => {
    const f = fake(timeout, () => ["another"]);
    await expect(createOrganisation(input, { call: f.call, checks: 4, ...fast })).rejects.toMatchObject({ code: OUTCOME_UNKNOWN });
    expect(f.sent).toEqual(["organisations", "session", "session", "session", "session"]);
  });

  it("looks first when the person tries again, so that nothing is created twice", async () => {
    const f = fake(() => new Error("must not be called"), () => ["northwind"]);
    await expect(createOrganisation(input, { call: f.call, unresolved: true, ...fast })).resolves.toBe("found");
    expect(f.creations()).toBe(0);
  });

  it("opens the earlier organisation when it finishes between looking and trying again", async () => {
    const f = fake(() => new ApiError(409, { status: 409, code: "SLUG_TAKEN" }), (n) => (n === 1 ? [] : ["northwind"]));
    await expect(createOrganisation(input, { call: f.call, unresolved: true, ...fast })).resolves.toBe("found");
    expect(f.creations()).toBe(1);
  });

  it("passes on a refusal, and an API that was never reached, at once", async () => {
    for (const refusal of [
      new ApiError(409, { status: 409, code: "SLUG_TAKEN" }),
      new ApiError(503, { status: 503, code: "ORGANISATION_SETUP_INCOMPLETE" }),
      new ApiError(502, { status: 502, code: "BACKEND_UNAVAILABLE" }),
    ]) {
      const f = fake(() => refusal, () => ["northwind"]);
      await expect(createOrganisation(input, { call: f.call, ...fast })).rejects.toBe(refusal);
      expect(f.sent).toEqual(["organisations"]);
    }
  });

  it("stops looking when the session has ended", async () => {
    const ended = new ApiError(401, { status: 401, code: "SESSION_INVALID" });
    const f = fake(() => new ApiError(0, { code: "NETWORK_ERROR" }), () => ended);
    await expect(createOrganisation(input, { call: f.call, ...fast })).rejects.toBe(ended);
  });

  it("treats an error page from a proxy in between as an unknown outcome", async () => {
    const f = fake(() => new ApiError(504, {}), () => ["northwind"]);
    await expect(createOrganisation(input, { call: f.call, ...fast })).resolves.toBe("found");
  });
});
