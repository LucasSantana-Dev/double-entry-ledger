# 0035. Transfer lookup, cursor pagination and compensating reversals

- Status: accepted
- Date: 2026-12-29

## Context

The [phase 9 spec](../specs/2026-12-29-phase-9-ledger-operations/spec.md) adds committed transfer lookup, paginated account statements and full reversals. The ledger already records two opposing entries for each movement. The [V1 migration](../../src/main/resources/db/migration/V1__create_ledger_schema.sql) rejects updates and deletes on entries. The [V4 migration](../../src/main/resources/db/migration/V4__create_statement_schema.sql) indexes the Kafka projection by account and sequence.

## Options

- Look up transfers in the ledger or wait for them to arrive in the Kafka projection. The ledger already holds the committed movement keyed by ID. The projection serves account history and can lag behind a successful write.
- Paginate the statement by offset or by an exclusive sequence cursor. An offset depends on the number of visible rows ahead of it. A sequence cursor gives each page a stable upper bound when a newer line appears.
- Edit the original movement or create a compensating transfer. Editing a movement conflicts with append-only history. A compensation adds two opposing entries and can use the existing outbox and reconciliation path.

## Decision

- Read the transfer and its reversal links directly from the ledger. Return a null sender for deposits so the public representation reveals only customer account IDs.
- Read statement pages from the Kafka projection in descending ledger sequence. Use an exclusive `before` cursor. The default page has 20 lines and the maximum is 100. Read at most `limit + 1` rows to decide whether another page exists.
- Execute reversals as new movements from the original recipient back to the original sender. Accept one full reversal per customer transfer. Use a unique self-reference on `transfers.reversal_of_id` to enforce this rule across concurrent requests with different idempotency keys.
- Write the compensation, both entries, the idempotency key and one outbox event in the same transaction. Use the existing movement event format so both movements appear in the statement after projection.

## Consequences

- The original transfer and reversal remain independently queryable. If the original recipient has spent the funds, the existing nonnegative balance rule can reject a reversal. A failed attempt leaves the transfer eligible for a later retry.
- A client retry with the same key replays the committed receipt. Once a compensation exists, a different key for that original is rejected.
- A page bounds the sequence range it reads. Delayed events may appear behind a cursor already consumed by the client. Restart from the first page to refresh the projected history.
- The new endpoints follow the prototype's local trust model. They require network isolation and disposable data until account-level authorization is implemented.
