# Phase 3A sandbox task drafts

The existing Bridge engine now supports enqueueing a study or exercise task draft from the independent sandbox once an authorized device confirms it. The app uses the original **Tasks** page, `missions` table and state publisher. It stores the task and its delivery receipt in one Room transaction. The submission has no automatic model, device, points, task-completion or timer side effects. The test app accepts text from the independent sandbox origin `https://projectbeta-auth-sandbox.shortdune10.chatgpt.site` only.

## Integrate into the independent Sites sandbox

1. Copy `task-drafts.mjs` and `task-drafts-mcp.mjs` to the sandbox Worker source. Append `migrations/task-drafts.sql` as the next D1 migration using the existing sandbox D1 binding. This adds a separate queue table. Leave the v1 simulation routes and existing MCP schema in place. D1 serializes the prepared claim/receipt batches in SQLite transactions. [Cloudflare D1 Worker API](https://developers.cloudflare.com/d1/worker-api/d1-database/#batch)
2. Construct `createSandboxTaskDraftAdapter` in the sandbox Worker and dispatch the two new HTTP routes. `authorizeDevice` must resolve an active sandbox device using **both** existing authentication checks and its authorized scope. Return the verified `{owner,device}` or null. `authorizeMcp` returns the sandbox owner scope after the existing verified Sites MCP identity and owner gate; use the same owner scope in both callbacks. A dedicated single-owner sandbox can return a fixed non-secret owner scope after those checks. `canTargetDevice(owner,device)` checks that the specified ID belongs to that sandbox owner and has an active grant. Missing callbacks fail closed. A caller-supplied owner or device header on its own is insufficient. The module never accepts a production namespace.
3. Add `adapter.tools` to the existing authenticated `tools/list`. Dispatch only matching sandbox tool names from the existing `tools/call` handler to `adapter.mcpCall(request, params.name, params.arguments)`. The resulting object is the MCP result. Use Sites' existing MCP capability and verified identity contract. Keep the test Site private.
4. Deploy only through the independent sandbox's normal workflow. A synthetic test pair from the owner goes through the existing site and device credential handoff. The device route requires the existing dual headers `OAI-Sites-Authorization` and `X-ProjectBeta-Device`. HEAD/GET, other application routes, and redirects have no new behavior.

```js
import { createSandboxTaskDraftAdapter } from "./task-drafts-mcp.mjs";
import { isSandboxTaskDraftPath } from "./task-drafts.mjs";

const drafts = createSandboxTaskDraftAdapter({
  db: env.DB,
  authorizeDevice: verifyExistingSandboxDevice,
  authorizeMcp: verifyExistingSandboxMcpOwner,
  canTargetDevice: deviceBelongsToVerifiedSandboxOwner,
});
if (isSandboxTaskDraftPath(new URL(request.url).pathname)) return drafts.deviceFetch(request);
// Existing MCP registration: tools: [...existingTools, ...drafts.tools]
// Existing authenticated tools/call: return drafts.mcpCall(request, params.name, params.arguments)
```

The named verifier functions in the example are integration points for the existing private checkout. The source contains no key, site account, or private data; no change to the deployed Site is implied.

## Contract and acceptance

- MCP `sandbox_create_task_draft`: mandatory namespace `project-beta-sandbox-task-draft`, sandbox device UUID, idempotency UUID, free plain-text title, category `study|exercise`, and schedule `once|daily`; optional details, UTC due time and TTL. Default 7200 seconds, up to 86400. Schedule/due are visible metadata; the draft is never scheduled for automatic completion. Changes to content on the same key conflict. The author's repeated identical submission returns the original operation.
- Device POST `/bridge/v1/task-drafts/claim` with `{}` returns `{operation:null}` or the same pending confirmation as before a lost response. The FIFO queue is target-device scoped. Preserve the Operation ID from enqueue through query.
- App: **设置 → Bridge → 沙盒任务与回执 → 授权本页沙盒任务 → 领取下一项**. The device presents the task's text, category, schedule and expiry. Choose **确认保存并发送回执** on the handset to save to the existing Task page and attempt receipt delivery. Closing or leaving the foreground revokes permission. Reopen and authorize to replay pending receipts. The existing Bridge connection also has to be enabled.
- Device POST `/bridge/v1/task-drafts/receipt` sends only `operation_id`, `idempotency_key`, `status:applied` and UTC `recorded_at`. Draft content, private user records and balances are absent from the acknowledgement. Identical retries are safe. Before claiming a new task the app first replays saved unsent receipts for that device. `发送待发回执` skips the claim.
- MCP `sandbox_get_task_draft` returns `pending`, `processing`, `expired`, `cancelled` or `applied` with UTC times. `applied` means the draft was saved on the phone and the sandbox received its receipt. A local save before expiry can be acknowledged after expiry; expired work is never reassigned. `sandbox_cancel_task_draft` can only cancel a pending, unexpired operation, and accepts an identical cancellation replay.
- Test the round trip with a synthetic study task and confirm the original UI shows its title/details and the sandbox shows `applied`. On an unconfirmed task the sandbox shows `processing`; on a saved draft with a lost reply, re-open, authorize and resend to observe one resulting task. Try cancelling a pending item. Check that pairing, chat and the v1 demo remain available.

## Scope and compatibility

The schema migration is additive from existing Room v10 or v11. A saved draft stays outside legacy edits, proof requests, automated validation, daily reset, model task ingestion, reward and timer handlers. The same Beta balance can influence existing purchases and state that includes the original lock duration. No independent capability boundary for that balance or the countdown has been established in the full-app build. Bridge therefore leaves task completion, +5, settlement, and timer changes disabled. Free text is accepted as inert UI data, with field-length, category, limited vocabulary and control-character checks. Use synthetic text in this sandbox. The text checks cannot classify all private user content.

Verification commands:

```sh
node --test bridge-v3a-sandbox/*.test.mjs
./gradlew :app:testDebugUnitTest
python tools/verify_bridge_draft_migration.py
```

The Node test uses real SQLite with a D1-shaped local adapter. The Android JVM test exercises the existing Bridge engine and actual OkHttp JSON serialization against an interceptor, plus a temporary SQLite task/outbox fixture. These do not prove an installed Android UI or the private deployed Sites authentication path.
