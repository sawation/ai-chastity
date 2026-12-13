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
const pointDeltaValid = (value) => Number.isInteger(value) && value >= -5 && value <= 5 && value !== 0;
const versionValid = (value) => Number.isSafeInteger(value) && value >= 0 && value < Number.MAX_SAFE_INTEGER;
const timerDeltaValid = (value) => Number.isInteger(value) && value >= -3600 && value <= 3600 && value !== 0;
const timestampValid = (value) => Number.isSafeInteger(value) && value >= 0;
const timerReasons = new Set(["timer_unavailable", "no_active_timer", "timer_limit"]);
const timerReceiptFields = ["timer_version", "before_end_millis", "after_end_millis",
    "before_remaining_seconds", "after_remaining_seconds"];
const stateReads = new Map([["sandbox_get_timer", "timer"], ["sandbox_get_points", "points"],
    ["sandbox_list_point_transactions", "point_transactions"]]);
const taskActions = new Map([
    ["sandbox_list_ordinary_tasks", "list"], ["sandbox_get_ordinary_task", "get"],
    ["sandbox_create_ordinary_task", "create"], ["sandbox_update_ordinary_task", "update"],
    ["sandbox_review_ordinary_task", "review"], ["sandbox_archive_ordinary_task", "archive"],
]);
const taskRefValid = (value) => typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
const taskActivity = /备考|背词|做题|刷题|练习|自习|听写|听读|跟读|背诵|汉字|文法|N[1-5]|JLPT|健身|跑步机|俯卧撑|深蹲|平板支撑|跳绳|游泳|骑行|仰卧起坐|学习|复习|单词|词汇|课文|课程|阅读|读书|写作|作业|语法|听力|日语|英语|数学|运动|锻炼|慢跑|跑步|散步|拉伸|步行|瑜伽|cycling|reading|study|exercise|walking/iu;
const taskExcluded = /实体|身体|硬件|穿戴|佩戴|取下|物理|蓝牙|证明|拍照|验收|限制|监督|胁迫|电击|钥匙|安全退出|私聊|隐私|私照|角色扮演|琉璃子|惩戒|口令|身份证|住址|手机号|邮箱|@|[0-9]{8,}/u;
const routine = /^(?:今天|早上|中午|下午|晚上|每日|每天|睡前|按时|记得)?(?:整理(?:书桌|桌面|房间|床铺|衣柜)|打扫(?:房间|卫生|厨房)|做家务|扫地|拖地|洗碗|洗衣服|晾衣服|倒垃圾|浇花|买菜|做饭|吃(?:早|午|晚)饭|吃(?:早|午|晚)餐|喝水|刷牙|洗脸|洗澡|早睡|早起|铺床|遛狗|喂猫|洗澡并清洁干净|复盘)(?:[ ]?[0-9]{1,3}(?:次|分钟|杯))?$/u;
const additionalPrivate = /鎖|鑰匙|懲罰|惩罚|惩处|奖惩|獎懲|惩戒|禁欲|束缚|拘束|身体控制|私密|隐私|保密|私处|性器|裸照|设备控制|远程控制|强制|调教|chastity|padlock|lockbox|restraint|punish|bondage|safeword|passcode|credential|bearer|apikey|authorization|cookie|secret/iu;
function ordinaryText(value, min, max) {
    if (!safeText(value, min, max)) return false;
    const compact = value.normalize("NFKC").replace(/[\s._·-]/gu, "");
    return !taskExcluded.test(compact) && !additionalPrivate.test(compact);
}
// The original draft category column only accepts study/exercise. Ordinary operations
// have a separate discriminator. Tag life writes there, never reclassify a native row.
const lifeActions = new Map([["create_life","create"], ["update_life","update"]]);
const nativeRewards = new Map([["Easy", 5], ["Medium", 7], ["Hard", 10], ["Hardcore", 20]]);
const nativeReward = (value) => [...nativeRewards.values()].includes(value);
const taskTitle = (value) => ordinaryText(value, 1, 80) && taskActivity.test(value);
const iso = (value) => new Date(value).toISOString();
const json = (body, status = 200) => Response.json(body, { status, headers: { "Cache-Control": "no-store" } });
const invalid = () => ({ error: "invalid_fields" });

function summarize(row, at) {
    const expired = ["pending", "processing"].includes(row.status) && row.expires_at <= at;
    return {
        namespace,
        operation_id: row.operation_id,
        status: expired ? "expired" : row.decision_status ?? row.status,
        ...(row.decision_reason ? { reason: row.decision_reason } : {}),
        ...(row.status === "applied" && (row.decision_status === null || row.decision_status === "applied")
            ? resultFields(row) : row.decision_status === "failed" && row.completion_report_json && row.batch_targets === null
                ? { completion_report: JSON.parse(row.completion_report_json) } : {}),
        expires_at: iso(row.expires_at),
        recorded_at: row.recorded_at === null ? null : iso(row.recorded_at),
        received_at: row.received_at === null ? null : iso(row.received_at),
    };
}

function resultFields(row) {
    if (row.batch_targets !== null) return { batch_report: JSON.parse(row.completion_report_json) };
    if (row.software_completion === 1) return { earned_points: row.earned_points,
        ...(row.completion_report_json === null ? {} : { completion_report: JSON.parse(row.completion_report_json) }) };
    if (row.task_management !== null) return { task_report: JSON.parse(row.task_report_json) };
    if (row.state_read_kind !== null) return { state_report: JSON.parse(row.state_report_json) };
    if (row.timer_delta_seconds !== null) {
        return { timer_version: row.timer_version, before_end_millis: row.expected_end_millis,
            after_end_millis: row.timer_after_end_millis, before_remaining_seconds: row.timer_before_remaining_seconds,
            after_remaining_seconds: row.timer_after_remaining_seconds };
    }
    if (row.requested_points_delta !== null) {
        return { points_delta: row.requested_points_delta, balance_version: row.balance_version };
    }
    return { task_revision: row.task_revision ?? 0 };
}

