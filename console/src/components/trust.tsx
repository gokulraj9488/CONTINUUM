"use client";

import { useState } from "react";
import { BadgeCheck, ShieldAlert, ShieldQuestion } from "lucide-react";
import { api } from "@/lib/api";
import { Badge, Button } from "@/components/ui";

export type Verification = {
  recordType: string;
  recordId: string;
  status: "VALID" | "PENDING" | "TAMPERED" | "ERASED_AFTER_SIGNING" | "SIGNATURE_INVALID" | "KEY_COMPROMISED" | "RECORD_MISSING" | "NOT_SIGNABLE";
  kid?: string;
  keyStatus?: string;
  signedAt?: string;
  digest?: string;
  digestMatches: boolean;
  signatureValid: boolean;
  explanation: string;
  meaning: string;
};

const TONE: Record<Verification["status"], "green" | "amber" | "red" | "slate"> = {
  VALID: "green",
  PENDING: "slate",
  TAMPERED: "red",
  ERASED_AFTER_SIGNING: "amber",
  SIGNATURE_INVALID: "red",
  KEY_COMPROMISED: "red",
  RECORD_MISSING: "red",
  NOT_SIGNABLE: "slate",
};

const TEXT: Record<Verification["status"], string> = {
  VALID: "Signature valid",
  PENDING: "Signing pending",
  TAMPERED: "Changed after signing",
  ERASED_AFTER_SIGNING: "Erased after signing",
  SIGNATURE_INVALID: "Signature invalid",
  KEY_COMPROMISED: "Key compromised",
  RECORD_MISSING: "Record missing",
  NOT_SIGNABLE: "Not signed",
};

export function VerificationBadge({ v }: { v: Verification }) {
  const Icon = v.status === "VALID" ? BadgeCheck : v.status === "PENDING" || v.status === "NOT_SIGNABLE" ? ShieldQuestion : ShieldAlert;
  return (
    <Badge tone={TONE[v.status]} icon={Icon} title={`${v.explanation}. ${v.meaning}`} testId="verification-status">
      {TEXT[v.status]}
    </Badge>
  );
}

/** Verifies one record on demand and shows the outcome with its meaning. */
export function VerifyButton({ recordType, recordId }: { recordType: string; recordId: string }) {
  const [v, setV] = useState<Verification | null>(null);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState<string | null>(null);
  // A record is signed shortly after it is written, so a first check can read "Signing pending":
  // keep a way to ask again instead of leaving the user with a dead badge.
  if (v && v.status !== "PENDING") return <VerificationBadge v={v} />;
  return (
    <span className="inline-flex items-center gap-2">
      <Button
        small
        busy={busy}
        data-testid="verify-record"
        onClick={async () => {
          setBusy(true);
          setFailed(null);
          try {
            setV(await api<Verification>("/trust/verify", { method: "POST", body: { recordType, recordId } }));
          } catch (e) {
            setFailed(e instanceof Error ? e.message : "Verification failed");
          } finally {
            setBusy(false);
          }
        }}
      >
        {v ? "Verify again" : "Verify"}
      </Button>
      {v && <VerificationBadge v={v} />}
      {failed && <span className="text-xs text-red-700">{failed}</span>}
    </span>
  );
}

export const SIGNATURE_MEANING =
  "A valid signature shows that a record has not changed since it was signed, and which key signed it. It does not show that the record is correct.";
