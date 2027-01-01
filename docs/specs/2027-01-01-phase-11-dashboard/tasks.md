# Phase 11 verification checklist

- Open the local dashboard file with networking unavailable and verify that the seeded accounts and actions are available.
- Create a simulated account, make a transfer and compare its two journal entries. Verify that duplicate replay returns the original movement and that invalid transfers leave state unchanged.
- Run the 1,000-transfer burst and check progress, outcomes, browser timing and reconciliation.
- Inspect outbox, publication and the statement projection. Exercise duplicate event delivery and confirm that the projection only applies the event once.
- Reset to the reproducible seed and confirm that prior operations and metrics clear.
- Check narrow and wide layouts, keyboard operation, accessible labels and status updates.
- Run the Node built-in tests and verify the documented entry point and roadmap.
