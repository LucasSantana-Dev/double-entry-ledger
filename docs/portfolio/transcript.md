# Ledger Lab demo transcript

[Watch the 62-second walkthrough](demo.mp4). The recording is silent and has English captions. All interactions use the offline dashboard and simulated data.

| Time | On screen |
|---|---|
| 00:00 | Ledger Lab starts with four accounts and eight seeded transfers. |
| 00:06 | Open New transfer and enter $125.00. The form shows Treasury as the sender, Checking as the recipient and `manual-1` as the idempotency key. |
| 00:16 | The journal shows transfer `TX-0009`. Transfer details show a $125.00 debit to Treasury and a matching credit to Checking. The simulated event moves from the outbox through Kafka to the statement. |
| 00:22 | Select Replay request. The dashboard reports that it reused the original transfer, two entries and event. |
| 00:29 | Select Redeliver event. The statement consumer ignores the duplicate and leaves statement balances unchanged. |
| 00:36 | Select Run 1,000 transfers. The browser queues the simulated requests and displays progress, successful transfers per second and p95 latency. The timing includes the simulation's artificial queue. |
| 00:46 | The burst reports 1,000 committed transfers and zero rejected requests. Select Reconcile. The dashboard reports that the journal and statements agree once delivery finishes. |
| 00:56 | The walkthrough closes with the repository address and the local entry point. |

## Reproduce the walkthrough

Open [dashboard/index.html](../../dashboard/index.html) in a modern browser. Select **Reset** to restore the same seeded accounts and transfers. Under **Transfer journal**, select **New transfer** and enter **125.00**. Keep Treasury, Checking and the generated key. Select **Send transfer**. Review the entries in **Transfer details** and wait for the **Statement** stage. Select **Replay request**, then **Redeliver event**.

Select **Run 1,000 transfers** at the top of the page. When the run completes, select **Reconcile** in **Transfer details**. The status switches to **Balanced. Journal and statements agree.** after the remaining events reach the statement. [Java API walkthrough](../../README.md#run-the-demo)
