ALTER TABLE bridge_v3a_task_drafts ADD COLUMN command_type TEXT NOT NULL DEFAULT 'create_task_draft'
    CHECK(command_type IN ('create_task_draft','update_task_draft','archive_task_draft'));
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN target_operation_id TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN expected_revision INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN decision_status TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN decision_reason TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN task_revision INTEGER;
