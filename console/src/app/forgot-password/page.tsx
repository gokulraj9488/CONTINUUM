import { redirect } from "next/navigation";
import { ForgotPassword } from "@/components/product/auth-forms";
import { productEnabled } from "@/lib/server/identity";

export const dynamic = "force-dynamic";

export default function Page() {
  if (!productEnabled()) redirect("/");
  return <ForgotPassword />;
}
