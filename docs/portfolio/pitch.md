# Double-entry ledger portfolio pitch

**Lucas Santana · Java backend engineering**

## Résumé

**Double-entry ledger** | Java 25, Spring Boot, Spring Security, PostgreSQL, Kafka, Testcontainers

- Built an authenticated transfer API with account ownership checks, caller-scoped idempotency, append-only journal entries and compensating reversals. A seeded PostgreSQL test recorded zero violations of seven ledger invariants across 21,975 concurrent submissions. [API architecture](../../README.md#architecture) · [Invariant results](../results.md#what-the-tests-prove)
- Evaluated four concurrency strategies. Conditional updates sustained 983 created transfers/s versus 228/s with serializable transactions in a closed workload with 256 clients and 90% of transfers touching one account. [Strategy benchmark](../results.md#benchmark-results)
- Tested bounded write admission in a 1,500 requests/s open-load step. Across five paired CI runners, the limiter recorded 116 to 145 ms p99 versus 1,027 to 1,163 ms for a pool timeout. Excess requests received HTTP 503 with retry guidance. [Experiment and trade-offs](../adr/0033-admission-control-limiter.md)
- Implemented a transactional outbox and an idempotent Kafka statement consumer. Verified zero reconciliation differences after recovery from four injected fault scenarios. [Event tests](../results.md#events)

## Interview opener

> I built a double-entry ledger to see what happens when transfers compete for the same balance, clients retry and Kafka redelivers. The ledger commits the balance changes, paired entries and outbox event in PostgreSQL. A seeded run exercised 21,975 concurrent submissions and found no violations of the seven invariants it checked. Then I compared strategies for overload. In a five-runner paired experiment at 1,500 offered requests per second, write admission had a lower p99 than a shorter connection-pool timeout on each runner. It returned explicit 503s under pressure, and only one limiter run met the full SLO on the initial jump. The project gave me a way to discuss the cost of predictable waiting alongside transaction correctness.

## Interview follow-ups

| Question | Answer to develop | Evidence |
|---|---|---|
| How do two concurrent debits preserve the same balance? | Walk through a conditional debit with a balance predicate. The debit, credit and journal commit together. Discuss the deterministic ordering of account locks. | [Strategy comparison](../results.md#benchmark-results) |
| How is request replay different from Kafka redelivery? | The request key is scoped to the authenticated caller. The consumer records the event ID and its statement lines in one transaction. Describe what happens when the relay publishes and then stops before marking the row. | [Architecture and sequences](../../README.md#architecture) · [Event tests](../results.md#events) |
| Did the concurrency limiter increase capacity? | Describe the shorter wait and the higher successful throughput measured during the paired overload step. The 10-connection pool still bounds concurrent database work. Some requests near capacity received 503s even where the baseline could have served them. | [Admission decision](../adr/0033-admission-control-limiter.md) |
| How should a client retry? | Honor `Retry-After` on overload. Retry with the same authenticated caller, key and payload so an already committed movement is replayed. | [API contract](../../README.md#explore-the-api-locally) |
| Which measurement would you repeat first? | Repeat the historical open-load comparison against the authenticated service with controlled warm-up, paired runs and per-status latency. The phase 7 results predate session and ownership checks. The offline dashboard illustrates the workflow using artificial queue delays. | [Comparison protocol](../benchmarks/2026-11-17-admission-control/results.md) · [Dashboard decision](../adr/0037-interactive-dashboard.md) |

## Rehearsal

1. Open the [slides](slides.html) and the [dashboard](../../dashboard/index.html) before the interview.
2. Reset the dashboard and rehearse a $125.00 transfer from Treasury to Checking using key `manual-1`, a request replay, an event redelivery and the 1,000-request burst. Use the [recorded walkthrough](demo.mp4) if live presentation time is tight.
3. Keep the benchmark table handy for questions about the five-runner range, the full SLO and the effect of 503s. Use the [authenticated walkthrough](../../README.md#run-the-demo) when you have time to demonstrate the actual service.

## LinkedIn draft

A retry should return the original transfer, even if the client missed the first response. I used that requirement to build a double-entry ledger in Java with PostgreSQL and Kafka.

One seeded test sent 21,975 concurrent requests across 20,000 keys. It checked seven invariants directly in PostgreSQL, including paired journal entries, nonnegative customer balances and consistent replays. It found zero violations in that run.

I also tested what happens when traffic jumps to 1,500 requests per second. On five paired CI runners, a write admission limiter kept p99 between 116 and 145 ms, compared with 1,027 to 1,163 ms for a pool timeout. Some requests received HTTP 503 with a retry hint, and only one of the five limiter runs met the full SLO on the initial jump. The result helped me explain a real trade-off between waiting and rejecting excess requests.

The repository includes the load-test data, fault-injection tests and an offline dashboard that illustrates the transfer and event lifecycle.

[Project and results](https://github.com/LucasSantana-Dev/double-entry-ledger)
