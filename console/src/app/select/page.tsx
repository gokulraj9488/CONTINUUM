import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { OrganisationSelect } from "@/components/product/auth-forms";
import { COOKIE, resolveSession } from "@/lib/server/session";

export const dynamic = "force-dynamic";

export default async function SelectPage() {
  const s = await resolveSession((await cookies()).get(COOKIE)?.value);
  const p = s?.info.product;
  if (!s || !p) redirect("/login");
  if (p.stage === "mfa" || p.stage === "enrol") redirect("/login/mfa");
  return <OrganisationSelect memberships={p.memberships} platformAdmin={p.platformAdmin} name={s.info.name} />;
}
