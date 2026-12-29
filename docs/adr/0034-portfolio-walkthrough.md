# 0034. A reproducible portfolio walkthrough

- Status: accepted
- Date: 2026-12-29

## Context

The results write-up in [ADR 0025](0025-results-write-up.md) gives reviewers performance and consistency evidence. Exercising the public API still required starting the stack and sending requests by hand. [Phase 8](../specs/2026-12-29-phase-8-portfolio/spec.md) adds a short walkthrough for reviewers and a contract for the four existing operations.

## Options

1. Document a manual series of requests. This gives reviewers control over each call and requires them to manage the service, copy IDs and check the responses.
2. Run a single integration test through HTTP on a random loopback port and publish a static OpenAPI contract. The test can verify the outcome and reuse the repository's container setup. A static contract requires updates when the controllers change.
3. Add a dashboard and generate the OpenAPI contract at runtime. That would provide a browser walkthrough and give the team more components and dependencies to maintain.

## Evidence

- The [demo test](../../src/test/java/tech/lucassantana/ledger/LedgerDemoTest.java) opens two accounts, deposits `100.00`, transfers `30.00`, replays that transfer and rejects an overspend. It verifies the replay header and transfer ID, the rejection type and final balances of `70.00` and `30.00`.
- The existing [Testcontainers configuration](../../src/test/java/tech/lucassantana/ledger/TestcontainersConfiguration.java) supplies two disposable containers, PostgreSQL and Kafka.
- The [OpenAPI contract](../../src/main/resources/static/openapi.yaml) describes opening an account, reading a balance, depositing funds and transferring funds. The application serves it using Spring Boot's static resource support.

## Decision

Use option 2. Put the single-command demo and both diagrams in the README and expose the contract at `/openapi.yaml`. Reuse the existing test and application dependencies. Keep the local deployment scope established in [ADR 0026](0026-no-public-deployment-cost-map-instead.md).

## Consequences

- The walkthrough exercises the real HTTP API and verifies the outcome using disposable data. It requires JDK 25 and a Docker engine.
- The demo covers a single sequential scenario. The [invariant tests and failure experiments](../results.md) cover concurrency and recovery.
- When an endpoint changes, update its contract and examples alongside the controller. Reviewers can load the contract into a local Swagger UI.
