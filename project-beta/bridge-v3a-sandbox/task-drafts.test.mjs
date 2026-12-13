import { test } from "node:test";
import assert from "node:assert/strict";
import { createFixtureDatabase } from "./test-sqlite.mjs";
import { createSandboxTaskDraftAdapter } from "./task-drafts-mcp.mjs";
import { callSandboxTaskDraftTool, handleSandboxTaskDraftDevice } from "./task-drafts.mjs";

const namespace = "project-beta-sandbox-task-draft";
const device = "00000000-0000-4000-8000-000000000001";
const wrongDevice = "00000000-0000-4000-8000-000000000002";
const key = "00000000-0000-4000-8000-000000000003";
const fixed = Date.parse("2026-01-01T12:00:00.000Z");

function fixture(options) {
    const { sqlite, db } = createFixtureDatabase(options);
    let at = fixed;
    const clock = () => at;
    const make = {
        namespace, device_id: device, idempotency_key: key,
        title: "日语阅读练习第一章", details: "读完第一章后记下三个新词", category: "study", schedule: "once",
    };
    const tool = (name, args, owner = "fixture-owner") => callSandboxTaskDraftTool("sandbox_" + name + "_task_draft", args,
        { db, clock, owner, canTargetDevice: async (_, id) => id === device });
    const mobile = (route, body, id = device) => handleSandboxTaskDraftDevice(
        new Request("https://fixture.invalid/bridge/v1/task-drafts/" + route, {
            method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
        }), { db, clock, authorizeDevice: async () => id ? { owner: "fixture-owner", device: id } : null });
    return { sqlite, db, tool, mobile, make, advance: (ms) => { at += ms; } };
}

test("owner enqueue → first claim → redelivery → receipt replay → owner query over the same SQLite records", async () => {
    const f = fixture();
    const queued = await f.tool("create", { ...f.make, due_at: "2026-01-02T12:00:00Z" });
    assert.equal(queued.status, "pending");
    assert.equal(queued.expires_at, "2026-01-01T14:00:00.000Z");
    const id = { namespace, operation_id: queued.operation_id };
    assert.equal((await f.tool("get", id)).status, "pending");
    assert.equal((await f.mobile("claim", {}, null)).status, 403);
    assert.equal((await (await f.mobile("claim", {}, wrongDevice)).json()).operation, null);
    const claimed = (await (await f.mobile("claim", {})).json()).operation;
    assert.equal(claimed.title, f.make.title);
    assert.equal(claimed.details, f.make.details);
    assert.equal(claimed.operation_id, queued.operation_id);
    assert.equal(claimed.due_at, "2026-01-02T12:00:00.000Z");
    assert.deepEqual((await (await f.mobile("claim", {})).json()).operation, claimed);
    assert.equal((await f.tool("cancel", id)).error, "not_cancellable");
    assert.equal((await f.tool("get", id, "other-owner")).error, "not_found");
    const receipt = { operation_id: id.operation_id, idempotency_key: key, recorded_at: new Date(fixed).toISOString(), status: "applied" };
    assert.equal((await f.mobile("receipt", receipt, wrongDevice)).status, 409);
    assert.equal((await f.mobile("receipt", { ...receipt, details: "unapproved" })).status, 400);
    assert.equal((await f.mobile("receipt", receipt)).status, 200);
    assert.equal((await f.mobile("receipt", receipt)).status, 200);
    assert.equal((await f.mobile("receipt", { ...receipt, idempotency_key: crypto.randomUUID() })).status, 409);
    const confirmed = await f.tool("get", id);
    assert.equal(confirmed.status, "applied");
    assert.equal(confirmed.title, undefined);
    assert.equal(confirmed.recorded_at, receipt.recorded_at);
    assert.equal((await (await f.mobile("claim", {})).json()).operation, null);
    f.sqlite.close();
});

test("expiration permits an existing saved receipt to arrive late, never reassigns expired work", async () => {
    const f = fixture();
    const queued = await f.tool("create", { ...f.make, ttl_seconds: 1 });
    const { operation_id } = queued;
    await f.mobile("claim", {});
    f.advance(1100);
    assert.equal((await f.tool("get", { namespace, operation_id })).status, "expired");
    assert.equal((await (await f.mobile("claim", {})).json()).operation, null);
    const old = { operation_id, idempotency_key: key, status: "applied" };
    assert.equal((await f.mobile("receipt", { ...old, recorded_at: new Date(fixed + 1000).toISOString() })).status, 409);
    assert.equal((await f.mobile("receipt", { ...old, recorded_at: new Date(fixed + 500).toISOString() })).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id })).status, "applied");
    f.sqlite.close();
});

test("idempotency, scope, pending cancellation and rejection of non-draft fields", async () => {
    const f = fixture();
    const operation = await f.tool("create", f.make);
    assert.deepEqual(await f.tool("create", f.make), operation);
    assert.equal((await f.tool("create", { ...f.make, title: "阅读第二章" })).error, "idempotency_conflict");
    for (const change of [{ namespace: "production" }, { reward: 5 }, { details: "凭据" }, { details: null },
        { due_at: "2026-02-30T12:00:00Z" }, { ttl_seconds: 86401 }, { category: "other" },
        { title: "good\u202Ebad" }]) {
        assert.equal((await f.tool("create", { ...f.make, ...change })).error, "invalid_fields");
    }
    assert.equal((await f.tool("create", { ...f.make, device_id: wrongDevice })).error, "forbidden");
    const id = { namespace, operation_id: operation.operation_id };
    assert.equal((await f.tool("cancel", id)).status, "cancelled");
    assert.equal((await (await f.mobile("claim", {})).json()).operation, null);
    f.sqlite.close();
});

