/**
 * Which navigation entries a person's role cannot open. This only avoids sending someone to a page
 * that will refuse them; it grants nothing and hides nothing the API would allow. The API remains the
 * only authority. Where the answer is unknown, the entry stays reachable.
 */
export type NavNeeds = { action: string; roles: string[]; who: string };

export type AccessContext = {
  /** A product session knows the actions its roles allow. */
  productAllowedActions?: string[] | null;
  /** A demonstration persona is described by the role keys it holds, e.g. "analyst + approver". */
  sandboxRole?: string | null;
};

export function roleKeys(role: string | null | undefined): string[] {
  return (role ?? "").split(/[^a-z_]+/).filter(Boolean);
}

export function isUnavailable(needs: NavNeeds | undefined, ctx: AccessContext): boolean {
  if (!needs) return false;
  if (ctx.productAllowedActions) return !ctx.productAllowedActions.includes(needs.action);
  const roles = roleKeys(ctx.sandboxRole);
  if (roles.length > 0) return !roles.some((r) => needs.roles.includes(r));
  return false;
}
