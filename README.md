# Double-entry ledger

[![CI](https://github.com/LucasSantana-Dev/double-entry-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/LucasSantana-Dev/double-entry-ledger/actions/workflows/ci.yml)

A Java money transfer service that records each movement as two equal and opposite entries. It uses PostgreSQL transactions to prevent concurrent spending from overdrawing an account, and idempotency keys to keep client retries from moving money twice.

Java 25, Spring Boot 4.1, PostgreSQL 18, Kafka, Testcontainers, OpenTelemetry and Grafana.

## Run the demo

With JDK 25 and Docker running, execute this command from the repository root.

```bash
./mvnw -q -Dtest=LedgerDemoTest test
```

The walkthrough starts the HTTP service with disposable PostgreSQL and Kafka containers. It checks each response and verifies the final balances. [Walkthrough decision](docs/adr/0034-portfolio-walkthrough.md)

```text
Opened two accounts with 0.00 each.
Deposited 100.00 into account A.
Transferred 30.00 from account A to account B.
Replayed the same transfer (Idempotent-Replayed: true).
Rejected overspending (HTTP 422).
Final balances: account A 70.00, account B 30.00.
```

If Testcontainers cannot find Docker with the Colima context, pass its socket explicitly for this run.

```bash
DOCKER_HOST="$(docker context inspect colima --format '{{.Endpoints.docker.Host}}')" \
TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock \
./mvnw -q -Dtest=LedgerDemoTest test
```

## Measured results

| Scenario | Observed result |
|---|---|
| Seeded concurrent workload with duplicate submissions | 21,975 submissions across 20,000 keys, with zero violations of the seven checked ledger invariants. [Invariant test results](docs/results.md#what-the-tests-prove) |
| Closed workload with 256 clients and 90% of transfers touching one account | The default conditional update created 983 transfers/s versus 228/s for serializable transactions, with zero HTTP 503 responses for the conditional update in this benchmark. [Strategy comparison](docs/results.md#benchmark-results) |
| Open workload jumping to 1,500 requests/s without a hot account | Across five paired CI runners, p99 was 116 to 145 ms with a concurrency limiter versus 1,027 to 1,163 ms with a pool timeout. The limiter rejected excess requests with HTTP 503 and `Retry-After`. [Admission control experiment](docs/adr/0033-admission-control-limiter.md) |
| Broker outage, interrupted publish bookkeeping, consumer crash and duplicate delivery | Each committed movement produced one outbox row. Kafka delivery was at least once, and the idempotent consumer applied each event once to the statement. Reconciliation found zero differences after recovery. [Fault-injection results](docs/results.md#events) |

The default conditional update checks available funds in the same SQL statement that debits the account. The limiter bounds time spent waiting for a write slot. It preserves throughput during overload at the cost of rejecting some requests near capacity. [Design decisions](docs/results.md#design-decisions)

## Architecture

```mermaid
flowchart LR
    client[HTTP client] --> api[Spring Boot API]
    api -->|One write transaction| db[("PostgreSQL ledger and outbox")]
    db -->|Read pending events| relay[Outbox relay]
    relay --> kafka[Kafka]
    kafka --> consumer[Statement consumer]
    consumer -->|Deduplicate and apply| statement[("PostgreSQL statement projection")]
    db --> reconcile[Reconciliation]
    statement --> reconcile
```

The ledger and statement projection use separate tables in the same PostgreSQL database. The outbox relay can send an event twice if it crashes after publishing and before recording success. The consumer stores the event ID and applies the statement lines in the same transaction. [Event design](docs/results.md#events)

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Transfer API
    participant D as PostgreSQL
    C->>A: POST /transfers with key K
    A->>D: Reserve K, debit and credit, append entries and outbox
    D-->>A: Commit original transfer
    A-->>C: 201 Created
    C->>A: Repeat same request with key K
    A->>D: Look up the committed transfer for K
    D-->>A: Original transfer
    A-->>C: 201 Created with Idempotent-Replayed true
```

One Grafana Tempo trace follows an HTTP transfer through SQL, outbox publication and statement processing. [Traces, metrics and kind deployment](docs/results.md#observability-and-deployment)

![Grafana Tempo trace spanning the HTTP request, SQL, outbox relay, Kafka send and statement consumer](docs/images/phase-4-trace.png)

## Explore the API locally

```bash
./mvnw spring-boot:test-run
```

The API listens on port 8080 with disposable PostgreSQL and Kafka containers. The [OpenAPI contract](src/main/resources/static/openapi.yaml) covers all seven operations and is served at [localhost:8080/openapi.yaml](http://localhost:8080/openapi.yaml). Open the YAML in a local Swagger UI to browse the operations, schemas and examples.

| Operation | Purpose |
|---|---|
| `POST /accounts` | Open a customer account |
| `GET /accounts/{id}` | Read an account and its current balance |
| `POST /deposits` | Credit a customer account from the internal settlement account |
| `POST /transfers` | Move funds between customer accounts |
| `GET /transfers/{id}` | Inspect a committed movement and its reversal links |
| `GET /accounts/{id}/statement` | Read projected statement lines, newest first |
| `POST /transfers/{id}/reversals` | Return the full amount of a customer transfer |

Deposits, transfers and reversals require `Idempotency-Key`. Pass amounts as decimal strings such as `"100.00"`. For a timeout or an in-progress `409`, retry with the same key and request. For `503`, wait for the `Retry-After` interval first. A `422` can report insufficient funds, an invalid transfer, a prior reversal or a key reused for a different request.

### Follow a transfer through reversal

With the local server running and `jq` available, open two disposable accounts, fund the first, and inspect a transfer before reversing it.

```bash
api=http://localhost:8080
alice=$(curl -fsS -X POST "$api/accounts" | jq -r .id)
bob=$(curl -fsS -X POST "$api/accounts" | jq -r .id)
deposit_key=$(uuidgen)
transfer_key=$(uuidgen)
reversal_key=$(uuidgen)

curl -fsS -X POST "$api/deposits" \
  -H "Idempotency-Key: $deposit_key" -H 'Content-Type: application/json' \
  -d "{\"accountId\":\"$alice\",\"amount\":\"100.00\"}"

transfer_id=$(curl -fsS -X POST "$api/transfers" \
  -H "Idempotency-Key: $transfer_key" -H 'Content-Type: application/json' \
  -d "{\"fromAccountId\":\"$alice\",\"toAccountId\":\"$bob\",\"amount\":\"30.00\"}" | jq -r .id)

curl -fsS "$api/transfers/$transfer_id" | jq .
curl -fsS -X POST "$api/transfers/$transfer_id/reversals" \
  -H "Idempotency-Key: $reversal_key" | jq .
curl -fsS "$api/transfers/$transfer_id" | jq .
curl -fsS "$api/accounts/$alice/statement?limit=2" | jq .
```

The reversal transfers `30.00` back to Alice and records a new operation. The original now has `reversedById` and the reversal has `reversalOfId`. Repeat the POST with the same key to replay its receipt. A new key for an already reversed transfer returns `422`. Reversals are full, apply only to transfers between customers, and require sufficient funds in the original recipient's account. Send the request without a body.

Statement lines arrive asynchronously from Kafka. Once the projection catches up, Alice's statement contains `30.00`, `-30.00` and `100.00` in descending ledger sequence. To continue from a response whose `nextBefore` is 101, request `?limit=2&before=101` on the same account. A null `nextBefore` marks the end of the currently visible rows. Start again without `before` to refresh and see delayed lines. [API and ledger decisions](docs/adr/0035-transfer-lookup-statements-and-compensation.md)

## Verification and limits

- Run `./mvnw verify` for the full build and tests. If Docker runs out of memory while several test contexts keep their own brokers alive, run `./mvnw verify -Dspring.test.context.cache.maxSize=1`. This trades extra startup time for lower memory use.
- Use `./mvnw test -Dtest=ConcurrentTransfersInvariantTest -Dledger.invariant.operations=20000 -Dledger.invariant.seed=7` for the larger invariant workload.
- Run `docker compose up -d --build` for the API and Grafana. Use Docker on a trusted local network and keep the demo data disposable. [Compose and dashboard walkthrough](docs/results.md#running-it-locally)
- Any client that can reach the API can read or modify customer accounts. Keep the prototype on a trusted local network with disposable data.
- Throughput depends on the workload and runner CPU. The contention and overload benchmarks ran on shared CI hardware without a Kafka broker. [Benchmark methods and limitations](docs/results.md#breaking-point)
- The application, PostgreSQL and Kafka used a combined 1,600 MiB of container memory limits in the footprint experiment. [Footprint, startup and cost measurements](docs/results.md#footprint-and-cost)

## Roadmap

| Phase | Delivered |
|---|---|
| 1 | Double-entry transfers, idempotency and invariant tests |
| 2 | Four concurrency strategies and virtual thread benchmarks |
| 3 | Transactional outbox, idempotent statements, reconciliation and fault injection |
| 4 | Traces, metrics and Kubernetes verification in CI |
| 5 | Container memory, startup and cost measurements |
| 6 | Capacity measurement under an open workload |
| 7 | Comparison of overload controls and selection of the concurrency limiter |
| 8 | Verified walkthrough, OpenAPI contract and architecture diagrams |
| 9 | Transfer lookup, cursor-paginated statements and full compensating reversals |

Read the [results](docs/results.md), the [decision records](docs/adr/) or the [technical write-up](docs/writeup/2026-11-16-ledger-consistency-under-concurrency-and-failure.md) for the experiments and trade-offs.
