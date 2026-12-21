import { NextRequest, NextResponse } from "next/server";
import { COOKIE, decodeCookie, encodeCookie } from "@/lib/server/session";
import { IdentityError, ORGANISATION_CREATE_TIMEOUT_MS, clientAddress, forgetTokens, identity, identityProblem, productEnabled } from "@/lib/server/identity";
import { cookieSecure } from "@/lib/server/cookie-security";

export const dynamic = "force-dynamic";

/**
 * Product sign-in, MFA, sessions, invitations and organisation selection, on behalf of the browser.
 * The session token lives only in the httpOnly cookie (SameSite=Lax, so that the return from a
 * single sign-on provider carries it; state-changing calls also need the console header and the
 * same origin). Every decision is the identity API's; this route only forwards and sets the cookie.
 */

const SESSION_MAX_AGE = 12 * 60 * 60;

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

function guard(request: NextRequest): NextResponse | null {
  if (!productEnabled()) return problem(404, "PRODUCT_DISABLED", "Sign-in is not offered here");
  if (request.method !== "GET") {
    if (request.headers.get("x-continuum-console") !== "1") return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
    const origin = request.headers.get("origin");
    if (origin && new URL(origin).host !== request.headers.get("host")) {
      return problem(403, "CROSS_ORIGIN", "Cross-origin calls are not accepted");
    }
  }
  return null;
}

function withSession(request: NextRequest, res: NextResponse, session: string | null, membership?: string | null) {
  if (session === null) {
    res.cookies.set(COOKIE, "", { httpOnly: true, sameSite: "lax", path: "/", maxAge: 0, secure: cookieSecure(request) });
    return res;
  }
  res.cookies.set(COOKIE, encodeCookie({ u: session, ...(membership ? { m: membership } : {}) }), {
    httpOnly: true,
    sameSite: "lax",
    path: "/",
    secure: cookieSecure(request),
    maxAge: SESSION_MAX_AGE,
  });
  return res;
}

type SessionResponse = { sessionToken: string; mfaRequired: boolean; mfaEnrolmentRequired: boolean };

async function handle(request: NextRequest, ctx: { params: Promise<{ op: string[] }> }) {
  const refused = guard(request);
  if (refused) return refused;
  const { op } = await ctx.params;
  const path = op.join("/");
  const cookie = decodeCookie(request.cookies.get(COOKIE)?.value);
  const session = cookie?.u;
  const body = request.method === "POST" ? ((await request.json().catch(() => ({}))) as Record<string, unknown>) : {};
  const address = clientAddress(request.headers);
  const agent = request.headers.get("user-agent") ?? undefined;
  try {
    switch (`${request.method} ${path}`) {
      case "POST login": {
        const r = await identity<SessionResponse>("/login", { body: { email: body.email, password: body.password }, address, agent, changes: false });
        return withSession(request, NextResponse.json({ mfaRequired: r.mfaRequired, mfaEnrolmentRequired: r.mfaEnrolmentRequired }), r.sessionToken);
      }
      case "POST mfa/verify": {
        const r = await identity<SessionResponse>("/mfa/verify", { session, body: { code: body.code }, address });
        return withSession(request, NextResponse.json({ verified: true }), r.sessionToken, cookie?.m);
      }
      case "POST mfa/enrol":
        return NextResponse.json(await identity("/mfa/enrol", { session, body: {} }));
      case "POST mfa/confirm": {
        const r = await identity<{ sessionToken: string; recoveryCodes: string[] }>("/mfa/confirm", { session, body: { code: body.code } });
        return withSession(request, NextResponse.json({ recoveryCodes: r.recoveryCodes }), r.sessionToken, cookie?.m);
      }
      case "POST mfa/disable":
        await identity("/mfa/disable", { session, body: { password: body.password } });
        return NextResponse.json({ removed: true });
      case "POST logout": {
        if (session) {
          await identity("/logout", { session, body: {} }).catch(() => undefined);
          forgetTokens(session);
        }
        return withSession(request, NextResponse.json({ signedOut: true }), null);
      }
      case "GET session":
        // BUG-02: no session cookie is "not signed in" (401), not a malformed request (400).
        if (!session) return problem(401, "SESSION_INVALID", "You are not signed in");
        return NextResponse.json(await identity("/session", { session }));
      case "POST organisation": {
        const me = await identity<{ memberships: { membershipId: string; status: string }[] }>("/session", { session });
        const chosen = me.memberships.find((m) => m.membershipId === body.membershipId && m.status === "ACTIVE");
        if (!chosen || !session) return problem(404, "NO_SUCH_MEMBERSHIP", "You are not an active member of that organisation");
        return withSession(request, NextResponse.json({ selected: chosen.membershipId }), session, chosen.membershipId);
      }
      case "POST organisations": {
        const r = await identity<{ membershipId: string }>("/organisations", {
          session,
          body: { name: body.name, slug: body.slug },
          timeoutMs: ORGANISATION_CREATE_TIMEOUT_MS,
        });
        return withSession(request, NextResponse.json(r, { status: 201 }), session ?? null, r.membershipId);
      }
      case "POST organisations/archive":
        return NextResponse.json(
          await identity("/organisations/archive", {
            session,
            body: { tenantId: body.tenantId, slug: body.slug, confirmSlug: body.confirmSlug, reason: body.reason },
          }),
        );
      case "POST organisations/restore":
        return NextResponse.json(await identity("/organisations/restore", { session, body: { tenantId: body.tenantId, slug: body.slug } }));
      case "GET sessions":
        if (!session) return problem(401, "SESSION_INVALID", "You are not signed in");
        return NextResponse.json(await identity("/sessions", { session }));
      case "POST sessions/revoke":
        await identity(`/sessions/${encodeURIComponent(String(body.sessionId))}/revoke`, { session, body: {} });
        return NextResponse.json({ revoked: true });
      case "POST password/change":
        await identity("/password/change", { session, body: { currentPassword: body.currentPassword, newPassword: body.newPassword } });
        return NextResponse.json({ changed: true });
      case "POST password/forgot":
        await identity("/password/forgot", { body: { email: body.email } });
        return NextResponse.json({ accepted: true }, { status: 202 });
      case "POST password/reset":
        await identity("/password/reset", { body: { token: body.token, newPassword: body.newPassword } });
        return NextResponse.json({ reset: true });
      case "POST register":
        await identity("/register", { body: { email: body.email, password: body.password, displayName: body.displayName } });
        return NextResponse.json({ accepted: true }, { status: 202 });
      case "POST email/verify":
        await identity("/email/verify", { body: { token: body.token } });
        return NextResponse.json({ verified: true });
      case "POST invitation/preview":
        return NextResponse.json(await identity("/invitations/preview", { body: { token: body.token }, changes: false }));
      case "POST invitation/accept": {
        const r = await identity<{ membershipId: string }>("/invitations/accept", { session, body: { token: body.token } });
        return withSession(request, NextResponse.json(r), session ?? null, r.membershipId);
      }
      case "POST invitation/register": {
        const r = await identity<SessionResponse>("/invitations/register", {
          body: { token: body.token, password: body.password, displayName: body.displayName },
          agent,
        });
        return withSession(request, NextResponse.json({ joined: true }), r.sessionToken);
      }
      case "GET oidc/providers":
        return NextResponse.json(await identity("/oidc/providers"));
      default:
        return problem(404, "NOT_FOUND", "Unknown sign-in operation");
    }
  } catch (e) {
    if (e instanceof IdentityError) return identityProblem(e);
    return problem(500, "SIGN_IN_ERROR", "The request could not be completed");
  }
}

export const GET = handle;
export const POST = handle;
