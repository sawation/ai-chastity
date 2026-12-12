// Additive routes for the independent sandbox only. Host supplies existing auth and D1 bindings.
const namespace = "project-beta-sandbox-task-draft";
const path = "/bridge/v1/task-drafts/";
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const forbidden = /锁|钥匙|处罚|惩罚|私密|裸照|验证码|凭据|密码|令牌|\b(?:lock|unlock|bluetooth|ble|key|punish|proof|password|token|oauth|cookie|secret)\b|https?[:：]|www\./iu;
const owners = /^[a-zA-Z0-9_-]{1,100}$/;
const table = "bridge_v3a_task_drafts";
const day = 86_400_000;

const shape = (value, required, optional = []) => value && typeof value === "object" && !Array.isArray(value) &&
    required.every((key) => Object.hasOwn(value, key)) &&
    Object.keys(value).every((key) => required.includes(key) || optional.includes(key));
const isUuid = (value) => typeof value === "string" && uuid.test(value);
const ownerValid = (value) => typeof value === "string" && owners.test(value);
const safeText = (value, lower, upper) => typeof value === "string" && value.length >= lower && value.length <= upper &&
    value === value.trim() && !/[\p{Cc}\p{Cf}]/u.test(value) && !forbidden.test(value.normalize("NFKC"));
const moment = (value) => {
    if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3})?Z$/.test(value)) return NaN;
    const parsed = Date.parse(value);
    return Number.isFinite(parsed) && iso(parsed).replace(/\.000Z$/, "Z") === value.replace(/\.000Z$/, "Z") ? parsed : NaN;
};
const iso = (value) => new Date(value).toISOString();
const json = (body, status = 200) => Response.json(body, { status, headers: { "Cache-Control": "no-store" } });
const invalid = () => ({ error: "invalid_fields" });

function summarize(row, at) {
    const expired = ["pending", "processing"].includes(row.status) && row.expires_at <= at;
    return {
        namespace,
        operation_id: row.operation_id,
        status: expired ? "expired" : row.status,
        expires_at: iso(row.expires_at),
        recorded_at: row.recorded_at === null ? null : iso(row.recorded_at),
        received_at: row.received_at === null ? null : iso(row.received_at),
    };
}

function wire(row) {
    return {
        namespace, operation_id: row.operation_id, idempotency_key: row.idempotency_key,
        type: "create_task_draft", status: "processing", created_at: iso(row.created_at), expires_at: iso(row.expires_at),
        title: row.title, details: row.details, category: row.category, schedule: row.schedule,
        due_at: row.due_at === null ? null : iso(row.due_at),
    };
}

export function isSandboxTaskDraftPath(pathname) {
    return pathname.startsWith(path);
}

/** Tool adapter. Invoke only after the embedding Site has granted the owner its separate sandbox MCP scope. */
export async function callSandboxTaskDraftTool(name, args, { db, owner, canTargetDevice, clock = Date.now }) {
    if (!ownerValid(owner)) return { error: "forbidden" };
    const at = clock();
    if (name === "sandbox_create_task_draft") {
        if (!shape(args, ["namespace", "device_id", "idempotency_key", "title", "category", "schedule"],
            ["details", "due_at", "ttl_seconds"]) || args.namespace !== namespace ||
            !isUuid(args.device_id) || !isUuid(args.idempotency_key) ||
            !safeText(args.title, 1, 80) || !safeText(args.details ?? "", 0, 480) ||
            (Object.hasOwn(args, "details") && typeof args.details !== "string") ||
            !["study", "exercise"].includes(args.category) || !["once", "daily"].includes(args.schedule)) return invalid();
        const ttl = Object.hasOwn(args, "ttl_seconds") ? args.ttl_seconds : 7200;
        const due = Object.hasOwn(args, "due_at") ? moment(args.due_at) : null;
        if (!Number.isInteger(ttl) || ttl < 1 || ttl > 86_400 ||
            (due !== null && (!Number.isFinite(due) || due > at + 366 * day))) return invalid();
        if (typeof canTargetDevice !== "function" || (await canTargetDevice(owner, args.device_id)) !== true) {
            return { error: "forbidden" };
        }
        const keyQuery = db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND idempotency_key=?`);
        let row = await keyQuery.bind(owner, args.idempotency_key).first();
        if (!row) {
            if (due !== null && due < at) return invalid();
            const operation = crypto.randomUUID();
            const results = await db.batch([
                db.prepare(`INSERT INTO ${table}
                    (owner_key,operation_id,idempotency_key,device_id,title,details,category,schedule,due_at,created_at,expires_at,ttl_seconds,status)
                    SELECT ?,?,?,?,?,?,?,?,?,?,?,?,'pending'
                    WHERE (SELECT count(*) FROM ${table}
                        WHERE owner_key=? AND status IN ('pending','processing') AND expires_at>?) < 64
                    ON CONFLICT(owner_key,idempotency_key) DO NOTHING`).bind(
                    owner, operation, args.idempotency_key, args.device_id, args.title, args.details ?? "",
                    args.category, args.schedule, due, at, at + ttl * 1000, ttl, owner, at),
                keyQuery.bind(owner, args.idempotency_key),
            ]);
            row = results[1].results[0];
            if (!row) return { error: "queue_limit" };
        }
        if (row.device_id !== args.device_id || row.title !== args.title || row.details !== (args.details ?? "") ||
            row.category !== args.category || row.schedule !== args.schedule || row.due_at !== due || row.ttl_seconds !== ttl) {
            return { error: "idempotency_conflict" };
        }
        return summarize(row, at);
    }
    if (!["sandbox_get_task_draft", "sandbox_cancel_task_draft"].includes(name) ||
        !shape(args, ["namespace", "operation_id"]) || args.namespace !== namespace || !isUuid(args.operation_id)) return invalid();
    const read = db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND operation_id=?`).bind(owner, args.operation_id);
    if (name === "sandbox_get_task_draft") {
        const row = await read.first();
        return row ? summarize(row, at) : { error: "not_found" };
    }
    const result = await db.batch([
        db.prepare(`UPDATE ${table} SET status='cancelled'
            WHERE owner_key=? AND operation_id=? AND status='pending' AND expires_at>?`).bind(owner, args.operation_id, at),
        read,
    ]);
    const row = result[1].results[0];
    if (!row) return { error: "not_found" };
    return row.status === "cancelled" ? summarize(row, at) : { error: "not_cancellable", ...summarize(row, at) };
}

