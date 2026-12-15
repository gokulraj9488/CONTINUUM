# Manual acceptance bug register

The single list of bugs found while the product owner tests the full product (https://localhost:8446, images `final5`)
with [PRODUCT_MANUAL_TEST_GUIDE.md](PRODUCT_MANUAL_TEST_GUIDE.md). Opened 2026-12-15.

Bugs are **collected first and fixed together** after manual acceptance, unless the owner asks for one to be fixed
earlier. Never paste passwords, authenticator codes, invitation links, tokens or cookies here.

**Severity** (proposed here, decided by the owner)

| Level | Meaning |
|---|---|
| Critical | Data loss, a wrong verdict, or a security or isolation failure |
| High | A main function fails, or misleads badly enough to cause harm |
| Medium | Wrong or misleading, with a workaround |
| Low | Cosmetic or minor |

**Status:** Open → Confirmed → Fixed in source → Verified. "Verified" requires the rebuilt application to pass the
regression test. Other outcomes: Not a bug, Deferred (owner's decision).

## Summary

| ID | Feature | Problem | Severity | Status |
|---|---|---|---|---|
| BUG-01 | Demo page | `/demo` still shows a demo introduction in the full product | Low | Fixed in source (404 when the demonstration is off); tests written, not yet run in a browser; not active |
| BUG-02 | Session API | `/api/auth/session` without a session answers 400 instead of 401 | Low | Fixed in source; unit test passes (71 console tests); browser check pending; not active |
| BUG-03 | Organisation creation | A slow creation is reported as "API cannot be reached" | High | Fixed and verified on new images; **not active** in the running product |
| BUG-04 | Organisation creation | The cause of the original 20-second delay is unknown | Medium | Open; instrumentation added, not active |
| BUG-05 | Memory import | The card says the file's content is not kept, but it is | Medium | Fixed in source (text corrected); not active |
| BUG-06 | Authentication | Invited people are never required to use an authenticator | Owner decided 2026-12-15 | Implemented in source for privileged roles; `IdentityIT` 15/15 passes; see [MFA_POLICY.md](MFA_POLICY.md); not active |
| BUG-07 | Availability | The product stalls for up to 100 seconds on this machine | High | Open; cause is very likely host memory paging to a hard disk |
| BUG-08 | Sign-in | Sign-in kept loading, then showed "Failed to fetch" | High | Open; environmental, same cause as BUG-07 |
| BUG-09 | Sign-in forms | Submitting before the page's scripts are ready clears the form without a message | Medium | Fixed and verified on new images; not active in the running product |
| BUG-10 | Sign-in and every save | A request sent after about 5 idle seconds can fail with 502 | High | Fixed and checked on new images; not active in the running product |
| BUG-11 | Dashboard | A failed load is shown as 0 and "No approvals are waiting" | High | Fixed in source; verified by browser test `02` (8 of 8); not active in the running product |

BUG-01 to BUG-04 were reported by the owner. BUG-05 and BUG-06 were found while writing the test guide.
BUG-07 was reported by the owner during testing.

### Classes used in the deployment readiness report

| Class | Bugs |
|---|---|
| Blocker | None found |
| Critical | None found |
| Major | BUG-03, BUG-09, BUG-10, BUG-11 (all fixed in source; verified on rebuilt images or by browser test; none is in the running product yet) |
| Minor | BUG-01, BUG-02, BUG-05 (fixed in source 2026-12-15, not active) |
| Environmental | BUG-07, BUG-08; BUG-04 probably, not proven |
| Owner decision | BUG-06 |

## Details

### BUG-01: `/demo` shows a demo introduction page
- **Reproduce:** Open `https://localhost:8446/demo`.
- **Expected:** The full product has no demo page: not found, or a redirect to sign-in.
- **Actual:** An introduction page is shown, ending "The interactive demonstration is not offered on this installation."
  A demo cannot be started (`DEMO_DISABLED`).
- **Evidence:** Answers 200, observed 2026-12-15.

### BUG-02: wrong status code without a session
- **Reproduce:** Without signing in, open `https://localhost:8446/api/auth/session`.
- **Expected:** 401.
- **Actual:** 400.
- **Evidence:** Observed 2026-12-15.

### BUG-03: slow organisation creation reported as API unavailable
- **Reproduce:** Create an organisation while the API takes longer than the console's time limit. This cannot be caused
  at will on the running product.
- **Expected:** The console waits, or says that the outcome is not known yet, and then finds the created organisation.
- **Actual:** "The CONTINUUM API cannot be reached", although the organisation was created after 20.5 seconds.
- **Workaround:** Do not press Create again. Refresh and look for the organisation.
- **State:** Fixed in source, and the automated tests for the fix pass. Verified on rebuilt images on 2026-12-15: the
  late-answer browser test passed. The running product does **not** contain it yet.
- **Limit of the proof:** the test imitates a lost answer in the browser; the original 20-second delay was not repeated.

### BUG-04: cause of the 20-second delay unknown
- **Reproduce:** Not reproducible so far. Seen once, when the first organisation was created.
- **Expected:** Creation takes under a second (normally 0.04 to 0.4 seconds).
- **Actual:** 20.5 seconds, including pauses of 9.5 and 10.4 seconds around provisioning.
- **State:** Step timings were added in source and are logged only after the rebuild. If it happens again before that,
  note the exact time and the duration.

### BUG-05: the import card contradicts what is stored
- **Reproduce:** As a Risk analyst read the import card on Memory. Import a file, then open Recorded evidence.
- **Expected:** The card says that the file is kept, encrypted, as evidence.
- **Actual:** The card says "its content is not kept", but the file is stored and can be downloaded.
- **Location:** [grc-import.tsx:64](../console/src/components/memory/grc-import.tsx#L64)
- **To confirm:** Tests C1 and D3.

### BUG-06: invited people are never required to use an authenticator
- **Reproduce:** Invite a person, accept, sign out and sign in again with the password only.
- **Expected:** For the owner to decide. People who approve, review and accept risks would normally need a second factor.
- **Actual (from source):** Only the administrator account requires an authenticator. Others can set one up voluntarily,
  and no setting makes it mandatory.
- **Decision needed:** Accept it as it is, or require an authenticator for all or some roles.
- **To confirm:** Tests B2 and A4.

### BUG-07: product stalled during inspection of Roles and permissions
- **Seen:** 2026-12-15, about 11:48:00 to 11:50:16 UTC (17:18 to 17:20 local). Reported by the owner.
- **Expected:** Pages answer within a second or two.
- **Actual:** The page froze; a refresh showed "This site can't be reached". In the API log two `GET /organisation/me`
  took 99 and 101 seconds and one readiness check took 77 seconds and answered 503. The product recovered by itself.
- **Excluded:** container crash or restart, out-of-memory kill, Java heap exhaustion, long garbage collection. No
  deadlock, pool timeout or database error was recorded.
- **Very likely cause:** Windows had paged about 3 GB of the Docker VM's 3.5 GB to `D:\pagefile.sys`, on a hard disk. The
  containers' CPU limits make such stalls longer. No paging data was recorded during the stall itself.
- **Not established:** which connection error the browser met; the proxy keeps no access log.
- **May explain BUG-04** (not proven).
- **Data:** intact; no permission, role or membership change.

### BUG-08: sign-in kept loading, then "Failed to fetch"
- **Seen:** 2026-12-15, 12:30:52 UTC. Reported by the owner.
- **Expected:** Sign-in answers within a second or two, or explains why it cannot.
- **Actual:** The proxy logged `lookup console: i/o timeout` for `POST /api/auth/login` and answered 502 after 15 seconds.
  The sign-in never reached the API, so the password was never checked.
- **Cause:** This machine. The proxy could not look up its neighbour container in time, while the computer was short of
  memory. A later test sign-in took 15.6 seconds, 13.1 of them in the API. Not the credentials, session or database.
- **Seen again:** 15:06:01 UTC, right after heavy tests on this computer: the same proxy error for the sign-in page. It
  recovered by itself; the next 12 loads took 0.3 to 6.5 seconds.
- **Application part:** The running images show the browser's raw message. The source also showed only "Request failed (502)" for a
  proxy failure; that text is corrected with BUG-10.
- **Proposed fix:** Free memory or move the page file to the SSD (owner approval needed), or use a larger host. Consider
  raising the proxy's limit of 0.25 CPU.
- **Note:** The diagnosis used one sign-in with an address that does not exist. It may appear as a failed attempt.

### BUG-09: sign-in form submitted before the page is ready
- **Found by:** Automated browser test `20-product.spec.ts`, 2026-12-15.
- **Reproduce:** On a slow machine or connection, fill in the form and press Sign in before the page's scripts have loaded.
- **Expected:** The form waits, or the sign-in is sent.
- **Actual:** The browser reloaded `/login?` with empty fields and no message. Nothing was sent to the server.
- **Security:** No credentials were put in the address; the fields have no names, so the browser does not include them.
- **Affected:** All seven forms for sign-in, authenticator codes, invitations, passwords, registration and organisations.
- **Fix:** The forms stay disabled until the page is ready (`AuthForm` in `auth-forms.tsx`). The running product does
  **not** contain it yet.

### BUG-10: requests can fail with 502 after a short pause
- **Found by:** Automated browser test `20-product.spec.ts`, 2026-12-15, 13:52:07 UTC, on a separate test stack.
- **Reproduce:** Not at will; it depends on timing. Open a page, wait 5 to 6 seconds, then sign in or save.
- **Expected:** The request is answered.
- **Actual:** 502. The proxy logged `connection reset by peer` for `POST /api/auth/login`.
- **Cause:** The console closed idle connections after 5 seconds (measured: 6.0), while the proxy reuses them for up to
  2 minutes. A request sent on a connection that is just closing is lost. The proxy does not repeat requests that change
  something. A slow machine makes this more likely, but it can happen on any host.
- **Fix:** The console keeps idle connections for 130 seconds (`console/Dockerfile`). A 502, 503 or 504 without a
  description now says that CONTINUUM did not answer.
  Checked on the new image: an idle connection stayed open for 30 seconds. The running product does **not** contain this yet.
- **Not the cause of BUG-08:** that failure was a name lookup timeout.

### BUG-11: the dashboard shows 0 when it could not load
- **Found by:** Automated browser test `02-dashboard-and-states.spec.ts`, 2026-12-15, real backend.
- **Reproduce:** Open the dashboard while the list of investigations cannot be read, for example during a stall.
- **Expected:** The numbers are shown as unknown.
- **Actual:** An error appeared at the top, but the tiles showed 0 open investigations, pending approvals, failed
  verifications and overdue actions, and the card said "No approvals are waiting". A timeout was also described as
  missing access rights.
- **Why it matters:** Someone could conclude that nothing needs attention.
- **Fix:** Tiles show "n/a, could not be loaded" and the cards say "Not loaded". A new browser test forces the failure.
  The running product does **not** contain it yet.

### Test corrections (not product defects)
These were found by the same runs. No requirement was relaxed and no test was removed; each change is explained.

| Test | What was wrong | Change |
|---|---|---|
| `04-signature-scenario` "recurs as a new finding" | Expected the closed investigation to stay CLOSED. The owner decision FR-I-10 says a verified closure contradicted by a new episode is reopened by rule. | Now requires OPEN, the earlier closure kept in the record, the new finding linked, and exactly one `REOPENED_BY_RULE` event with rule `CONTRADICTING_EVENT`. Stricter than before. |
| `05-approvals...` "risk acceptor decides" | With the slow-host setting (x4) a 60-second wait ran longer than the 55-second acceptance, which expired and reopened the investigation before the test looked. | Expiry and waits scale together; the optional wait is 5 seconds. Same assertions. |
| `20-product` | New tests added for BUG-09 (form disabled before scripts run, no-JavaScript browser) and BUG-03. | Added. |
| `02-dashboard-and-states` | New test added for BUG-11 (a failed load shows "n/a", never 0). | Added. |

## New bugs

Copy this block, take the next number (BUG-12), and add a line to the summary.

```
### BUG-NN: short title
- **Feature:**
- **Found in test:**      (for example E4)
- **Date and time:**
- **Role used:**
- **Severity:**           Critical / High / Medium / Low
- **Reproduce:**          1. ... 2. ... 3. ...
- **Expected:**
- **Actual:**             exact message, and the page address
- **Every time?**
- **Screenshot or file:**
- **Status:** Open
```

## Update 2026-12-15 (evening): BUG-01, BUG-02, BUG-05, BUG-06 fixed in source

None of these is in the running product. They are verified only as far as stated; "Verified" needs the rebuilt
images and the browser tests.

| Bug | Change | Checked so far | Fix before public deployment? |
|---|---|---|---|
| BUG-01 | `console/src/app/demo/page.tsx`: when the demonstration is off the page is a 404 and no longer describes a demonstration. Links to `/demo` were already hidden in the product | Typecheck, lint and build pass; browser test added to `20-product.spec.ts` (not yet run) | Yes: it is wrong wording in the real product. Small, no architecture impact |
| BUG-02 | `console/src/app/api/auth/[...op]/route.ts`: `GET session` and `GET sessions` without a session cookie answer 401 `SESSION_INVALID` and do not call the API | Unit test in `backend-timeouts.test.ts` passes; browser/HTTP check added to `20-product.spec.ts` (not yet run) | Yes: protocol correctness; cheap |
| BUG-05 | `console/src/components/memory/grc-import.tsx`: the card now says the file is kept encrypted as evidence and can be downloaded by people allowed to read evidence content | Typecheck, lint and build pass; wording only | Yes: the old text misleads about retention (privacy claim) |
| BUG-06 | Privileged roles require an authenticator (backend and console); see [MFA_POLICY.md](MFA_POLICY.md) | `ArchitectureTest` 52/52, `IdentityIT` 15/15 (new test included), console tests 71/71 | Yes: it is the owner's decision, and it protects approval and administration |

No new defect was found while making these changes.

## Update 2026-12-16: results on the committed HEAD `97473c9`

Verified on HEAD: backend 361 unit and 444 integration tests pass; console 71 of 71; typecheck, lint, production build and
`npm audit` (0) pass. Browser verification on the HEAD images (`post1`) is **partial**:

| Item | Result |
|---|---|
| BUG-01 (`/demo` is a 404 in the product) | **Verified in a browser-driven HTTP test** on the HEAD images (`20-product`) |
| BUG-02 (`GET /api/auth/session` without a session is 401) | **Verified** in the same test |
| BUG-09 (form disabled before scripts run) | **Verified again** on the HEAD images |
| First administrator enrols an authenticator and creates an organisation | **Passed** on the HEAD images |
| BUG-05 (import card wording) | Not browser-tested; wording only |
| BUG-06 (authenticator for privileged roles) | Backend verified (`IdentityIT` 15 of 15). **Browser flows not run** |
| `20-product` test "the owner invites a risk analyst, who joins through the link" | **Interrupted; environmentally inconclusive; rerun required** (below) |

### INCONCLUSIVE: invitation test interrupted by host memory pressure (not a confirmed product defect)

- **What happened:** the test waited for the invitation link; the page stayed on its loading state until the 270-second test
  timeout. The console's own log shows backend calls configured with a 10 to 20 second timeout that reported about 480 to
  510 seconds elapsed, which means the console process was not running for most of that time. At that moment the host had
  under 100 MB of free memory, with about 3 GB in memory compression (the same condition as BUG-07 and BUG-08). The API itself answered the
  members request in 33 ms.
- **Classification:** interrupted and environmentally inconclusive. It is **not** recorded as a product defect and **not**
  recorded as passed. The invitation function was not shown to work or fail on the HEAD images.
- **Still required:** rerun this test and the rest of `20-product.spec.ts` (custom role, privileged-role authenticator flow,
  suspension) on a fresh isolated stack when the host has enough free memory, together with the other browser suites. The invitation
  path is covered by `IdentityIT` at API level on HEAD; that does not replace the browser run.
- **Not changed:** product code. No timeout was increased and no assertion was relaxed.

Next ID: BUG-12.
