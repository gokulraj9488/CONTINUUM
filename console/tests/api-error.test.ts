import { describe, expect, it } from "vitest";
import { ApiError } from "@/lib/api";

describe("the message of a failed request", () => {
  it("explains a proxy failure that carries no description", () => {
    for (const status of [502, 503, 504]) {
      const e = new ApiError(status, {});
      expect(e.message).toContain("did not answer");
      expect(e.message).toContain(String(status));
      expect(e.code).toBe(`HTTP_${status}`);
    }
  });
  it("shows the server's own description unchanged", () => {
    expect(new ApiError(503, { detail: "The API is starting." }).message).toBe("The API is starting.");
    expect(new ApiError(500, {}).message).toBe("Request failed (500)");
  });
});
