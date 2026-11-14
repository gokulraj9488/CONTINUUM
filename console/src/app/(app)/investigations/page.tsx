"use client";

import { useState } from "react";
import Link from "next/link";
import { Person } from "@/components/session";
import { Card, EmptyState, ErrorPanel, Loading, PageHeader, PriorityBadge, Select, StateBadge, Table, td, th } from "@/components/ui";
import { label } from "@/lib/format";
import { useApi } from "@/lib/hooks";
import type { Summary } from "@/lib/types";

const STATES = ["PROPOSED", "OPEN", "INVESTIGATING", "AWAITING_APPROVAL", "AWAITING_ACTION", "ACTION_CLAIMED", "AWAITING_VERIFICATION", "VERIFIED", "CLOSED"];

export default function InvestigationsPage() {
  const [state, setState] = useState("");
  const list = useApi<Summary[]>(`/investigations?limit=200${state ? `&state=${state}` : ""}`);

  return (
    <div>
      <PageHeader
        title="Investigations"
        subtitle="Every investigation, with its owner and where it is in the lifecycle."
        actions={
          <Select aria-label="Filter by state" data-testid="state-filter" value={state} onChange={(e) => setState(e.target.value)} className="w-56">
            <option value="">All states</option>
            {STATES.map((s) => (
              <option key={s} value={s}>
                {label(s)}
              </option>
            ))}
          </Select>
        }
      />
      <Card>
        {list.error ? (
          <ErrorPanel error={list.error} onRetry={list.reload} />
        ) : !list.data ? (
          <Loading rows={4} />
        ) : list.data.length === 0 ? (
          <EmptyState title={state ? "No investigations in this state" : "There are no investigations yet"}>
            {state ? "Choose another state to see more." : "Open one from the finding queue."}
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
    </div>
  );
}
