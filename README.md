# CONTINUUM

Persistent GRC intelligence layer. **Phase 2: Persistent Memory Core and Platform** is conditionally accepted. **Phase 3:
Continuous Change Intelligence** is implemented and every engineering criterion is closed (P3-AC-04, the 9,000,000-event dry-run, passed in run R12-C; P3-AC-08 is enforced by the database), and it is **accepted with a documented product-owner waiver of P3-AC-09** (2026-11-14): the independent non-engineer usability session was not conducted and no independent usability success is claimed ([docs/PHASE3_P3_AC_09_DISPOSITION.md](docs/PHASE3_P3_AC_09_DISPOSITION.md)). The connector contract v1 is frozen (CC-1), D-7 and ADR-019 are accepted and CC-2 (a causation identifier) is deferred (all 2026-11-13). The product definition lives in
[docs/MASTER_PRODUCT_SPEC.md](docs/MASTER_PRODUCT_SPEC.md); Phase 3 is described in
[docs/PHASE3_IMPLEMENTATION.md](docs/PHASE3_IMPLEMENTATION.md) and its evidence in
[docs/PHASE3_ACCEPTANCE_REPORT.md](docs/PHASE3_ACCEPTANCE_REPORT.md).

**Phase 4: Persistent Investigation and Independent Verification** is implemented as a backend on the branch `phase4-investigations` (investigations, ownership, claims, approvals, independent verification, reopening; a deterministic end-to-end demonstration in [docs/demo/SIGNATURE_DEMONSTRATION.md](docs/demo/SIGNATURE_DEMONSTRATION.md); no AI). A minimal **operator console** ([console/](console/README.md)) is built over it and tested against the real backend. Phase 4 is awaiting the product owner's release approval: its usability criterion P4-AC-09 is WAIVED by the product owner (no session held, not a usability pass) and additive backend improvements are deferred ([docs/PHASE4_ACCEPTANCE_REPORT.md](docs/PHASE4_ACCEPTANCE_REPORT.md)).

This is a synthetic-data foundation. No real HRIS, identity provider or customer system is integrated, and no
customer validation has taken place.

## Requirements

| Tool | Version | Notes |
|---|---|---|
| JDK | 21 | The build enforces Java 21 (Maven Enforcer). `JAVA_HOME` must point to a JDK 21. |
| Maven | 3.9 or later | |
| Docker | any recent | Required for the integration tests (Testcontainers starts real PostgreSQL 16.4). |

## Build and test

```bash
mvn clean verify
```

This compiles with `-Xlint:all`, runs the unit and architecture tests, starts a real PostgreSQL in Docker, applies all
Flyway migrations and runs the integration tests as the non-owner, non-superuser application role.

| Command | What it runs |
|---|---|
| `mvn test` | Unit and architecture tests only. No Docker needed. |
| `mvn verify` | Everything above plus the integration tests (Docker required). |
| `mvn verify -Dit.test=TenantIsolationIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false` | One integration test class. |
| `mvn verify -Pbenchmark ...` | The P2-AC-05 and Phase 3 ingestion benchmarks (see [docs/PHASE2_TEST_REPORT.md](docs/PHASE2_TEST_REPORT.md) and [docs/PHASE3_TEST_REPORT.md](docs/PHASE3_TEST_REPORT.md)). Not part of the normal build. |
| `mvn verify -Dit.test=OpenApiContractIT -Dopenapi.update=true ...` | Regenerate the committed OpenAPI snapshot after an intended API change. |

## Running locally

1. Start PostgreSQL (`docker compose up -d postgres` uses `docker-compose.yml`) and create the roles:
   copy `.env.example` to `.env`, set the passwords, then run `ops/db/00-roles.sql` as the database superuser after
   substituting the `__..._PASSWORD__` placeholders (see [docs/PHASE2_IMPLEMENTATION.md](docs/PHASE2_IMPLEMENTATION.md)).
2. Provide a public key that verifies development tokens (`CONTINUUM_OIDC_PUBLIC_KEY_LOCATION`).
3. `mvn spring-boot:run -Dspring-boot.run.profiles=local`

Health: `/actuator/health/liveness` and `/actuator/health/readiness`. API documentation: `/v3/api-docs` (enabled only
with the `local` profile). The committed snapshot is [docs/api/openapi.json](docs/api/openapi.json).

## Repository layout

| Path | Contents |
|---|---|
| `src/main/java/com/continuum/platform` | Tenancy, authentication, authorisation, audit, outbox, error handling, configuration. |
| `src/main/java/com/continuum/integration` | Canonical events, encrypted raw event store, signed webhooks, normalisation, connector contract and synthetic connectors. |
| `src/main/java/com/continuum/intelligence` | Declarative rules, deterministic evaluation, findings, dry-run and replay, outbound webhooks. |
| `src/main/java/com/continuum/memory` | Entities, bitemporal facts, supersession, provenance, evidence metadata, erasure, staleness. |
| `src/main/resources/db/migration` | Flyway migrations V001 to V010. |
| `ops/db` | Database role provisioning (runs once, outside Flyway). |
| `src/test` | Unit, architecture, PostgreSQL integration, contract and benchmark tests. |
| `docs` | Specification, architecture decisions, Phase 2 design, security review, test and acceptance reports. |
| `tools` | Dependency vulnerability scan script. |

## Technology (ADR-010)

Java 21, Spring Boot 4.1.2, PostgreSQL 16, Spring `JdbcClient` with explicit SQL, HikariCP, Flyway, REST with OpenAPI.
No JPA or Hibernate, no ORM, no message broker, no Python service, no microservices. The frontend (Next.js and
TypeScript) is introduced in Phase 4.
