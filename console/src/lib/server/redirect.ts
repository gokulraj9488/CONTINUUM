import { NextResponse } from "next/server";

/**
 * A redirect that stays on whatever public origin the visitor used. Behind a TLS proxy the request URL the
 * server sees carries the internal host and port, so a redirect built with `new URL(path, request.url)` sends
 * the visitor to an address that does not exist (found by the AP-4 hardened-stack run: the demo exit led to
 * https://localhost:3100/). A relative Location is resolved by the browser against the address it actually used.
 * Only same-origin paths are accepted.
 */
export function redirectTo(path: string, status: 301 | 302 | 303 | 307 | 308 = 307): NextResponse {
  if (!path.startsWith("/") || path.startsWith("//")) throw new Error("redirectTo accepts same-origin paths only");
  return new NextResponse(null, { status, headers: { Location: path } });
}
