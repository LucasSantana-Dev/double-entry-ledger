# Keeping a double-entry ledger responsive under overload

At 1,500 requests per second, one benchmark runner completed 150 transfers per second even though the database continued to balance. On that same runner, a concurrency limiter raised completed transfers to 1,255 per second. The difference came from how long requests were allowed to queue before they could begin a database transaction. [Per-runner results](../benchmarks/2026-11-17-admission-control/results.md#path-effect-same-runner)

## Where requests accumulated

The Java service posts a debit and credit together in PostgreSQL. Its default strategy debits an account with an update that checks for sufficient funds in the same SQL statement. An idempotency record commits with the transfer, so a client that loses a response can use the original key to retrieve the committed result. Those rules protect balances and prevent duplicate movements. [Balance update decision](../adr/0020-default-strategy-conditional-update.md) · [Idempotency design](../adr/0006-idempotency-key-in-postgres.md)

Early throughput tests used a closed workload. Each virtual client waited for its previous response before sending another request. When the service slowed down, requests arrived more slowly. To measure overload, I switched to an open workload with scheduled arrivals independent of response times and measured latency from the scheduled send time. [Load model and latency definition](../adr/0030-breaking-point-slo-open-model.md)

In the breaking-point experiments, there were up to 8,192 requests in progress, most waiting behind 10 database connections. The pool could wait up to 30 seconds for a connection while the benchmark client gave up after 5 seconds. Requests could still occupy resources after their clients timed out. I wanted to see whether limiting work before the pool would keep the service responsive while it continued to commit transfers. [Breaking-point results](../results.md#breaking-point) · [Admission decision](../adr/0033-admission-control-limiter.md)

## Two ways to bound the wait

I ran each configuration on each of five GitHub-hosted runners with four vCPUs. The arms ran in shuffled order within each repetition, so each comparison paired measurements from the same runner. The load generator, service and PostgreSQL shared the VM. The environment used the conditional-update strategy, predated user authentication and ran without a Kafka broker. [Experiment specification](../specs/2026-11-17-admission-control/spec.md) · [Run results](../benchmarks/2026-11-17-admission-control/results.md)

| Configuration | Where a write could wait | Response under overload |
|---|---|---|
| Baseline | Up to 30 seconds to acquire a database connection | Client timeouts at 5 seconds |
| Shorter pool timeout | Up to 1 second to acquire a connection | Server errors without `Retry-After` |
| Concurrency limiter | Up to 100 ms to acquire one of 16 write slots before entering the handler | HTTP 503 with `Retry-After: 1` when all slots stay busy |

The 100 ms setting bounds the wait for an admission slot. Once admitted, a request still pays for database access and transaction execution. Each slot is released in a `finally` block. The implementation now also guards reversals, which were added after the experiment. [Limiter implementation](../../src/main/java/tech/lucassantana/ledger/api/AdmissionFilter.java) · [Reversals decision](../adr/0035-transfer-lookup-statements-and-compensation.md)

## What changed at 1,500 requests per second

The table covers the first two minutes after the jump, with no deliberately hot account. Goodput counts created transfers per second. The p99 is measured over scheduled requests, including fast failures, so read it alongside completed transfers and the error rate. [Benchmark tables](../benchmarks/2026-11-17-admission-control/results.md#arms-under-the-jump-to-1500-reqs)

| Configuration | Median created/s | Median p99 | p99 range across runners | Median error share | Runners within SLO |
|---|---:|---:|---:|---:|---:|
| Baseline | 199 | 5,000 ms | 914 to 5,000 ms | 86.72% | 0 of 5 |
| Shorter pool timeout | 1,297 | 1,078 ms | 1,027 to 1,163 ms | 13.52% | 0 of 5 |
| Concurrency limiter | 1,397 | 126 ms | 116 to 145 ms | 6.84% | 1 of 5 |

The limiter had lower p99 and completed more transfers than the shorter pool timeout on all five paired runners. Four runners still missed the combined objective of p99 at most 500 ms and errors at most 1%. All five limiter runs met that objective during the 1,000 requests per second recovery probe. [Admission decision](../adr/0033-admission-control-limiter.md) · [Capacity definition](../adr/0030-breaking-point-slo-open-model.md)

Rejecting work early has a cost near the threshold. On one runner, the baseline handled 1,200 requests per second without errors and the limiter rejected 1.4% at that rate. I kept the limiter because it improved goodput during the overload jump and gave callers an explicit signal. For an overload response, the caller can wait for the hinted delay and retry the same payload with the same idempotency key. The 16-slot setting is tied to the tested 10-connection pool and needs reevaluation if that pool changes. [Decision and trade-offs](../adr/0033-admission-control-limiter.md)

## Verify the money and the response

The workload checked the ledger after each step. Every step passed the checks across all three arms. The project also exercises double entries, nonnegative customer balances and duplicate submission handling in a seeded invariant suite against PostgreSQL. One recorded run processed 21,975 submissions across 20,000 keys with zero violations of the seven checked invariants. [Admission experiment](../benchmarks/2026-11-17-admission-control/results.md) · [Invariant test results](../results.md#what-the-tests-prove)

A committed transfer also writes its outbox row in the same transaction. The relay can deliver the event more than once, and the statement consumer deduplicates by event ID in the same transaction that applies the projection. Fault injection exercises interrupted delivery and verifies that reconciliation returns to zero differences after recovery. [Outbox and fault-injection results](../results.md#events)

These are historical results from a controlled environment. The current API includes authentication, ownership checks and reversals. Its current capacity requires a fresh measurement with those features enabled. The browser dashboard uses simulated data and a timed queue. The container-backed walkthrough exercises the real HTTP API with PostgreSQL and Kafka. [Browser dashboard](../../dashboard/index.html) · [Run the API walkthrough](../../README.md#run-the-demo)
