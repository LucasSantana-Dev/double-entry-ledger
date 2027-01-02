"use strict";

const byId = id => document.getElementById(id);
const text = (id, value) => { byId(id).textContent = value; };
const usd = new Intl.NumberFormat("en-US", { style: "currency", currency: "USD" });
const integer = new Intl.NumberFormat("en-US", { maximumFractionDigits: 0 });
const decimal = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1 });
const money = cents => usd.format(cents / 100);
const stages = ["Outbox", "Kafka", "Statement"];
const tones = ["violet", "blue", "green", "amber"];
const pageSize = 5;
const burstSize = 1_000;
const chart = byId("chart");
const defaultChartWidth = 560;
let chartWidth = defaultChartWidth;
let db = new Ledger();
let accountById = new Map();
let nameCounts = new Map();
let transfers = [];
let visibleRows = new Map();
let selectedId = db.transfers.at(-1)?.id;
let page = 0;
let running = false;
let burstController;
let runningMetrics = false;
let reconcileActive = false;
let pending = false;
let nextKey = 1;

function element(tag, value, className) {
    const node = document.createElement(tag);
    if (value !== undefined) node.textContent = value;
    if (className) node.className = className;
    return node;
}

function announce(id, message, error = false) {
    const target = byId(id);
    target.dataset.error = String(error);
    target.textContent = message;
}

function amountInCents(value, field) {
    const parts = /^(\d+)(?:\.(\d{1,2}))?$/.exec(value.trim());
    if (!parts) {
        const error = new Error("Enter a dollar amount with up to two decimal places.");
        error.field = field;
        throw error;
    }
    const cents = Number(parts[1]) * 100 + Number((parts[2] ?? "").padEnd(2, "0"));
    if (!Number.isSafeInteger(cents)) {
        const error = new Error("Enter a smaller dollar amount to stay within the simulation limit.");
        error.field = field;
        throw error;
    }
    return cents;
}

function updateStats() {
    text("account-count", integer.format(accountById.size));
    const total = Array.from(accountById.values()).reduce((sum, account) => sum + account.balance, 0);
    text("total-balance", money(total) + " in balances");
    const entries = transfers.reduce((count, transfer) => count + transfer.entries.length, 0);
    text("entry-count", integer.format(entries));
    text("transfer-count", integer.format(transfers.length) + " committed transfers");
}

function renderAccounts() {
    const rows = Array.from(accountById.values(), ({ id, name, balance }, i) => {
        const row = element("li", undefined, "account-row");
        const letters = Array.from(name.split(/\s+/).slice(0, 2), word => Array.from(word)[0]).join("").toUpperCase();
        const monogram = element("span", letters, "monogram " + tones[i % tones.length]);
        monogram.setAttribute("aria-hidden", "true");
        const identity = element("div", undefined, "account-identity");
        identity.append(element("strong", name), element("span", id));
        row.append(monogram, identity, element("span", money(balance), "amount"));
        return row;
    });
    byId("accounts").replaceChildren(...rows);
}

function accountLabel(id) {
    const { name } = accountById.get(id);
    return nameCounts.get(name.toLowerCase()) > 1 ? name + " (" + id + ")" : name;
}

function setStage(node, stage) {
    node.dataset.stage = String(stage);
    node.textContent = stages[stage];
}

