"use client";

import { ApprovalCard } from "@/components/approval-card";
import { Card, EmptyState, ErrorPanel, Loading, PageHeader } from "@/components/ui";
import { useLoader } from "@/lib/hooks";
import { isPending, loadWork } from "@/lib/workqueue";

export default function ApprovalsPage() {
  const work = useLoader("work", (signal) => loadWork(signal));
  const all = work.data?.approvals ?? [];
  const pending = all.filter(isPending);
  const decided = all.filter((a) => !isPending(a));

  return (
    <div>
      <PageHeader
        title="Approvals"
        subtitle="High-impact actions and risk acceptances wait here for someone other than the requester. The system enforces who may decide."
      />
      {work.error ? (
        <Card>
          <ErrorPanel error={work.error} onRetry={work.reload} />
        </Card>
      ) : !work.data ? (
        <Card>
          <Loading rows={4} />
        </Card>
      ) : (
        <div className="space-y-8">
          <section>
            <h2 className="mb-3 text-sm font-semibold text-slate-900">Waiting for a decision ({pending.length})</h2>
            {pending.length === 0 ? (
              <Card>
                <EmptyState title="No approvals are waiting">When a high-impact action or a risk acceptance needs a decision it appears here.</EmptyState>
              </Card>
            ) : (
              <div className="space-y-4" data-testid="pending-approvals">
                {pending.map((a) => (
                  <ApprovalCard key={a.requestId} approval={a} onDecided={work.reload} />
                ))}
              </div>
            )}
          </section>
          <section>
            <h2 className="mb-3 text-sm font-semibold text-slate-900">Decided, in open investigations ({decided.length})</h2>
            {decided.length === 0 ? (
              <Card>
                <EmptyState title="Nothing decided yet" />
              </Card>
            ) : (
              <div className="space-y-4" data-testid="decided-approvals">
                {decided.map((a) => (
                  <ApprovalCard key={a.requestId} approval={a} onDecided={work.reload} />
                ))}
              </div>
            )}
          </section>
        </div>
      )}
    </div>
  );
}
