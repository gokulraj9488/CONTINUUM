import { ApiError } from "@/lib/api";
import type { ProductMembership } from "@/lib/types";

/**
 * Creating an organisation when the answer may never arrive. Creation is not repeatable: sending it
 * again blindly could fail confusingly, or hide that the first request worked. So a request whose
 * outcome is unknown is never resent. The person's memberships are read instead, until the
 * organisation appears or the wait runs out, and before any later attempt they are read first.
 */

export type Call = <T>(path: string, body?: unknown, method?: "GET" | "POST") => Promise<T>;

export type CreateOptions = {
  call: Call;
  /** An earlier attempt at this identifier ended without a known outcome. */
  unresolved?: boolean;
  /** Told once when the wait for an unknown outcome begins. */
  onChecking?: () => void;
  sleep?: (ms: number) => Promise<void>;
  checks?: number;
  intervalMs?: number;
};

export const OUTCOME_UNKNOWN = "ORGANISATION_OUTCOME_UNKNOWN";

/** True when a request may have been carried out although no answer arrived. */
export function outcomeUnknown(e: unknown): boolean {
  if (!(e instanceof ApiError)) return false;
  // A server error without a code is not CONTINUUM's answer but that of a proxy in between.
  return e.status === 0 || e.problem.outcomeUnknown === true || (e.status >= 500 && e.problem.code === undefined);
}

async function find(call: Call, slug: string): Promise<ProductMembership | undefined> {
  const me = await call<{ memberships?: ProductMembership[] }>("session", undefined, "GET");
  return (me.memberships ?? []).find((m) => m.slug === slug && m.status === "ACTIVE");
}

/**
 * Creates the organisation and selects it. Resolves once it is selected; "found" means it had been
 * created by a request whose answer was lost. Rejects with the API's refusal, or with
 * ORGANISATION_OUTCOME_UNKNOWN when it is still not known whether it was created.
 */
export async function createOrganisation(input: { name: string; slug: string }, o: CreateOptions): Promise<"created" | "found"> {
  const { call, checks = 20, intervalMs = 3_000 } = o;
  const sleep = o.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms)));
  const slug = input.slug.trim().toLowerCase();

  const select = async (m: ProductMembership) => {
    await call("organisation", { membershipId: m.membershipId });
    return "found" as const;
  };

  if (o.unresolved) {
    const earlier = await find(call, slug);
    if (earlier) return select(earlier);
  }
  try {
    await call("organisations", { name: input.name, slug });
    return "created";
  } catch (e) {
    // After an unresolved attempt, "already used" can mean that attempt finished a moment ago.
    if (o.unresolved && e instanceof ApiError && e.code === "SLUG_TAKEN") {
      const earlier = await find(call, slug);
      if (earlier) return select(earlier);
    }
    if (!outcomeUnknown(e)) throw e;
  }

  o.onChecking?.();
  for (let i = 0; i < checks; i++) {
    if (i > 0) await sleep(intervalMs);
    let found: ProductMembership | undefined;
    try {
      found = await find(call, slug);
    } catch (e) {
      // The API being slow or away is why we are here; keep looking. A refusal ends it.
      if (e instanceof ApiError && e.status !== 0 && e.status < 500) throw e;
    }
    if (found) return select(found);
  }
  throw new ApiError(504, {
    status: 504,
    code: OUTCOME_UNKNOWN,
    detail:
      "We could not confirm whether the organisation was created. Wait a moment and choose Create again with the same identifier: we check first, so it cannot be created twice.",
  });
}
