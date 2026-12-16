import { NextRequest, NextResponse } from "next/server";
import {
  COOKIE,
  accessCodeMatches,
  accessCodeRequired,
  apiBase,
  gatewayHeaders,
  sessionSecret,
  encodeCookie,
  loadPersonaFile,
  demoEnabled,
  resolveSession,
  type FilePersona,
  type ResolvedSession,
} from "@/lib/server/session";
import { IdentityError, identityProblem } from "@/lib/server/identity";
import { failureBody, upstreamFailure } from "@/lib/server/upstream";
import { cookieSecure } from "@/lib/server/cookie-security";

export const dynamic = "force-dynamic";

const PROBE_TIMEOUT_MS = 10_000;

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/** The people the demo sign-in offers (never their tokens). */
function publicPersonas(): Omit<FilePersona, "token">[] {
  return (loadPersonaFile()?.personas ?? []).map(({ token: _token, ...rest }) => rest);
}

export async function GET(request: NextRequest) {
  let s: ResolvedSession | null;
  try {
    s = await resolveSession(request.cookies.get(COOKIE)?.value);
  } catch (e) {
    if (e instanceof IdentityError) return identityProblem(e);
    throw e;
  }
  if (!s) {
    return NextResponse.json({ authenticated: false, demo: demoEnabled(), accessCodeRequired: accessCodeRequired(), personas: publicPersonas() });
  }
  return NextResponse.json(s.info);
}

export async function POST(request: NextRequest) {
  if (request.headers.get("x-continuum-console") !== "1") {
    return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
  }
  const body = (await request.json().catch(() => ({}))) as { persona?: string; token?: string; accessCode?: string };
  let cookie: string;
  if (body.persona) {
    if (!demoEnabled() || !loadPersonaFile()?.personas.some((p) => p.key === body.persona)) {
      return problem(400, "UNKNOWN_PERSONA", "That demo identity does not exist");
    }
    if (accessCodeRequired()) {
      if (!sessionSecret()) {
        return problem(503, "SESSION_SECRET_MISSING", "The demo sign-in is closed: the console has no session secret");
      }
      if (!accessCodeMatches(body.accessCode)) {
        return problem(401, "ACCESS_CODE_REJECTED", "The access code is not correct");
      }
    }
    cookie = encodeCookie({ p: body.persona });
  } else if (body.token && body.token.split(".").length === 3) {
    // The token is checked against the backend before it is accepted.
    const startedAt = Date.now();
    try {
      const probe = await fetch(`${apiBase()}/api/v1/investigations?limit=1`, {
        headers: { ...gatewayHeaders(), Authorization: `Bearer ${body.token}` },
        signal: AbortSignal.timeout(PROBE_TIMEOUT_MS),
      });
      if (probe.status === 401) {
        return problem(401, "TOKEN_REJECTED", "The backend did not accept this token");
      }
    } catch (e) {
      const f = upstreamFailure(e, { method: "GET", path: "/api/v1/investigations", timeoutMs: PROBE_TIMEOUT_MS, startedAt });
      return NextResponse.json(failureBody(f), { status: f.status });
    }
    cookie = encodeCookie({ t: body.token });
  } else {
    return problem(400, "SIGN_IN_INPUT_REQUIRED", "Choose a person or paste a bearer token");
  }
  const res = NextResponse.json({ authenticated: true });
  res.cookies.set(COOKIE, cookie, {
    httpOnly: true,
    sameSite: "strict",
    path: "/",
    secure: cookieSecure(request),
    maxAge: 60 * 60 * 6,
  });
  return res;
}

export async function DELETE(request: NextRequest) {
  if (request.headers.get("x-continuum-console") !== "1") {
    return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
  }
  const res = NextResponse.json({ authenticated: false });
  res.cookies.set(COOKIE, "", { httpOnly: true, sameSite: "strict", path: "/", maxAge: 0 });
  return res;
}
