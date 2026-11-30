-- Test runs started from the web UI/API, or imported from command-line result folders.
CREATE TABLE test_run (
    id              VARCHAR(64) PRIMARY KEY,
    label           VARCHAR(60)  NOT NULL DEFAULT '',
    profile         VARCHAR(255),
    source          VARCHAR(8)   NOT NULL,          -- web | cli
    settings        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status          VARCHAR(16)  NOT NULL,          -- running | completed | stopped | failed
    started_at      TIMESTAMPTZ  NOT NULL,
    ended_at        TIMESTAMPTZ,
    exit_code       INTEGER,
    stop_requested  BOOLEAN      NOT NULL DEFAULT FALSE,
    samples         BIGINT,
    errors          BIGINT,
    error_pct       DOUBLE PRECISION,
    throughput      DOUBLE PRECISION,
    avg_ms          DOUBLE PRECISION,
    first_sample_ms BIGINT,
    last_sample_ms  BIGINT,
    window_start_ms BIGINT,
    has_report      BOOLEAN      NOT NULL DEFAULT FALSE
);
CREATE INDEX test_run_started_at ON test_run (started_at DESC);

-- Per-transaction results from the run's JMeter report (statistics.json); "Total" covers all.
CREATE TABLE run_transaction (
    id          BIGSERIAL PRIMARY KEY,
    run_id      VARCHAR(64) NOT NULL REFERENCES test_run (id) ON DELETE CASCADE,
    name        VARCHAR(255) NOT NULL,
    samples     BIGINT,
    errors      BIGINT,
    error_pct   DOUBLE PRECISION,
    throughput  DOUBLE PRECISION,
    mean_ms     DOUBLE PRECISION,
    median_ms   DOUBLE PRECISION,
    p90_ms      DOUBLE PRECISION,
    p95_ms      DOUBLE PRECISION,
    p99_ms      DOUBLE PRECISION,
    max_ms      DOUBLE PRECISION,
    UNIQUE (run_id, name)
);

-- Domain controller and load-generator (worker) resource use over the run's steady state,
-- captured from Prometheus when the run ends.
CREATE TABLE run_resource_metric (
    id      BIGSERIAL PRIMARY KEY,
    run_id  VARCHAR(64) NOT NULL REFERENCES test_run (id) ON DELETE CASCADE,
    scope   VARCHAR(8)  NOT NULL,                   -- dc | worker
    host    VARCHAR(255) NOT NULL,
    metric  VARCHAR(64) NOT NULL,
    unit    VARCHAR(16) NOT NULL,
    value   DOUBLE PRECISION NOT NULL
);
CREATE INDEX run_resource_metric_run ON run_resource_metric (run_id);
