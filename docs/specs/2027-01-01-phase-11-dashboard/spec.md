# Phase 11 interactive dashboard

Build a standalone, interactive portfolio demo that lets a reviewer follow a transfer from its ledger entries to the statement projection and compare a worked example with a burst of requests.

## Acceptance criteria

- Open `dashboard/index.html` directly in a modern browser. Use browser-native HTML, CSS and JavaScript with no dependencies, backend, credentials, network access or build step. Label the dashboard, data, Kafka flow and performance figures as simulated.
- Seed a reproducible scenario. Let viewers create accounts and transfer amounts in integer cents. Reject invalid or unfunded movements without writing entries or events. Show the debit and credit for committed transfers.
- Replay a request with the same idempotency key and show that the transfer, entries and event are applied once. Reject a different payload with a previously used key.
- Provide one action to submit 1,000 transfers through the browser simulation and show progress and outcomes. Report measured browser throughput and latency, plus reconciliation results. Keep the workload bounded and the display responsive.
- Visualize the simulated Kafka flow from outbox through publication to statement projection. Make clear that duplicate delivery can occur and the consumer applies each event once.
- Reconcile journal and projected state so the viewer can check consistency. Provide a reset to the seeded state. Keep all state in memory in the active page.
- Make the dashboard usable on mobile and desktop, with labeled controls, keyboard access and accessible progress and feedback. Cover core invariants and the scenario workflows with Node built-in tests. CI checks the dashboard JavaScript syntax and runs the model tests with the runner's preinstalled Node.
- Link the dashboard prominently from the README alongside the authenticated API walkthrough. Keep the Java service and real infrastructure available through the existing local workflow. No publication or deployment is part of this phase.
