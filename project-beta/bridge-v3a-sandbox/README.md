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

## Updates, soft archive and on-device decisions

Apply `migrations/task-draft-revisions.sql` after `task-drafts.sql` before installing the revised Worker source. If the first migration is already present, apply only the second as the next ordered migration. An existing v1 client still sends `{}` to claim and cannot receive update or archive commands. A revised client opts in with `{"revision_protocol":1}` and requires the revised Worker. Configure the app and Worker as a pair for this follow-up.

- `sandbox_update_task_draft` takes the original create operation UUID as `target_operation_id`, an `expected_revision`, the existing device and a fresh idempotency UUID. It replaces the allowed task text, category and schedule metadata atomically. Omitted details become empty and omitted due time clears the previous deadline.
- `sandbox_archive_task_draft` takes the same IDs and revision, without content. It hides the draft from the active task list and dashboard while keeping the record. **显示归档草稿** in the original task page reveals it. The operation does not delete anything and archived rows cannot be modified through the Bridge.
- Both changes require a previously applied sandbox create operation belonging to the same authorized device and owner. A newly saved draft is revision 0. Successful changes increment the revision once. The app is authoritative and rejects stale revisions. The queue's original creation result retains its initial revision; a change receipt returns that change's exact resulting revision.
- The handset shows the original operation and its local title when available, plus the expected revision. The owner can confirm the change or choose **拒绝并发送回执**. The accepted status remains `applied`. A deliberate refusal is `rejected / declined_on_device`. An unusable target or stale version results in `failed / task_unavailable` or `failed / stale_revision`. A claimed operation that expires on the phone can return `failed / expired`. Without active authorization, no device receipt is written. The queue still shows its own time-based expiry.
- Receipt retries preserve the original result and timestamp. Update and archive success receipts add only `task_revision`; non-success receipts add only a fixed `reason`. Target text and the installed balance are excluded. On-device permission, expiry, target state and revision are checked before the narrow Room update. Legacy tasks outside the sandbox do not become eligible, including legacy tasks whose ordinary title happens to match.
- Local Room v13 adds the archival state, monotonic revision and immutable request/result metadata. The existing receipt and task use the same transaction. Synthetic tests cover v10, v11 and v12 upgrades, late or duplicate decisions, denial, rollback, conflicts, local snapshot saves and reopens. No real handset or hosted authentication was exercised for the follow-up.

## Local software-only completion checkpoint

This checkpoint is for local verification. The independent v14 sandbox and APK remain on their original contract. With `-PbridgeSoftwareOnly=true`, the debug build keeps the existing package, launcher, data directory and UI. Gradle selects the inert local panel in place of the physical adapter sources. The merged manifest removes the corresponding device capabilities. The runtime checks its own package declarations and refuses software writes when a previous hardware binding is present. The ordinary debug and release builds keep software settlement disabled.

A future tested Worker may append `software-rewards.sql` after the two task migrations. `sandbox_complete_ordinary_task` takes the sandbox scope, device UUID, idempotency key and optional TTL. It cannot specify a real task, amount, title, evidence, attachment, device operation or timer. The app declares `software_completion:1` only after the foreground owner enables the separate page permission and runtime checks pass. The previous clients cannot claim these operations.

The handset lists only eligible already reviewed tasks from the existing model. The owner selects one ordinary learning or exercise item and expressly confirms its completion. Eligibility and permission are checked again at commit. The operation applies the existing +5 reward reducer, records the reward in the existing history and ledger, and publishes the committed task and balance. One Room transaction writes the task, balance, history, ledger and receipt. A stable claim per task and local business date stops reuse under a different operation ID. The local epoch prevents stale app snapshots overwriting settlement. The receipt sends only fixed `earned_points:5` on success plus the original operation data. A deliberate refusal sends a fixed code. The raw task and account balance stay on the phone.

No output APK should be packaged from this checkpoint. An existing saved hardware binding must be investigated offline before considering a software-only replacement. Direct adjustments of the existing balance or timer and broader original-task editing/review still require a verified safe execution boundary, including data reuse between builds and the legacy timer's safety dependencies. The local simulated +/-1 workflow remains distinct.

```sh
./gradlew --offline -PbridgeSoftwareOnly=true :app:testDebugUnitTest :app:compileReleaseKotlin
python tools/verify_bridge_software_artifacts.py
python tools/verify_bridge_draft_migration.py
node --test bridge-v3a-sandbox/*.test.mjs
```

## Direct original balance adjustment