async function smallJson(request) {
    if (request.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() !== "application/json") return null;
    const stream = request.body?.getReader();
    if (!stream) return null;
    const decoder = new TextDecoder("utf-8", { fatal: true });
    let text = "";
    let size = 0;
    try {
        for (;;) {
            const { value, done } = await stream.read();
            if (done) return JSON.parse(text + decoder.decode());
            size += value.byteLength;
            if (size > 2048) {
                await stream.cancel();
                return null;
            }
            text += decoder.decode(value, { stream: true });
        }
    } catch {
        return null;
    } finally {
        stream.releaseLock();
    }
}

/**
 * authorizeDevice must verify the existing Site access AND live device credential/sandbox scope.
 * It returns the verified { owner, device }; neither may come from request JSON.
 */
export async function handleSandboxTaskDraftDevice(request, { db, authorizeDevice, clock = Date.now }) {
    const url = new URL(request.url);
    if (url.search || !["claim", "receipt"].some((route) => url.pathname === path + route)) return json({ error: "not_found" }, 404);
    if (request.method !== "POST") return json({ error: "method" }, 405);
    let identity;
    try {
        identity = await authorizeDevice?.(request);
    } catch {
        return json({ error: "forbidden" }, 403);
    }
    if (!ownerValid(identity?.owner) || !isUuid(identity?.device)) return json({ error: "forbidden" }, 403);
    const { owner, device } = identity;
    const body = await smallJson(request);
    const at = clock();
    if (url.pathname === path + "claim") {
        if (!shape(body, [])) return json(invalid(), 400);
        const result = await db.batch([
            db.prepare(`UPDATE ${table} SET status='processing', claimed_at=?
                WHERE operation_id=(SELECT operation_id FROM ${table}
                    WHERE owner_key=? AND device_id=? AND status='pending' AND expires_at>?
                    ORDER BY created_at, operation_id LIMIT 1)
                AND NOT EXISTS (SELECT 1 FROM ${table} WHERE owner_key=? AND device_id=? AND status='processing' AND expires_at>?)`)
                .bind(at, owner, device, at, owner, device, at),
            db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND device_id=? AND status='processing' AND expires_at>?
                ORDER BY claimed_at, operation_id LIMIT 1`).bind(owner, device, at),
        ]);
        const row = result[1].results[0];
        return json({ operation: row ? wire(row) : null });
    }
    if (!shape(body, ["operation_id", "idempotency_key", "status", "recorded_at"]) || !isUuid(body.operation_id) ||
        !isUuid(body.idempotency_key) || body.status !== "applied") return json(invalid(), 400);
    const recorded = moment(body.recorded_at);
    if (!Number.isFinite(recorded) || recorded > at + 60_000) return json(invalid(), 400);
    const result = await db.batch([
        db.prepare(`UPDATE ${table} SET status='applied', recorded_at=?, received_at=?
            WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=? AND status='processing'
            AND created_at<=? AND expires_at>?`)
            .bind(recorded, at, owner, device, body.operation_id, body.idempotency_key, recorded, recorded),
        db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=?`)
            .bind(owner, device, body.operation_id, body.idempotency_key),
    ]);
    const row = result[1].results[0];
    if (row?.status !== "applied" || row.recorded_at !== recorded) return json({ error: "receipt_conflict" }, 409);
    return json({ operation_id: row.operation_id, status: row.status });
}