function renderJournal() {
    const journal = byId("journal");
    const focusedId = document.activeElement?.classList.contains("journal-id")
        ? document.activeElement.textContent : undefined;
    const first = transfers.length - page * pageSize;
    const last = Math.max(0, first - pageSize);
    const rows = transfers.slice(last, first).reverse();
    visibleRows = new Map();

    journal.replaceChildren(...rows.map(transfer => {
        const { id, from, to, amount, stage } = transfer;
        const row = element("tr");
        row.setAttribute("role", "row");
        const select = element("button", id, "text-button journal-id");
        select.type = "button";
        select.setAttribute("aria-label", "Inspect " + id);
        select.addEventListener("click", () => {
            selectedId = id;
            announce("inspection-feedback", "");
            updateSelection();
            if (matchMedia("(max-width: 820px)").matches) byId("inspector-title").focus();
        });
        const idCell = element("td");
        idCell.append(select);
        const route = element("td");
        const arrow = element("span", "→", "route-arrow");
        arrow.setAttribute("aria-label", "to");
        route.append(element("span", accountLabel(from), "route-name"), arrow,
            element("span", accountLabel(to), "route-name"));
        const status = element("span", undefined, "pill");
        const statusCell = element("td");
        statusCell.append(status);
        for (const cell of [idCell, route, element("td", money(amount), "amount"), statusCell]) {
            cell.setAttribute("role", "cell");
            row.append(cell);
        }
        visibleRows.set(id, { row, select, status });
        setStage(status, stage);
        return row;
    }));

    if (focusedId) {
        const button = visibleRows.get(focusedId)?.select ?? visibleRows.values().next().value?.select;
        button?.focus({ preventScroll: true });
    }
    byId("newer").disabled = page === 0 || running;
    byId("older").disabled = last === 0 || running;
    text("journal-count", integer.format(last + 1) + " to " + integer.format(first) + " of " + integer.format(transfers.length));
}

function updateSelection() {
    for (const [id, { row, select }] of visibleRows) {
        const active = id === selectedId;
        row.classList.toggle("is-selected", active);
        select.setAttribute("aria-pressed", String(active));
    }
    const transfer = transfers.find(item => item.id === selectedId);
    byId("selection").hidden = !transfer;
    byId("no-selection").hidden = Boolean(transfer);
    byId("selected-status").hidden = !transfer;
    if (!transfer) return;

    text("inspected-id", transfer.id + " · " + money(transfer.amount));
    text("inspected-key", transfer.key);
    byId("entries").replaceChildren(...transfer.entries.map(({ accountId, direction, amount }) => {
        const row = element("li");
        row.append(
            element("span", direction, "direction " + direction),
            element("span", accountLabel(accountId)),
            element("span", (direction === "debit" ? "−" : "+") + money(amount), "amount"),
        );
        return row;
    }));
    updateInspectorStage(transfer.stage);
}

function updateInspectorStage(stage) {
    setStage(byId("selected-status"), stage);
    const steps = Array.from(byId("pipeline").children);
    steps.forEach((step, index) => {
        step.classList.toggle("done", index <= stage);
        step.setAttribute("aria-label", stages[index] + (index <= stage ? " reached" : " pending"));
        if (index === stage) step.setAttribute("aria-current", "step");
        else step.removeAttribute("aria-current");
    });
    byId("redeliver").disabled = running || stage < 2;
}

function svg(tag, attributes, label) {
    const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
    for (const [name, value] of Object.entries(attributes)) node.setAttribute(name, value);
    if (label !== undefined) node.textContent = label;
    return node;
}

