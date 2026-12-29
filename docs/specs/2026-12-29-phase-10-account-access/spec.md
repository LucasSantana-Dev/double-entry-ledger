# Phase 10: authenticated account access

## Acceptance criteria

- Authenticate requests to all seven ledger operations. A missing, invalid or revoked credential returns 401. Keep health probes and the OpenAPI document accessible. Do not log credentials or use a shared demo identity.
- Assign account ownership from the authenticated caller when opening an account. Never trust a caller-supplied owner. Existing accounts with no identity and the internal settlement account cannot be claimed through HTTP.
- Only the owner reads an account, views its statement, makes a simulated deposit into it or debits it. Allow a transfer to another user's customer account. Only participants may look up that movement. Return 404 for inaccessible resources without revealing balances or a previous response.
- Check authorization before idempotent replay. Scope keys and their locks by user. Preserve the existing amount rules, balancing, event and retry invariants.
- Exercise distinct users and an unrelated third party, failed operations without side effects, legitimate cross-user transfers, replay isolation and revocation. Use disposable credentials only. Keep the demo, telemetry tests, benchmark clients, deployment smoke script, footprint experiment, README and OpenAPI aligned.
- No public deployment, changes to existing user data outside test containers, or publication as part of this phase.
