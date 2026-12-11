-- Phase 2: Self-hosted sharded Danmaku table
-- Time-bucketed by 180,000ms (3 minutes) for millisecond-level range retrieval.

CREATE TABLE IF NOT EXISTS danmakus (
    id           BIGSERIAL PRIMARY KEY,
    episode_id   BIGINT       NOT NULL,
    time_ms      INTEGER      NOT NULL CHECK (time_ms >= 0),
    time_bucket  SMALLINT     NOT NULL CHECK (time_bucket >= 0),
    mode         SMALLINT     NOT NULL DEFAULT 1 CHECK (mode IN (1, 2, 3)),
    color        VARCHAR(16)  NOT NULL DEFAULT '#FFFFFF',
    content      VARCHAR(160) NOT NULL,
    sender_name  VARCHAR(64)  NOT NULL DEFAULT '匿名漫迷',
    is_spoiler   BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_danmakus_ep_bucket_time
    ON danmakus (episode_id, time_bucket, time_ms);
