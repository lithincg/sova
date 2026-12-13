CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE dlq_clusters (
    id             uuid        PRIMARY KEY,
    fingerprint    text        NOT NULL,
    sample_error   text        NOT NULL,
    embedding      vector(768) NOT NULL,
    category       varchar(40) NOT NULL DEFAULT 'PENDING_TRIAGE',
    safe_to_replay boolean     NOT NULL DEFAULT false,
    summary        text,
    suggested_fix  text,
    job_count      int         NOT NULL DEFAULT 1,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_dlq_clusters_embedding
    ON dlq_clusters USING hnsw (embedding vector_cosine_ops);

ALTER TABLE jobs
    ADD COLUMN cluster_id uuid REFERENCES dlq_clusters (id) ON DELETE SET NULL;

CREATE INDEX idx_jobs_cluster_id ON jobs (cluster_id) WHERE cluster_id IS NOT NULL;
