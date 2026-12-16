import { NextRequest, NextResponse } from "next/server";
import { COOKIE, decodeCookie, encodeCookie } from "@/lib/server/session";
import { sandboxSession } from "@/lib/server/sandbox";
import { cookieSecure } from "@/lib/server/cookie-security";

export const dynamic = "force-dynamic";

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/**
 * Switches to another predefined person of the visitor's own sandbox. Only the sandbox's personas
 * exist; each has exactly the roles shown, enforced by the API. This is how a visitor plays the
 * approver, the IAM administrator or the auditor, never a way to gain anything a persona lacks.
 */
export async function POST(request: NextRequest) {
  if (request.headers.get("x-continuum-console") !== "1") {
    return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
  }
  const c = decodeCookie(request.cookies.get(COOKIE)?.value);
  if (!c?.s || !c.k) {
    return problem(401, "NOT_IN_DEMO", "Start the demonstration first");
  }
  const body = (await request.json().catch(() => ({}))) as { persona?: string };
  if (!body.persona || !/^[a-z]{2,20}$/.test(body.persona)) {
    return problem(400, "UNKNOWN_PERSONA", "That person is not part of the demonstration");
  }
  const sb = await sandboxSession(c.s, c.k, body.persona);
  if (!sb) {
    return problem(400, "UNKNOWN_PERSONA", "That person is not part of the demonstration, or the demonstration has ended");
  }
  const res = NextResponse.json({ persona: body.persona });
  const maxAge = Math.max(60, Math.floor((Date.parse(sb.expiresAt) - Date.now()) / 1000));
  res.cookies.set(COOKIE, encodeCookie({ s: c.s, k: c.k, p: body.persona }), {
    httpOnly: true,
    sameSite: "strict",
    path: "/",
    secure: cookieSecure(request),
    maxAge,
  });
  return res;
}
