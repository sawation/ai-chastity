import { callSandboxTaskDraftTool, handleSandboxTaskDraftDevice } from "./task-drafts.mjs";

const namespace = { const: "project-beta-sandbox-task-draft" };
const uuid = { type: "string", pattern: "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$" };
const schema = (properties, required) => ({
    type: "object", properties: { namespace, ...properties }, required: ["namespace", ...required], additionalProperties: false,
});
const operation = schema({ operation_id: uuid }, ["operation_id"]);
const draftFields = {
    title: { type: "string", minLength: 1, maxLength: 80 }, details: { type: "string", maxLength: 480 },
    category: { enum: ["study", "exercise"] }, schedule: { enum: ["once", "daily"] },
    due_at: { type: "string", format: "date-time" },
};
const queueFields = {
    device_id: uuid, idempotency_key: uuid, ttl_seconds: { type: "integer", minimum: 1, maximum: 86400, default: 7200 },
};
const changeFields = { target_operation_id: uuid, expected_revision: { type: "integer", minimum: 0, maximum: 2147483646 } };
const changeRequired = ["device_id", "idempotency_key", "target_operation_id", "expected_revision"];


export const sandboxTaskDraftTools = [
    {
        name: "sandbox_create_task_draft",
        description: "Queue an ordinary study or exercise draft in the independent test sandbox. Use synthetic text and an approved sandbox device ID. The device must authorize this scope.",
        inputSchema: schema({ ...queueFields, ...draftFields }, ["device_id", "idempotency_key", "title", "category", "schedule"]),
    },
    {
        name: "sandbox_update_task_draft",
        description: "Queue a replacement of the ordinary text and schedule on an already saved sandbox draft. Requires its expected revision and device authorization.",
        inputSchema: schema({ ...queueFields, ...changeFields, ...draftFields }, [...changeRequired, "title", "category", "schedule"]),
    },
    {
        name: "sandbox_archive_task_draft",
        description: "Queue a soft archive preserving the stored draft of an already saved sandbox draft. Requires its expected revision and device authorization.",
        inputSchema: schema({ ...queueFields, ...changeFields }, changeRequired),
    },
    {
        name: "sandbox_complete_ordinary_tasks",
        description: "Only on an explicit user declaration of completion, submit 1-8 distinct ordinary task references and revisions. Device policy may settle automatically. Inspect each result for actual credit.",
        inputSchema: schema({ ...queueFields, targets: { type: "array", minItems: 1, maxItems: 8,
            items: { type: "object", additionalProperties: false, required: ["task_ref", "expected_task_revision"],
                properties: { task_ref: { type: "string", pattern: "^[0-9a-f]{64}$" },
                    expected_task_revision: { type: "integer", minimum: 0, maximum: 2147483646 } } } } },
        ["device_id", "idempotency_key", "targets"]),
    },
    {
        name: "sandbox_complete_ordinary_task",
        description: "Only on an explicit user declaration, submit an already reviewed ordinary task. A scoped reference and revision may settle automatically under device policy. Without a target the owner must select and confirm on the phone. Do not transmit evidence or a reward amount.",
        inputSchema: { ...schema({ ...queueFields, task_ref: { type: "string", pattern: "^[0-9a-f]{64}$" },
            expected_task_revision: { type: "integer", minimum: 0, maximum: 2147483646 } }, ["device_id", "idempotency_key"]),
            dependentRequired: { task_ref: ["expected_task_revision"], expected_task_revision: ["task_ref"] } },
    },
    {
        name: "sandbox_adjust_points",
        description: "Request one signed Beta points adjustment on an authorized software-only device. Requires the current balance version and local authorization.",
        inputSchema: schema({ ...queueFields, delta: { type: "integer", minimum: -5, maximum: 5, not: { const: 0 } },
            expected_balance_version: { type: "integer", minimum: 0, maximum: 9007199254740990 },
            reason: { type: "string", minLength: 1, maxLength: 120 } },
        ["device_id", "idempotency_key", "delta", "expected_balance_version", "reason"]),
    },
    {
        name: "sandbox_adjust_timer",
        description: "Request a signed adjustment to an already active, locally enabled software countdown. Requires local authorization. No permission for any physical action is granted.",
        inputSchema: schema({ ...queueFields, delta_seconds: { type: "integer", minimum: -3600, maximum: 3600, not: { const: 0 } },
            expected_timer_version: { type: "integer", minimum: 0, maximum: 9007199254740990 },
            expected_end_millis: { type: "integer", minimum: 0, maximum: 9007199254740991 } },
        ["device_id", "idempotency_key", "delta_seconds", "expected_timer_version", "expected_end_millis"]),
    },
    ...[
        ["list_ordinary_tasks", false, false, false],
        ["get_ordinary_task", true, false, false],
        ["create_ordinary_task", false, false, true],
        ["update_ordinary_task", true, true, true],
        ["review_ordinary_task", true, true, false],
        ["archive_ordinary_task", true, true, false],
    ].map(([name, target, revision, content]) => ({
        name: "sandbox_" + name,
        description: "Request the named ordinary-task action on the software-only phone. The local authorization policy governs each operation. A proposed difficulty never awards credit on creation. reward_points requires matching difficulty. Read requests can return a limited task summary. Use life for ordinary household routines. Legacy drafts have a separate two-category schema.",
        inputSchema: schema({ ...queueFields, ...(content ? { ...draftFields, category: { enum: ["study", "exercise", "life"] }, acceptance: { type: "string", minLength: 1, maxLength: 320 } } : {}),
            ...(name === "list_ordinary_tasks" ? { completed_filter: { type: "boolean" }, schedule_filter: { enum: ["once", "daily"] }, after_task_ref: { type: "string", pattern: "^[0-9a-f]{64}$" } } : {}),
            ...(content || name === "review_ordinary_task" ? { difficulty: { enum: ["Easy", "Medium", "Hard", "Hardcore"] }, reward_points: { enum: [5, 7, 10, 20] } } : {}),
            ...(target ? { task_ref: { type: "string", pattern: "^[0-9a-f]{64}$" } } : {}),
            ...(revision ? { expected_task_revision: { type: "integer", minimum: 0, maximum: 2147483646 } } : {}) },
        ["device_id", "idempotency_key", ...(content ? ["title", "category", "schedule"] : []),
            ...(target ? ["task_ref"] : []), ...(revision ? ["expected_task_revision"] : [])]),
    })),
    ...["get_timer", "get_points", "list_point_transactions"].map((name) => ({
        name: "sandbox_" + name,
        description: "Request a fresh software-state snapshot from the phone. It requires the owner's separate read authorization under the configured phone policy.",
        inputSchema: schema({ ...queueFields,
            ...(name === "list_point_transactions" ? { before_operation_id: { type: "string", format: "uuid" } } : {}) },
        ["device_id", "idempotency_key"]),
    })),
    {
        name: "sandbox_get_task_draft",
        description: "Read the sandbox queue or delivery receipt by operation ID, including an applied outcome when the handset has committed it.",
        inputSchema: operation,
    },
    {
        name: "sandbox_cancel_task_draft",
        description: "Cancel a sandbox draft only while it is pending; a claimed or applied draft is no longer cancellable.",
        inputSchema: operation,
    },
];

export function createSandboxTaskDraftAdapter({ db, authorizeDevice, authorizeMcp, canTargetDevice, clock }) {
    const deviceFetch = (request) => handleSandboxTaskDraftDevice(request, { db, authorizeDevice, clock });

    async function mcpCall(request, name, args) {
        // The host invokes this from its existing Site-authenticated tools/call dispatcher.
        let result;
        try {
            const owner = await authorizeMcp?.(request);
            result = await callSandboxTaskDraftTool(name, args, { db, owner, canTargetDevice, clock });
        } catch {
            result = { error: "sandbox_unavailable" };
        }
        return { isError: !!result.error, content: [{ type: "text", text: JSON.stringify(result) }] };
    }

    return { deviceFetch, mcpCall, tools: sandboxTaskDraftTools };
}
