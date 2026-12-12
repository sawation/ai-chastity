# Bridge 3A software points checkpoint

This is work in progress on the original application and Room database. It does not ship an APK or deploy the independent sandbox.

## Direct points adjustment

The full application software-only build retains its original debug package and launcher. Its Bridge uses `sandbox_adjust_points` only as a request to the phone. The route is distinct from the older simulated balance endpoint.

- A sandbox owner queues a signed change from -5 through +5 excluding zero, with a reason and an expected balance version. No arbitrary new balance or account identifier is accepted. The version is available on the handset only when the separate foreground points permission is enabled. Queuing or claiming alone never changes the balance.
- The handset displays the change, reason and local version before a person confirms. The entry point checks software runtime, installed capabilities, absence of a saved hardware binding, current foreground permission and the absence of active legacy proof. The point writer cannot access a physical, proof or emergency service.
- A matching transaction changes the original `app_meta.betaTokens`, increments the durable balance revision, adds the reason and signed delta to the original history and token ledger, and inserts the idempotent outbox receipt. Point balance and revision are evaluated again at commit. A changed local balance revision, an underflow or an expired/declined operation fails with an explicit code. The actual balance stays on the phone. The server receives the confirmed delta and new version.
- Task settlement retains the existing +5 reducer, original task and same ledger. Both ordinary local balance saves and recognized Bridge changes advance balance revisions. A separate software write epoch protects against an older UI snapshot replacing committed state.

## Cross-build guard

The current hardware-capable build checks the software write epoch in Room's open callback. A database with software writes is refused before the launcher or existing widget loads application state. The UI keeps the record and shows a compatibility notice. A normal hardware-capable database with no software write epoch remains eligible. No destructive fallback or downgrade migration is configured. The older delivered code uses a lower Room schema and lacks a downgrade migration; the new guard covers a same-schema hardware-capable build. [Room migration behavior](https://developer.android.com/training/data-storage/room/migrating-db-versions#missing-migration-path)

The software debug backup rules exclude the durable app database and its legacy preference mirror from both configured cloud backup and device transfer. The installed data remains in place. Actual Xiaomi manufacturer transfers and downgrade handling still require handset verification. [Android backup and transfer rules](https://developer.android.com/identity/data/autobackup#IncludeExclude)

## Countdown

The original `app_meta.lockedUntilMillis` remains read-only through the Bridge. The full app's `RouleteApp` proof coroutine considers the field even in the software configuration, and the original daily reset increases the same deadline for incomplete validated tasks. The existing local reset clears the proof record and is tied to the legacy flow. A positive or zero administrative adjustment on that field therefore could flow into a proof or safety interaction. No independently owned countdown marker exists in this model. This checkpoint adds no timer handler, local stop that calls the legacy reset, or permission capable of authorizing either. The tests verify the timer is unchanged and that the sandbox rejects a timer mutation. No-active, zero-clamp and independent local stop semantics remain unimplemented.

The verified task scope is the ordinary Bridge drafts plus explicit completion of a reviewed ordinary task from the existing model. Full remote CRUD and review for arbitrary existing records are still pending.

## Verification

Run the software debug JVM tests, ordinary Release Kotlin compile, Node Worker tests, generated manifest/classes checks and synthetic Room migration checks. The temporary database checks use synthetic v10–v14 input schemas and the actual conditional SQL from the DAO. No device, hosted sandbox, production record or active model was used. The Android UI was compiled but handset behavior and covering an existing install are unverified.

The updated MCP and receipt wire contract is in [the sandbox guide](bridge-v3a-sandbox/README.md).