function renderChart() {
    const samples = transfers.slice(-12);
    const metrics = db.metrics;
    const plotBurst = runningMetrics && metrics.series.length > 0;
    const values = plotBurst ? metrics.series : samples.map(({ amount }) => amount / 100);
    const names = plotBurst ? values.map((_, i) => "Batch " + (i + 1)) : samples.map(({ id }) => id);
    const max = Math.max(1, ...values);
    const scale = 10 ** Math.floor(Math.log10(max));
    const top = Math.ceil(max / scale) * scale;
    const left = chartWidth === defaultChartWidth ? 64 : 72;
    const right = chartWidth - 11;
    const topY = 12;
    const baseline = 149;
    const nodes = [];
    const compact = new Intl.NumberFormat("en-US", { notation: "compact", maximumFractionDigits: 1 });
    const axisLabel = value => (plotBurst ? "" : "$") + compact.format(value);
    const readableValue = value => plotBurst ? decimal.format(value) + " tx/s" : usd.format(value);
    for (let index = 0; index < 5; index += 1) {
        const y = topY + index * (baseline - topY) / 4;
        nodes.push(
            svg("line", { x1: left, x2: right, y1: y, y2: y, class: "chart-grid" }),
            svg("text", { x: left - 12, y: y + 4, "text-anchor": "end" }, axisLabel(top * (4 - index) / 4)),
        );
    }

    const points = values.map((value, index) => [
        left + index * (right - left) / Math.max(values.length - 1, 1),
        baseline - (baseline - topY) * value / top,
    ]);
    if (points.length) {
        const path = points.map(([x, y], index) => (index === 0 ? "M" : "L") + x + " " + y).join(" ");
        nodes.push(svg("path", { d: path + " L" + points.at(-1)[0] + " " + baseline + " L" + left + " " + baseline + " Z", fill: "url(#chart-fill)" }));
        nodes.push(svg("path", { d: path, class: "chart-line" }));
        points.forEach(([x, y], index) => {
            const marker = svg("circle", { cx: x, cy: y, r: 3.6, class: "chart-point" });
            marker.append(svg("title", {}, names[index] + " · " + readableValue(values[index])));
            nodes.push(marker);
        });
    }
    const tickIndices = new Set([0, values.length - 1]);
    if (right - left >= 340) tickIndices.add(Math.round((values.length - 1) / 2));
    for (const index of tickIndices) {
        if (!names[index]) continue;
        const alignment = index === 0 ? "start" : index === values.length - 1 ? "end" : "middle";
        nodes.push(svg("text", { x: points[index][0], y: 174, "text-anchor": alignment }, names[index]));
    }
    const series = names.map((name, i) => name + " " + readableValue(values[i])).join(", ");
    chart.setAttribute("aria-label", (plotBurst ? "Simulated throughput by batch. " : "Recent transfer amounts. ") + series);
    text("chart-caption", plotBurst ? "Successful transfers per second by batch" : "Amounts across the latest transfers");
    const chartKey = byId("chart-key");
    chartKey.replaceChildren(element("span", undefined, "dot"), plotBurst ? "Simulated throughput" : "Transfer amount");
    byId("chart-content").replaceChildren(...nodes);
}

function renderReconciliation() {
    const status = byId("reconciliation-status");
    if (!reconcileActive) {
        status.removeAttribute("data-ok");
        status.textContent = "Compare balances against the journal and statement.";
        return;
    }
    const { ok, drift, projectionDrift, pending } = db.reconcile();
    status.dataset.ok = String(ok);
    let result;
    if (ok) {
        result = "Balanced. Journal and statements agree.";
    } else if (pending && drift === 0) {
        const events = pending === 1 ? "1 event is" : integer.format(pending) + " events are";
        result = events + " in transit. Rechecking as the statement updates.";
    } else {
        result = "Journal difference " + money(drift) + " · Statement difference " + money(projectionDrift);
    }
    if (status.textContent !== result) status.textContent = result;
}

function refresh() {
    accountById = new Map(db.accounts.map(account => [account.id, account]));
    nameCounts = new Map();
    for (const { name } of accountById.values()) {
        const label = name.toLowerCase();
        nameCounts.set(label, (nameCounts.get(label) ?? 0) + 1);
    }
    transfers = db.transfers;
    pending = transfers.some(({ stage }) => stage < 2);
    updateStats();
    renderAccounts();
    renderJournal();
    updateSelection();
    renderChart();
    renderReconciliation();
}

// Keep event delivery progressing without replacing focused journal controls.
setInterval(() => {
    if (!pending) return;
    db.tick();
    transfers = db.transfers;
    pending = transfers.some(({ stage }) => stage < 2);
    for (const transfer of transfers) {
        const visible = visibleRows.get(transfer.id);
        if (visible) setStage(visible.status, transfer.stage);
        if (transfer.id === selectedId) updateInspectorStage(transfer.stage);
    }
    renderReconciliation();
}, 850);

function setRunning(value) {
    running = value;
    for (const id of ["reset", "open-account", "open-transfer", "replay"]) byId(id).disabled = value;
    const button = byId("run-burst");
    button.dataset.running = String(value);
    button.removeAttribute("aria-disabled");
    byId("run-icon").setAttribute("href", value ? "#i-stop" : "#i-play");
    text("run-label", value ? "Stop · 0 / 1,000" : "Run 1,000 transfers");
}

