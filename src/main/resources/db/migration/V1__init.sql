CREATE TABLE jobs (
    id             uuid        PRIMARY KEY,
    name           text        NOT NULL,
    cron_expr      text        NOT NULL,
    timezone       text        NOT NULL DEFAULT 'UTC',
    handler_type   text        NOT NULL,               -- HTTP | SLEEP | FAIL
    payload        jsonb       NOT NULL DEFAULT '{}',
    misfire_policy text        NOT NULL DEFAULT 'SKIP', -- SKIP | CATCH_UP
    enabled        boolean     NOT NULL DEFAULT true,
    next_run_at    timestamptz,
    deleted_at     timestamptz,
    created_at     timestamptz NOT NULL,
    updated_at     timestamptz NOT NULL
);

-- a job's name can be reused once the original is soft-deleted
CREATE UNIQUE INDEX jobs_name_active ON jobs (name) WHERE deleted_at IS NULL;

-- covers the claim query: enabled, not deleted, due now
CREATE INDEX jobs_due ON jobs (next_run_at) WHERE enabled AND deleted_at IS NULL;

CREATE TABLE job_runs (
    id            uuid        PRIMARY KEY,
    job_id        uuid        NOT NULL REFERENCES jobs(id),
    status        text        NOT NULL,   -- RUNNING | SUCCEEDED | FAILED | SKIPPED
    scheduled_for timestamptz NOT NULL,
    started_at    timestamptz NOT NULL,
    finished_at   timestamptz,
    duration_ms   bigint,
    error         text
);

-- enforces "no overlapping runs of the same job" at the schema level,
-- correct even with concurrent schedulers claiming from different nodes
CREATE UNIQUE INDEX one_active_run_per_job ON job_runs (job_id) WHERE status = 'RUNNING';

-- makes double-dispatch of the same occurrence idempotent instead of
-- double-recorded (e.g. two nodes claim the same due job in a race)
CREATE UNIQUE INDEX runs_dedupe ON job_runs (job_id, scheduled_for);

-- keyset pagination over all runs, newest first
CREATE INDEX runs_recent ON job_runs (started_at DESC, id DESC);

-- keyset pagination scoped to one job
CREATE INDEX runs_by_job ON job_runs (job_id, started_at DESC);
