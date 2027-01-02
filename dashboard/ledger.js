"use strict";

class LedgerInputError extends Error {
    constructor(message, field) {
        super(message);
        this.field = field;
    }
}

globalThis.Ledger = class Ledger {
    #accounts = new Map();
    #transfers = [];
    #byKey = new Map();
    #byId = new Map();
    #outbox = [];
    #published = [];
    #applied = new Set();
    #openingTotal = 0;
    #burstNumber = 0;
    #running = false;
    #metrics = { completed: 0, failed: 0, replays: 0, cancelled: 0, tps: 0, p95: 0, series: [] };

    constructor() {
        const treasury = this.create("Treasury", 2_500_000).id;
        const checking = this.create("Checking", 480_000).id;
        const savings = this.create("Savings", 750_000).id;
        const operations = this.create("Operations", 320_000).id;
        const seeds = [
            [treasury, checking, 45_000],
            [checking, savings, 18_500],
            [treasury, operations, 24_800],
            [operations, savings, 9_200],
            [savings, checking, 7_500],
            [checking, operations, 12_750],
            [operations, treasury, 3_400],
            [treasury, savings, 31_250],
        ];
        seeds.forEach(([from, to, amount], i) => this.transfer(from, to, amount, "seed-" + (i + 1)));
        this.tick();
        this.tick();
    }

    get accounts() {
        return Array.from(this.#accounts.values(), account => ({ ...account }));
    }

    get transfers() {
        return this.#transfers.map(transfer => this.#snapshot(transfer));
    }

    get metrics() {
        return { ...this.#metrics, series: [...this.#metrics.series] };
    }

    create(name, openingCents) {
        const label = typeof name === "string" ? name.trim() : "";
        if (!label || label.length > 80) {
            throw new LedgerInputError("Enter an account name from 1 to 80 characters.", "name");
        }
        if (!Number.isSafeInteger(openingCents) || openingCents < 0) {
            throw new LedgerInputError("Opening balance must be a nonnegative whole number of cents.", "opening");
        }
        // Bound the sum of every account so reconciliation can also sum differences exactly.
        if (openingCents > Math.floor(Number.MAX_SAFE_INTEGER / 2) - this.#openingTotal) {
            throw new LedgerInputError("This opening balance exceeds the simulation limit.", "opening");
        }
        const id = "A-" + String(this.#accounts.size + 1).padStart(3, "0");
        const account = { id, name: label, openingCents, balance: openingCents, projectedBalance: openingCents };
        this.#accounts.set(id, account);
        this.#openingTotal += openingCents;
        return { ...account };
    }

    transfer(from, to, cents, key) {
        const source = this.#accounts.get(from);
        const destination = this.#accounts.get(to);
        if (!source || !destination || from === to) {
            throw new LedgerInputError("Choose two different accounts.", source ? "to" : "from");
        }
        if (!Number.isSafeInteger(cents) || cents <= 0) {
            throw new LedgerInputError("Transfer amount must be a positive whole number of cents.", "amount");
        }
        const token = typeof key === "string" ? key.trim() : "";
        if (!token || token.length > 128) {
            throw new LedgerInputError("Enter an idempotency key from 1 to 128 characters.", "key");
        }
        const existing = this.#byKey.get(token);
        if (existing) {
            if (existing.from !== from || existing.to !== to || existing.amount !== cents) {
                throw new LedgerInputError("This idempotency key already belongs to a different transfer.", "key");
            }
            return { transfer: this.#snapshot(existing), replay: true };
        }
        if (source.balance < cents) {
            throw new LedgerInputError("The source account has insufficient funds.", "amount");
        }

        // This synchronous commit is atomic within the browser event loop.
        const id = "TX-" + String(this.#transfers.length + 1).padStart(4, "0");
        const entries = [
            { accountId: from, direction: "debit", amount: cents },
            { accountId: to, direction: "credit", amount: cents },
        ];
        const transfer = { id, from, to, amount: cents, key: token, stage: 0, entries };
        source.balance -= cents;
        destination.balance += cents;
        this.#transfers.push(transfer);
        this.#byKey.set(token, transfer);
        this.#byId.set(id, transfer);
        this.#outbox.push(transfer);
        return { transfer: this.#snapshot(transfer), replay: false };
    }

    tick() {
        const deliveries = this.#published;
        this.#published = this.#outbox;
        this.#outbox = [];
        for (const event of this.#published) {
            event.stage = 1;
        }
        for (const event of deliveries) {
            this.#apply(event);
        }
    }

    redeliver(transferId) {
        const event = this.#byId.get(transferId);
        if (!event || event.stage !== 2) {
            throw new LedgerInputError("Wait for this event to reach the statement before redelivering it.");
        }
        return this.#apply(event);
    }

    reconcile() {
        const balances = new Map(Array.from(this.#accounts.values(), ({ id, openingCents }) => [id, openingCents]));
        for (const transfer of this.#transfers) {
            for (const { accountId, direction, amount } of transfer.entries) {
                const change = direction === "debit" ? -amount : amount;
                balances.set(accountId, balances.get(accountId) + change);
            }
        }
        let drift = 0;
        let projectionDrift = 0;
        for (const { id, balance, projectedBalance } of this.#accounts.values()) {
            drift += Math.abs(balance - balances.get(id));
            projectionDrift += Math.abs(projectedBalance - balances.get(id));
        }
        const pending = this.#outbox.length + this.#published.length;
        return { ok: drift === 0 && projectionDrift === 0 && pending === 0, drift, projectionDrift, pending };
    }

    async burst(onProgress = () => {}, signal) {
        if (this.#running) {
            throw new LedgerInputError("A burst is already running.");
        }
        this.#running = true;
        this.#metrics = { completed: 0, failed: 0, replays: 0, cancelled: 0, tps: 0, p95: 0, series: [] };
        const count = 1_000;
        const pending = new Map();
        const cancelPending = () => {
            for (const [timer, release] of pending) {
                clearTimeout(timer);
                release(false);
            }
            pending.clear();
        };
        try {
            if (signal?.aborted) {
                this.#metrics.cancelled = count;
                return this.metrics;
            }
            signal?.addEventListener("abort", cancelPending, { once: true });
            const batchSize = 50;
            const batchDelay = 90;
            const [first, second] = this.accounts.sort((a, b) => b.balance - a.balance);
            let prefix;
            do {
                prefix = "burst-" + (++this.#burstNumber) + "-";
            } while (Array.from({ length: count }, (_, i) => prefix + (i + 1)).some(key => this.#byKey.has(key)));

            // Submit all requests at once. A timed gate per batch models queue delays.
            const started = performance.now();
            const latencies = [];
            let previousSample = started;
            const batches = Array.from({ length: count / batchSize }, async (_, batch) => {
                const offset = batch * batchSize;
                const gate = new Promise(resolve => {
                    const timer = setTimeout(() => {
                        pending.delete(timer);
                        resolve(true);
                    }, (batch + 1) * batchDelay);
                    pending.set(timer, resolve);
                });
                const requests = Array.from({ length: batchSize }, async (_, index) => {
                    const i = offset + index;
                    const [source, destination] = i % 2 === 0 ? [first, second] : [second, first];
                    if (!await gate) return;
                    try {
                        const { replay } = this.transfer(source.id, destination.id, 100, prefix + (i + 1));
                        return replay ? "replays" : "completed";
                    } catch (error) {
                        if (!(error instanceof LedgerInputError)) {
                            throw error;
                        }
                        return "failed";
                    } finally {
                        latencies.push(performance.now() - started);
                    }
                });
                const outcomes = await Promise.all(requests);
                if (!await gate) return;
                const completedBefore = this.#metrics.completed;
                for (const outcome of outcomes) {
                    this.#metrics[outcome]++;
                }
                const now = performance.now();
                const completedInBatch = this.#metrics.completed - completedBefore;
                this.#metrics.series.push(completedInBatch * 1_000 / Math.max(1, now - previousSample));
                this.#metrics.tps = this.#metrics.completed * 1_000 / Math.max(1, now - started);
                this.#metrics.p95 = latencies[Math.ceil(latencies.length * 0.95) - 1];
                previousSample = now;
                onProgress(this.metrics);
            });
            const outcomes = await Promise.allSettled(batches);
            const rejection = outcomes.find(outcome => outcome.status === "rejected");
            if (rejection) {
                throw rejection.reason;
            }
            if (signal?.aborted) {
                const { completed, failed, replays } = this.#metrics;
                this.#metrics.cancelled = count - completed - failed - replays;
            }
            return this.metrics;
        } finally {
            signal?.removeEventListener("abort", cancelPending);
            this.#running = false;
        }
    }

    #apply(event) {
        if (this.#applied.has(event.id)) {
            return false;
        }
        // The statement consumer uses the event ID and its own projected balances.
        this.#accounts.get(event.from).projectedBalance -= event.amount;
        this.#accounts.get(event.to).projectedBalance += event.amount;
        this.#applied.add(event.id);
        event.stage = 2;
        return true;
    }

    #snapshot(transfer) {
        return { ...transfer, entries: transfer.entries.map(entry => ({ ...entry })) };
    }
};
