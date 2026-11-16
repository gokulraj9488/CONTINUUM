export function fmtDateTime(iso?: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString(undefined, {
    year: "numeric",
    month: "short",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    timeZoneName: "short",
  });
}

export function fmtDate(iso?: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  return Number.isNaN(d.getTime())
    ? iso
    : d.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "2-digit" });
}

export function shortId(id?: string | null): string {
  return id ? id.slice(0, 8) : "—";
}

/** RESOLVED_VERIFIED becomes "Resolved verified". */
export function label(code?: string | null): string {
  if (!code) return "—";
  const s = code.replace(/([a-z])([A-Z])/g, "$1 $2").replace(/_/g, " ").toLowerCase();
  return s.charAt(0).toUpperCase() + s.slice(1);
}

/** The investigation states in the order of the lifecycle, for the progress bar. */
export const STATE_ORDER = [
  "OPEN",
  "INVESTIGATING",
  "AWAITING_APPROVAL",
  "AWAITING_ACTION",
  "ACTION_CLAIMED",
  "AWAITING_VERIFICATION",
  "VERIFIED",
  "CLOSED",
] as const;

/** A datetime-local value (no zone) to an ISO instant, interpreting it in the browser's zone. */
export function localToIso(local: string): string {
  return new Date(local).toISOString();
}

export function isUuid(s: string): boolean {
  return /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/.test(s);
}
