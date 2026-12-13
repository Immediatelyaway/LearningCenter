-- Only root plans store overrides. NULL follows the user's playback progress.
ALTER TABLE learning_plan_video ADD COLUMN completion_override BOOLEAN DEFAULT NULL;
