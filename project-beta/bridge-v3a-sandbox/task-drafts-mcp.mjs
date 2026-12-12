import { callSandboxTaskDraftTool, handleSandboxTaskDraftDevice } from "./task-drafts.mjs";

const namespace = { const: "project-beta-sandbox-task-draft" };
const uuid = { type: "string", pattern: "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$" };
const schema = (properties, required) => ({
    type: "object", properties: { namespace, ...properties }, required: ["namespace", ...required], additionalProperties: false,
});
const operation = schema({ operation_id: uuid }, ["operation_id"]);

export const sandboxTaskDraftTools = [
    {
        name: "sandbox_create_task_draft",
        description: "Queue an ordinary study or exercise draft in the independent test sandbox. Use synthetic text and an approved sandbox device ID. The phone owner must confirm before it appears on the original task page.",
        inputSchema: schema({
            device_id: uuid, idempotency_key: uuid, title: { type: "string", minLength: 1, maxLength: 80 },
            details: { type: "string", maxLength: 480 }, category: { enum: ["study", "exercise"] },
            schedule: { enum: ["once", "daily"] }, due_at: { type: "string", format: "date-time" },
            ttl_seconds: { type: "integer", minimum: 1, maximum: 86400, default: 7200 },
        }, ["device_id", "idempotency_key", "title", "category", "schedule"]),
    },
    {
        name: "sandbox_get_task_draft",
        description: "Read the sandbox queue or delivery receipt by operation ID. Applied means the draft was added, not that the task was completed.",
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