test("the MCP adapter publishes only its sandbox tools and checks authorized owner context for calls", async () => {
    const f = fixture();
    const request = new Request("https://fixture.invalid/mcp", { method: "POST" });
    const noOwner = createSandboxTaskDraftAdapter({ db: f.db });
    const names = noOwner.tools.map((tool) => tool.name);
    assert.deepEqual(names, ["sandbox_create_task_draft", "sandbox_update_task_draft", "sandbox_archive_task_draft", "sandbox_complete_ordinary_tasks", "sandbox_complete_ordinary_task", "sandbox_adjust_points", "sandbox_adjust_timer", "sandbox_list_ordinary_tasks", "sandbox_get_ordinary_task", "sandbox_create_ordinary_task",
        "sandbox_update_ordinary_task", "sandbox_review_ordinary_task", "sandbox_archive_ordinary_task", "sandbox_get_timer", "sandbox_get_points", "sandbox_list_point_transactions", "sandbox_get_task_draft", "sandbox_cancel_task_draft"]);
    assert.equal((await noOwner.mcpCall(request, names[0], f.make)).isError, true);
    const adapter = createSandboxTaskDraftAdapter({
        db: f.db, authorizeMcp: async () => "fixture-owner",
        canTargetDevice: async (_, id) => id === device, clock: () => fixed,
    });
    const result = await adapter.mcpCall(request, names[0], f.make);
    assert.equal(result.isError, false);
    assert.equal(JSON.parse(result.content[0].text).status, "pending");
    f.sqlite.close();
});

test("updates and archives require a saved same-device creation, v1 cannot claim changes, v2 returns revision", async () => {
    const f = fixture();
    const target = await f.tool("create", f.make);
    const changeKey = crypto.randomUUID();
    const change = { ...f.make, target_operation_id: target.operation_id, expected_revision: 0,
        idempotency_key: changeKey, title: "阅读第二章" };
    assert.equal((await f.tool("update", change)).error, "task_unavailable");
    await f.mobile("claim", {});
    await f.mobile("receipt", { operation_id: target.operation_id, status: "applied", idempotency_key: key,
        recorded_at: new Date(fixed).toISOString() });
    assert.equal((await f.tool("get", { namespace, operation_id: target.operation_id })).task_revision, 0);
    const update = await f.tool("update", change);
    assert.equal(update.status, "pending");
    assert.equal((await f.tool("update", { ...change, expected_revision: 1 })).error, "idempotency_conflict");
    assert.equal((await (await f.mobile("claim", {})).json()).operation, null);
    const v2 = { revision_protocol: 1 };
    const claimed = (await (await f.mobile("claim", v2)).json()).operation;
    assert.equal(claimed.type, "update_task_draft");
    assert.equal(claimed.expected_revision, 0);
    assert.equal(claimed.title, "阅读第二章");
    const receipt = { operation_id: update.operation_id, idempotency_key: changeKey, status: "applied",
        recorded_at: new Date(fixed).toISOString(), task_revision: 1 };
    assert.equal((await f.mobile("receipt", { ...receipt, task_revision: 2 })).status, 409);
    assert.equal((await f.mobile("receipt", receipt)).status, 200);
    assert.equal((await f.mobile("receipt", receipt)).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id: update.operation_id })).task_revision, 1);
    const archive = await f.tool("archive", { namespace, device_id: device, target_operation_id: target.operation_id,
        expected_revision: 1, idempotency_key: crypto.randomUUID() });
    const offered = (await (await f.mobile("claim", v2)).json()).operation;
    assert.equal(archive.operation_id, offered.operation_id);
    assert.equal(offered.type, "archive_task_draft");
    assert.equal(offered.title, undefined);
    const applied = { operation_id: archive.operation_id, idempotency_key: offered.idempotency_key, status: "applied",
        recorded_at: new Date(fixed).toISOString(), task_revision: 2 };
    assert.equal((await f.mobile("receipt", applied)).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id: archive.operation_id })).task_revision, 2);
    f.sqlite.close();
});

