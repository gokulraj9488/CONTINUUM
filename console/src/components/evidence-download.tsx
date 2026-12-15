"use client";

import { Download } from "lucide-react";
import { Button } from "@/components/ui";
import { useMutation } from "@/lib/hooks";
import { downloadEvidenceContent } from "@/lib/evidence-content";

/**
 * Downloads evidence that CONTINUUM keeps. The bytes are released only after the backend has
 * re-verified them against their recorded SHA-256; the read is audited. A refusal (no right to the
 * content, altered, erased) is shown as an error, never hidden.
 */
export function EvidenceDownload({ evidenceId, small = true }: { evidenceId: string; small?: boolean }) {
  const m = useMutation();
  return (
    <Button
      type="button"
      small={small}
      busy={m.busy}
      data-testid="evidence-download"
      onClick={() => void m.run(() => downloadEvidenceContent(evidenceId), "Content re-verified against its fingerprint and downloaded")}
    >
      <Download className="h-3.5 w-3.5" /> Download
    </Button>
  );
}