function setMetric(id, value) {
    const placeholder = typeof value === "string";
    text(id, placeholder ? value : decimal.format(value));
    byId(id).classList.toggle("metric-placeholder", placeholder);
    byId(id + "-unit").hidden = placeholder;
}

function updateBurst({ completed, failed, replays, tps, p95, cancelled = 0 }) {
    const processed = completed + failed + replays;
    byId("progress").value = processed;
    const count = integer.format(processed) + " / 1,000";
    text("progress-count", count);
    if (!burstController.signal.aborted) text("run-label", "Stop · " + count);
    text("burst-result", integer.format(completed) + " committed · " + integer.format(failed)
        + " rejected · " + integer.format(replays) + " replays" + (cancelled ? " · " + integer.format(cancelled) + " stopped" : ""));
    setMetric("throughput", processed ? tps : "Not run");
    setMetric("p95", processed ? p95 : "Not run");
}

byId("run-burst").addEventListener("click", async () => {
    if (running) {
        if (burstController.signal.aborted) return;
        burstController.abort();
        text("run-label", "Stopping…");
        byId("run-burst").setAttribute("aria-disabled", "true");
        return;
    }
    burstController = new AbortController();
    setRunning(true);
    runningMetrics = true;
    page = 0;
    announce("notice", "Burst started. 1,000 simulated requests submitted.");
    announce("inspection-feedback", "");
    byId("burst-progress").hidden = false;
    byId("progress").value = 0;
    text("progress-count", "0 / 1,000");
    text("burst-result", "Processing requests…");
    setMetric("throughput", "Running…");
    setMetric("p95", "Running…");
    refresh();
    try {
        const metrics = await db.burst(progress => {
            updateBurst(progress);
            refresh();
        }, burstController.signal);
        updateBurst(metrics);
        reconcileActive = true;
        selectedId = transfers.at(-1)?.id;
        const stopped = metrics.cancelled ?? 0;
        const processed = metrics.completed + metrics.failed + metrics.replays;
        const outcome = stopped ? "Burst stopped. " : processed === burstSize ? "Burst complete. " : "Burst ended. ";
        announce("notice", outcome + integer.format(metrics.completed) + " transfers committed. "
            + integer.format(metrics.failed) + " requests rejected."
            + (stopped ? " " + integer.format(stopped) + " requests stopped before processing." : ""));
    } catch (error) {
        announce("notice", error.message, true);
        if (byId("progress").value === 0) {
            setMetric("throughput", "Not run");
            setMetric("p95", "Not run");
        }
    } finally {
        burstController = undefined;
        setRunning(false);
        refresh();
        if (document.activeElement === document.body) byId("run-burst").focus();
    }
});

const resetDialog = byId("reset-dialog");
byId("reset").addEventListener("click", () => {
    resetDialog.returnValue = "";
    resetDialog.showModal();
});
resetDialog.addEventListener("close", () => {
    byId("reset").focus();
    if (resetDialog.returnValue !== "reset") return;
    db = new Ledger();
    selectedId = db.transfers.at(-1)?.id;
    runningMetrics = false;
    reconcileActive = false;
    page = 0;
    nextKey = 1;
    byId("burst-progress").hidden = true;
    setMetric("throughput", "Not run");
    setMetric("p95", "Not run");
    announce("inspection-feedback", "");
    refresh();
    announce("notice", "Simulation reset to the starting accounts and transfers.");
});

byId("newer").addEventListener("click", () => {
    page -= 1;
    renderJournal();
    updateSelection();
    if (byId("newer").disabled) byId("older").focus();
});
byId("older").addEventListener("click", () => {
    page += 1;
    renderJournal();
    updateSelection();
    if (byId("older").disabled) byId("newer").focus();
});

byId("reconcile").addEventListener("click", () => {
    reconcileActive = true;
    renderReconciliation();
});

