"use client";

import { useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { NewInvestigationDialog } from "@/components/investigation/forms";
import { Person } from "@/components/session";
import { Button, Card, EmptyState, ErrorPanel, Loading, PageHeader, PriorityBadge, Select, StateBadge, Table, td, th } from "@/components/ui";
import { label } from "@/lib/format";
import { useApi } from "@/lib/hooks";
import type { Summary } from "@/lib/types";

const STATES = ["PROPOSED", "OPEN", "INVESTIGATING", "AWAITING_APPROVAL", "AWAITING_ACTION", "ACTION_CLAIMED", "AWAITING_VERIFICATION", "VERIFIED", "CLOSED"];

export default function InvestigationsPage() {
  const router = useRouter();
  const [state, setState] = useState("");
  const [creating, setCreating] = useState(false);
  const list = useApi<Summary[]>(`/investigations?limit=200${state ? `&state=${state}` : ""}`);

  return (
    <div>
      <PageHeader
        title="Investigations"
        subtitle="Every investigation, with its owner and where it is in the lifecycle."
        actions={
          <div className="flex items-center gap-2">
            <Button data-testid="new-investigation" onClick={() => setCreating(true)}>
              New investigation
            </Button>
            <Link href="/investigations/templates" data-testid="templates-link" className="rounded-lg px-3 py-2 text-sm font-medium text-indigo-700 ring-1 ring-indigo-200 hover:bg-indigo-50">
              Templates
            </Link>
            <Select aria-label="Filter by state" data-testid="state-filter" value={state} onChange={(e) => setState(e.target.value)} className="w-56">
              <option value="">All states</option>
              {STATES.map((s) => (
                <option key={s} value={s}>
                  {label(s)}
                </option>
              ))}
            </Select>
          </div>
        }
      />
      <Card>
        {list.error ? (
          <ErrorPanel error={list.error} onRetry={list.reload} />
        ) : !list.data ? (
          <Loading rows={4} />
        ) : list.data.length === 0 ? (
          <EmptyState title={state ? "No investigations in this state" : "There are no investigations yet"}>
            {state ? "Choose another state to see more." : "Open one from the finding queue, or with New investigation."}
          </EmptyState>
        ) : (
          <Table testId="investigations-table">
            <thead>
              <tr>
                <th className={th}>Investigation</th>
                <th className={th}>Priority</th>
                <th className={th}>State</th>
                <th className={th}>Owner</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((i) => (
                <tr key={i.investigationId} data-testid={`investigation-row-${i.investigationId}`}>
                  <td className={td}>
                    <Link href={`/investigations/${i.investigationId}`} className="font-medium text-indigo-700 hover:underline">
                      {i.title}
                    </Link>
                  </td>
                  <td className={td}>
                    <PriorityBadge value={i.priority} />
                  </td>
                  <td className={td}>
                    <StateBadge value={i.state} />
                  </td>
                  <td className={td}>
                    <Person id={i.ownerId} />
                  </td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
      </Card>
      {creating && <NewInvestigationDialog open onClose={() => setCreating(false)} onCreated={(id) => router.push(`/investigations/${id}`)} />}
    </div>
  );
}
