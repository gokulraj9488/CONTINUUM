import { NextRequest, NextResponse } from "next/server";
import { isAllowed } from "@/lib/proxy-policy";
import { COOKIE, apiBase, resolveSession } from "@/lib/server/session";

export const dynamic = "force-dynamic";

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/**
 * A thin, allow-listed pass-through to the CONTINUUM REST API. It adds the caller's bearer token
 * (which never reaches the browser) and returns the backend's answer, status and body unchanged, so
 * a refusal by the backend (401, 403, 404, 409, 422) is shown to the person exactly as given. It
 * contains no business logic and decides nothing about who may do what.
 */
async function forward(request: NextRequest, ctx: { params: Promise<{ path: string[] }> }) {
  const { path } = await ctx.params;
  const apiPath = "/" + path.join("/");
  const method = request.method.toUpperCase();

  if (!isAllowed(method, apiPath)) {
    return problem(404, "PROXY_PATH_NOT_ALLOWED", "The console does not forward this request");
  }
  if (method !== "GET") {
    // Same-site cookie plus a custom header: a cross-site page cannot make this call.
    if (request.headers.get("x-continuum-console") !== "1") {
      return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
    }
    const origin = request.headers.get("origin");
    if (origin && new URL(origin).host !== request.headers.get("host")) {
      return problem(403, "CROSS_ORIGIN", "Cross-origin calls are not accepted");
    }
  }
  const session = await resolveSession(request.cookies.get(COOKIE)?.value);
  if (!session || !session.token) {
    return problem(401, "NOT_SIGNED_IN", "Sign in to continue");
  }

  const url = `${apiBase()}${apiPath}${request.nextUrl.search}`;
  const init: RequestInit = {
    method,
    headers: {
      Authorization: `Bearer ${session.token}`,
      Accept: "application/json",
      ...(method === "POST" || method === "PUT" ? { "Content-Type": "application/json" } : {}),
    },
    body: method === "POST" || method === "PUT" ? await request.text() : undefined,
    signal: AbortSignal.timeout(30_000),
    cache: "no-store",
  };
  try {
    const upstream = await fetch(url, init);
    // A 204, 205 or 304 answer has no body; the Response constructor refuses one, even an empty one.
    const empty = upstream.status === 204 || upstream.status === 205 || upstream.status === 304;
    const text = empty ? null : await upstream.text();
    return new NextResponse(text, {
      status: upstream.status,
      headers: {
        "Content-Type": upstream.headers.get("content-type") ?? "application/json",
        "Cache-Control": "no-store",
      },
    });
  } catch {
    return problem(502, "BACKEND_UNAVAILABLE", "The CONTINUUM API cannot be reached");
  }
}

export const GET = forward;
export const POST = forward;
export const PUT = forward;
