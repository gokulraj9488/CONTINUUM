import { redirect } from "next/navigation";
import { VerifyEmail } from "@/components/product/auth-forms";
import { productEnabled } from "@/lib/server/identity";

export const dynamic = "force-dynamic";

export default async function Page({ searchParams }: { searchParams: Promise<{ token?: string }> }) {
  if (!productEnabled()) redirect("/");
  const { token } = await searchParams;
  if (!token) redirect("/login");
  return <VerifyEmail token={token} />;
}
