import { label } from "@/lib/format";
import type { Enrichment, ResolvedAlias, Statement } from "@/lib/types";

/** Why an AI narrative cannot be used as the starting point of a closing summary, or null if it can. */
export function draftRefusal(e: Enrichment): string | null {
  const claims = e.content.statements.filter((s) => s.kind === "CLAIM" && s.citations.length > 0);
  if (claims.length === 0) {
    return "This draft contains no supported statement (only hypotheses), so it cannot be used as a closing summary.";
  }
  return null;
}

function cited(s: Statement, resolved: Record<string, ResolvedAlias>): string {
  if (s.citations.length === 0) return "";
  const refs = s.citations.map((a) => {
    const r = resolved[a];
    return r ? `${label(r.type)} ${r.id.slice(0, 8)}` : a;
  });
  return ` (cites ${refs.join(", ")})`;
}

/**
 * The text copied into the close dialog when a person chooses "Use as draft". Every statement keeps
 * its kind ("Supported" for a cited claim, "Hypothesis, not established" otherwise) and its
 * citations, and a header names the AI provenance, so that an AI hypothesis cannot silently become a
 * factual closing summary. The person edits the text and submits it as themselves. Returns null when
 * the draft must not be used (see {@link draftRefusal}).
 */
export function draftFromNarrative(e: Enrichment): string | null {
  if (draftRefusal(e)) return null;
  const byId = new Map(e.content.statements.map((s) => [s.id, s]));
  const header =
    `[AI-generated draft, advisory: ${e.provenance.provider}/${e.provenance.model}, ` +
    `enrichment ${e.enrichmentId.slice(0, 8)}. Check every statement; remove or confirm each hypothesis before submitting.]`;
  const sections = (e.content.sections ?? []).map((sec) => {
    const lines = sec.statementIds
      .map((id) => byId.get(id))
      .filter((s): s is Statement => !!s)
      .map((s) => {
        const kind = s.kind === "CLAIM" ? "Supported" : "Hypothesis, not established";
        return `- [${kind}] ${s.text}${cited(s, e.content.resolved)}`;
      });
    return `${label(sec.heading)}:\n${lines.join("\n")}`;
  });
  return [header, ...sections].join("\n\n");
}