test("declined, stale and expired decisions are durable with immutable receipt replay", async () => {
    const f = fixture();
    const v2 = { revision_protocol: 1 };
    const declined = await f.tool("create", f.make);
    await f.mobile("claim", v2);
    const refusal = { operation_id: declined.operation_id, idempotency_key: key, status: "rejected",
        reason: "declined_on_device", recorded_at: new Date(fixed).toISOString() };
    assert.equal((await f.mobile("receipt", refusal)).status, 200);
    assert.equal((await f.mobile("receipt", refusal)).status, 200);
    assert.equal((await f.mobile("receipt", { ...refusal, status: "failed", reason: "stale_revision" })).status, 409);
    assert.equal((await f.tool("get", { namespace, operation_id: declined.operation_id })).status, "rejected");

    const secondKey = crypto.randomUUID();
    const saved = await f.tool("create", { ...f.make, idempotency_key: secondKey });
    await f.mobile("claim", {});
    assert.equal((await f.mobile("receipt", { operation_id: saved.operation_id, idempotency_key: secondKey,
        status: "applied", recorded_at: new Date(fixed).toISOString() })).status, 200);
    const archiveKey = crypto.randomUUID();
    const stale = await f.tool("archive", { namespace, device_id: device, target_operation_id: saved.operation_id,
        expected_revision: 1, idempotency_key: archiveKey });
    await f.mobile("claim", v2);
    assert.equal((await f.mobile("receipt", { operation_id: stale.operation_id, idempotency_key: archiveKey,
        status: "failed", reason: "stale_revision", recorded_at: new Date(fixed).toISOString() })).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id: stale.operation_id })).reason, "stale_revision");
    const expKey = crypto.randomUUID();
    const exp = await f.tool("create", { ...f.make, ttl_seconds: 1, idempotency_key: expKey });
    await f.mobile("claim", v2);
    f.advance(1001);
    assert.equal((await f.mobile("receipt", { operation_id: exp.operation_id, idempotency_key: expKey,
        status: "failed", reason: "expired", recorded_at: new Date(fixed + 1001).toISOString() })).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id: exp.operation_id })).reason, "expired");
    f.sqlite.close();
});

test("all ordered D1 migrations preserve v14 receipts and let an old client finish its in-flight claim", async () => {
    const applied = crypto.randomUUID();
    const inFlight = crypto.randomUUID();
    const inFlightKey = crypto.randomUUID();
    const f = fixture({ beforeUpgrade(sqlite) {
        const insert = sqlite.prepare(`INSERT INTO bridge_v3a_task_drafts
            (owner_key, operation_id, idempotency_key, device_id, title, details, category, schedule, created_at, expires_at,
             ttl_seconds, status, claimed_at, recorded_at, received_at)
            VALUES ('fixture-owner',?,?,?,?,?,'study','once',?,?,7200,?,?,?,?)`);
        insert.run(applied, crypto.randomUUID(), device, "已送达草稿", "", fixed, fixed + 7200000, "applied", fixed, fixed, fixed);
        insert.run(inFlight, inFlightKey, device, "待确认草稿", "", fixed, fixed + 7200000, "processing", fixed, null, null);
    } });
    assert.equal((await f.tool("get", { namespace, operation_id: applied })).status, "applied");
    assert.equal((await f.tool("get", { namespace, operation_id: inFlight })).status, "processing");
    const olderClaim = await (await f.mobile("claim", {})).json();
    assert.equal(olderClaim.operation.operation_id, inFlight);
    assert.equal(olderClaim.operation.type, "create_task_draft");
    assert.equal(olderClaim.operation.title, "待确认草稿");
    assert.equal(Object.keys(olderClaim.operation).length, 12);
    const reply = await f.mobile("receipt", { operation_id: inFlight, idempotency_key: inFlightKey, status: "applied",
        recorded_at: new Date(fixed).toISOString() });
    assert.deepEqual(await reply.json(), { operation_id: inFlight, status: "applied" });
    assert.equal((await f.tool("get", { namespace, operation_id: inFlight })).recorded_at, new Date(fixed).toISOString());
    assert.equal((await f.tool("get", { namespace, operation_id: applied })).recorded_at, new Date(fixed).toISOString());
    f.sqlite.close();
});

test("software completion has capability-gated delivery, a native reward and sparse receipt", async () => {
    const f = fixture();
    const toolName = "sandbox_complete_ordinary_task";
    const args = { namespace, device_id: device, idempotency_key: key };
    const owner = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    assert.equal((await callSandboxTaskDraftTool(toolName, { ...args, task_id: "private" }, owner)).error, "invalid_fields");
    assert.equal((await callSandboxTaskDraftTool(toolName, { ...args, earned_points: 8 }, owner)).error, "invalid_fields");
    const queued = await callSandboxTaskDraftTool(toolName, args, owner);
    assert.equal(queued.status, "pending");
    assert.equal((await (await f.mobile("claim", { revision_protocol: 1 })).json()).operation, null);
    const wire = (await (await f.mobile("claim", { revision_protocol: 1, software_completion: 1 })).json()).operation;
    assert.equal(wire.type, "complete_ordinary_task");
    assert.equal(wire.title, undefined);
    assert.equal(wire.target_operation_id, undefined);
    const receipt = { operation_id: queued.operation_id, idempotency_key: key, status: "applied",
        recorded_at: new Date(fixed).toISOString() };
    assert.equal((await f.mobile("receipt", receipt)).status, 409);
    assert.equal((await f.mobile("receipt", { ...receipt, earned_points: 6 })).status, 400);
    assert.equal((await f.mobile("receipt", { ...receipt, earned_points: 5 })).status, 200);
    assert.equal((await f.mobile("receipt", { ...receipt, earned_points: 5 })).status, 200);
    const observed = await f.tool("get", { namespace, operation_id: queued.operation_id });
    assert.equal(observed.earned_points, 5);
    assert.equal(observed.task_revision, undefined);
    f.sqlite.close();
});

