import type { ReactNode } from "react";
import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { SessionProvider } from "@/components/session";
import { Shell } from "@/components/shell";
import { COOKIE, resolveSession } from "@/lib/server/session";

export const dynamic = "force-dynamic";

export default async function AppLayout({ children }: { children: ReactNode }) {
  const jar = await cookies();
  const session = await resolveSession(jar.get(COOKIE)?.value);
  if (!session) redirect("/login");
  const stage = session.info.product?.stage;
  if (stage === "mfa" || stage === "enrol") redirect("/login/mfa");
  if (stage === "select") redirect("/select");
  return (
    <SessionProvider value={session.info}>
      <Shell>{children}</Shell>
    </SessionProvider>
  );
}
