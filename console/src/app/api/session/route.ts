import { NextRequest, NextResponse } from "next/server";
import {
  COOKIE,
  accessCodeMatches,
  accessCodeRequired,
  apiBase,
  sessionSecret,
  encodeCookie,
  loadPersonaFile,
  demoEnabled,
  resolveSession,
  type FilePersona,
} from "@/lib/server/session";

export const dynamic = "force-dynamic";

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/** The people the demo sign-in offers (never their tokens). */
function publicPersonas(): Omit<FilePersona, "token">[] {
  return (loadPersonaFile()?.personas ?? []).map(({ token: _token, ...rest }) => rest);
}

export async function GET(request: NextRequest) {
  const s = await resolveSession(request.cookies.get(COOKIE)?.value);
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
    try {
      const probe = await fetch(`${apiBase()}/api/v1/investigations?limit=1`, {
        headers: { Authorization: `Bearer ${body.token}` },
        signal: AbortSignal.timeout(10_000),
      });
      if (probe.status === 401) {
        return problem(401, "TOKEN_REJECTED", "The backend did not accept this token");
      }
    } catch {
      return problem(502, "BACKEND_UNAVAILABLE", "The CONTINUUM API cannot be reached");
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
    secure: request.nextUrl.protocol === "https:",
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
