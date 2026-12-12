ALTER TABLE bridge_v3a_task_drafts ADD COLUMN requested_points_delta INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN expected_balance_version INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN balance_version INTEGER;
