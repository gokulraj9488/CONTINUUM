import { apiBase, gatewayHeaders, type ResolvedSession } from "@/lib/server/session";
import { IdentityError, accessToken, identity, productEnabled, type Me } from "@/lib/server/identity";
import { gatewayFailure, parseJson, upstreamFailure } from "@/lib/server/upstream";
import type { ProductInfo } from "@/lib/types";

const ROLE_LABEL: Record<string, string> = {
  ORGANISATION_OWNER: "Organisation owner",
  ORGANISATION_ADMIN: "Organisation administrator",
  GRC_MANAGER: "GRC manager",
  RISK_ANALYST: "Risk analyst",
  INVESTIGATOR: "Investigator",
  AUDITOR: "Auditor",
};

export function roleLabel(role?: string): string {
  return role ? (ROLE_LABEL[role] ?? role) : "";
}

type MeInOrganisation = { actorId: string; productRole: string | null; allowedActions: string[] };
type Member = { userId: string; actorId: string; displayName: string; email: string; productRole: string; status: string; you: boolean };

const cache = new Map<string, { at: number; me: MeInOrganisation; directory: Record<string, string> }>();

const VIEW_TIMEOUT_MS = 10_000;

async function read(path: string, headers: Record<string, string>): Promise<{ ok: boolean; status: number; json: unknown }> {
  const startedAt = Date.now();
  const call = { method: "GET", path, timeoutMs: VIEW_TIMEOUT_MS, startedAt };
  let res: Response;
  let json: unknown;
  try {
    res = await fetch(`${apiBase()}${path}`, { headers, cache: "no-store", signal: AbortSignal.timeout(VIEW_TIMEOUT_MS) });
    json = res.ok ? await res.json() : parseJson(await res.text());
  } catch (e) {
    const f = upstreamFailure(e, call);
    throw new IdentityError(f.status, f.code, f.detail);
  }
  const g = gatewayFailure(res.status, json, call);
  if (g) throw new IdentityError(g.status, g.code, g.detail);
  return { ok: res.ok, status: res.status, json: res.ok ? json : undefined };
}

type OrganisationView = { me: MeInOrganisation; directory: Record<string, string> };

/** Views being read now, per token: concurrent callers share one read instead of each making their own. */
const reading = new Map<string, Promise<OrganisationView>>();

function organisationView(token: string): Promise<OrganisationView> {
  const hit = cache.get(token);
  if (hit && Date.now() - hit.at < 60_000) return Promise.resolve(hit);
  const pending = reading.get(token);
  if (pending) return pending;
  const read = loadOrganisationView(token).finally(() => reading.delete(token));
  reading.set(token, read);
  return read;
}

async function loadOrganisationView(token: string): Promise<OrganisationView> {
  const headers = { ...gatewayHeaders(), Authorization: `Bearer ${token}`, Accept: "application/json" };
  const meRes = await read("/api/v1/organisation/me", headers);
  if (!meRes.ok) throw new IdentityError(meRes.status, "ORGANISATION_UNAVAILABLE", "The organisation could not be opened");
  const me = meRes.json as MeInOrganisation;
  const directory: Record<string, string> = {};
  const membersRes = await read("/api/v1/organisation/members", headers);
  if (membersRes.ok) {
    const members = membersRes.json as (Member & { membershipId: string; policyRoles: string[] })[];
    // The directory maps the organisation's people (actor ids) to their names, for display only.
    for (const m of members) directory[m.actorId] = m.displayName;
  }
  const value = { at: Date.now(), me, directory };
  cache.set(token, value);
  if (cache.size > 2000) {
    const now = Date.now();
    for (const [k, v] of cache) if (now - v.at > 60_000) cache.delete(k);
  }
  return value;
}

/**
 * Resolves a product session: the account and its memberships from the identity API, then, when an
 * organisation is chosen, a five-minute access token for that membership. Stages other than "ready"
 * carry no token; the workspace refuses them and sends the person to finish signing in.
 */
export async function resolveProductSession(sessionToken: string, membershipId?: string): Promise<ResolvedSession | null> {
  if (!productEnabled() || !sessionToken) return null;
  let me: Me;
  try {
    me = await identity<Me>("/session", { session: sessionToken });
  } catch (e) {
    // Only a refusal ends the session. An API that is slow or away says nothing about it.
    if (e instanceof IdentityError && e.status >= 500) throw e;
    return null;
  }
  const base: ProductInfo = {
    userId: me.userId,
    email: me.email,
    platformAdmin: me.platformAdmin,
    mfaEnabled: me.mfaEnabled,
    stage: "ready",
    memberships: me.memberships ?? [],
    allowedActions: [],
  };
  const info = (stage: ProductInfo["stage"], extra: Partial<ProductInfo> = {}) => ({
    token: "",
    info: {
      authenticated: true,
      name: me.displayName,
      title: me.email,
      demo: false,
      directory: {},
      harness: false,
      product: { ...base, ...extra, stage },
    },
  });
  if (!me.mfaSatisfied) return info("mfa");
  if (me.mfaRequired && !me.mfaEnabled) return info("enrol");
  const active = base.memberships.filter((m) => m.status === "ACTIVE");
  const current = active.find((m) => m.membershipId === membershipId) ?? (active.length === 1 ? active[0] : undefined);
  if (!current) return info("select");
  try {
    const token = await accessToken(sessionToken, current.membershipId);
    const org = await organisationView(token);
    return {
      token,
      info: {
        authenticated: true,
        name: me.displayName,
        title: roleLabel(current.productRole),
        role: roleLabel(current.productRole),
        tenant: current.organisationName,
        actorId: org.me.actorId,
        demo: false,
        directory: org.directory,
        harness: false,
        product: { ...base, stage: "ready", current, allowedActions: org.me.allowedActions },
      },
    };
  } catch (e) {
    if (e instanceof IdentityError && e.status >= 500) throw e;
    // BUG-06: a role with privileged permissions needs an authenticator. A role granted after
    // sign-in is found when the access token is minted: send the person to enrolment.
    if (e instanceof IdentityError && e.code === "MFA_ENROLMENT_REQUIRED") return info("enrol");
    return info("select");
  }
}
