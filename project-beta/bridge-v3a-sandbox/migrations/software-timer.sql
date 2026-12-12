ALTER TABLE bridge_v3a_task_drafts ADD COLUMN timer_delta_seconds INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN expected_timer_version INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN expected_end_millis INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN timer_version INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN timer_after_end_millis INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN timer_before_remaining_seconds INTEGER;
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN timer_after_remaining_seconds INTEGER;
