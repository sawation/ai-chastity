# Bridge simulator background sync

The debug settings page offers separate foreground and background controls. Background defaults off and requires an explicit confirmation for the current pairing. WorkManager schedules one network-constrained periodic job with a 15-minute interval and exponential backoff on temporary failures. The operating system determines when it actually runs. Foreground sync remains available.

The worker and foreground coordinator share a process mutex and use the existing simulator ledger and receipt outbox. Each background job is bound to a random local permission ID. Disabling permission, re-pairing, revoking or forgetting credentials invalidates the ID, including inside the ledger write transaction. A previously committed receipt stays queued for delivery. After a restart, the next permitted run drains the outbox before requesting a fresh operation. The debug database and encrypted credentials remain under the existing no-backup directory. WorkManager receives only the random permission ID.

The settings page displays the device grant deadline and the last operation's deadline separately. There is an in-app reminder within 24 hours of grant expiry. Phase-one pair, rotate and revoke still use the existing contract. There is no automatic renewal or separate short-lived access token in this client.

Future renewal requires a server contract that distinguishes device authorization from short-lived credentials, limits token scope, permits authenticated recovery after a lost response, and invalidates renewal on revocation. Confirm interoperability before wiring an automatic path.

The worker, scheduler and WorkManager dependency are debug-only. The release build has no WorkManager integration for the simulator.
