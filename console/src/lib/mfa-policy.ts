/**
 * Which product roles require an authenticator (BUG-06). The API decides, from the organisation's
 * own policy: anyone who can approve, accept risk, record an assurance review or administer members,
 * policy, integrations, credentials, AI settings, retention or erasure must use a second factor,
 * and so must every platform administrator. This list only tells people before they find out. The
 * three built-in roles below hold such permissions; a custom role may too, which the API checks.
 */
export const ROLES_NEEDING_AUTHENTICATOR: ReadonlySet<string> = new Set(["ORGANISATION_OWNER", "ORGANISATION_ADMIN", "GRC_MANAGER", "INVESTIGATOR", "AUDITOR"]);

export function needsAuthenticator(role: string): boolean {
  return ROLES_NEEDING_AUTHENTICATOR.has(role);
}