test("existing points adjustment claims only with its capability and keeps the versioned decision", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const args = { namespace, device_id: device, idempotency_key: key, delta: -4, expected_balance_version: 9, reason: "更正合成练习记录" };
    const tool = "sandbox_adjust_points";
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, delta: 0 }, options)).error, "invalid_fields");
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, delta: 6 }, options)).error, "invalid_fields");
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, reason: "密码" }, options)).error, "invalid_fields");
    const created = await callSandboxTaskDraftTool(tool, args, options);
    assert.equal(created.status, "pending");
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, expected_balance_version: 8 }, options)).error, "idempotency_conflict");
    assert.equal((await (await f.mobile("claim", { software_completion: 1 })).json()).operation, null);
    assert.equal((await (await f.mobile("claim", { software_points: 1 }, wrongDevice)).json()).operation, null);
    const claimed = (await (await f.mobile("claim", { software_points: 1 })).json()).operation;
    assert.equal(claimed.type, "adjust_points");
    assert.equal(claimed.reason, args.reason);
    assert.equal(claimed.expected_balance_version, 9);
    const body = { operation_id: created.operation_id, idempotency_key: key, status: "applied",
        recorded_at: new Date(fixed).toISOString(), points_delta: -4, balance_version: 10 };
    assert.equal((await f.mobile("receipt", { ...body, points_delta: 4 })).status, 409);
    assert.equal((await f.mobile("receipt", { ...body, balance_version: 11 })).status, 409);
    assert.equal((await f.mobile("receipt", { ...body, balance: 96 })).status, 400);
    assert.equal((await f.mobile("receipt", body)).status, 200);
    assert.equal((await f.mobile("receipt", body)).status, 200);
    const observed = await f.tool("get", { namespace, operation_id: created.operation_id });
    assert.equal(observed.status, "applied");
    assert.equal(observed.points_delta, -4);
    assert.equal(observed.balance_version, 10);
    f.sqlite.close();
});

test("the sandbox gates software countdown adjustments and records clamped same-operation results", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const args = { namespace, device_id: device, idempotency_key: key,
        delta_seconds: -90, expected_timer_version: 3, expected_end_millis: fixed + 30_000 };
    const tool = "sandbox_adjust_timer";
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, delta_seconds: 0 }, options)).error, "invalid_fields");
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, mode: "unsafe" }, options)).error, "invalid_fields");
    const created = await callSandboxTaskDraftTool(tool, args, options);
    assert.equal(created.status, "pending");
    assert.equal((await callSandboxTaskDraftTool(tool, { ...args, expected_timer_version: 4 }, options)).error, "idempotency_conflict");
    assert.equal((await (await f.mobile("claim", { software_points: 1 })).json()).operation, null);
    const claimed = (await (await f.mobile("claim", { software_timer: 1 })).json()).operation;
    assert.equal(claimed.type, "adjust_timer");
    const body = { operation_id: created.operation_id, idempotency_key: key, status: "applied",
        recorded_at: new Date(fixed).toISOString(), timer_version: 4, before_end_millis: fixed + 30_000,
        after_end_millis: fixed, before_remaining_seconds: 30, after_remaining_seconds: 0 };
    assert.equal((await f.mobile("receipt", { ...body, timer_version: 5 })).status, 409);
    assert.equal((await f.mobile("receipt", { ...body, after_remaining_seconds: 1 })).status, 400);
    assert.equal((await f.mobile("receipt", body)).status, 200);
    assert.equal((await f.mobile("receipt", body)).status, 200);
    const observed = await f.tool("get", { namespace, operation_id: created.operation_id });
    assert.equal(observed.timer_version, 4);
    assert.equal(observed.after_end_millis, fixed);

    const key2 = crypto.randomUUID();
    const noActive = await callSandboxTaskDraftTool(tool, { ...args, idempotency_key: key2, expected_end_millis: fixed }, options);
    await f.mobile("claim", { software_timer: 1 });
    assert.equal((await f.mobile("receipt", { operation_id: noActive.operation_id, idempotency_key: key2, status: "failed",
        recorded_at: new Date(fixed).toISOString(), reason: "no_active_timer" })).status, 200);
    f.sqlite.close();
});

