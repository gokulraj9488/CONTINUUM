import { NextResponse } from "next/server";
import { apiBase, gatewayHeaders } from "@/lib/server/session";

export const dynamic = "force-dynamic";

/**
 * Safe wake-up probe for the product API. The browser polls this GET endpoint while a Render Free
 * instance starts; credentials are never sent and no identity or business state is changed.
 */
export async function GET() {
  try {
    const response = await fetch(`${apiBase()}/actuator/health/readiness`, {
      method: "GET",
      headers: { Accept: "application/json", ...gatewayHeaders() },
      cache: "no-store",
      signal: AbortSignal.timeout(8_000),
    });
    const body = (await response.json().catch(() => ({}))) as { status?: string };
    if (response.ok && body.status === "UP") {
      return NextResponse.json({ status: "ready" }, { headers: { "Cache-Control": "no-store" } });
    }
  } catch {
    // A sleeping or starting backend is expected to be temporarily unreachable.
  }

  return NextResponse.json(
    { status: "starting" },
    { status: 503, headers: { "Cache-Control": "no-store", "Retry-After": "5" } },
  );
}