Apply `software-points.sql` after the earlier sandbox task and software reward migrations. The new `sandbox_adjust_points` tool has the usual namespace, device UUID, idempotency key and optional TTL, plus a required integer `delta` between -5 and +5 excluding zero, `expected_balance_version` and a plain-text `reason` of up to 120 characters. The handset shows its current version locally after explicit foreground points authorization. It opts in to claiming these operations with `software_points:1`. Completion and points permissions are independent. Previous clients can continue to claim their existing operation types.

The handset verifies the version and shows the reason before local confirmation. Success acknowledgement adds `points_delta` and `balance_version`; the sandbox validates them against the queued adjustment. The actual balance and local ledger contents are omitted. The pending cancellation and receipt replay rules apply. A stale balance version or underflow produces a fixed error without changing balance. Direct countdown writes remain absent because the original persisted deadline still participates in the legacy proof and reset flows.

## Active software countdown

Apply `software-timer.sql` after `software-points.sql`. `sandbox_adjust_timer` requires the existing namespace, target device and idempotency UUID, a nonzero integer `delta_seconds` between -3600 and +3600, `expected_timer_version` and `expected_end_millis`. The owner sees the latter two values on the phone when timer permission is enabled. The Android filter sends `software_timer:1` only for an eligible attested software configuration under separate foreground authorization. An old or points-only client cannot claim it.

A confirmation can adjust only an active locally owned countdown. It cannot adopt or start a timer. The phone returns `timer_version`, `before_end_millis`, `after_end_millis`, `before_remaining_seconds` and `after_remaining_seconds` on success. The Worker checks the dates, version, delta and zero clamp against the authoritative queued request, then accepts exact receipt replay. Typed failures include `no_active_timer`, `timer_unavailable`, `timer_limit`, and the usual stale, expiry and decision outcomes. No attached state or proof data are included. Local stop remains available at the original home screen regardless of Bridge connectivity.

The previous paragraphs documenting a blocked timer describe the earlier checkpoints. The new source has no intermediate APK or hosted deployment.

## Ordinary tasks in the original task table

Apply `software-tasks.sql` after the previous migrations. A verified software configuration may separately enable task reads or task management on the Bridge page. The page displays the specific local record and proposed changes. It previews the fields before sharing any read result. Local task snapshots that change before confirmation invalidate the read permission for that request. A receipt with task text waits for explicit read authorization if connectivity is lost or the page closes.

- `sandbox_create_ordinary_task` creates a user-approved ordinary study or exercise task in the original custom-task table. The proposed title, details, category, once/daily setting and optional UTC deadline are supplied by the caller. The new task requires review.
- `sandbox_list_ordinary_tasks` reads at most 12 ordinary custom tasks after local confirmation, optionally filtering on completion or once/daily schedule. Results include a stable device-scoped reference and a revision. They signal truncation when more matches exist. `sandbox_get_ordinary_task` reads one reference with additional approved details and due time when available.
- `sandbox_update_ordinary_task`, `sandbox_review_ordinary_task` and `sandbox_archive_ordinary_task` use the reference and expected revision. An edit requires a new review. A locally confirmed review grants eligibility for the existing five-point reward without paying it. Archival preserves the record and history. A completed or archived item cannot be edited. Legacy system tasks, evidence, images and sensitive entries are outside this scope.
- Existing ordinary completion stays a separate permission and operation. It uses the existing reward transaction and a unique task-day claim. Archive and ordinary edits do not issue a payment.
- Mutations return a sparse `task_report` with reference, revision, status and reward metadata. Reads add only approved fields. Internal task IDs, proof material, actual unrelated account records and credentials remain on the phone. The original operation query returns durable reports after receipt acknowledgement. Existing pending cancellation rules apply.

All tests use synthetic data. Deployed dual authentication and a complete Android installation have not been exercised in this checkpoint.

## Explicit software-state reads

Apply `software-state-reads.sql` last. `sandbox_get_timer`, `sandbox_get_points`, and `sandbox_list_point_transactions` enqueue fresh reads of the existing local state. Each requires its own device read capability and exact phone preview confirmation. When the page is offline the request remains queued or awaits the receipt, rather than claiming new data. A pending read receipt is withheld until the same local read scope is granted again.

Timer replies expose the attested software deadline, actual remaining seconds and timer version. Start time is available for a new local software timer and can be null for an adopted one. Points replies expose the original balance and version after separate read approval. Transaction results include at most 12 entries from the original ledger correlated to the same device's approved software operations, with the matched before/after balances when recorded. Old unrelated and sensitive transactions stay local.

The app advertises `software_timer_read` or `software_wallet_read` for those two separate read groups. The ordinary-task write capabilities are individually checked using `software_task_create`, `software_task_update`, `software_task_review` and `software_task_archive`. Read authorization can neither mutate state nor send a pending receipt from a different read scope.
