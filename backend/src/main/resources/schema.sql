CREATE TABLE IF NOT EXISTS panel_state (
 id integer PRIMARY KEY, revision bigint NOT NULL, selection_version bigint NOT NULL
);
INSERT INTO panel_state VALUES (1,0,0) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS panel_requests (
 id bigserial PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT now(),
 actor text NOT NULL, operation text NOT NULL, args text NOT NULL, base bigint NOT NULL,
 state text NOT NULL DEFAULT 'pending', resolved_at timestamptz, job_id bigint
);
CREATE TABLE IF NOT EXISTS panel_history (
 id bigserial PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT now(), actor text NOT NULL,
 operation text NOT NULL, job_id bigint, request_id bigint, selection_version bigint NOT NULL, before_data text, after_data text
);
CREATE INDEX IF NOT EXISTS panel_job_changes ON panel_history(job_id,id DESC);
CREATE INDEX IF NOT EXISTS panel_pending ON panel_requests(state,id);
CREATE TABLE IF NOT EXISTS panel_projects (
 id bigserial PRIMARY KEY, name varchar(120) NOT NULL,
 selection_version bigint NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS panel_project_names ON panel_projects(lower(name));
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS permission_revision bigint NOT NULL DEFAULT 0;
ALTER TABLE panel_projects ADD COLUMN IF NOT EXISTS ai_actions text NOT NULL DEFAULT '[]';
INSERT INTO panel_projects(name,selection_version)
 SELECT 'Default Project',selection_version FROM panel_state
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

CREATE TABLE IF NOT EXISTS panel_governance (
 scope bigint PRIMARY KEY, revision bigint NOT NULL DEFAULT 0, rules text NOT NULL DEFAULT '{}'
);
INSERT INTO panel_governance(scope) VALUES (0) ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS panel_bindings (
 session_key text PRIMARY KEY, project_id bigint NOT NULL REFERENCES panel_projects(id) ON DELETE CASCADE,
 job_id bigint, revision bigint NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS panel_binding_job ON panel_bindings(job_id);
