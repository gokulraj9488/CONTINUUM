# CONTINUUM — AP-3 M1 Report: Control-family abstraction

Date 2026-12-07. Base: local commit `4837306` (tag `ap2-checkpoint`), uncommitted M1 changes on `phase-1-foundation`. Nothing pushed. M2 onward not started.

## What changed
- **Domain (pure):** `ControlFamily` (key, claim types, required snapshot kinds, versioned tests, claim-to-test evaluation); `ControlFamilies` (closed compiled-in set, builds the one `TestRegistry`, fails at start-up on a test whose family differs from its owner, duplicate family or duplicate test version); `PrivilegedAccessReview` (the AP-2 family; claim evaluation moved unchanged out of the engine). `AssuranceEngine.execute(family, tests, inputs)` added; the 2-arg form is kept as a compatible shorthand. `TestRegistry.latest(family)` added.
- **App:** `AssessmentParser` reads the shared envelope and takes allowed fields and claim types from the declared family; `AssessmentCodec` per family parses and canonicalises the family section (`PrivilegedAccessCodec` holds the moved code); `AssessmentCodecs` pairs families and codecs and fails start-up on a mismatch. `AssessmentService` records the family and refuses a later version that changes a source's family (`ASSESSMENT_FAMILY_CHANGED`). `RunService` selects tests and claim evaluation through the version's family; replay uses the pinned tests and the version's family.
- **Database:** V031 adds `control_family` (default `PRIVILEGED_ACCESS_REVIEW`, format CHECK) to `assessment_version` and `assurance_run`. No row rewritten; append-only triggers untouched.
- **API:** unchanged (same endpoints and OpenAPI snapshot). The unknown-family error now lists the supported families.
- **ADRs:** 031–034 (ADR-030 was already taken, so the AP-3 decisions D1–D7 are recorded as 031–034). Roadmap and SYSTEM_ARCHITECTURE updated.

## Tests actually executed (sequential, Testcontainers PostgreSQL)
| Run | Result |
|---|---|
| New unit tests: `ControlFamiliesTest` (4), `AssessmentFamiliesTest` (4) — two families side by side, per-family claim evaluation and codecs, shared verdict table, mis-wired family refused, unknown family refused | pass |
| Full `mvn -B -o verify` | **302 unit, 370 integration, 0 failures; Spotless pass; SpotBugs BugInstance size 0** |
| AP-2 regression inside that run | `AssuranceEngineTest` (unchanged), `AssuranceIT` 22, `ErasureIT` 8 (assurance) + 13 (memory), `DemoSandboxIT` 3, `MigrationAndPrivilegeIT` (expected list now includes 031), `MigrationUpgradeIT`, `OpenApiContractIT`, `ProvisioningIT`, `TenantIsolationApiIT`, `ArchitectureTest` 49 |
| One SpotBugs finding (CT_CONSTRUCTOR_THROW in `AssessmentCodecs`) | fixed by making the class final; re-verified |
Not run: console/Playwright suites (no console change in M1); CI (unverified, no remote).

## Trade-offs and limits
- The run-start API still carries an HR and an identity snapshot id. A family needing other kinds is refused with `FAMILY_SNAPSHOTS_UNSUPPORTED`; M2 adds an additive family-aware form. `PopulationService` still accepts only HR and IDENTITY (the parser set); M2 adds the new kind and should assert every declared kind has a parser.
- `Parsed`/`Section` still carry the reviewed-population shape (declared count, accounts); M2 will extend the section if the second family needs a different shape.
- The second family is proven only with a test-only fixture; no product behaviour changed for privileged access review (existing tests unchanged and green; result hashes unchanged).
- `assessment_version`/`assurance_run` rows have no family column history; existing rows take the default, which is correct for all AP-2 data.

## Checkpoint
`ap2-checkpoint` still points to `4837306`; no history rewritten. Next milestone: **M2**, User Access Recertification (AR-01..07).