test("original task management and task sharing have separate versioned claims and sparse receipts", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const standard = { namespace, device_id: device };
    const reference = "a".repeat(64);
    const build = await callSandboxTaskDraftTool("sandbox_create_ordinary_task", {
        ...standard, idempotency_key: key, title: "日语阅读", category: "study", schedule: "daily",
    }, options);
    assert.equal((await (await f.mobile("claim", { software_task_read: 1 })).json()).operation, null);
    assert.equal((await (await f.mobile("claim", { software_task_create: 1 })).json()).operation.task_action, "create");
    assert.equal((await (await f.mobile("claim", { software_task_review: 1 })).json()).operation, null);
    const body = { operation_id: build.operation_id, idempotency_key: key, status: "applied", recorded_at: new Date(fixed).toISOString() };
    const item = { task_ref: reference, revision: 0, archived: false, completed: false, review: "Draft", reward_points: 0 };
    assert.equal((await f.mobile("receipt", body)).status, 409);
    assert.equal((await f.mobile("receipt", { ...body, task_report: { entries: [{ ...item, title: "日语阅读" }], truncated: false } })).status, 400);
    assert.equal((await f.mobile("receipt", { ...body, task_report: { entries: [item], truncated: false } })).status, 200);
    const otherKey = crypto.randomUUID();
    const read = await callSandboxTaskDraftTool("sandbox_get_ordinary_task", {
        ...standard, idempotency_key: otherKey, task_ref: reference,
    }, options);
    assert.equal((await (await f.mobile("claim", { software_task_create: 1 })).json()).operation, null);
    assert.equal((await (await f.mobile("claim", { software_task_read: 1 })).json()).operation.task_ref, reference);
    const accepted = { ...body, operation_id: read.operation_id, idempotency_key: otherKey,
        task_report: { entries: [{ ...item, title: "日语阅读" }], truncated: false } };
    assert.equal((await f.mobile("receipt", accepted)).status, 200);
    assert.equal((await f.mobile("receipt", accepted)).status, 200);
    const summary = await f.tool("get", { namespace, operation_id: read.operation_id });
    assert.equal(summary.task_report.entries[0].title, "日语阅读");
    f.sqlite.close();
});

test("the two software-state read scopes reject cross-capability claims and out-of-schema data", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const standard = { namespace, device_id: device };
    const timer = await callSandboxTaskDraftTool("sandbox_get_timer", { ...standard, idempotency_key: key }, options);
    assert.equal((await (await f.mobile("claim", { software_timer: 1, software_wallet_read: 1 })).json()).operation, null);
    assert.equal((await (await f.mobile("claim", { software_timer_read: 1 })).json()).operation.state_kind, "timer");
    const timerReceipt = { operation_id: timer.operation_id, idempotency_key: key, status: "applied", recorded_at: new Date(fixed).toISOString() };
    const view = { timer_version: 2, started_at_millis: null, end_millis: fixed + 14_500, active: true, remaining_seconds: 15 };
    assert.equal((await f.mobile("receipt", { ...timerReceipt, state_report: { ...view, proof: "unapproved" } })).status, 400);
    assert.equal((await f.mobile("receipt", { ...timerReceipt, state_report: view })).status, 200);
    assert.deepEqual((await f.tool("get", { namespace, operation_id: timer.operation_id })).state_report, view);
    const id = crypto.randomUUID();
    const points = await callSandboxTaskDraftTool("sandbox_get_points", { ...standard, idempotency_key: id }, options);
    assert.equal((await (await f.mobile("claim", { software_timer_read: 1 })).json()).operation, null);
    assert.equal((await (await f.mobile("claim", { software_wallet_read: 1 })).json()).operation.state_kind, "points");
    const pointsReceipt = { ...timerReceipt, operation_id: points.operation_id, idempotency_key: id,
        state_report: { balance: 56, balance_version: 2 } };
    assert.equal((await f.mobile("receipt", pointsReceipt)).status, 200);
    assert.equal((await f.mobile("receipt", pointsReceipt)).status, 200);
    const observed = await f.tool("get", { namespace, operation_id: points.operation_id });
    assert.equal(observed.state_report.balance, 56);
    f.sqlite.close();
});

test("native difficulty, task criteria and paginated reads travel through the authorized queue", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const queue = (name, args = {}) => callSandboxTaskDraftTool("sandbox_" + name, {
        namespace, device_id: device, idempotency_key: key, ...args,
    }, options);
    const reference = (n) => n.toString(16).padStart(64, "0");
    const recorded_at = new Date(fixed).toISOString();
    const content = { title: "复习单词", category: "study", schedule: "daily", acceptance: "默写三个词" };
    assert.equal((await queue("create_ordinary_task", { ...content, acceptance: "拍照" })).error, "invalid_fields");
    const created = await queue("create_ordinary_task", content);
    assert.equal((await (await f.mobile("claim", { software_task_create: 1 })).json()).operation.acceptance, content.acceptance);
    const row = { task_ref: reference(1), revision: 0, archived: false, completed: false, review: "Draft", reward_points: 0 };
    const accept = (operation_id, idempotency_key, task_report) =>
        f.mobile("receipt", { operation_id, idempotency_key, status: "applied", recorded_at, task_report });
    assert.equal((await accept(created.operation_id, key, { entries: [row], truncated: false })).status, 200);

    const reviewKey = crypto.randomUUID();
    const reviewed = await queue("review_ordinary_task", {
        task_ref: row.task_ref, expected_task_revision: 0, difficulty: "Hard", idempotency_key: reviewKey,
    });
    assert.equal((await (await f.mobile("claim", { software_task_review: 1 })).json()).operation.difficulty, "Hard");
    const reviewedRow = { ...row, revision: 1, review: "Validated", reward_points: 10 };
    assert.equal((await accept(reviewed.operation_id, reviewKey, { entries: [{ ...reviewedRow, reward_points: 5 }], truncated: false })).status, 400);
    assert.equal((await accept(reviewed.operation_id, reviewKey, { entries: [reviewedRow], truncated: false })).status, 200);

    const pageKey = crypto.randomUUID();
    const page = await queue("list_ordinary_tasks", { after_task_ref: row.task_ref, idempotency_key: pageKey });
    assert.equal((await (await f.mobile("claim", { software_task_read: 1 })).json()).operation.after_task_ref, row.task_ref);
    const entries = Array.from({ length: 12 }, (_, index) => ({
        ...reviewedRow, task_ref: reference(index + 2), title: "复习单词", schedule: "daily", difficulty: "Hard",
    }));
    assert.equal((await accept(page.operation_id, pageKey, { entries, truncated: true, next_cursor: reference(1) })).status, 400);
    assert.equal((await accept(page.operation_id, pageKey, { entries, truncated: true, next_cursor: reference(13) })).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id: page.operation_id })).task_report.next_cursor, reference(13));
    f.sqlite.close();
});

