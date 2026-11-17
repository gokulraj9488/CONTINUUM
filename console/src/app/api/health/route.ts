import { NextResponse } from "next/server";

export const dynamic = "force-dynamic";

/** Liveness of the console and the exact revision it was built from (deployment verification). */
export function GET() {
  return NextResponse.json(
    { status: "ok", revision: process.env.CONTINUUM_REVISION ?? "local" },
    { headers: { "Cache-Control": "no-store" } },
  );
}
