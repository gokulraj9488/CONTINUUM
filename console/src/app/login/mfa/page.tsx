import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { MfaStep } from "@/components/product/auth-forms";
import { COOKIE, resolveSession } from "@/lib/server/session";

export const dynamic = "force-dynamic";

export default async function MfaPage() {
  const s = await resolveSession((await cookies()).get(COOKIE)?.value);
  const stage = s?.info.product?.stage;
  if (!s || !stage) redirect("/login");
  if (stage === "mfa" || stage === "enrol") return <MfaStep stage={stage} />;
  // A signed-in person without an authenticator may add one at any time.
  if (!s.info.product?.mfaEnabled) return <MfaStep stage="enrol" />;
  redirect("/select");
}
