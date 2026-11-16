import { accessCodeRequired, demoEnabled, loadPersonaFile } from "@/lib/server/session";
import { LoginForm } from "./login-form";

export const dynamic = "force-dynamic";

export default async function LoginPage({ searchParams }: { searchParams: Promise<{ expired?: string }> }) {
  const { expired } = await searchParams;
  const file = demoEnabled() ? loadPersonaFile() : null;
  const personas = (file?.personas ?? []).map(({ token: _token, ...rest }) => rest);
  return <LoginForm personas={personas} expired={expired === "1"} accessCode={accessCodeRequired()} />;
}
