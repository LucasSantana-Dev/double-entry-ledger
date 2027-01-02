"use strict";

const assert = require("node:assert/strict");
const { test } = require("node:test");
require("./ledger.js");

test("seeds four accounts and eight reconciled transfers", () => {
    const db = new Ledger();
    assert.equal(db.accounts.length, 4);
    assert.equal(db.transfers.length, 8);
    assert.equal(db.transfers.every(transfer => transfer.stage === 2), true);
    assert.deepEqual(db.reconcile(), { ok: true, drift: 0, projectionDrift: 0, pending: 0 });

    const viewerSnapshot = db.transfers[0];
    viewerSnapshot.entries[0].amount = 0;
    assert.notEqual(db.transfers[0].entries[0].amount, 0);
});

test("creates accounts with an opening balance and posts equal debit and credit entries", () => {
    const db = new Ledger();
    const source = db.create("  Test issuer  ", 500);
    const destination = db.create("Test receiver", 0);
    assert.equal(source.name, "Test issuer");
    assert.equal(source.openingCents, 500);
    const { transfer, replay } = db.transfer(source.id, destination.id, 125, "payment");
    assert.equal(replay, false);
    assert.deepEqual(transfer.entries, [
        { accountId: source.id, direction: "debit", amount: 125 },
        { accountId: destination.id, direction: "credit", amount: 125 },
    ]);
    assert.equal(db.accounts.find(({ id }) => id === source.id).balance, 375);
    assert.equal(db.accounts.find(({ id }) => id === destination.id).balance, 125);
    assert.deepEqual(db.reconcile(), { ok: false, drift: 0, projectionDrift: 250, pending: 1 });
});

test("rejects invalid and unfunded movements without ledger or outbox changes", () => {
    const db = new Ledger();
    const source = db.create("Empty", 0);
    const destination = db.accounts[0];
    const accountsBefore = db.accounts;
    const transfersBefore = db.transfers;
    assert.throws(() => db.create("", 0), /name/);
    assert.throws(() => db.create("Fractional", 1.1), /whole number/);
    assert.throws(() => db.create("Over maximum", Number.MAX_SAFE_INTEGER), /exceeds/);
    assert.throws(() => db.transfer(source.id, source.id, 1, "self"), /different accounts/);
    assert.throws(() => db.transfer("absent", destination.id, 1, "missing"), /different accounts/);
    assert.throws(() => db.transfer(source.id, destination.id, 0, "zero"), /positive whole number/);
    assert.throws(() => db.transfer(source.id, destination.id, 0.1, "fractional"), /whole number/);
    assert.throws(() => db.transfer(source.id, destination.id, 1, ""), /idempotency key/);
    assert.throws(() => db.transfer(source.id, destination.id, 1, "unfunded"), {
        message: /insufficient funds/,
        field: "amount",
    });
    assert.deepEqual(db.accounts, accountsBefore);
    assert.deepEqual(db.transfers, transfersBefore);
    assert.equal(db.reconcile().pending, 0);
});

test("replay preserves the first transfer and conflicting payloads fail", () => {
    const db = new Ledger();
    const source = db.create("Exact funds", 120);
    const destination = db.accounts[0];
    const first = db.transfer(source.id, destination.id, 120, "retry-test");
    const repeated = db.transfer(source.id, destination.id, 120, "retry-test");
    assert.deepEqual(repeated, { transfer: first.transfer, replay: true });
    assert.throws(() => db.transfer(source.id, destination.id, 100, "retry-test"), /different transfer/);
    assert.equal(db.transfers.length, 9);
    assert.equal(db.reconcile().pending, 1);
});

test("outbox publishes and projects independently and the consumer drops redelivery", () => {
    const db = new Ledger();
    const [source, destination] = db.accounts;
    const { transfer } = db.transfer(source.id, destination.id, 100, "outbox-test");
    assert.equal(transfer.stage, 0);
    assert.throws(() => db.redeliver(transfer.id), /Wait/);
    db.tick();
    assert.equal(db.transfers.at(-1).stage, 1);
    assert.equal(db.reconcile().pending, 1);
    db.tick();
    assert.equal(db.transfers.at(-1).stage, 2);
    const accountsBefore = db.accounts;
    assert.equal(db.redeliver(transfer.id), false);
    assert.deepEqual(db.accounts, accountsBefore);
    assert.deepEqual(db.reconcile(), { ok: true, drift: 0, projectionDrift: 0, pending: 0 });
});

test("a 1,000-request burst reports progress, keeps balances and reconciles", async () => {
    const db = new Ledger();
    const [source, destination] = db.accounts;
    db.transfer(source.id, destination.id, 1, "burst-1-1");
    const before = db.accounts.map(({ balance }) => balance);
    const samples = [];
    const run = db.burst(metrics => samples.push(metrics));
    await assert.rejects(db.burst(), /already running/);
    const result = await run;
    assert.equal(result.completed, 1_000);
    assert.equal(result.failed, 0);
    assert.equal(result.replays, 0);
    assert.equal(result.cancelled, 0);
    assert.ok(result.tps > 0);
    assert.ok(result.p95 > 0);
    assert.equal(result.series.length, 20);
    assert.equal(samples[0].completed, 50);
    assert.equal(samples.at(-1).completed, 1_000);
    assert.equal(db.transfers.length, 1_009);
    assert.deepEqual(db.accounts.map(({ balance }) => balance), before);
    assert.equal(db.reconcile().pending, 1_001);
    db.tick();
    db.tick();
    assert.deepEqual(db.reconcile(), { ok: true, drift: 0, projectionDrift: 0, pending: 0 });

    const reset = new Ledger();
    assert.equal(reset.transfers.length, 8);
    assert.equal(reset.metrics.completed, 0);
});


test("stopping a burst preserves processed transfers and releases the queue", { timeout: 1_500 }, async () => {
    const db = new Ledger();
    const controller = new AbortController();
    const samples = [];
    const before = db.accounts.map(({ balance }) => balance);
    const result = await db.burst(metrics => {
        samples.push(metrics);
        controller.abort();
    }, controller.signal);

    assert.equal(samples.length, 1);
    assert.equal(result.completed, 50);
    assert.equal(result.cancelled, 950);
    assert.deepEqual(result, { ...samples[0], cancelled: 950 });
    assert.equal(db.transfers.length, 58);
    assert.deepEqual(db.accounts.map(({ balance }) => balance), before);
    assert.equal(db.reconcile().pending, 50);
    db.tick();
    db.tick();
    assert.deepEqual(db.reconcile(), { ok: true, drift: 0, projectionDrift: 0, pending: 0 });

    const next = new AbortController();
    const rerun = await db.burst(() => next.abort(), next.signal);
    assert.equal(rerun.completed, 50);
    assert.equal(rerun.cancelled, 950);
    assert.equal(db.transfers.length, 108);
    assert.equal(samples.length, 1);
});

test("a signal cancelled before the first batch leaves balances and metrics untouched", async () => {
    const db = new Ledger();
    const controller = new AbortController();
    const before = db.accounts;
    const notify = () => assert.fail("A cancelled batch should not report progress");
    const pending = db.burst(notify, controller.signal);
    controller.abort();

    const expected = { ...db.metrics, cancelled: 1_000 };
    assert.deepEqual(await pending, expected);
    assert.deepEqual(await db.burst(notify, controller.signal), expected);
    assert.deepEqual(db.accounts, before);
    assert.equal(db.transfers.length, 8);
    assert.equal(db.reconcile().ok, true);
});
