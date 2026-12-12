# Bridge 3A software regression

The full-app software build preserves `MainActivity`, the existing app data directory and the existing countdown, wallet and task screens. The same assignment of package and signer is available for a later final build. This work did not produce or install an APK and did not deploy the Worker.

| Requirement | Source result | Local verification |
| --- | --- | --- |
| Original countdown | Local software start, explicit adoption, always-offline stop, independent read and adjust scopes, current deadline and revision check, zero clamp and typed inactive failure | Kotlin writer and SQLite transaction fixtures, actual sandbox Worker with SQLite adapter |
| Safety separation | Software mode does not subscribe to old proof scheduling, emergency control or legacy daily timer effects. Old time-prize and shop-time actions are unavailable in the software variant. Its normal snapshots cannot replace the timer row. Ownership and state revision persist. | Compiled software configuration, guard condition tests, Room migrations and proof metadata preservation tests |
| Original balance | Independent read and write permission, signed adjustments and reasons inside the original wallet, history and ledger, idempotent receipts | Kotlin and Worker protocol tests, conditional SQL and rollback checks |
| Ordinary tasks | In the original table, local confirmation for create, filtered list, get, update, human review, soft archive and completion. The app handles daily and one-time ordinary tasks. | Kotlin state/permission tests and Node queue tests, original task reward reducer and transaction tests |
| Task rewards | Existing approved +5 via original wallet/history/ledger. One claim per task and business day. | Synthetic day boundary and settlement rollback tests |
| Queue and privacy | Separate capabilities, dual authentication interface, operation/TTL/idempotency, pending cancellation, immutable receipt replay. Read content needs separate authorization even after restart. | Tests use synthetic caller/device identity and SQLite. No hosted auth or physical device was used. |
| Data | Additive Room upgrades and original package boundary, protected legacy proof and transfer channels | Disposable SQLite copies, schema parity, compiled manifest/class checks |

Task lists are capped at 12 entries per approved read. Ledger reads return only reviewed software entries linked to the same Bridge installation, not unrelated historical records. Soft archive is the supported deletion semantics. The original uncoupled tasks and timer use no remote physical or proof path.

## Withheld release

The actual Android home and Bridge controls, same-signature cover installation, Kotlin/Android Room device-open behavior, deployed sandbox authentication and end-to-end application/Worker acknowledgement have not been observed on a device. There is no intermediate APK, deployment, real account, model charge, production write or test against a physical device. For the Worker schema, action arguments, field selection and opt-in capability contract, see [Sandbox README](bridge-v3a-sandbox/README.md).

Verification record for this checkpoint: 221 JVM tests passed, including 55 Bridge tests, with zero failures or skips. 16 Node Worker tests passed. Software debug and ordinary Release Kotlin compiled. The compiled software configuration retained the original launcher and package, and excluded device API references and permissions as checked by the artifact verifier. Disposable SQLite fixtures from Room v10–v17 migrated to v18 and preserved proof metadata through timer, task, wallet, receipt rollback and reopen. Version code 15 is reserved for the eventual final APK.
