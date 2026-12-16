/**
 * Whether a cookie set for this request must carry the Secure attribute. Behind a TLS-terminating proxy (Render,
 * Caddy) the server may see plain HTTP, so three signals are accepted and any one of them turns Secure on: the
 * request's own protocol, the proxy's X-Forwarded-Proto, and a CONSOLE_PUBLIC_BASE_URL that starts with https://.
 * A hosted deployment sets CONSOLE_PUBLIC_BASE_URL, so the session cookie can never be issued without Secure there,
 * whatever the proxy forwards. Plain HTTP on a developer machine (no signal) still works.
 */
export function cookieSecure(request: { nextUrl: { protocol: string }; headers: { get(name: string): string | null } }): boolean {
  if (request.nextUrl.protocol === "https:") return true;
  const forwarded = request.headers.get("x-forwarded-proto");
  if (forwarded && forwarded.split(",")[0].trim().toLowerCase() === "https") return true;
  return (process.env.CONSOLE_PUBLIC_BASE_URL ?? "").trim().toLowerCase().startsWith("https://");
}
