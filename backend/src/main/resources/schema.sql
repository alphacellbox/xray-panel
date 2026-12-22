CREATE TABLE IF NOT EXISTS panel_state (
 id integer PRIMARY KEY, revision bigint NOT NULL
);
INSERT INTO panel_state(id,revision) SELECT 1,0 WHERE NOT EXISTS (SELECT 1 FROM panel_state WHERE id=1) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS panel_requests (
 id bigserial PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT now(),
 actor text NOT NULL, operation text NOT NULL, args text NOT NULL, base bigint NOT NULL,
 state text NOT NULL DEFAULT 'pending', resolved_at timestamptz, job_id bigint
);
CREATE TABLE IF NOT EXISTS panel_history (
 id bigserial PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT now(), actor text NOT NULL,
 operation text NOT NULL, job_id bigint, request_id bigint, before_data text, after_data text
);
CREATE INDEX IF NOT EXISTS panel_job_changes ON panel_history(job_id,id DESC);
CREATE INDEX IF NOT EXISTS panel_pending ON panel_requests(state,id);
CREATE TABLE IF NOT EXISTS panel_projects (
 id bigserial PRIMARY KEY, name varchar(120) NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS panel_project_names ON panel_projects(lower(name));
-- A folder only groups projects. Jobs, permissions and approvals still use project IDs.
CREATE TABLE IF NOT EXISTS panel_project_folders (
 id bigserial PRIMARY KEY, name varchar(120) NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS panel_folder_names ON panel_project_folders(lower(name));
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS folder_id bigint REFERENCES panel_project_folders(id) ON DELETE SET NULL;
CREATE INDEX IF NOT EXISTS panel_projects_by_folder ON panel_projects(folder_id) WHERE folder_id IS NOT NULL;
-- Overview is a shared dashboard preference. Each job can override the project filter once.
CREATE TABLE IF NOT EXISTS panel_overview_projects (
 project_id bigint PRIMARY KEY REFERENCES panel_projects(id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS panel_overview_jobs (
 job_id bigint PRIMARY KEY, visible boolean NOT NULL
);
-- A deleted project keeps its ID, name and all dependent rows for owner recovery.
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS deleted_at timestamptz;
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS permission_revision bigint NOT NULL DEFAULT 0;
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS ai_actions text NOT NULL DEFAULT '[]';
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS auto_mode boolean NOT NULL DEFAULT false;
INSERT INTO panel_projects(name)
 SELECT 'Default Project' FROM panel_state
 WHERE id=1 AND NOT EXISTS (SELECT 1 FROM panel_projects);
ALTER TABLE panel_state ADD COLUMN IF NOT EXISTS active_project bigint NOT NULL DEFAULT 1 REFERENCES panel_projects(id);
ALTER TABLE panel_requests ADD COLUMN IF NOT EXISTS project_id bigint NOT NULL DEFAULT 1 REFERENCES panel_projects(id);
ALTER TABLE panel_requests ADD COLUMN IF NOT EXISTS created_project_id bigint REFERENCES panel_projects(id);
ALTER TABLE panel_history ADD COLUMN IF NOT EXISTS project_id bigint NOT NULL DEFAULT 1 REFERENCES panel_projects(id);
ALTER TABLE IF EXISTS jobs ADD COLUMN IF NOT EXISTS project_id bigint NOT NULL DEFAULT 1 REFERENCES panel_projects(id);
ALTER TABLE IF EXISTS jobs ADD COLUMN IF NOT EXISTS archived boolean NOT NULL DEFAULT false;
CREATE INDEX IF NOT EXISTS panel_project_history ON panel_history(project_id,id);
CREATE TABLE IF NOT EXISTS panel_ideas (
 id bigserial PRIMARY KEY, project_id bigint NOT NULL REFERENCES panel_projects(id),
 text text NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS panel_idea_names ON panel_ideas(project_id,md5(lower(text)));
ALTER TABLE panel_ideas ADD COLUMN IF NOT EXISTS state text NOT NULL DEFAULT 'active';
ALTER TABLE panel_history ADD COLUMN IF NOT EXISTS idea_id bigint;
CREATE INDEX IF NOT EXISTS panel_idea_changes ON panel_history(idea_id,id DESC);
CREATE TABLE IF NOT EXISTS panel_events (
 id bigserial PRIMARY KEY, project_id bigint NOT NULL REFERENCES panel_projects(id) ON DELETE CASCADE,
 job_id bigint, created_at timestamptz NOT NULL DEFAULT now(), payload text NOT NULL
);
CREATE INDEX IF NOT EXISTS panel_events_cursor ON panel_events(project_id,id);
-- Independent of job snapshots: undo, archive and deletion cannot erase gap decisions.
CREATE SEQUENCE IF NOT EXISTS panel_gap_ids;
CREATE TABLE IF NOT EXISTS panel_progress (
 project_id bigint NOT NULL REFERENCES panel_projects(id) ON DELETE CASCADE,
 job_id bigint NOT NULL, data text NOT NULL, PRIMARY KEY(project_id,job_id)
);
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS gap_weights text DEFAULT '{"low":1,"medium":5,"high":10}' NOT NULL;

-- Owner dashboard only. Never publish other projects through the session event feed.
CREATE TABLE IF NOT EXISTS panel_alerts (
 id bigserial PRIMARY KEY, project_id bigint NOT NULL REFERENCES panel_projects(id) ON DELETE CASCADE,
 job_id bigint, request_id bigint, operation text NOT NULL, detail text, created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS panel_governance (
 scope bigint PRIMARY KEY, revision bigint NOT NULL DEFAULT 0, rules text NOT NULL DEFAULT '{}'
);
INSERT INTO panel_governance(scope) VALUES (0) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS panel_execution (
 job_id bigint PRIMARY KEY, project_id bigint NOT NULL REFERENCES panel_projects(id) ON DELETE CASCADE
);

-- Public job updates are independent of execution grants and undo.
-- Writers hold the panel_state lock. A committed id orders events even across restarts.
CREATE TABLE IF NOT EXISTS panel_job_activity (
 id bigserial PRIMARY KEY, project_id bigint NOT NULL REFERENCES panel_projects(id) ON DELETE CASCADE,
 job_id bigint NOT NULL, request_id bigint, source text NOT NULL, kind text NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(), reported_at timestamptz,
 summary text NOT NULL
);
CREATE INDEX IF NOT EXISTS panel_activity_by_job ON panel_job_activity(project_id,job_id,id DESC);
CREATE INDEX IF NOT EXISTS panel_activity_by_request ON panel_job_activity(request_id) WHERE request_id IS NOT NULL;
-- Keep retry receipts even while the owner is reviewing a report, or after declining it.
ALTER TABLE panel_requests ADD COLUMN IF NOT EXISTS activity_key uuid;
CREATE UNIQUE INDEX IF NOT EXISTS panel_activity_receipt ON panel_requests(project_id,job_id,activity_key)
 WHERE activity_key IS NOT NULL;
