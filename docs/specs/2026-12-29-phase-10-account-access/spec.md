# Phase 10: authenticated account access

## Acceptance criteria

- Authenticate requests to all seven ledger operations. A missing, invalid or revoked credential returns 401. Keep health probes and the OpenAPI document accessible. Do not log credentials or use a shared demo identity.
- Assign account ownership from the authenticated caller when opening an account. Never trust a caller-supplied owner. Existing accounts with no identity and the internal settlement account cannot be claimed through HTTP.
- Only the owner reads an account, views its statement, makes a simulated deposit into it or debits it. Allow a transfer to another user's customer account. Only participants may look up that movement. Return 404 for inaccessible resources without revealing balances or a previous response.
- Check authorization before idempotent replay. Scope keys and their locks by user. Preserve the existing amount rules, balancing, event and retry invariants.
- Exercise distinct users and an unrelated third party, failed operations without side effects, legitimate cross-user transfers, replay isolation and revocation. Use disposable credentials only. Keep the demo, telemetry tests, benchmark clients, deployment smoke script, footprint experiment, README and OpenAPI aligned.
- No public deployment, changes to existing user data outside test containers, or publication as part of this phase.

## Identity contract

- Spring Security with a stateless HTTP security chain. POST /users accepts JSON username (3 to 64 ASCII letters, digits, underscore or hyphen), password (12 to 128 characters). Return 201 with userId (UUID) and username. Duplicate username returns 409. Store only an adaptive salted password hash. No default credentials.
- POST /sessions with the same credentials returns 200 with userId, token (random opaque credential) and expiresAt (UTC instant, 1 hour lifetime). Reject wrong credentials with a generic 401. Authenticate ledger requests through the Authorization header using the standard bearer scheme. DELETE /sessions/current returns 204 and revokes that session immediately. Store a token digest only. Use Cache-Control: no-store. Keep health, OpenAPI and identity creation public. Metrics for benchmarks require authentication if enabled.
- A reversal debits the original recipient, so only that account owner may authorize it. Both participants can read the original and compensation. A nonparticipant receives 404. Apply existing 422 eligibility rules for visible deposits and reversals.
- Pre-existing ownerless accounts remain inaccessible. Never assign them to the first registrant or allow incoming transfers to them. Leave internal service tests independent of HTTP principals. Use an owner UUID prefix plus colon in the stored HTTP idempotency key. Isolate preexisting keys on migration.
- Implementation units: production and migration, integration tests and demo, external clients and documentation. Merge locally and validate as one change.
