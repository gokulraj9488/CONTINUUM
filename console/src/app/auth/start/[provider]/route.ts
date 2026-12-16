import { redirectTo } from "@/lib/server/redirect";
import { NextRequest, NextResponse } from "next/server";
import { IdentityError, identity, productEnabled } from "@/lib/server/identity";
import { cookieSecure } from "@/lib/server/cookie-security";

export const dynamic = "force-dynamic";

/** The console's public address (the redirect registered with each identity provider). */
function publicBase(request: NextRequest): string {
  return (process.env.CONSOLE_PUBLIC_BASE_URL ?? request.nextUrl.origin).replace(/\/+$/, "");
}

/**
 * Begins single sign-on: the API creates a single-use state, nonce and PKCE verifier (kept on the
 * server) and returns the provider's authorisation address. The state is also kept in a short-lived
 * httpOnly cookie, so the callback is accepted only in the browser that started it.
 */
export async function GET(request: NextRequest, ctx: { params: Promise<{ provider: string }> }) {
  if (!productEnabled()) return redirectTo("/");
  const { provider } = await ctx.params;
  if (!/^[a-z][a-z0-9-]{1,30}$/.test(provider)) return NextResponse.redirect(new URL("/login?sso=invalid", request.url));
  try {
    const r = await identity<{ authorizationUrl: string; state: string }>(`/oidc/${provider}/start`, {
      body: { redirectUri: `${publicBase(request)}/auth/callback/${provider}` },
    });
    const res = NextResponse.redirect(r.authorizationUrl);
    res.cookies.set("ct_oidc", r.state, {
      httpOnly: true,
      sameSite: "lax",
      path: "/auth/callback",
      secure: cookieSecure(request),
      maxAge: 600,
    });
    return res;
  } catch (e) {
    const code = e instanceof IdentityError ? e.code : "SSO_UNAVAILABLE";
    return redirectTo(`/login?sso=${encodeURIComponent(code)}`);
  }
}
