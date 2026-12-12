ALTER TABLE bridge_v3a_task_drafts ADD COLUMN task_management TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN task_ref TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN expected_task_revision INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN task_report_json TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN completed_filter INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN schedule_filter TEXT;
