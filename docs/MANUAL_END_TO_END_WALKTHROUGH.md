# Manual end-to-end walkthrough (browser)

For the product owner to perform by hand in the `Northwind Synthetic` organisation, using only the ordinary screens and the
synthetic records already there. Nothing here resets, deletes or regenerates data. Screen, tab and button names below were
checked against the console source at the time of writing; they are written exactly as they appear.

Wait for the hosted console to wake before starting (the first request can take about a minute on the free plan). Sign in,
complete the second factor, and choose `Northwind Synthetic` on the organisation page. Do not choose `Northwind Holdings` or
`northwind-demo`.

## Who can do what (enforced by the system)

| Role (Users and roles) | Can |
|---|---|
| Organisation owner (the creator of the organisation) | decide approvals; manage users. Cannot open investigations, request or claim actions, or attest. |
| GRC manager | open and close investigations, request an action, define a verification requirement, decide approvals, record an attestation |
| Investigator | open investigations, request an action, **claim** an action as done, define a verification requirement, record an attestation |
| Risk analyst | open and close investigations, request an action, define a verification requirement |
| Auditor (read-only) | view, verify the audit chain, export |

So the owner account alone cannot complete the loop. Invite two more people under **Users and roles** (a GRC manager and an
Investigator), and use separate browser profiles. The requester of an approval cannot decide it, and the verifier of a
requirement must not be the claimant.

## Steps

1. **Dashboard.** Wait for the tiles: Open investigations, Pending approvals, Verification needs attention, Findings not yet
   investigated, Closed without verification, Actions past their due date, Outdated conclusions, Connector health. A card that
   cannot load says "Not loaded", never a zero.
2. **Findings.** Open a finding. See "What the rule found": Affected, Why, Not known, Freshness, History. An unclaimed finding
   has an **Open investigation** button in the list; an investigated one has **Open investigation** on its own page.
3. **Investigations.** Open the investigation linked to the finding (the list also has **New investigation**). Tabs: Overview,
   Actions and claims, Verification, Approvals, Outcome, Timeline, Audit and export. Use an investigation that is still open;
   if every one is closed, stop and tell me rather than reopening one.
4. **Actions and claims** (as GRC manager or Investigator): **Request an action** and fill in the description, impact and
   completion criteria. A high-impact action asks for approval.
5. **Approvals** (as the owner or GRC manager, not the requester): open **Approvals** in the left menu, choose Approve or
   Reject in the Decision list, write a justification, and press **Record decision**. The Dashboard's "Pending approvals" count
   goes down.
6. **Actions and claims** (as Investigator): **Claim it is done** on the approved action.
7. **Verification tab:** **Define a verification requirement** for the action; then, as a different person from the
   claimant, **Record an attestation** (or let a connector read-back run if one is connected; the hosted site has none).
   The left-menu **Verification** screen is separate: it lists signed records with a **Verify** button and the signing keys.
8. **Outcome tab:** **Close the investigation** with an outcome. Outcomes other than a verified resolution show on the
   Dashboard under "Closed without verification".
9. **Audit** (left menu): press **Verify the chain**; it recomputes every record. **Evidence** (left menu) lists recorded
   evidence with its fingerprint and signature. On the investigation's **Audit and export** tab use **Export JSON** or
   **Export PDF**.

If something fails or looks wrong, stop and note the screen, the time and the message code (for example `BACKEND_TIMEOUT`).
Do not retry a change that may already have been applied.
