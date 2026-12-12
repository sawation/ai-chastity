// Pure fixture handler for a separate, externally authenticated sandbox route.
// This module has no runtime bindings or production-data inputs.
const namespace = "bridge-v3a-fixture";
const tasks = Object.freeze([
  Object.freeze({ task_id: "v3a-fixture-study", title: "合成学习任务", completed: true, reward_points: 5, review_status: "synthetic_fixture" }),
  Object.freeze({ task_id: "v3a-fixture-exercise", title: "合成运动任务", completed: false, reward_points: 5, review_status: "synthetic_fixture" }),
]);
const tools = new Set(["get_points", "list_point_transactions", "list_tasks", "get_task"]);
const meta = Object.freeze({ namespace, fixture_only: true, freshness: "offline_fixture", observed_at: null });

export function resolveFixtureRead(operation, args) {
  if (typeof operation !== "string" || !tools.has(operation)) return { ok: false, error: "unsupported_operation" };
  if (!args || typeof args !== "object" || Array.isArray(args) || !Object.hasOwn(args, "namespace") || args.namespace !== namespace)
    return { ok: false, error: "invalid_namespace" };
  const allowed = new Set(["namespace", "require_fresh"]);
  if (operation === "list_tasks") allowed.add("completed");
  if (operation === "get_task") allowed.add("task_id");
  if (Object.keys(args).some((key) => !allowed.has(key))) return { ok: false, error: "invalid_fields" };
  if ("require_fresh" in args && typeof args.require_fresh !== "boolean") return { ok: false, error: "invalid_fields" };
  if ("completed" in args && typeof args.completed !== "boolean") return { ok: false, error: "invalid_fields" };
  if (operation === "get_task" && typeof args.task_id !== "string") return { ok: false, error: "invalid_fields" };
  if (args.require_fresh === true) return { ok: false, ...meta, error: "fresh_data_unavailable" };
  if (operation === "get_points") return { ok: true, ...meta, balance: 105 };
  if (operation === "list_point_transactions") return {
    ok: true, ...meta, transactions: [{
      transaction_id: "67f214e4-002b-46c8-af39-6f51a5006807",
      reason: "synthetic_task_completion", delta: 5, timestamp_millis: 1767225600000,
    }],
  };
  if (operation === "list_tasks") return {
    ok: true, ...meta, tasks: tasks.filter((task) => args.completed === undefined || task.completed === args.completed),
  };
  const task = tasks.find((entry) => entry.task_id === args.task_id);
  return task ? { ok: true, ...meta, task } : { ok: false, ...meta, error: "not_found" };
}

const path = "/bridge/v3a/sandbox/read";
const maxBytes = 4_096;

async function readSmallJson(request) {
  const reader = request.body?.getReader();
  if (!reader) return null;
  const text = new TextDecoder("utf-8", { fatal: true });
  let decoded = "";
  let bytes = 0;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) return JSON.parse(decoded + text.decode());
      bytes += value.byteLength;
      if (bytes > maxBytes) {
        await reader.cancel();
        return null;
      }
      decoded += text.decode(value, { stream: true });
    }
  } catch {
    return null;
  } finally {
    reader.releaseLock();
  }
}

function json(body, status) {
  return Response.json(body, { status, headers: { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" } });
}

/** The embedding Worker must verify its existing credentials AND sandbox read scope. */
export async function handleFixtureRead(request, authorize) {
  const target = new URL(request.url);
  if (target.pathname !== path || target.search) return json({ ok: false, error: "not_found" }, 404);
  if (request.method !== "POST") {
    return new Response(null, { status: 405, headers: { Allow: "POST", "Cache-Control": "no-store" } });
  }
  let approved = false;
  try {
    approved = typeof authorize === "function" && (await authorize(request, namespace)) === true;
  } catch {
    // Authentication failures are indistinguishable from missing permission.
  }
  if (!approved) return json({ ok: false, error: "forbidden" }, 403);
  const media = request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase();
  if (media !== "application/json") return json({ ok: false, error: "unsupported_media_type" }, 415);
  const body = await readSmallJson(request);
  if (!body || typeof body !== "object" || Array.isArray(body) || Object.keys(body).length !== 2 ||
      !Object.hasOwn(body, "operation") || !Object.hasOwn(body, "arguments")) {
    return json({ ok: false, error: "invalid_request" }, 400);
  }
  const result = resolveFixtureRead(body.operation, body.arguments);
  const status = result.ok ? 200 : result.error === "fresh_data_unavailable" ? 409 : result.error === "not_found" ? 404 : 400;
  return json(result, status);
}
