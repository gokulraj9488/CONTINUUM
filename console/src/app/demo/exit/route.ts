import { redirectTo } from "@/lib/server/redirect";
import { NextRequest, NextResponse } from "next/server";
import { COOKIE } from "@/lib/server/session";

export const dynamic = "force-dynamic";

/**
 * Leaves the demonstration in one navigation: the session cookie is cleared and the visitor lands on
 * the product introduction. (Clearing first and navigating afterwards would let a page's background
 * refresh see the ended session and send the visitor to the sign-in page instead.)
 */
export async function GET(request: NextRequest) {
  const res = redirectTo("/", 303);
  res.cookies.set(COOKIE, "", { httpOnly: true, sameSite: "strict", path: "/", maxAge: 0 });
  return res;
}
