"use client";

import { FlaskConical } from "lucide-react";
import { Badge, Button, Card, CardHeader, EmptyState, ErrorPanel, Loading, PageHeader, Table, td, th } from "@/components/ui";
import { harness } from "@/lib/api";
import { useLoader, useMutation } from "@/lib/hooks";

type Account = { accountRef: string; login: string; person: string; enabled: boolean; privileged: boolean };

/**
 * Demonstration only. In the product the identity provider is another company's system and an
 * administrator changes it there. Here you can play that administrator. CONTINUUM is not told: it
 * finds out only when a verification reads the provider back.
 */
export default function HarnessPage() {
  const accounts = useLoader("idp-accounts", () => harness<Account[]>("/idp/accounts"));
  const m = useMutation();

  return (
    <div>
      <PageHeader title="Demonstration identity provider" subtitle="Stands in for the external identity provider. Not part of the product." />
      <div className="mb-6 flex gap-3 rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-900">
        <FlaskConical className="h-5 w-5 shrink-0" />
        <div>
          Disabling an account here changes only the synthetic provider. CONTINUUM does not hear about it; it learns the new state when a verification reads the provider back. Use this to play the
          administrator who really did the work. Enabling an account again is reported to CONTINUUM, as the provider&apos;s webhook would: if the person has left, the rule raises a new finding linked to the
          earlier one, and conclusions that relied on the account being disabled are flagged as potentially outdated.
        </div>
      </div>
      <Card className="mb-6">
        <CardHeader title="Organisational change (synthetic HR)" subtitle="Demonstration only: stands in for the HR system republishing its export." />
        <div className="space-y-3 px-5 py-4 text-sm text-slate-700">
          <p>
            Publish a revised synthetic HR export in which Robin Chen has now left. It is imported through the ordinary population import, as yourself. Nothing already recorded changes: every earlier assurance run
            becomes stale for a stated reason, and a person may then start a reassessment.
          </p>
          <Button
            data-testid="publish-org-change"
            busy={m.busy}
            onClick={async () => {
              await m.run(() => harness<unknown>("/org-change", "POST"), "Revised HR export published. Earlier assurance runs are now stale.");
            }}
          >
            Publish revised HR export
          </Button>
        </div>
      </Card>
      <Card className="mb-6">
        <CardHeader title="Revised identity export (synthetic identity provider)" subtitle="Demonstration only: stands in for the administrator disabling the account and the identity export being re-run." />
        <div className="space-y-3 px-5 py-4 text-sm text-slate-700">
          <p>
            Publish a revised identity export in which the leaver&apos;s privileged account (arivera) is disabled. It is imported through the ordinary population import, as yourself, as a <strong>new version</strong> of
            the identity evidence: the original export, its hash and every earlier run stay as they are. Earlier runs become stale; a person may then start a reassessment, which tests the new evidence with the same
            deterministic tests.
          </p>
          <Button
            data-testid="publish-identity-change"
            busy={m.busy}
            onClick={async () => {
              await m.run(() => harness<unknown>("/identity-change", "POST"), "Revised identity export published as a new evidence version. Earlier assurance runs are now stale.");
            }}
          >
            Publish revised identity export
          </Button>
        </div>
      </Card>
      <Card>
        <CardHeader title="Accounts at the provider" />
        {accounts.error ? (
          <ErrorPanel error={accounts.error} onRetry={accounts.reload} />
        ) : !accounts.data ? (
          <Loading />
        ) : accounts.data.length === 0 ? (
          <EmptyState title="The provider has no accounts" />
        ) : (
          <Table testId="idp-accounts">
            <thead>
              <tr>
                <th className={th}>Account</th>
                <th className={th}>Person</th>
                <th className={th}>Status at the provider</th>
                <th className={th} />
              </tr>
            </thead>
            <tbody>
              {accounts.data.map((a) => (
                <tr key={a.accountRef} data-testid={`idp-${a.accountRef}`}>
                  <td className={td}>
                    <div className="font-medium">{a.login}</div>
                    <div className="font-mono text-xs text-slate-500">{a.accountRef}{a.privileged ? " · privileged" : ""}</div>
                  </td>
                  <td className={td}>{a.person}</td>
                  <td className={td}>
                    <Badge tone={a.enabled ? "orange" : "green"} testId={`idp-status-${a.accountRef}`}>
                      {a.enabled ? "Enabled" : "Disabled"}
                    </Badge>
                  </td>
                  <td className={td}>
                    {a.enabled ? (
                      <Button
                        small
                        data-testid={`idp-disable-${a.accountRef}`}
                        busy={m.busy}
                        onClick={async () => {
                          const r = await m.run(() => harness<unknown>(`/idp/accounts/${a.accountRef}/disable`, "POST"), `Account ${a.login} disabled at the provider`);
                          if (r) accounts.reload();
                        }}
                      >
                        Disable at the provider
                      </Button>
                    ) : (
                      <Button
                        small
                        data-testid={`idp-enable-${a.accountRef}`}
                        busy={m.busy}
                        onClick={async () => {
                          const r = await m.run(() => harness<unknown>(`/idp/accounts/${a.accountRef}/enable`, "POST"), `Account ${a.login} enabled again; the provider reported it to CONTINUUM`);
                          if (r) accounts.reload();
                        }}
                      >
                        Enable again
                      </Button>
                    )}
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