test("targeted completion bonds the disclosed task and version to the receipt", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const args = { namespace, device_id: device, idempotency_key: key, task_ref: "3".repeat(64), expected_task_revision: 4 };
    const noRevision = { ...args };
    delete noRevision.expected_task_revision;
    assert.equal((await callSandboxTaskDraftTool("sandbox_complete_ordinary_task", noRevision, options)).error, "invalid_fields");
    const queued = await callSandboxTaskDraftTool("sandbox_complete_ordinary_task", args, options);
    const claim = (await (await f.mobile("claim", { software_completion: 1 })).json()).operation;
    assert.equal(claim.task_ref, args.task_ref);
    assert.equal(claim.expected_task_revision, 4);
    const basic = { operation_id: queued.operation_id, idempotency_key: key, status: "applied",
        recorded_at: new Date(fixed).toISOString(), earned_points: 7 };
    assert.equal((await f.mobile("receipt", basic)).status, 409);
    const report = { task_ref: args.task_ref, completed: true, revision: 5, ledger_id: queued.operation_id };
    assert.equal((await f.mobile("receipt", { ...basic, completion_report: { ...report, before_balance: 10, after_balance: 15 } })).status, 400);
    assert.equal((await f.mobile("receipt", { ...basic, completion_report: report })).status, 200);
    assert.equal((await f.mobile("receipt", { ...basic, completion_report: report })).status, 200);
    assert.deepEqual((await f.tool("get", { namespace, operation_id: queued.operation_id })).completion_report, report);
    f.sqlite.close();
});

test("ledger pagination retains the last disclosed operation ID", async () => {
    const f = fixture();
    const options = { db: f.db, clock: () => fixed, owner: "fixture-owner", canTargetDevice: async () => true };
    const cursor = crypto.randomUUID();
    const args = { namespace, device_id: device, idempotency_key: key, before_operation_id: cursor };
    const queued = await callSandboxTaskDraftTool("sandbox_list_point_transactions", args, options);
    const operation = (await (await f.mobile("claim", { software_wallet_read: 1 })).json()).operation;
    assert.equal(operation.before_operation_id, cursor);
    const tx = Array.from({ length: 12 }, () => ({ operation_id: crypto.randomUUID(), points_delta: 7,
        source: "ordinary_task", reason: null, before_balance: 2, after_balance: 9, recorded_at_millis: fixed - 1 }));
    const receipt = { operation_id: queued.operation_id, idempotency_key: key, status: "applied", recorded_at: new Date(fixed).toISOString() };
    const send = (next_cursor) => f.mobile("receipt", { ...receipt, state_report: { transactions: tx, next_cursor } });
    assert.equal((await send(cursor)).status, 400);
    const last = tx.at(-1).operation_id;
    assert.equal((await send(last)).status, 200);
    assert.equal((await f.tool("get", { namespace, operation_id: queued.operation_id })).state_report.next_cursor, last);
    f.sqlite.close();
});

test("batch requires distinct revisions, capable client and replay-safe itemized receipt", async () => {
    const f = fixture();
    const targets = ["a","b"].map(c => ({task_ref:c.repeat(64), expected_task_revision:1}));
    const enqueue = items => callSandboxTaskDraftTool("sandbox_complete_ordinary_tasks",
        {namespace,device_id:device,idempotency_key:key,targets:items},
        {db:f.db,clock:()=>fixed,owner:"fixture-owner",canTargetDevice:async()=>true});
    assert.equal((await enqueue([targets[0],targets[0]])).error,"invalid_fields");
    const queued = await enqueue(targets);
    assert.equal(queued.status,"pending");
    assert.equal((await (await f.mobile("claim",{software_completion:1})).json()).operation,null);
    const claimed = (await (await f.mobile("claim",{software_completion:1,software_batch:1})).json()).operation;
    assert.deepEqual(claimed.targets,targets);
    const batch = [{...targets[0],status:"applied",earned_points:5,ledger_id:wrongDevice,revision:2},
        {...targets[1],status:"failed",reason:"stale_revision"}];
    const receipt = {operation_id:queued.operation_id,idempotency_key:key,status:"applied",
        recorded_at:new Date(fixed).toISOString(),batch_report:{batch}};
    assert.equal((await f.mobile("receipt",receipt)).status,200);
    assert.equal((await f.mobile("receipt",receipt)).status,200);
    batch[0].earned_points=7;
    assert.equal((await f.mobile("receipt",receipt)).status,409);
    f.sqlite.close();
});

