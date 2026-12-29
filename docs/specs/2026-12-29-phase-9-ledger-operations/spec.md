# Phase 9: transfer lookup, statements and compensating reversals

Preserve the phase 1 invariants, existing responses and Kafka event format. Keep this a local prototype. Account ownership and authorization are separate work.

## HTTP acceptance criteria

- GET /transfers/{id} returns 200 with id, type (TRANSFER, DEPOSIT, REVERSAL), fromAccountId (null for deposit), toAccountId, amount, createdAt, reversalOfId and reversedById (nullable). Read committed ledger data directly. Unknown IDs return 404 with /problems/transfer-not-found. Never expose the settlement account ID or idempotency keys.
- GET /accounts/{id}/statement reads the Kafka projection in descending ledger sequence. Query parameters limit (1 to 100, default 20) and before (optional exclusive positive int64 sequence). Return 200 with items (transferId, sequence, signed decimal string amount, occurredAt) and nextBefore (last returned sequence if more rows exist, otherwise null). Fetch at most limit + 1 lines. Unknown and settlement accounts return 404. Invalid input returns 400. Newer arrivals do not shift later pages. Document eventual consistency and refresh for delayed events.
- POST /transfers/{id}/reversals takes Idempotency-Key and no body. Always reverse the full original transfer between customers. Return 201 with the existing transfer receipt fields plus reversalOfId. Replaying the same operation with the same key returns 201 with Idempotent-Replayed. Existing write errors apply. 404 for unknown transfer. 422 for deposits, reversals, already reversed transfers with another key, insufficient funds or key mismatch. A concurrent conflict may return 409. Preserve admission control and bounded retries.
- Flyway V6 adds nullable transfers.reversal_of_id with unique self reference. A reversal uses the same transaction as its two entries, key and one outbox event. One compensation per original across competing keys. No mutation of previous movements. Failure leaves no effects.

## Delivery and verification

The write owner handles V6, reversal, errors and write tests. The read owner handles both queries and read tests with the above SQL contract. Documentation owner handles ADRs, README, OpenAPI and its coverage test. Lead integrates, verifies HTTP and persistence tests, concurrent attempts, projection, documentation and full Maven build. Keep changes local to this branch.
