import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { InvitationAccept } from "@/components/product/auth-forms";
import { productEnabled } from "@/lib/server/identity";
import { COOKIE, resolveSession } from "@/lib/server/session";

export const dynamic = "force-dynamic";

export default async function InvitePage({ searchParams }: { searchParams: Promise<{ token?: string }> }) {
  if (!productEnabled()) redirect("/");
  const { token } = await searchParams;
  if (!token) redirect("/login");
  const s = await resolveSession((await cookies()).get(COOKIE)?.value);
  const ready = !!s?.info.product && s.info.product.stage !== "mfa" && s.info.product.stage !== "enrol";
  return <InvitationAccept token={token} signedIn={ready} />;
}
