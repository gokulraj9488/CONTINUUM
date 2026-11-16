"use client";

import Link from "next/link";
import { AlertTriangle } from "lucide-react";
import { useApi } from "@/lib/hooks";
import type { AiBudgetView } from "@/lib/types";

/** The tenant's AI budget notice: amber when nearly used, red when used up (P5-AC-07). */
export function BudgetNotice() {
  const b = useApi<AiBudgetView>("/ai/budget");
  if (!b.data || !b.data.notice) return null;
  const red = b.data.state === "EXHAUSTED";
  return (
    <div
      role="status"
      data-testid="budget-notice"
      data-state={b.data.state}
      className={`mb-6 flex items-center gap-2 rounded-lg border px-4 py-2.5 text-sm ${red ? "border-red-200 bg-red-50 text-red-900" : "border-amber-200 bg-amber-50 text-amber-900"}`}
    >
      <AlertTriangle className="h-4 w-4" />
      <span className="font-medium">{b.data.notice}.</span>
      <span>
        {b.data.tokensUsed.toLocaleString()} of {b.data.tokenCap.toLocaleString()} tokens this month. Findings and investigations are unaffected.
      </span>
      <Link href="/ai-settings" className="ml-auto text-xs font-medium underline">
        AI settings
      </Link>
    </div>
  );
}
