CREATE TABLE IF NOT EXISTS bridge_v3a_task_drafts (
    owner_key TEXT NOT NULL,
    operation_id TEXT NOT NULL PRIMARY KEY,
    idempotency_key TEXT NOT NULL,
    device_id TEXT NOT NULL,
    title TEXT NOT NULL,
    details TEXT NOT NULL,
    category TEXT NOT NULL CHECK(category IN ('study', 'exercise')),
    schedule TEXT NOT NULL CHECK(schedule IN ('once', 'daily')),
    due_at INTEGER,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    ttl_seconds INTEGER NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('pending','processing','applied','cancelled')),
    claimed_at INTEGER,
    recorded_at INTEGER,
    received_at INTEGER,
    UNIQUE(owner_key, idempotency_key)
);
-- statement-breakpoint
CREATE INDEX IF NOT EXISTS bridge_v3a_task_drafts_queue
    ON bridge_v3a_task_drafts(owner_key, device_id, status, expires_at, created_at);
