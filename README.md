# Double-entry ledger

**[Try Ledger Lab in your browser](https://lucassantana-dev.github.io/double-entry-ledger/)**

The demo uses simulated data and runs without setup or sign-in.

[![CI](https://github.com/LucasSantana-Dev/double-entry-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/LucasSantana-Dev/double-entry-ledger/actions/workflows/ci.yml)

A Java money transfer service that records each movement as two equal and opposite entries. It uses PostgreSQL transactions to prevent concurrent spending from overdrawing an account, and idempotency keys to keep client retries from moving money twice.

Java 25, Spring Boot 4.1, Spring Security, PostgreSQL 18, Kafka, Testcontainers, OpenTelemetry and Grafana.

## Project walkthrough

[![Ledger Lab walkthrough preview showing the dashboard and transfer journal](docs/portfolio/preview.jpg)](docs/portfolio/demo.mp4)

The video follows a simulated transfer through its journal entries, request replay and statement reconciliation. Download the MP4 to play it locally. [Video transcript](docs/portfolio/transcript.md)

| Material | Open |
|---|---|
| Technical article on the 1,500 requests/s overload experiment | [Keeping a double-entry ledger responsive under overload](docs/writeup/admission-control.md) |
| Interview presentation | [Offline slides](docs/portfolio/slides.html) · [PDF](docs/portfolio/slides.pdf) |
| Professional summary | [Interview pitch, résumé bullets and LinkedIn draft](docs/portfolio/pitch.md) |

## Interactive dashboard

To try a transfer, send $125 from Treasury to Checking. The journal shows a $125 debit from Treasury and a $125 credit to Checking. Choose **Replay request** to see the same transfer returned without a second debit or credit. Once the event reaches **Statement**, choose **Reconcile** to confirm that the journal and statement balances agree.

You can also create accounts, follow events from the outbox to the statement, or run a burst of 1,000 simulated requests. To run the same demo offline, open [dashboard/index.html](dashboard/index.html) from a local checkout.

The dashboard runs with disposable data in the browser tab. The burst queues 1,000 asynchronous submissions together, then releases 20 groups of 50 at 90 ms intervals. The requests alternate $1 transfers between the two accounts with the highest balances. Throughput counts successful unique transfers per second. The p95 latency includes the simulated queue delay. Run `node --test dashboard/ledger.test.js` from the repository root to verify the model. For Java ledger measurements, see the [benchmark results](docs/results.md#benchmark-results). [Dashboard decision](docs/adr/0037-interactive-dashboard.md)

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

These measurements predate Spring Security and the account ownership checks introduced in phase 10.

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
    client[HTTP client] --> auth[Spring Security]
    auth --> api[Spring Boot API]
    auth -->|Validate session| identity[("PostgreSQL users and sessions")]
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
    C->>A: POST /transfers with bearer credentials and key K
    A->>D: Check source owner, reserve caller's K, record movement
    D-->>A: Commit original transfer
    A-->>C: 201 Created
    C->>A: Repeat with the same identity and key K
    A->>D: Check source owner and look up caller's committed transfer
    D-->>A: Original transfer
    A-->>C: 201 Created with Idempotent-Replayed true
```

One Grafana Tempo trace follows an HTTP transfer through SQL, outbox publication and statement processing. [Traces, metrics and kind deployment](docs/results.md#observability-and-deployment)

![Grafana Tempo trace spanning the HTTP request, SQL, outbox relay, Kafka send and statement consumer](docs/images/phase-4-trace.png)

## Explore the API locally

```bash
./mvnw spring-boot:test-run
```

The API listens on port 8080 with disposable PostgreSQL and Kafka containers. Open the [OpenAPI contract](src/main/resources/static/openapi.yaml) at [localhost:8080/openapi.yaml](http://localhost:8080/openapi.yaml) or load it into a local Swagger UI.

| Operation | Access |
|---|---|
| `POST /users` | Register a username and password |
| `POST /sessions` | Sign in with a username and password for a one-hour bearer session |
| `DELETE /sessions/current` | Revoke the session used in the request |
| `POST /accounts` | Open an account owned by the signed-in user |
| `GET /accounts/{id}` | Read the signed-in user's account and balance |
| `POST /deposits` | Make a simulated deposit into the signed-in user's account |
| `POST /transfers` | Debit the signed-in user's account and credit any active customer account |
| `GET /transfers/{id}` | Inspect a movement as a participant, including its reversal links |
| `GET /accounts/{id}/statement` | Read the signed-in user's statement, newest first |
| `POST /transfers/{id}/reversals` | Return the full amount as the owner of the original recipient account |

Supply the session token in the Authorization header using the Bearer scheme. Missing, invalid, expired or revoked credentials receive `401`. An authenticated request for an inaccessible account or transfer receives `404`.

Deposits, transfers and reversals require `Idempotency-Key`. Keys are scoped to the signed-in user and checked after authorization. Pass amounts as decimal strings such as `"100.00"`. For a timeout or an in-progress `409`, retry as the same user with the same key and request. For `503`, wait for the `Retry-After` interval first. A `422` can report insufficient funds, an invalid transfer, a prior reversal or a key reused for a different request.

### Follow a transfer through reversal

With the local server running and `jq` available, register two disposable users, fund Alice's account and send Bob a transfer. Bob can then return the funds. The shell example keeps credentials in local variables and sends them to curl over pipes.

```bash
(
set +x
set -euo pipefail
api=http://localhost:8080

new_session() {
  local credentials
  credentials=$(printf '{"username":"%s-%s","password":"%s"}' "$1" "$(uuidgen)" "$(uuidgen)")
  printf '%s' "$credentials" |
    curl -fsS -H 'Content-Type: application/json' --data-binary @- "$api/users" >/dev/null
  printf '%s' "$credentials" |
    curl -fsS -H 'Content-Type: application/json' --data-binary @- "$api/sessions" | jq -er .token
}

ledger_request() {
  local session="$1"
  shift
  printf 'Authorization: Bearer %s\n' "$session" | curl -fsS -H @- "$@"
}

alice_session=$(new_session alice)
bob_session=$(new_session bob)
alice=$(ledger_request "$alice_session" -X POST "$api/accounts" | jq -er .id)
bob=$(ledger_request "$bob_session" -X POST "$api/accounts" | jq -er .id)

ledger_request "$alice_session" -X POST "$api/deposits" \
  -H "Idempotency-Key: $(uuidgen)" -H 'Content-Type: application/json' \
  -d "{\"accountId\":\"$alice\",\"amount\":\"100.00\"}" | jq .

transfer_id=$(ledger_request "$alice_session" -X POST "$api/transfers" \
  -H "Idempotency-Key: $(uuidgen)" -H 'Content-Type: application/json' \
  -d "{\"fromAccountId\":\"$alice\",\"toAccountId\":\"$bob\",\"amount\":\"30.00\"}" | jq -er .id)

ledger_request "$alice_session" "$api/transfers/$transfer_id" | jq .
ledger_request "$bob_session" -X POST "$api/transfers/$transfer_id/reversals" \
  -H "Idempotency-Key: $(uuidgen)" | jq .
ledger_request "$alice_session" "$api/transfers/$transfer_id" | jq .
ledger_request "$alice_session" "$api/accounts/$alice/statement?limit=2" | jq .

ledger_request "$alice_session" -X DELETE "$api/sessions/current"
ledger_request "$bob_session" -X DELETE "$api/sessions/current"
)
```

The reversal transfers `30.00` back to Alice and records a new operation. The original now has `reversedById` and the reversal has `reversalOfId`. Repeat the POST with the same key to replay its receipt. A new key for an already reversed transfer returns `422`. Reversals are full, apply only to transfers between customers, and require sufficient funds in the original recipient's account. Send the request without a body.

Statement lines arrive asynchronously from Kafka. Once the projection catches up, Alice's statement contains `30.00`, `-30.00` and `100.00` in descending ledger sequence. To continue from a response whose `nextBefore` is 101, request `?limit=2&before=101` on the same account. A null `nextBefore` marks the end of the currently visible rows. Start again without `before` to refresh and see delayed lines. [API and ledger decisions](docs/adr/0035-transfer-lookup-statements-and-compensation.md)

## Verification and limits

- Run `./mvnw verify` for the full build and tests. If Docker runs out of memory while several test contexts keep their own brokers alive, run `./mvnw verify -Dspring.test.context.cache.maxSize=1`. This trades extra startup time for lower memory use.
- Use `./mvnw test -Dtest=ConcurrentTransfersInvariantTest -Dledger.invariant.operations=20000 -Dledger.invariant.seed=7` for the larger invariant workload.
- Run `docker compose up -d --build` for the API and Grafana. Use Docker on a trusted local network and keep the demo data disposable. [Compose and dashboard walkthrough](docs/results.md#running-it-locally)
- Keep the prototype on a trusted local network with disposable data. The demo uses plaintext HTTP on localhost. Internet exposure would require TLS, registration and sign-in rate limits, and an operational account recovery policy.
- The migration keeps customer accounts created before phase 10 and their ledger records. Those accounts have no owner and are inaccessible through the API. New registrations cannot claim them. [Identity and authorization decisions](docs/adr/0036-authenticated-account-access.md)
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
| 10 | Registration, revocable sessions, account ownership and cross-user isolation tests |
| 11 | Interactive browser dashboard for transfers, retries, event delivery and reconciliation |
| 12 | Technical article, recorded dashboard walkthrough and interview materials |

Read the [results](docs/results.md), the [decision records](docs/adr/) or the [technical write-up](docs/writeup/2026-11-16-ledger-consistency-under-concurrency-and-failure.md) for the experiments and trade-offs.
