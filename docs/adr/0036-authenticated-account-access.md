# ADR 0036 - Authenticated account access

## Status

Accepted for phase 10.

## Context

Phase 9 offered seven ledger operations in a trusted local environment. Clients could identify any customer account by UUID. Phase 10 adds registration, login, revocation and account-level authorization. The owner chose Spring Security with passwords and revocable bearer sessions. The owner also chose to limit reversal requests to the owner of the account returning the funds. The acceptance criteria and full identity contract are in the [phase 10 spec](../specs/2026-12-29-phase-10-account-access/spec.md).

## Decision

- Use a stateless Spring Security filter chain. Registration establishes a unique username and stores a PBKDF2-HMAC-SHA256 hash with a per-password 16-byte salt and 600,000 iterations. Login returns an opaque token from 32 random bytes. PostgreSQL stores its SHA-256 digest and one-hour expiration. Revocation deletes that session's record. Each authenticated request validates its session.
- Set new account ownership from the authenticated principal. Require the owner for an account read, statement, simulated deposit and debit. Allow the owner to credit another user's account through a transfer. Give both owners access to a committed movement. Reversals authorize the owner of the original recipient, because the reversal debits that account.
- Return the same `404` for missing and inaccessible accounts or movements. Perform authorization before replay and scope write keys and their advisory locks to the user ID.
- Preserve historical ledger rows during [Flyway V7](../../src/main/resources/db/migration/V7__add_ledger_identity.sql). Customer accounts created before this phase keep their balances and transfer history. Without an owner, they remain inaccessible over HTTP. The settlement account remains internal. Existing idempotency keys move into a separate legacy namespace.

## Alternatives

- A per-user API key would reduce the onboarding flow to one request. It would couple identity creation to a long-lived credential and omit password-based login.
- Signed self-contained tokens allow local validation. Immediate revocation would still need server-side state. A database-backed opaque token keeps expiration and revocation in the same lookup.
- Reversal limited to two accounts under the same owner would simplify authorization. Requiring the owner of the original recipient preserves cross-user reversals and protects the account that returns money.

## Consequences and verification

- Session validation and account checks add database work to the authenticated request path. Published measurements predate this phase. The deployment smoke test and benchmark clients now sign in through the API with disposable users.
- Cross-user isolation, authenticated replay, revocation, expiry and reversal permissions are covered by integration tests. The tests use PostgreSQL and Kafka in disposable containers.
- The local prototype uses simulated funds. A public deployment would require TLS and abuse controls on registration and sign-in. Operators would also need procedures for account recovery, legacy ownership assignment and expired-session retention.
