import Link from "next/link";
import { accessCodeRequired, demoEnabled, loadPersonaFile } from "@/lib/server/session";
import { publicDemoEnabled } from "@/lib/server/sandbox";
import { LoginForm } from "./login-form";
import { productEnabled } from "@/lib/server/identity";
import { ProductLogin } from "@/components/product/auth-forms";

export const dynamic = "force-dynamic";

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ expired?: string; sso?: string }> }) {
  const { expired, sso } = await searchParams;
  if (productEnabled()) {
    return <ProductLogin ssoError={sso} selfSignup={process.env.CONSOLE_SELF_SIGNUP === "on"} />;
  }
  const file = demoEnabled() ? loadPersonaFile() : null;
  const personas = (file?.personas ?? []).map(({ token: _token, ...rest }) => rest);
  return (
    <>
      <LoginForm personas={personas} expired={expired === "1"} accessCode={accessCodeRequired()} />
      {publicDemoEnabled() && (
        <p className="pb-10 text-center text-sm text-slate-600">
          New to CONTINUUM?{" "}
          <Link href="/demo" className="font-medium text-indigo-700 underline-offset-2 hover:underline" data-testid="login-explore-demo">
            Explore the interactive demo
          </Link>{" "}
          with a fictional organisation, no account needed.
        </p>
      )}
    </>
  );
}
