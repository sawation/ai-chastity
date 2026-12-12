ALTER TABLE bridge_v3a_task_drafts ADD COLUMN after_task_ref TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN task_difficulty TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN task_acceptance TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN before_operation_id TEXT;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN completion_report_json TEXT;
