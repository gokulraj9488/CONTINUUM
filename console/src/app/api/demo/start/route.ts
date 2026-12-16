import { NextRequest, NextResponse } from "next/server";
import { COOKIE, accessCodeMatches, accessCodeRequired, encodeCookie } from "@/lib/server/session";
import { SandboxError, allowStart, createSandbox, publicDemoEnabled } from "@/lib/server/sandbox";
import { cookieSecure } from "@/lib/server/cookie-security";

export const dynamic = "force-dynamic";

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/**
 * Starts a self-service demonstration: asks the API for a new sandbox (a fictional organisation of
 * this visitor's own) and signs the visitor in as its security analyst. The sandbox secret is kept
 * in the httpOnly cookie; no token reaches the page.
 */
export async function POST(request: NextRequest) {
  if (!publicDemoEnabled()) {
    return problem(404, "DEMO_DISABLED", "The demonstration is not offered here");
  }
  if (request.headers.get("x-continuum-console") !== "1") {
    return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
  }
  const origin = request.headers.get("origin");
  if (origin && new URL(origin).host !== request.headers.get("host")) {
    return problem(403, "CROSS_ORIGIN", "Cross-origin calls are not accepted");
  }
  // Where an access code is configured (an invited audience only, such as the Render showcase), a
  // sandbox is started only for someone who gives it. Checked before the rate limit counts the attempt.
  if (accessCodeRequired()) {
    const body = (await request.json().catch(() => ({}))) as { accessCode?: unknown };
    if (!accessCodeMatches(body.accessCode)) {
      return problem(403, "ACCESS_CODE_INVALID", "This demonstration needs the access code you were given");
    }
  }
  const address = (request.headers.get("x-forwarded-for") ?? "").split(",")[0].trim() || "local";
  if (!allowStart(address)) {
    return problem(429, "DEMO_RATE_LIMITED", "You have started several demonstrations recently; please continue with your current one or try again later");
  }
  try {
    const s = await createSandbox();
    const res = NextResponse.json({ started: true, organisation: s.organisation, expiresAt: s.expiresAt });
    const maxAge = Math.max(60, Math.floor((Date.parse(s.expiresAt) - Date.now()) / 1000));
    res.cookies.set(COOKIE, encodeCookie({ s: s.sandboxId, k: s.secret, p: "analyst" }), {
      httpOnly: true,
      sameSite: "strict",
      path: "/",
      secure: cookieSecure(request),
      maxAge,
    });
    return res;
  } catch (e) {
    if (e instanceof SandboxError) return problem(e.status, e.code, e.message);
    return problem(500, "DEMO_ERROR", "The demonstration could not be started");
  }
}