test("draft capability isolation and proposed rewards cannot mint arbitrary points", async () => {
    const f = fixture();
    const ordinary = args => callSandboxTaskDraftTool("sandbox_create_ordinary_task",
        {...f.make, ...args},{db:f.db,clock:()=>fixed,owner:"fixture-owner",canTargetDevice:async()=>true});
    assert.equal((await ordinary({reward_points:7})).error,"invalid_fields");
    assert.equal((await ordinary({difficulty:"Easy",reward_points:20})).error,"invalid_fields");
    assert.equal((await ordinary({difficulty:"Medium",reward_points:7})).status,"pending");
    assert.equal((await (await f.mobile("claim",{draft_actions:["create_task_draft"]})).json()).operation,null);
    const op = (await (await f.mobile("claim",{draft_actions:[],software_task_create:1})).json()).operation;
    assert.equal(op.difficulty,"Medium");
    assert.equal(op.task_action,"create");
    assert.equal(op.reward_points,undefined);
    f.sqlite.close();
    const old = fixture();
    await old.tool("create", old.make);
    assert.equal((await (await old.mobile("claim",{draft_actions:[],software_task_create:1})).json()).operation,null);
    assert.equal((await (await old.mobile("claim",{draft_actions:["create_task_draft"]})).json()).operation.type,"create_task_draft");
    old.sqlite.close();
});

test("v17 parks a durable confirmation, recovers a lost claim and preserves v16 serialization", async () => {
    const f = fixture();
    const first = await f.tool("create",f.make);
    assert.equal((await (await f.mobile("claim",{})).json()).operation.operation_id,first.operation_id);
    f.advance(10);
    const next = await callSandboxTaskDraftTool("sandbox_get_points",
        {namespace,device_id:device,idempotency_key:wrongDevice},
        {db:f.db,clock:()=>fixed+10,owner:"fixture-owner",canTargetDevice:async()=>true});
    const capabilities = {draft_actions:[],software_wallet_read:1};
    const claim = async args => (await (await f.mobile("claim",args)).json()).operation;
    assert.equal(await claim(capabilities),null);
    const modern = {...capabilities,held_operation_ids:[first.operation_id]};
    assert.equal((await claim(modern)).operation_id,next.operation_id);
    assert.equal((await claim(modern)).operation_id,next.operation_id);
    assert.equal((await f.mobile("claim",{held_operation_ids:["not-an-id"]})).status,400);
    assert.equal((await f.mobile("claim",{held_operation_ids:Array(65).fill(key)})).status,400);
    assert.equal((await f.tool("get",{namespace,operation_id:first.operation_id})).status,"processing");
    assert.equal((await f.mobile("receipt",{operation_id:first.operation_id,idempotency_key:key,
        recorded_at:new Date(fixed+10).toISOString(),status:"rejected",reason:"declined_on_device"})).status,200);
    f.sqlite.close();
});

test("life writes are versioned independently of legacy draft categories and claims", async () => {
    const f = fixture();
    const env = { db:f.db, clock:()=>fixed, owner:"fixture-owner", canTargetDevice:async()=>true };
    const args = {namespace,device_id:device,idempotency_key:key,title:"整理书桌",category:"life",schedule:"once"};
    const create = input => callSandboxTaskDraftTool("sandbox_create_ordinary_task",input,env);
    assert.equal((await f.tool("create",args)).error,"invalid_fields");
    for (const fields of [{title:"不明确"}, {details:"私 密"}, {acceptance:"私聊"}, {title:"惩罚"}, {details:"钥匙"}]) {
        assert.equal((await create({...args,...fields})).error, "invalid_fields");
    }
    const first = await create(args);
    assert.equal(first.status,"pending");
    assert.equal((await create(args)).operation_id,first.operation_id);
    const claim = async fields => (await (await f.mobile("claim",fields)).json()).operation;
    assert.equal(await claim({software_task_create:1}),null);
    assert.equal(await claim({software_life:1}),null);
    assert.equal(await claim({software_life:1,software_task_update:1}),null);
    const op = await claim({software_task_create:1,software_life:1});
    assert.equal(op.category,"life");
    assert.equal(op.task_action,"create");
    const task_ref = "a".repeat(64);
    const item = {task_ref,revision:0,completed:false,archived:false,review:"Draft",reward_points:0};
    const receipt = {operation_id:first.operation_id,idempotency_key:key,recorded_at:new Date(fixed).toISOString(),
        status:"applied",task_report:{entries:[item],truncated:false}};
    assert.equal((await f.mobile("receipt",receipt)).status,200);
    const update = await callSandboxTaskDraftTool("sandbox_update_ordinary_task",
        {...args,task_ref,expected_task_revision:0,title:"洗碗",idempotency_key:wrongDevice},env);
    assert.equal(update.status,"pending");
    assert.equal(await claim({software_task_update:1}),null);
    const changed = await claim({software_life:1,software_task_update:1});
    assert.equal(changed.category,"life");
    assert.equal(changed.task_action,"update");
    assert.equal((await f.mobile("receipt",{...receipt,operation_id:update.operation_id,idempotency_key:wrongDevice,
        task_report:{entries:[{...item,revision:1}],truncated:false}})).status,200);
    f.sqlite.close();
});

