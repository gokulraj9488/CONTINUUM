import { NextRequest, NextResponse } from "next/server";
import { COOKIE, encodeCookie } from "@/lib/server/session";
import { IdentityError, identity, productEnabled } from "@/lib/server/identity";

export const dynamic = "force-dynamic";

/** Completes single sign-on: the API exchanges the code, verifies the ID token and opens a session. */
export async function GET(request: NextRequest, ctx: { params: Promise<{ provider: string }> }) {
  if (!productEnabled()) return NextResponse.redirect(new URL("/", request.url));
  const { provider } = await ctx.params;
  const code = request.nextUrl.searchParams.get("code");
  const state = request.nextUrl.searchParams.get("state");
  const expected = request.cookies.get("ct_oidc")?.value;
  const fail = (reason: string) => {
    const res = NextResponse.redirect(new URL(`/login?sso=${encodeURIComponent(reason)}`, request.url));
    res.cookies.set("ct_oidc", "", { path: "/auth/callback", maxAge: 0 });
    return res;
  };
  if (!/^[a-z][a-z0-9-]{1,30}$/.test(provider) || !code || !state) return fail("SSO_CANCELLED");
  if (!expected || expected !== state) return fail("OIDC_STATE_INVALID");
  try {
    const r = await identity<{ sessionToken: string; mfaRequired: boolean }>(`/oidc/${provider}/callback`, {
      body: { code, state },
      agent: request.headers.get("user-agent") ?? undefined,
    });
    const res = NextResponse.redirect(new URL(r.mfaRequired ? "/login/mfa" : "/select", request.url));
    res.cookies.set(COOKIE, encodeCookie({ u: r.sessionToken }), {
      httpOnly: true,
      sameSite: "lax",
      path: "/",
      secure: request.nextUrl.protocol === "https:",
      maxAge: 12 * 60 * 60,
    });
    res.cookies.set("ct_oidc", "", { path: "/auth/callback", maxAge: 0 });
    return res;
  } catch (e) {
    return fail(e instanceof IdentityError ? e.code : "SSO_FAILED");
  }
}
