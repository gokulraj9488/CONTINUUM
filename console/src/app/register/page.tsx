import { redirect } from "next/navigation";
import { Register } from "@/components/product/auth-forms";
import { productEnabled } from "@/lib/server/identity";

export const dynamic = "force-dynamic";

export default function Page() {
  if (!productEnabled() || process.env.CONSOLE_SELF_SIGNUP !== "on") redirect("/login");
  return <Register />;
}
