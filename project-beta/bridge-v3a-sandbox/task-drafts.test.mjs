import { test } from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { readFileSync } from "node:fs";
import { createSandboxTaskDraftAdapter } from "./task-drafts-mcp.mjs";
import { callSandboxTaskDraftTool, handleSandboxTaskDraftDevice } from "./task-drafts.mjs";

const namespace = "project-beta-sandbox-task-draft";
const device = "00000000-0000-4000-8000-000000000001";
const wrongDevice = "00000000-0000-4000-8000-000000000002";
const key = "00000000-0000-4000-8000-000000000003";
const fixed = Date.parse("2026-01-01T12:00:00.000Z");

function fixture() {
    const sqlite = new DatabaseSync(":memory:");
    sqlite.exec(readFileSync(new URL("migrations/task-drafts.sql", import.meta.url), "utf8"));
    const db = {
        prepare(query) {
            return { bind(...args) {
                return {
                    first: async () => sqlite.prepare(query).get(...args),
                    run: () => {
                        const stmt = sqlite.prepare(query);
                        if (query.trim().startsWith("SELECT")) return { results: stmt.all(...args) };
                        stmt.run(...args);
                        return { results: [] };
                    },
                };
            } };
        },
        async batch(statements) {
            sqlite.exec("BEGIN");
            try {
                const results = statements.map((stmt) => stmt.run());
                sqlite.exec("COMMIT");
                return results;
            } catch (e) {
                sqlite.exec("ROLLBACK");
                throw e;
            }
        },
    };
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
    assert.deepEqual(names, ["sandbox_create_task_draft", "sandbox_get_task_draft", "sandbox_cancel_task_draft"]);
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
