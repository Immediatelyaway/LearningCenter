CREATE TABLE learning_plan_dependency (
 plan_id BIGINT NOT NULL, prerequisite BIGINT NOT NULL, successor BIGINT NOT NULL,
 PRIMARY KEY(plan_id,prerequisite,successor),
 FOREIGN KEY(plan_id,prerequisite) REFERENCES learning_plan_video(plan_id,video_id) ON DELETE CASCADE,
 FOREIGN KEY(plan_id,successor) REFERENCES learning_plan_video(plan_id,video_id) ON DELETE CASCADE
);
