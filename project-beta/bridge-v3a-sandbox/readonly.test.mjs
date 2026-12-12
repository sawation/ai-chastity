import assert from "node:assert/strict";
import test from "node:test";
import { resolveFixtureRead } from "./readonly.mjs";

const fixture = { namespace: "bridge-v3a-fixture" };

test("points and transactions are explicitly synthetic and never fresh", () => {
  const points = resolveFixtureRead("get_points", fixture);
  assert.deepEqual(points, { ok: true, ...fixture, fixture_only: true, freshness: "offline_fixture", observed_at: null, balance: 105 });
  assert.equal(resolveFixtureRead("list_point_transactions", fixture).transactions[0].delta, 5);
  for (const command of ["get_points", "list_point_transactions", "list_tasks", "get_task"]) {
    const result = resolveFixtureRead(command, { ...fixture, require_fresh: true,
      ...(command === "get_task" ? { task_id: "v3a-fixture-study" } : {}) });
    assert.equal(result.error, "fresh_data_unavailable");
    assert.equal(result.balance, undefined);
    assert.equal(result.task, undefined);
  }
});

test("only the synthetic catalog, completion filter and aliases are exposed", () => {
  assert.equal(resolveFixtureRead("list_tasks", fixture).tasks.length, 2);
  const task = resolveFixtureRead("list_tasks", { ...fixture, completed: false }).tasks[0];
  assert.deepEqual(resolveFixtureRead("get_task", { ...fixture, task_id: task.task_id }).task, task);
  assert.equal(resolveFixtureRead("get_task", { ...fixture, task_id: "unknown" }).error, "not_found");
});

test("rejects formal scope, injected fields, mutations and malformed inputs", () => {
  assert.equal(resolveFixtureRead("get_points", { namespace: "production" }).error, "invalid_namespace");
  assert.equal(resolveFixtureRead("get_points", { ...fixture, user_id: "fixture" }).error, "invalid_fields");
  assert.equal(resolveFixtureRead("list_tasks", { ...fixture, completed: "true" }).error, "invalid_fields");
  assert.equal(resolveFixtureRead("adjust_points", { ...fixture, delta: 1 }).error, "unsupported_operation");
  assert.equal(resolveFixtureRead("get_task", null).error, "invalid_namespace");
});

test("adapter requires the embedding sandbox authorization and does not dispatch other routes", async () => {
  const { handleFixtureRead } = await import("./readonly.mjs");
  const endpoint = "https://fixture.invalid/bridge/v3a/sandbox/read";
  const post = (body, uri = endpoint) => new Request(uri, {
    method: "POST", headers: { "Content-Type": "application/json" }, body,
  });
  const body = JSON.stringify({ operation: "get_points", arguments: fixture });
  assert.equal((await handleFixtureRead(post(body))).status, 403);
  assert.equal((await handleFixtureRead(post(body), async () => { throw Error("fixture"); })).status, 403);
  assert.equal((await handleFixtureRead(post(body, "https://fixture.invalid/bridge/v1/state"), () => true)).status, 404);
  assert.equal((await handleFixtureRead(new Request(endpoint), () => true)).status, 405);
  const response = await handleFixtureRead(post(body), (_req, scope) => scope === fixture.namespace);
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("Cache-Control"), "no-store");
  assert.equal((await response.json()).balance, 105);
  const fresh = JSON.stringify({ operation: "get_points", arguments: { ...fixture, require_fresh: true } });
  assert.equal((await handleFixtureRead(post(fresh), () => true)).status, 409);
  assert.equal((await handleFixtureRead(post(" ".repeat(4_097)), () => true)).status, 400);
});
