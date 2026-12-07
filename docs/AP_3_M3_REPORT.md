# AP-3 M3 report — persistent investigation and change intelligence

Status: backend complete and verified with focused tests; console, Playwright and the AI explanation are still open.

## Investigation (ADR-031, decision D6)
- No parallel lifecycle: `InvestigationService.openFromSourceWithinCommand` opens a normal investigation (same states, versions, owner, events, outcomes) with provenance on its CREATED event; `noteSourceEventWithinCommand` records later links on its timeline.
- `assurance.finding_investigation_link` (V033, append-only, forced RLS) links a finding `(run, findingNo)` to an investigation. A finding belongs to one investigation (asking again returns it); an investigation may hold many findings, from several runs.
- Endpoints: `POST /runs/{id}/findings/{n}/investigation`, `POST /investigations/{id}/findings`, `GET /investigations/{id}/explanation`.
- Authorisation: new action `assurance.investigation.link` (analyst, humans only; explicit `ai_system` DENY, rule 368); creating a case also needs `investigation.create`.
- ArchUnit: investigation must not depend on assurance; assurance uses only the investigation services (not its persistence or lifecycle internals).

## Change intelligence (ADR-034)
- `RunCurrency` (pure domain) + `RunCurrencyService` compute, at read time, whether a run is CURRENT or STALE with reasons NEWER_SNAPSHOT, EVIDENCE_CHANGED, NEWER_TEST_VERSION, ORG_CHANGE (counts of added/removed/status/date changes between HR snapshots). `GET /runs/{id}/staleness`.
- Kept separate: currency (CURRENT/STALE), the recorded verdict (SUPPORTED/QUALIFIED/INCONCLUSIVE/UNSUPPORTED, never altered by staleness) and `reassessable` (false once evidence is deleted or personal data erased).
- `run_evidence_status` records each evidence item's status when a run used it (older runs default to VERIFIED).
- Human-started reassessment `POST /runs/{id}/reassess` (needs a reason; `assurance.run.execute`): a new run on the same assessment version with the current tests and the newest (or named) snapshots, plus `run_reassessment` with the reasons and differences (verdict, snapshots, test versions/outcomes, findings added/removed). Differences hold identifiers and tokens only. The original run, its findings, reviews and signed decisions are never modified. Reassessing after evidence deletion yields an INCONCLUSIVE run, not an error.
- The explanation view lists why a case was opened, per run its currency, human decisions (marked signed, unchanged by later data), reassessments and what changed, and flags a closed investigation whose underlying data changed ("conclusion possibly stale"); nothing is closed or changed automatically.

## Migration and API
V033 (new): three tables, policy rules 309 and 368. API additions: six operations (OpenAPI snapshot updated; contract and cross-tenant cases added for each).

## Verification actually run
RunCurrencyTest (5), ArchitectureTest (51, incl. the two new rules), AssuranceChangeIT (4: investigation lifecycle and tenant/role limits, stale and reassess with the original and signed review preserved, deleted evidence, tenant isolation), OpenApiContractIT, TenantIsolationApiIT, MigrationAndPrivilegeIT, MigrationUpgradeIT, ProvisioningIT (279 rules), AiActorPolicyIT, InvestigationControlsIT, AssuranceIT, AccessRecertificationIT — all green on the last run of each; SpotBugs 0. A full `verify` is still to be run.

## Not yet done
Console screens and Playwright for M2/M3; AI explanation (enrichment module); demo scenario; documentation roll-up.

## Final gap closure (2026-12-07)

Investigation from a finding, organisational change, staleness and reassessment are now in the real demo sandbox and guided tour (Playwright-verified, 8 tests), and the AI explanation (`ASSURANCE_EXPLANATION`, ADR-033) can explain the run without changing it.