function wire(row) {
    const operation = {
        namespace, operation_id: row.operation_id, idempotency_key: row.idempotency_key,
        type: row.state_read_kind !== null ? "read_software_state" : row.task_management !== null ? "manage_ordinary_task" : row.timer_delta_seconds !== null ? "adjust_timer" : row.requested_points_delta !== null ? "adjust_points" : row.software_completion === 1 ? "complete_ordinary_task" : row.command_type, status: "processing", created_at: iso(row.created_at), expires_at: iso(row.expires_at),
    };
    if (row.batch_targets !== null) return { ...operation, targets: JSON.parse(row.batch_targets) };
    if (row.state_read_kind !== null) return { ...operation, state_kind: row.state_read_kind,
        ...(row.before_operation_id === null ? {} : { before_operation_id: row.before_operation_id }) };
    if (row.task_management !== null) {
        const life = lifeActions.has(row.task_management);
        operation.task_action = lifeActions.get(row.task_management) ?? row.task_management;
        if (row.task_ref !== null) operation.task_ref = row.task_ref;
        if (row.expected_task_revision !== null) operation.expected_task_revision = row.expected_task_revision;
        if (row.completed_filter !== null) operation.completed_filter = row.completed_filter === 1;
        if (row.schedule_filter !== null) operation.schedule_filter = row.schedule_filter;
        if (row.after_task_ref !== null) operation.after_task_ref = row.after_task_ref;
        if (row.task_difficulty !== null) operation.difficulty = row.task_difficulty;
        if (row.task_acceptance !== null) operation.acceptance = row.task_acceptance;
        if (["create", "update"].includes(operation.task_action)) Object.assign(operation, {
            title: row.title, details: row.details, category: life ? "life" : row.category, schedule: row.schedule,
            due_at: row.due_at === null ? null : iso(row.due_at),
        });
        return operation;
    }
    if (row.timer_delta_seconds !== null) {
        return { ...operation, delta_seconds: row.timer_delta_seconds, expected_timer_version: row.expected_timer_version,
            expected_end_millis: row.expected_end_millis };
    }
    if (row.requested_points_delta !== null) {
        return { ...operation, delta: row.requested_points_delta, expected_balance_version: row.expected_balance_version, reason: row.details };
    }
    if (row.software_completion === 1 && row.task_ref !== null) {
        return { ...operation, task_ref: row.task_ref, expected_task_revision: row.expected_task_revision };
    }
    if (row.software_completion !== 1 && row.command_type !== "archive_task_draft") {
        Object.assign(operation, {
            title: row.title, details: row.details, category: row.category, schedule: row.schedule,
            due_at: row.due_at === null ? null : iso(row.due_at),
        });
    }
    if (row.command_type !== "create_task_draft") {
        operation.target_operation_id = row.target_operation_id;
        operation.expected_revision = row.expected_revision;
    }
    return operation;
}

export function isSandboxTaskDraftPath(pathname) {
    return pathname.startsWith(path);
}

