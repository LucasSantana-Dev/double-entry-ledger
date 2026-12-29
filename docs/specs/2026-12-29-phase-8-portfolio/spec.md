# Phase 8: a reproducible portfolio walkthrough

A reviewer should understand the problem, run a verified example with one command and inspect the HTTP contract. Keep the ledger, runtime dependencies and public deployment unchanged. Use local, disposable data.

## Acceptance and ownership

- Demo owner: add LedgerDemoTest under src/test, using the existing Spring Boot and Testcontainers stack. Run with ./mvnw -Dtest=LedgerDemoTest test. Show two accounts, a deposit of 100.00, a transfer of 30.00, its replay, rejection of overspending and final balances of 70.00 and 30.00. Fail on any mismatch.
- Contract owner: document all four existing operations in src/main/resources/static/openapi.yaml with examples and error behavior. Verify the served contract in tests. Allow inspection with Swagger UI without adding a build dependency.
- Documentation owner: revise README.md with the command, expected output, architecture and sequence diagrams, measured results and trade-offs, limitations and phases 6 through 8. Keep detailed evidence linked.
- Lead: integrate all three on the phase branch, check the links, contract, demo and Maven verify. Stop for changes to API semantics or publication.
