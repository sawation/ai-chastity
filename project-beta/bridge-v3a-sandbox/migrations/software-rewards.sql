ALTER TABLE bridge_v3a_task_drafts ADD COLUMN software_completion INTEGER NOT NULL DEFAULT 0
    CHECK(software_completion IN (0,1));
-- statement-breakpoint
ALTER TABLE bridge_v3a_task_drafts ADD COLUMN earned_points INTEGER;
