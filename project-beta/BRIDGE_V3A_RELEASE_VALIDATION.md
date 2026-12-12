# Bridge 3A release validation

The source has been verified with synthetic data. No APK was built or uploaded. The public delivery branch uses a single clean fast-forward commit from the previous public baseline, preserving the same tested source tree while leaving the local development history intact.

## Acceptance audit update

The [acceptance matrix](BRIDGE_V3A_ACCEPTANCE_MATRIX.md) tracks the current source, superseding the counts and earlier limits below. This revision passed **227 JVM tests (61 Bridge, zero skipped)** and **19 Node tests**, including the end-to-end JVM Bridge transport and Worker receipt for a targeted task and the hold on balance-bearing receipts until wallet read permission returns. The disposable SQLite migration check covered Room v10 through v18 to v19. Software Debug and ordinary Release Kotlin compiled, and the generated manifest/class audit passed. The previous cloud emulator limitation still applies.

The matching Worker adds one migration, `software-task-refinements.sql`, after the earlier state-read migration. For a v14 sandbox install, apply all seven additive follow-ups in documented order. The updated private sandbox candidate is pending hosted validation. There was no APK build, deployment, hosted mutation, native Chat run or handset test in this audit.

## Android entry points

The inspection follows the original `MainActivity` home, task and Bridge screens through the existing main-thread state owner. Software countdown start and offline stop use the local timer writer. Confirmations use the sandbox Bridge engine, which checks paired origin, foreground visibility, version and operation-specific permission. Successful writes publish committed task, balance or timer state immediately. An old Compose snapshot cannot overwrite a newer Bridge write epoch. This does not substitute for observing screen refresh on an installed application.

Validation found one interaction bug. Saving a native task edit or review may advance the Room revision before Compose has that revision. Completion now compares the saved and displayed task content separately from the durable revision. Different task content still fails, while a revision-only difference no longer blocks a valid five-point settlement.

## Regression checks

- **223 JVM tests passed**, including **57 Bridge tests**, with no skipped tests. Software Debug and normal Release Kotlin compiled. The independent manifest and compiled-class audit found the original launcher and package, with device permissions and the concrete hardware driver absent from the software configuration.
- A cross-process scenario used the actual Android JVM `BridgeApi`, `BridgeEngine` and software writers with the real Worker modules. A pipe replaced HTTPS/TLS and the test host checked synthetic dual authorization headers. The scenario covered independent claim flags, foreground revocation, timer zero clamp, wallet version conflict, receipt loss and replay, read-consent hold and reauthorization, ordinary-task review and same-day reward deduplication across different operation IDs, a next-local-day reward, and pending cancellation. It verifies the same state projections used by the app and does not run Compose or Android Room on a device.
- **16 Node tests passed.** A disposable SQLite instance used the v14 baseline migration, received synthetic v14 rows, then applied all six additions in order. The current Worker served the old claim shape, accepted the original in-flight receipt and preserved the previous receipt. The v14 baseline SQL is byte-identical to the public baseline. The new migration/worker contract was exercised locally only.
- Synthetic v10–v17 SQLite databases upgraded through Room v18. The checker compared the generated schema and executed the actual conditional DAO SQL. Data survived rollback, close and reopen. The countdown neither altered proof metadata nor touched the balance. Task settlement retained the ledger and outbox.
- The registered **private Auth Sandbox** answered a read-only status request and returned `not_found` for a fabricated draft operation ID. Its registered task tools still expose the v14 draft generation. No new Worker migration or code was deployed and no live operation was queued.
- The Android 12/API 32 image was present. The SDK acceleration probe reported no CPU virtualization support, there was no `/dev/kvm`, and the workspace lacked space for a fresh disposable boot. No Android UI tap, installed upgrade, Xiaomi run or native Chat invocation occurred.

## Remaining gates

The Dot owns integration of the candidate Worker with the existing Auth Sandbox owner and active-device verification. Apply only the six new migrations to an existing v14 D1 database, in the order documented in the [sandbox guide](bridge-v3a-sandbox/README.md). Validate the candidate on the hosted isolated sandbox. The package gate still needs installed Android behavior and a complete upgrade with the previous signer/version history verified. Do not infer those results from JVM reconstruction or the earlier read-only hosted call.

The Worker bundle contains just the production adapter, migration SQL, integration documentation and source provenance. It contains no test data, logs, role assets or credentials. No intermediate APK or source package embedded in the app was delivered.

For the cross-process test, set `BETA_BRIDGE_WORKER_HARNESS` to the absolute path of `bridge-v3a-sandbox/test-android-transport.mjs` and run the existing `:app:testDebugUnitTest` command with `-PbridgeSoftwareOnly=true`.