byId("redeliver").addEventListener("click", () => {
    try {
        const applied = db.redeliver(selectedId);
        announce("inspection-feedback", applied ? "Event applied to the statement." : "Duplicate event ignored. Statement balances stayed the same.");
        renderReconciliation();
    } catch (error) {
        announce("inspection-feedback", error.message, true);
    }
});

byId("replay").addEventListener("click", () => {
    const transfer = transfers.find(item => item.id === selectedId);
    try {
        const { replay } = db.transfer(transfer.from, transfer.to, transfer.amount, transfer.key);
        announce("inspection-feedback", replay
            ? "Request replayed. The original transfer, two entries and event were reused."
            : "Transfer committed.");
        if (!replay) refresh();
    } catch (error) {
        announce("inspection-feedback", error.message, true);
    }
});

function bindDialog(prefix, open, submit) {
    const dialog = byId(prefix + "-dialog");
    const form = byId(prefix + "-form");
    const errorMessage = form.querySelector(".form-error");
    const trigger = byId("open-" + prefix);
    const fields = Array.from(form.querySelectorAll("input, select"));
    const descriptions = new Map(fields.map(field => [field, field.getAttribute("aria-describedby")]));
    function clearError() {
        errorMessage.textContent = "";
        for (const [field, description] of descriptions) {
            field.removeAttribute("aria-invalid");
            if (description) field.setAttribute("aria-describedby", description);
            else field.removeAttribute("aria-describedby");
        }
    }
    dialog.querySelectorAll("[data-close]").forEach(button => button.addEventListener("click", () => dialog.close()));
    trigger.addEventListener("click", () => {
        clearError();
        form.reset();
        if (open) open();
        dialog.showModal();
    });
    form.addEventListener("submit", event => {
        event.preventDefault();
        clearError();
        try {
            const message = submit(new FormData(form));
            dialog.close();
            announce("inspection-feedback", "");
            refresh();
            announce("notice", message);
        } catch (error) {
            errorMessage.textContent = error.message;
            const field = form.elements.namedItem(error.field);
            if (field instanceof HTMLElement && descriptions.has(field)) {
                const description = descriptions.get(field);
                field.setAttribute("aria-invalid", "true");
                field.setAttribute("aria-describedby", [description, errorMessage.id].filter(Boolean).join(" "));
                field.focus();
            }
        }
    });
}

bindDialog("account", null, fields => {
    const account = db.create(fields.get("name"), amountInCents(fields.get("opening"), "opening"));
    return account.name + " opened with " + money(account.balance) + ".";
});

bindDialog("transfer", () => {
    for (const id of ["transfer-from", "transfer-to"]) {
        const select = byId(id);
        select.replaceChildren(...Array.from(accountById.values(), ({ id, name }) => new Option(name + " (" + id + ")", id)));
    }
    byId("transfer-to").selectedIndex = 1;
    const usedKeys = new Set(transfers.map(({ key }) => key));
    let key;
    do {
        key = "manual-" + nextKey++;
    } while (usedKeys.has(key));
    byId("transfer-key").value = key;
}, fields => {
    const { transfer, replay } = db.transfer(
        fields.get("from"), fields.get("to"), amountInCents(fields.get("amount"), "amount"), fields.get("key"),
    );
    selectedId = transfer.id;
    const selectedIndex = transfers.findIndex(item => item.id === transfer.id);
    page = replay ? Math.floor((transfers.length - 1 - selectedIndex) / pageSize) : 0;
    return replay ? transfer.id + " replayed. No new entries or event." : transfer.id + " committed. Follow its event to the statement.";
});

function updateChartWidth(width) {
    // A compact viewBox keeps text near its CSS size on narrow cards.
    const nextWidth = Math.min(defaultChartWidth, Math.max(220, Math.floor(width)));
    if (nextWidth === chartWidth) return;
    chartWidth = nextWidth;
    chart.setAttribute("viewBox", "0 0 " + chartWidth + " 180");
    renderChart();
}

new ResizeObserver(([entry]) => updateChartWidth(entry.contentRect.width)).observe(chart);
refresh();