test("ordinary life receipt supports corrected titles but rejects private data even when classified", async () => {
    const f = fixture();
    const options = {db:f.db,clock:()=>fixed,owner:"fixture-owner",canTargetDevice:async()=>true};
    const queued = await callSandboxTaskDraftTool("sandbox_list_ordinary_tasks",
        {namespace,device_id:device,idempotency_key:key},options);
    assert.equal((await f.mobile("claim",{software_task_read:1})).status,200);
    const item = {task_ref:"b".repeat(64),revision:3,completed:true,archived:false,review:"Validated",
        reward_points:7,difficulty:"Medium",title:"收拾东西",category:"life",source:"Template",schedule:"daily"};
    const report = fields => f.mobile("receipt",{operation_id:queued.operation_id,idempotency_key:key,status:"applied",
        recorded_at:new Date(fixed).toISOString(),task_report:{entries:[{...item,...fields}],truncated:false}});
    for (const title of ["隐 私","日语锁具","身体控制","生活奖惩","惩 罚","lockbox","私人手机号"]) {
        assert.equal((await report({title})).status,400);
    }
    assert.equal((await report({category:"other"})).status,400);
    assert.equal((await report({})).status,200);
    const result = await f.tool("get",{namespace,operation_id:queued.operation_id});
    assert.equal(result.task_report.entries[0].category,"life");
    f.sqlite.close();
});

test("MCP advertises life only for current ordinary create and update", () => {
    const { tools } = createSandboxTaskDraftAdapter({});
    const category = name => tools.find(tool => tool.name === "sandbox_" + name).inputSchema.properties.category.enum;
    for (const action of ["create","update"]) {
        assert.deepEqual(category(action+"_ordinary_task"),["study","exercise","life"]);
        assert.deepEqual(category(action+"_task_draft"),["study","exercise"]);
    }
});

test("v19 distinguishes a fresh claim from a processing replay even in the same millisecond", async () => {
    const f = fixture();
    const args = {namespace,device_id:device,idempotency_key:key,task_ref:"c".repeat(64),expected_task_revision:2};
    const queued = await callSandboxTaskDraftTool("sandbox_complete_ordinary_task",args,
        {db:f.db,clock:()=>fixed,owner:"fixture-owner",canTargetDevice:async()=>true});
    const claim = async body => (await (await f.mobile("claim",body)).json()).operation;
    const input = {software_completion:1,completion_protocol:2,held_operation_ids:[]};
    assert.equal((await claim(input)).recovered_claim,false);
    assert.equal((await claim(input)).recovered_claim,true);
    assert.equal((await claim({software_completion:1})).recovered_claim,undefined);
    assert.equal(await claim({...input,held_operation_ids:[queued.operation_id]}),null);
    const basic = {operation_id:queued.operation_id,idempotency_key:key,status:"failed",
        recorded_at:new Date(fixed).toISOString(),reason:"review_required"};
    const report = {task_ref:args.task_ref,completed:false,earned_points:0,reason:basic.reason,revision:2};
    for (const change of [{earned_points:5},{completed:true},{revision:-1},{title:"隐私"},{reason:"stale_revision"}]) {
        assert.equal((await f.mobile("receipt",{...basic,completion_report:{...report,...change}})).status,400);
    }
    assert.equal((await f.mobile("receipt",{...basic,completion_report:report})).status,200);
    const read = await f.tool("get",{namespace,operation_id:queued.operation_id});
    assert.equal(read.status,"failed");
    assert.deepEqual(read.completion_report,report);
    f.sqlite.close();
});

test("v19 batch permits redacted retry only, never a changed outcome or protected title", async () => {
    const f = fixture();
    const targets = ["c","d"].map(char => ({task_ref:char.repeat(64),expected_task_revision:0}));
    const queued = await callSandboxTaskDraftTool("sandbox_complete_ordinary_tasks",
        {namespace,device_id:device,idempotency_key:key,targets},
        {db:f.db,clock:()=>fixed,owner:"fixture-owner",canTargetDevice:async()=>true});
    await f.mobile("claim",{software_completion:1,software_batch:1,completion_protocol:2,held_operation_ids:[]});
    const ok = {...targets[0],status:"applied",revision:1,earned_points:5,completed:true,ledger_id:wrongDevice};
    const failed = {...targets[1],status:"failed",revision:null,earned_points:0,completed:false,reason:"task_unavailable"};
    const send = async (a,b) => (await f.mobile("receipt",{operation_id:queued.operation_id,idempotency_key:key,
        status:"applied",recorded_at:new Date(fixed).toISOString(),batch_report:{batch:[a,b]}})).status;
    assert.equal(await send(ok,{...failed,title:"普通任务"}),400);
    assert.equal(await send(ok,{...failed,earned_points:5}),400);
    assert.equal(await send({...ok,title:"复习单词"},failed),200);
    assert.equal(await send(ok,failed),200);
    assert.equal(await send({...ok,title:"整理书桌"},failed),409);
    assert.equal(await send({...ok,earned_points:7},failed),409);
    f.sqlite.close();
});
