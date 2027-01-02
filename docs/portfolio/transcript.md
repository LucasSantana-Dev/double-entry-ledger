# Ledger Lab demo transcript

[Watch the 61-second walkthrough](demo.mp4). The recording is silent and has English captions. It shows the Encaixe identity and uses the offline dashboard with simulated data.

| Time | On screen |
|---|---|
| 00:00 | Ledger Lab starts with four accounts and eight seeded transfers. |
| 00:06 | Open New transfer and enter $125.00. The form shows Treasury as the sender, Checking as the recipient and `manual-1` as the idempotency key. |
| 00:14 | Select `TX-0009` in the journal. The transfer details show a debit of −$125.00 from Treasury and a credit of +$125.00 to Checking. The simulated event moves from the outbox through Kafka to the statement. |
| 00:21 | Select Replay request. The dashboard reports that it reused the original transfer, two entries and event. |
| 00:28 | Select Redeliver event. The statement consumer skips the duplicate and leaves statement balances unchanged. |
| 00:35 | Select Run 1,000 transfers. While the run is active, the button changes to Stop and displays progress. The browser reports successful transfers per second and p95 latency, including time spent in the artificial queue. |
| 00:45 | The burst reports 1,000 committed transfers and zero rejected requests. Select Reconcile. The dashboard reports that the journal and statements agree once delivery finishes. |
| 00:55 | The walkthrough closes with the repository address and the local entry point. |

## Reproduce the walkthrough

Open [dashboard/index.html](../../dashboard/index.html) in a modern browser. Select **Reset** and confirm with **Reset simulation** to restore the seeded accounts and transfers. Under **Transfer journal**, select **New transfer** and enter **125.00**. Keep Treasury, Checking and the generated key. Select **Send transfer**, then select **TX-0009** in the journal. Review the signed entries under **Transfer details** and wait for the **Statement** stage. Select **Replay request**, then **Redeliver event**.

Select **Run 1,000 transfers** at the top of the page. Let the run finish, then select **Reconcile** in **Transfer details**. The status switches to **Balanced. Journal and statements agree.** after the remaining events reach the statement. [Java API walkthrough](../../README.md#run-the-demo)
