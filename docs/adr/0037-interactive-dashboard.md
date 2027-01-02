# ADR 0037 - Interactive dashboard

## Status

Accepted for phase 11.

## Context

The command-line walkthrough verifies real transfers and replay against the authenticated API. A reviewer who wants to interact with that workflow needs JDK 25, Docker and Testcontainers infrastructure for PostgreSQL and Kafka. [Walkthrough setup](../../README.md#run-the-demo)

The phase 11 dashboard should let a reviewer interact with the main scenarios, including a burst of 1,000 submissions, with an entry point that works from a local checkout.

## Decision

Open the dashboard as a static HTML page. Keep the simulated ledger, request keys, event queue and statement projection in the browser tab. Model amounts as integer cents and label the demonstration data and metrics as simulated. Reset replaces the tab state with a reproducible sample.

## Alternatives

| Option | Requirements for a reviewer | Evidence it provides |
|---|---|---|
| Browser simulation | One local HTML entry point and zero application services or credentials | Interactive examples of double-entry accounting, replay, event processing and reconciliation |
| Local API client | JDK 25, Docker, the API, PostgreSQL and Kafka, plus a disposable account and session | Actual authenticated API, database and broker behavior |
| Hosted API client | A deployed API, PostgreSQL and Kafka, plus authentication and abuse controls for public workloads | Live infrastructure behavior with ongoing operations and deployment work |

The existing [Maven build](../../pom.xml), [Compose configuration](../../compose.yaml) and [authenticated API workflow](../../README.md#explore-the-api-locally) document the requirements for a real service. The browser option reduces setup to opening the page and keeps the real service available for integration evidence.

## Consequences and verification

The burst enqueues 1,000 asynchronous requests together in one JavaScript runtime. It releases 20 batches of 50 at 90 ms intervals, alternating $1 transfers between the two accounts with the highest balances. Throughput is successful unique transfers per second, and p95 measures submission through completion, including the simulated queue delay. Both figures illustrate how requests move through that queue and depend on the device and browser scheduler. See the [integration tests and experiments](../results.md) for PostgreSQL contention, broker recovery and Java throughput.

Verify the browser model with `node --test dashboard/ledger.test.js`. Exercise the dashboard from the local file, including the transfer, replay, burst, event flow, reconciliation and reset. [Phase 11 acceptance criteria](../specs/2027-01-01-phase-11-dashboard/spec.md)