/** Tool adapter. Invoke only after the embedding Site has granted the owner its separate sandbox MCP scope. */
export async function callSandboxTaskDraftTool(name, args, { db, owner, canTargetDevice, clock = Date.now }) {
    if (!ownerValid(owner)) return { error: "forbidden" };
    const at = clock();
    const batch = name === "sandbox_complete_ordinary_tasks";
    const completing = batch || name === "sandbox_complete_ordinary_task";
    const adjustingPoints = name === "sandbox_adjust_points";
    const adjustingTimer = name === "sandbox_adjust_timer";
    const management = taskActions.get(name) ?? null;
    const stateKind = stateReads.get(name) ?? null;
    const command = name === "sandbox_create_task_draft" || completing || adjustingPoints || adjustingTimer || management || stateKind ? "create_task_draft"
        : name === "sandbox_update_task_draft" ? "update_task_draft"
        : name === "sandbox_archive_task_draft" ? "archive_task_draft" : null;
    if (command) return enqueue(db, owner, args, command, canTargetDevice, at, completing, adjustingPoints, adjustingTimer, management, stateKind, batch);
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

async function enqueue(db, owner, args, command, canTargetDevice, at, completing, adjustingPoints, adjustingTimer, management, stateKind, batch) {
    const revise = command !== "create_task_draft";
    const taskTarget = (management !== null && !["list", "create"].includes(management)) ||
        (completing && !batch && (Object.hasOwn(args, "task_ref") || Object.hasOwn(args, "expected_task_revision")));
    const taskRevision = taskTarget && management !== "get";
    const taskContent = ["create", "update"].includes(management);
    const noContent = completing || adjustingPoints || adjustingTimer || stateKind !== null ||
        (management !== null && !taskContent) || command === "archive_task_draft";
    const required = ["namespace", "device_id", "idempotency_key"];
    const optional = ["ttl_seconds"];
    if (adjustingPoints) required.push("delta", "expected_balance_version", "reason");
    if (adjustingTimer) required.push("delta_seconds", "expected_timer_version", "expected_end_millis");
    if (revise) required.push("target_operation_id", "expected_revision");
    if (taskTarget) required.push("task_ref");
    if (management === "list") optional.push("completed_filter", "schedule_filter", "after_task_ref");
    if (management === "review" || taskContent) optional.push("difficulty", "reward_points");
    if (batch) required.push("targets");
    if (stateKind === "point_transactions") optional.push("before_operation_id");
    if (taskContent) optional.push("acceptance");
    if (taskRevision) required.push("expected_task_revision");
    if (!noContent) {
        required.push("title", "category", "schedule");
        optional.push("details", "due_at", "acceptance");
    }
    if (!shape(args, required, optional) || args.namespace !== namespace ||
        !isUuid(args.device_id) || !isUuid(args.idempotency_key)) return invalid();
    let batchTargets = null;
    if (batch) {
        if (!Array.isArray(args.targets) || args.targets.length < 1 || args.targets.length > 8 ||
            args.targets.some((t) => !shape(t, ["task_ref", "expected_task_revision"]) || !taskRefValid(t.task_ref) ||
                !Number.isInteger(t.expected_task_revision) || t.expected_task_revision < 0 || t.expected_task_revision >= 2147483647) ||
            new Set(args.targets.map((t) => t.task_ref)).size !== args.targets.length) return invalid();
        batchTargets = JSON.stringify(args.targets.map(({ task_ref, expected_task_revision }) => ({ task_ref, expected_task_revision })));
    }
    if (Object.hasOwn(args, "reward_points") && nativeRewards.get(args.difficulty) !== args.reward_points) return invalid();
    if (taskTarget && !taskRefValid(args.task_ref)) return invalid();
    if (Object.hasOwn(args, "before_operation_id") && !isUuid(args.before_operation_id)) return invalid();
    if (Object.hasOwn(args, "after_task_ref") && !taskRefValid(args.after_task_ref)) return invalid();
    if (Object.hasOwn(args, "difficulty") && !nativeRewards.has(args.difficulty)) return invalid();
    if (Object.hasOwn(args, "acceptance") && !ordinaryText(args.acceptance, 1, 320)) return invalid();
    if (Object.hasOwn(args, "completed_filter") && typeof args.completed_filter !== "boolean") return invalid();
    if (Object.hasOwn(args, "schedule_filter") && !["daily", "once"].includes(args.schedule_filter)) return invalid();
    if (taskRevision && (!Number.isInteger(args.expected_task_revision) || args.expected_task_revision < 0 ||
        args.expected_task_revision >= 2147483647)) return invalid();
    const life = taskContent && args.category === "life";
    if (taskContent && (!(life ? ordinaryText(args.title, 1, 80) && routine.test(args.title) : taskTitle(args.title)) ||
        !ordinaryText(args.details ?? "", 0, 480))) return invalid();
    if (adjustingPoints && (!pointDeltaValid(args.delta) || !versionValid(args.expected_balance_version) || !safeText(args.reason, 1, 120))) {
        return invalid();
    }
    if (adjustingTimer && (!timerDeltaValid(args.delta_seconds) || !versionValid(args.expected_timer_version) ||
        !timestampValid(args.expected_end_millis))) return invalid();
    if (revise && (!isUuid(args.target_operation_id) || !Number.isInteger(args.expected_revision) ||
        args.expected_revision < 0 || args.expected_revision >= 2147483647)) return invalid();
    if (!noContent && (!safeText(args.title, 1, 80) || !safeText(args.details ?? "", 0, 480) ||
        (Object.hasOwn(args, "details") && typeof args.details !== "string") ||
        (!life && !["study", "exercise"].includes(args.category)) || !["once", "daily"].includes(args.schedule))) return invalid();
    const ttl = Object.hasOwn(args, "ttl_seconds") ? args.ttl_seconds : 7200;
    const due = Object.hasOwn(args, "due_at") ? moment(args.due_at) : null;
    if (!Number.isInteger(ttl) || ttl < 1 || ttl > 86_400 ||
        (due !== null && (!Number.isFinite(due) || due > at + 366 * day))) return invalid();
    if (typeof canTargetDevice !== "function" || (await canTargetDevice(owner, args.device_id)) !== true) {
        return { error: "forbidden" };
    }
    const keyQuery = db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND idempotency_key=?`);
    let row = await keyQuery.bind(owner, args.idempotency_key).first();
    const target = args.target_operation_id ?? null;
    const revision = args.expected_revision ?? null;
    const title = args.title ?? "";
    const details = adjustingPoints ? args.reason : args.details ?? "";
    const delta = args.delta ?? null;
    const balanceVersion = args.expected_balance_version ?? null;
    const timeDelta = args.delta_seconds ?? null;
    const timerVersion = args.expected_timer_version ?? null;
    const timerEnd = args.expected_end_millis ?? null;
    const taskRef = args.task_ref ?? null;
    const taskRev = args.expected_task_revision ?? null;
    const completedFilter = Object.hasOwn(args, "completed_filter") ? Number(args.completed_filter) : null;
    const scheduleFilter = args.schedule_filter ?? null;
    const afterTaskRef = args.after_task_ref ?? null;
    const taskDifficulty = args.difficulty ?? null;
    const taskAcceptance = args.acceptance ?? null;
    const beforeOperationId = args.before_operation_id ?? null;
    // Archive carries no text on the wire; category/schedule are inert SQL compatibility values.
    const category = life ? "study" : args.category ?? "study"; // inert legacy draft column for tagged writes
    const storedAction = life ? management + "_life" : management;
    const schedule = args.schedule ?? "once";
    if (!row) {
        if (due !== null && due < at) return invalid();
        if (revise) {
            const original = await db.prepare(`SELECT operation_id FROM ${table}
                WHERE operation_id=? AND owner_key=? AND device_id=? AND command_type='create_task_draft'
                AND software_completion=0 AND requested_points_delta IS NULL AND timer_delta_seconds IS NULL AND task_management IS NULL AND state_read_kind IS NULL AND status='applied' AND COALESCE(decision_status,'applied')='applied'`).bind(target, owner, args.device_id).first();
            if (!original) return { error: "task_unavailable" };
        }
        const operation = crypto.randomUUID();
        const results = await db.batch([
            db.prepare(`INSERT INTO ${table}
                (owner_key,operation_id,idempotency_key,device_id,title,details,category,schedule,due_at,created_at,expires_at,ttl_seconds,status,
                 command_type,target_operation_id,expected_revision,software_completion,requested_points_delta,expected_balance_version,
                 timer_delta_seconds,expected_timer_version,expected_end_millis,task_management,task_ref,expected_task_revision,completed_filter,schedule_filter,state_read_kind,after_task_ref,task_difficulty,task_acceptance,before_operation_id,batch_targets)
                SELECT ?,?,?,?,?,?,?,?,?,?,?,?,'pending',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?
                WHERE (SELECT count(*) FROM ${table}
                    WHERE owner_key=? AND status IN ('pending','processing') AND expires_at>?) < 64
                ON CONFLICT(owner_key,idempotency_key) DO NOTHING`).bind(owner, operation, args.idempotency_key, args.device_id,
                title, details, category, schedule, due, at, at + ttl * 1000, ttl, command, target, revision, completing ? 1 : 0, delta, balanceVersion, timeDelta, timerVersion, timerEnd, storedAction, taskRef, taskRev, completedFilter, scheduleFilter, stateKind, afterTaskRef, taskDifficulty, taskAcceptance, beforeOperationId, batchTargets, owner, at),
            keyQuery.bind(owner, args.idempotency_key),
        ]);
        row = results[1].results[0];
        if (!row) return { error: "queue_limit" };
    }
    if (row.device_id !== args.device_id || row.title !== title || row.details !== details ||
        row.category !== category || row.schedule !== schedule || row.due_at !== due || row.ttl_seconds !== ttl ||
        row.command_type !== command || row.software_completion !== (completing ? 1 : 0) || row.target_operation_id !== target || row.expected_revision !== revision ||
        row.requested_points_delta !== delta || row.expected_balance_version !== balanceVersion ||
        row.timer_delta_seconds !== timeDelta || row.expected_timer_version !== timerVersion || row.expected_end_millis !== timerEnd ||
        row.task_management !== storedAction || row.task_ref !== taskRef || row.expected_task_revision !== taskRev ||
        row.completed_filter !== completedFilter || row.schedule_filter !== scheduleFilter || row.state_read_kind !== stateKind ||
        row.after_task_ref !== afterTaskRef || row.task_difficulty !== taskDifficulty || row.task_acceptance !== taskAcceptance || row.before_operation_id !== beforeOperationId || row.batch_targets !== batchTargets) {
        return { error: "idempotency_conflict" };
    }
    return summarize(row, at);
}

async function smallJson(request, maximum = 2048) {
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
            if (size > maximum) {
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
    const body = await smallJson(request, url.pathname === path + "receipt" ? 8192 : 4096);
    const at = clock();
    if (url.pathname === path + "claim") {
        const taskWriteFields = ["software_task_create", "software_task_update", "software_task_review", "software_task_archive"];
        if (!shape(body, [], ["completion_protocol", "software_life", "held_operation_ids", "draft_actions", "software_only", "software_batch", "revision_protocol", "software_completion", "software_points", "software_timer", "software_task_read", "software_timer_read", "software_wallet_read", ...taskWriteFields]) ||
            (Object.hasOwn(body, "software_life") && body.software_life !== 1) ||
            (Object.hasOwn(body, "held_operation_ids") && (!Array.isArray(body.held_operation_ids) ||
                body.held_operation_ids.length > 64 || !body.held_operation_ids.every(isUuid) ||
                new Set(body.held_operation_ids).size !== body.held_operation_ids.length)) ||
            (Object.hasOwn(body, "draft_actions") && (!Array.isArray(body.draft_actions) || body.draft_actions.length > 3 ||
                body.draft_actions.some(action => !["create_task_draft","update_task_draft","archive_task_draft"].includes(action)))) ||
            (Object.hasOwn(body, "software_only") && body.software_only !== 1) ||
            (Object.hasOwn(body, "completion_protocol") && (body.completion_protocol !== 2 || body.software_completion !== 1)) ||
            (Object.hasOwn(body, "software_batch") && (body.software_batch !== 1 || body.software_completion !== 1)) ||
            (Object.hasOwn(body, "revision_protocol") && body.revision_protocol !== 1) ||
            (Object.hasOwn(body, "software_completion") && body.software_completion !== 1) ||
            (Object.hasOwn(body, "software_points") && body.software_points !== 1) ||
            (Object.hasOwn(body, "software_timer") && body.software_timer !== 1) ||
            (Object.hasOwn(body, "software_task_read") && body.software_task_read !== 1) ||
            taskWriteFields.some((field) => Object.hasOwn(body, field) && body[field] !== 1) ||
            (Object.hasOwn(body, "software_timer_read") && body.software_timer_read !== 1) ||
            (Object.hasOwn(body, "software_wallet_read") && body.software_wallet_read !== 1)) return json(invalid(), 400);
        const batchAllowed = Number(body.software_batch === 1);
        const drafts = ["create_task_draft","update_task_draft","archive_task_draft"].map(action =>
            Number(body.software_only !== 1 && (!body.draft_actions || body.draft_actions.includes(action))));
        const supportsRevisions = body.revision_protocol === 1 ? 1 : 0;
        const supportsCompletion = body.software_completion === 1 ? 1 : 0;
        const supportsPoints = body.software_points === 1 ? 1 : 0;
        const supportsTimer = body.software_timer === 1 ? 1 : 0;
        const taskRead = body.software_task_read === 1 ? 1 : 0;
        const taskWrites = taskWriteFields.map((field) => Number(body[field] === 1));
        taskWrites.splice(2, 0, Number(body.software_life === 1 && body.software_task_create === 1),
            Number(body.software_life === 1 && body.software_task_update === 1));
        const timerRead = body.software_timer_read === 1 ? 1 : 0;
        const walletRead = body.software_wallet_read === 1 ? 1 : 0;
        // v17: the authenticated device can park an already persisted decision while
        // receiving other eligible work. No remote status or TTL changes for parked IDs.
        const inbox = Object.hasOwn(body, "held_operation_ids");
        const held = JSON.stringify(body.held_operation_ids ?? []);
        const eligible = `owner_key=? AND device_id=? AND expires_at>?
                    AND (command_type='create_task_draft' OR ?=1) AND (software_completion=0 OR ?=1)
                    AND (batch_targets IS NULL OR ?=1)
                    AND ((command_type='create_task_draft' AND ?=1) OR (command_type='update_task_draft' AND ?=1)
                        OR (command_type='archive_task_draft' AND ?=1) OR task_management IS NOT NULL OR state_read_kind IS NOT NULL OR requested_points_delta IS NOT NULL
                        OR timer_delta_seconds IS NOT NULL OR software_completion=1)
                    AND (requested_points_delta IS NULL OR ?=1) AND (timer_delta_seconds IS NULL OR ?=1)
                    AND (task_management IS NULL OR (task_management IN ('list','get') AND ?=1)
                         OR (task_management='create' AND ?=1) OR (task_management='update' AND ?=1)
                         OR (task_management='create_life' AND ?=1) OR (task_management='update_life' AND ?=1)
                         OR (task_management='review' AND ?=1) OR (task_management='archive' AND ?=1))
                    AND (state_read_kind IS NULL OR (state_read_kind='timer' AND ?=1)
                         OR (state_read_kind IN ('points','point_transactions') AND ?=1))`;
        const values = [owner, device, at, supportsRevisions, supportsCompletion, batchAllowed, ...drafts,
            supportsPoints, supportsTimer, taskRead, ...taskWrites, timerRead, walletRead];
        // Read prior processing IDs in the same atomic batch. No reliance on an
        // adapter's affected-row metadata, matching timestamps or RETURNING support.
        const before = body.completion_protocol === 2 ? [
            db.prepare(`SELECT operation_id FROM ${table} WHERE owner_key=? AND device_id=?
                AND status='processing' AND software_completion=1 AND expires_at>?`).bind(owner, device, at),
        ] : [];
        const result = await db.batch([
            ...before,
            db.prepare(`UPDATE ${table} SET status='processing', claimed_at=?
                WHERE status='pending' AND operation_id=(SELECT operation_id FROM ${table}
                    WHERE ${eligible} AND (status='pending' OR (?=1 AND status='processing'
                        AND operation_id NOT IN (SELECT value FROM json_each(?))))
                    ORDER BY CASE WHEN status='processing' THEN 0 ELSE 1 END,created_at,operation_id LIMIT 1)
                AND (?=1 OR NOT EXISTS (SELECT 1 FROM ${table}
                    WHERE owner_key=? AND device_id=? AND status='processing' AND expires_at>?))`)
                .bind(at,...values,Number(inbox),held,Number(inbox),owner,device,at),
            db.prepare(`SELECT * FROM ${table} WHERE ${eligible} AND status='processing'
                AND operation_id NOT IN (SELECT value FROM json_each(?))
                ORDER BY claimed_at, operation_id LIMIT 1`).bind(...values,held),
        ]);
        const row = result[before.length + 1].results[0];
        const operation = row ? wire(row) : null;
        if (row?.software_completion === 1 && body.completion_protocol === 2) {
            operation.recovered_claim = result[0].results.some(item => item.operation_id === row.operation_id);
        }
        return json({ operation });
    }
    return acceptReceipt(db, owner, device, body, at);
}

async function acceptReceipt(db, owner, device, body, at) {
    if (body && isUuid(body.operation_id)) {
        const row = await db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND device_id=? AND operation_id=?`)
            .bind(owner, device, body.operation_id).first();
        if (row?.batch_targets) return acceptBatch(db, row, body, at);
    }
    if (!shape(body, ["operation_id", "idempotency_key", "status", "recorded_at"], ["reason", "task_revision", "earned_points", "points_delta", "balance_version", "task_report", "state_report", "completion_report", ...timerReceiptFields]) ||
        !isUuid(body.operation_id) || !isUuid(body.idempotency_key)) return json(invalid(), 400);
    const recorded = moment(body.recorded_at);
    if (!Number.isFinite(recorded) || recorded > at + 60_000) return json(invalid(), 400);
    const status = body.status;
    const reason = body.reason ?? null;
    const revision = body.task_revision ?? null;
    const earned = body.earned_points ?? null;
    const delta = body.points_delta ?? null;
    const balanceVersion = body.balance_version ?? null;
    const hasPoints = Object.hasOwn(body, "points_delta") || Object.hasOwn(body, "balance_version");
    const hasTimer = timerReceiptFields.some((field) => Object.hasOwn(body, field));
    const timerVersion = body.timer_version ?? null;
    const beforeEnd = body.before_end_millis ?? null;
    const afterEnd = body.after_end_millis ?? null;
    const beforeSeconds = body.before_remaining_seconds ?? null;
    const afterSeconds = body.after_remaining_seconds ?? null;
    const validTimer = hasTimer && timerReceiptFields.every((field) => timestampValid(body[field])) &&
        timerVersion > 0 && beforeEnd > recorded && afterEnd >= recorded &&
        beforeSeconds === Math.ceil((beforeEnd - recorded) / 1000) && afterSeconds === Math.ceil((afterEnd - recorded) / 1000) &&
        afterSeconds <= 86400 && !hasPoints && !Object.hasOwn(body, "earned_points") && !Object.hasOwn(body, "task_revision");
    const hasReport = Object.hasOwn(body, "task_report");
    const hasCompletion = Object.hasOwn(body, "completion_report");
    const hasStateReport = Object.hasOwn(body, "state_report");
    const valid = status === "applied" ? !Object.hasOwn(body, "reason") &&
        (!hasCompletion || (nativeReward(earned) && !hasReport && !hasStateReport && !hasTimer && !hasPoints)) &&
        (!Object.hasOwn(body, "earned_points") || (nativeReward(earned) && !Object.hasOwn(body, "task_revision"))) &&
        (!Object.hasOwn(body, "task_revision") || (Number.isInteger(revision) && revision > 0 && revision <= 2147483647)) &&
        (!hasStateReport || (!hasReport && !hasTimer && !hasPoints &&
            !Object.hasOwn(body, "earned_points") && !Object.hasOwn(body, "task_revision"))) &&
        (!hasReport || (!hasTimer && !hasPoints && !Object.hasOwn(body, "earned_points") && !Object.hasOwn(body, "task_revision"))) &&
        (!hasTimer || validTimer) && (!hasPoints || (pointDeltaValid(delta) && Number.isSafeInteger(balanceVersion) && balanceVersion > 0 &&
            !Object.hasOwn(body, "task_revision") && !Object.hasOwn(body, "earned_points")))
        : (!hasCompletion || status === "failed" && completionFailures.has(reason)) && !hasStateReport && !hasReport && !hasTimer && !hasPoints && !Object.hasOwn(body, "task_revision") && !Object.hasOwn(body, "earned_points") &&
          ((status === "rejected" && reason === "declined_on_device") ||
           (status === "failed" && (["stale_revision", "task_unavailable", "expired", "points_out_of_range", ...timerReasons].includes(reason) || hasCompletion && completionFailures.has(reason))));
    if (!valid) return json(invalid(), 400);
    let taskReportJson = null;
    if (hasReport) {
        const requested = await db.prepare(`SELECT task_management,task_ref,expected_task_revision,completed_filter,schedule_filter,after_task_ref,task_difficulty FROM ${table}
            WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=?`)
            .bind(owner, device, body.operation_id, body.idempotency_key).first();
        taskReportJson = validatedTaskReport(body.task_report, requested);
        if (taskReportJson === null) return json(invalid(), 400);
    }
    let stateReportJson = null;
    if (hasStateReport) {
        const request = await db.prepare(`SELECT state_read_kind,before_operation_id FROM ${table}
            WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=?`)
            .bind(owner, device, body.operation_id, body.idempotency_key).first();
        stateReportJson = validatedStateReport(body.state_report, request?.state_read_kind, recorded, request?.before_operation_id);
        if (stateReportJson === null) return json(invalid(), 400);
    }
    let completionReportJson = null;
    if (hasCompletion) {
        const request = await db.prepare(`SELECT software_completion,task_ref,expected_task_revision FROM ${table}
            WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=?`)
            .bind(owner, device, body.operation_id, body.idempotency_key).first();
        completionReportJson = validatedCompletionReport(body.completion_report, request, body.operation_id, earned, reason);
        if (completionReportJson === null) return json(invalid(), 400);
    }
    const result = await db.batch([
        db.prepare(`UPDATE ${table} SET status='applied', recorded_at=?, received_at=?, decision_status=?, decision_reason=?, task_revision=?, earned_points=?, balance_version=?,
            timer_version=?,timer_after_end_millis=?,timer_before_remaining_seconds=?,timer_after_remaining_seconds=?,task_report_json=?,state_report_json=?,completion_report_json=?
            WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=? AND status='processing'
            AND created_at<=? AND ((?='expired' AND expires_at<=?) OR (COALESCE(?,'')<>'expired' AND expires_at>?))
            AND (COALESCE(?,'')<>'points_out_of_range' OR requested_points_delta IS NOT NULL)
            AND (?=0 OR timer_delta_seconds IS NOT NULL)
            AND (?<>'applied' OR (state_read_kind IS NOT NULL AND ? IS NOT NULL) OR
                (state_read_kind IS NULL AND ? IS NULL AND ((task_management IS NOT NULL AND ? IS NOT NULL)
                OR (task_management IS NULL AND ? IS NULL AND ((timer_delta_seconds IS NOT NULL AND expected_timer_version+1=? AND expected_end_millis=?
                         AND max(?, expected_end_millis + timer_delta_seconds*1000)=?)
                OR (timer_delta_seconds IS NULL AND ? IS NULL AND ((requested_points_delta=? AND expected_balance_version+1=?)
                OR (requested_points_delta IS NULL AND ? IS NULL AND
                    ((software_completion=1 AND ? IS NOT NULL AND ((task_ref IS NULL AND ? IS NULL) OR (task_ref IS NOT NULL AND ? IS NOT NULL))) OR (software_completion=0 AND ? IS NULL
                        AND ((command_type='create_task_draft' AND ? IS NULL) OR expected_revision+1=?)))))))))))`)
            .bind(recorded, at, status, reason, revision, earned, balanceVersion, timerVersion, afterEnd, beforeSeconds, afterSeconds, taskReportJson, stateReportJson, completionReportJson,
                owner, device, body.operation_id, body.idempotency_key, recorded, reason, recorded, reason, recorded,
                reason, timerReasons.has(reason) ? 1 : 0, status, stateReportJson, stateReportJson, taskReportJson, taskReportJson, timerVersion, beforeEnd, recorded, afterEnd, timerVersion,
                delta, balanceVersion, delta, earned, completionReportJson, completionReportJson, earned, revision, revision),
        db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND device_id=? AND operation_id=? AND idempotency_key=?`)
            .bind(owner, device, body.operation_id, body.idempotency_key),
    ]);
    const row = result[1].results[0];
    if (row?.status !== "applied" || row.recorded_at !== recorded || (row.decision_status ?? "applied") !== status ||
        row.decision_reason !== reason || row.task_revision !== revision || row.earned_points !== earned || row.balance_version !== balanceVersion ||
        (status === "applied" && (row.requested_points_delta ?? null) !== delta) ||
        !matchesCompletion(row.completion_report_json, completionReportJson) || row.task_report_json !== taskReportJson || row.state_report_json !== stateReportJson || row.timer_version !== timerVersion || row.timer_after_end_millis !== afterEnd ||
        row.timer_before_remaining_seconds !== beforeSeconds || row.timer_after_remaining_seconds !== afterSeconds ||
        (hasTimer && (row.expected_end_millis !== beforeEnd || row.timer_delta_seconds === null))) return json({ error: "receipt_conflict" }, 409);
    return json({ operation_id: row.operation_id, status });
}


const completionFailures = new Set(["task_unavailable", "stale_revision", "review_required",
    "already_completed", "reward_invalid", "cycle_changed"]);

// A retry after expiry/revocation can omit a previously delivered title. No other
// difference is accepted. Never change the first durable response.
function matchesCompletion(saved, incoming) {
    if (saved === incoming) return true;
    if (!saved || !incoming) return false;
    const original = JSON.parse(saved), retry = JSON.parse(incoming);
    const newer = retry.batch ?? [retry];
    (original.batch ?? [original]).forEach((item, index) => {
        const next = newer[index];
        if (next && (!Object.hasOwn(item, "title") || !Object.hasOwn(next, "title"))) {
            delete item.title;
            delete next.title;
        }
    });
    return JSON.stringify(original) === JSON.stringify(retry);
}

function completionExtras(item, fields, reason, earned) {
    if (Object.hasOwn(item, "title")) {
        if (reason === "task_unavailable" || !ordinaryText(item.title, 1, 80)) return false;
        fields.push("title");
    }
    if (reason) {
        if (!completionFailures.has(reason)) return false;
        fields.push("completed", "revision", "earned_points");
        return item.completed === false && item.earned_points === 0 &&
            (versionValid(item.revision) || reason === "task_unavailable" && item.revision === null);
    }
    if (!fields.includes("completed") && Object.hasOwn(item, "completed")) {
        if (item.completed !== true) return false;
        fields.push("completed");
    }
    if (!fields.includes("earned_points") && Object.hasOwn(item, "earned_points")) {
        if (item.earned_points !== earned) return false;
        fields.push("earned_points");
    }
    return true;
}

function validatedCompletionReport(report, request, operationId, earned, reason) {
    if (request?.software_completion !== 1 || !taskRefValid(request.task_ref) || report?.task_ref !== request.task_ref) return null;
    if (reason) {
        const fields = ["task_ref", "reason"];
        if (report.reason !== reason || !completionExtras(report, fields, reason) || !shape(report, fields)) return null;
        return JSON.stringify(Object.fromEntries(fields.map(key => [key, report[key]])));
    }
    const fields = ["task_ref", "completed", "revision", "ledger_id"];
    if (!completionExtras(report, fields, null, earned) ||
        !shape(report, fields, ["before_balance", "after_balance"]) || report.task_ref !== request.task_ref ||
        report.completed !== true || report.revision !== request.expected_task_revision + 1 || report.ledger_id !== operationId) return null;
    const sharesBalances = Object.hasOwn(report, "before_balance") || Object.hasOwn(report, "after_balance");
    if (sharesBalances && (![report.before_balance, report.after_balance].every((value) =>
        Number.isInteger(value) && value >= 0 && value <= 2147483647) || report.after_balance - report.before_balance !== earned)) return null;
    return JSON.stringify(Object.fromEntries((sharesBalances ? [...fields, "before_balance", "after_balance"] : fields)
        .map((field) => [field, report[field]])));
}

function validatedTaskReport(report, request) {
    const action = lifeActions.get(request?.task_management) ?? request?.task_management;
    if (!action || !shape(report, ["entries", "truncated"], action === "list" ? ["next_cursor"] : []) || typeof report.truncated !== "boolean" ||
        !Array.isArray(report.entries) || report.entries.length > 12) return null;
    if (action !== "list" && (report.entries.length !== 1 || report.truncated)) return null;
    if (report.truncated && report.entries.length !== 12) return null;
    const includeText = action === "get" || action === "list";
    const fields = ["task_ref", "revision", "archived", "completed", "review", "reward_points"];
    if (includeText) fields.push("title");
    const optional = includeText ? ["schedule", "category", "difficulty", "source", "proposed_difficulty"] : [];
    if (action === "get") optional.push("details", "due_at", "acceptance");
    const entries = [];
    for (const item of report.entries) {
        if (!shape(item, fields, optional) || !taskRefValid(item.task_ref) || !Number.isInteger(item.revision) || item.revision < 0 ||
            item.revision > 2147483647 || typeof item.archived !== "boolean" || typeof item.completed !== "boolean" ||
            !["Draft", "Validated", "Rejected", "Failed"].includes(item.review) ||
            !Number.isInteger(item.reward_points) || item.reward_points < 0 || item.reward_points > 20 ||
            (includeText && !taskTitle(item.title) && !(["study","exercise","life"].includes(item.category) &&
                ordinaryText(item.title, 1, 80))) || (request.task_ref !== null && item.task_ref !== request.task_ref)) return null;
        if (Object.hasOwn(item, "category") && !["study", "exercise", "life"].includes(item.category)) return null;
        if (Object.hasOwn(item, "schedule") && !["daily", "once"].includes(item.schedule)) return null;
        if (Object.hasOwn(item, "source") && !["Template", "Custom", "Daily", "Bridge"].includes(item.source)) return null;
        if (Object.hasOwn(item, "proposed_difficulty") && (item.review !== "Draft" || !nativeRewards.has(item.proposed_difficulty))) return null;
        if (Object.hasOwn(item, "difficulty") && nativeRewards.get(item.difficulty) !== item.reward_points) return null;
        if (Object.hasOwn(item, "acceptance") && !ordinaryText(item.acceptance, 1, 320)) return null;
        if (Object.hasOwn(item, "details") && !ordinaryText(item.details, 0, 480)) return null;
        if (Object.hasOwn(item, "due_at") && !Number.isFinite(moment(item.due_at))) return null;
        if (request.completed_filter !== null && item.completed !== (request.completed_filter === 1)) return null;
        if (request.schedule_filter !== null && item.schedule !== request.schedule_filter) return null;
        if (action === "create" && (item.revision !== 0 || item.review !== "Draft" || item.archived || item.completed || item.reward_points !== 0)) return null;
        if (!includeText && action !== "create" && item.revision !== request.expected_task_revision + 1) return null;
        if (action === "update" && (item.review !== "Draft" || item.archived || item.completed || item.reward_points !== 0)) return null;
        if (action === "review" && (item.review !== "Validated" || item.archived || item.completed || !nativeReward(item.reward_points) || (request.task_difficulty && item.reward_points !== nativeRewards.get(request.task_difficulty)))) return null;
        if (action === "archive" && !item.archived) return null;
        entries.push(Object.fromEntries([...fields, ...optional.filter((field) => Object.hasOwn(item, field))]
            .map((field) => [field, item[field]])));
    }
    if (new Set(entries.map((item) => item.task_ref)).size !== entries.length) return null;
    if (request.after_task_ref !== null || Object.hasOwn(report, "next_cursor")) {
        let previous = request.after_task_ref ?? "";
        for (const item of entries) {
            if (item.task_ref <= previous) return null;
            previous = item.task_ref;
        }
        if (report.truncated ? report.next_cursor !== previous : Object.hasOwn(report, "next_cursor")) return null;
    }
    return JSON.stringify({ entries, truncated: report.truncated,
        ...(Object.hasOwn(report, "next_cursor") ? { next_cursor: report.next_cursor } : {}) });
}


function validatedStateReport(report, kind, recorded, cursor) {
    const signedInt = (value) => Number.isInteger(value) && value >= -2147483648 && value <= 2147483647;
    const positiveVersion = (value) => Number.isSafeInteger(value) && value >= 0;
    if (kind === "timer") {
        const fields = ["timer_version", "started_at_millis", "end_millis", "active", "remaining_seconds"];
        if (!shape(report, fields) || !positiveVersion(report.timer_version) ||
            !(report.started_at_millis === null || (timestampValid(report.started_at_millis) && report.started_at_millis <= recorded)) ||
            !(report.end_millis === null || timestampValid(report.end_millis))) return null;
        const remaining = Math.max(0, Math.ceil(((report.end_millis ?? recorded) - recorded) / 1000));
        if (remaining !== report.remaining_seconds || report.active !== (remaining > 0)) return null;
        return JSON.stringify(Object.fromEntries(fields.map((field) => [field, report[field]])));
    }
    if (kind === "points") {
        if (!shape(report, ["balance", "balance_version"]) || !signedInt(report.balance) || !positiveVersion(report.balance_version)) return null;
        return JSON.stringify({ balance: report.balance, balance_version: report.balance_version });
    }
    if (kind !== "point_transactions" || !shape(report, ["transactions"], ["next_cursor"]) || !Array.isArray(report.transactions) ||
        report.transactions.length > 12) return null;
    const fields = ["operation_id", "points_delta", "source", "reason", "before_balance", "after_balance", "recorded_at_millis"];
    const transactions = [];
    for (const row of report.transactions) {
        if (!shape(row, fields) || !isUuid(row.operation_id) || !timestampValid(row.recorded_at_millis) ||
            !["ordinary_task", "bridge_adjustment"].includes(row.source) ||
            !(row.reason === null || safeText(row.reason, 1, 120)) ||
            (row.source === "ordinary_task" ? !nativeReward(row.points_delta) : !pointDeltaValid(row.points_delta))) return null;
        const totalsMatch = row.before_balance === null && row.after_balance === null ||
            signedInt(row.before_balance) && signedInt(row.after_balance) && row.after_balance - row.before_balance === row.points_delta;
        if (!totalsMatch) return null;
        transactions.push(Object.fromEntries(fields.map((field) => [field, row[field]])));
    }
    if (new Set(transactions.map((row) => row.operation_id)).size !== transactions.length) return null;
    if (cursor && transactions.some((row) => row.operation_id === cursor)) return null;
    if (Object.hasOwn(report, "next_cursor") &&
        (transactions.length !== 12 || report.next_cursor !== transactions.at(-1).operation_id)) return null;
    return JSON.stringify({ transactions,
        ...(Object.hasOwn(report, "next_cursor") ? { next_cursor: report.next_cursor } : {}) });
}

async function acceptBatch(db, row, body, at) {
    const time = moment(body.recorded_at);
    const status = body.status;
    const reason = body.reason ?? null;
    const required = ["operation_id", "idempotency_key", "status", "recorded_at"];
    if (row.idempotency_key !== body.idempotency_key || !Number.isFinite(time) || time < row.created_at ||
        time > at + 60000 || (time >= row.expires_at) !== (reason === "expired")) return json(invalid(), 400);
    let report = null;
    if (status === "applied") {
        if (!shape(body, [...required, "batch_report"]) || !shape(body.batch_report, ["batch"])) return json(invalid(), 400);
        const items = body.batch_report.batch;
        const targets = JSON.parse(row.batch_targets);
        if (!Array.isArray(items) || items.length !== targets.length) return json(invalid(), 400);
        const ledgers = new Set();
        const canonical = [];
        for (const [i, item] of items.entries()) {
            const target = targets[i];
            const fields = ["task_ref", "expected_task_revision", "status"];
            if (item?.task_ref !== target.task_ref || item.expected_task_revision !== target.expected_task_revision) return json(invalid(), 400);
            if (item.status === "applied") {
                fields.push("revision", "earned_points", "ledger_id");
                if (item.revision !== target.expected_task_revision + 1 || !nativeReward(item.earned_points) ||
                    !isUuid(item.ledger_id) || ledgers.has(item.ledger_id)) return json(invalid(), 400);
                ledgers.add(item.ledger_id);
            } else {
                fields.push("reason");
                if (item.status !== "failed" || !completionFailures.has(item.reason)) return json(invalid(), 400);
            }
            // v16–18 failures carry only a reason. v19 always carries a zero-credit outcome.
            if (item.status === "applied" || Object.hasOwn(item, "completed")) {
                if (!completionExtras(item, fields, item.reason, item.earned_points)) return json(invalid(), 400);
            } else if (!["task_unavailable", "stale_revision"].includes(item.reason)) return json(invalid(), 400);
            if (!shape(item, fields)) return json(invalid(), 400);
            canonical.push(Object.fromEntries(fields.map((field) => [field, item[field]])));
        }
        report = JSON.stringify({ batch: canonical });
    } else if (!shape(body, [...required, "reason"]) || !(status === "rejected" && reason === "declined_on_device" ||
        status === "failed" && reason === "expired")) return json(invalid(), 400);
    const result = await db.batch([
        db.prepare(`UPDATE ${table} SET status='applied', recorded_at=?, received_at=?, decision_status=?, decision_reason=?,
            completion_report_json=? WHERE owner_key=? AND device_id=? AND operation_id=? AND status='processing'`)
            .bind(time, at, status, reason, report, row.owner_key, row.device_id, row.operation_id),
        db.prepare(`SELECT * FROM ${table} WHERE owner_key=? AND device_id=? AND operation_id=?`)
            .bind(row.owner_key, row.device_id, row.operation_id),
    ]);
    const saved = result[1].results[0];
    if (saved?.status !== "applied" || saved.recorded_at !== time || saved.decision_status !== status ||
        saved.decision_reason !== reason || !matchesCompletion(saved.completion_report_json, report)) return json({ error: "receipt_conflict" }, 409);
    return json({ operation_id: row.operation_id, status });
}
