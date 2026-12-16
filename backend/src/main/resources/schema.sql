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
