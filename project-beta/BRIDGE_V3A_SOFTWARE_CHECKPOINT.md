# Bridge 3A software-only development checkpoint

The distributed v14 APK and its remote source remain separate from this local work. No APK or Site deployment is produced at this checkpoint.

## Full application boundary

`-PbridgeSoftwareOnly=true` compiles the existing debug package and full `MainActivity`. It selects the inert panel source and excludes the existing concrete device adapter from the debug compiler. The default debug and release variants use the existing adapter with Bridge software settlement disabled. The software debug manifest removes the relevant device permissions and feature. Runtime authorization checks its installed declarations and the presence of a legacy binding before offering settlement. Neither the verifier nor the reward writer opens any device service or makes device calls.

A copy of a database with a stored physical binding must not be used to cover-install this build. A future final release also needs compatibility verification for transfers between software-only and hardware-capable installations. Synthetic fixtures cover migration of the existing database only.

## Existing task settlement

The independent sandbox queue can request a completion without a task ID, attachment, free text or reward amount. Only a separately authorized foreground software page can claim it. A person on the handset selects an already reviewed ordinary task whose original reward is 5 and confirms actual completion. The scope excludes routine system tasks, unsafe task categories, archived or completed records, drafts and any task without an existing eligible review. No model or evidence call is added.

Settlement reuses the application task, balance, history and token ledger, plus the existing outbox. The existing completion reducer calculates the reward. Conditional SQL updates the ordinary task and the balance in the same transaction as the ledger, history and receipt. A unique task + local business date claim and the existing operation and idempotency keys protect replay. The app publishes the result from the same main-thread state owner. Older app snapshots cannot replace a newer settlement generation. The Worker sees outcome and 5 earned points on success, with local task content and balance excluded.

The reviewed contract is in [the sandbox integration guide](bridge-v3a-sandbox/README.md), together with the migration order, MCP method, claim capability and receipt fields.

## Verification

- 209 JVM tests passed, including 43 Bridge tests. The software debug variant and ordinary Release Kotlin compiled. The new cases cover software/runtime capability checks, foreground permission recheck, reuse of the task reward reducer, confirmation and decline, rollback, replay and crossing a local calendar date.
- 12 Node Worker tests passed against the SQLite-backed test adapter. The completion operation cannot be claimed without the new capability. The old client route, fixed reward, sparse receipt and identical retries are covered.
- Synthetic v10, v11, v12 and v13 Room schemas upgraded through v14. The checker compared generated schemas and executed the real conditional task and balance SQL. A conflicting receipt rolled back the task, balance and ledger. A later successful transaction reopened with one reward and an unchanged countdown.
- The compiled app classes and merged software manifest retained the normal debug package and launcher. They contained no concrete device session or device API references in app classes and no Bluetooth permission or feature.
- No physical equipment, account, deployed Site, handset, Android database or live model was used. Cover installation and hosted sandbox authentication require later validation.

## Remaining before a final package

Generic writes to the main balance and countdown are disabled. The main timer still shares persisted state with legacy proof and emergency flows. Removing the device adapter from one build does not prove isolation of that state or of data reused by another build. Ordinary original-task management outside the verified settlement path also still needs a safe, reviewed connection. The existing approved sandbox drafts retain update, archive and receipt support.

The final APK, version increase to 15, public checkpoint and delivery are deferred until the remaining scope and complete-install compatibility have been verified.
