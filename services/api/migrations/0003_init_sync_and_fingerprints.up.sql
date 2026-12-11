-- Phase 3: Cross-device watch progress (optimistic lock) & 16MB file fingerprints

CREATE TABLE IF NOT EXISTS watch_progress (
    id           BIGSERIAL PRIMARY KEY,
    profile_id   VARCHAR(64) NOT NULL DEFAULT 'default',
    episode_id   BIGINT      NOT NULL,
    position_ms  BIGINT      NOT NULL CHECK (position_ms >= 0),
    duration_ms  BIGINT      NOT NULL DEFAULT 0 CHECK (duration_ms >= 0),
    device_name  VARCHAR(64) NOT NULL DEFAULT 'unknown',
    version      BIGINT      NOT NULL DEFAULT 1,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (profile_id, episode_id)
);

CREATE INDEX IF NOT EXISTS idx_watch_progress_profile_updated
    ON watch_progress (profile_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS file_fingerprints (
    file_hash_16m CHAR(32)    PRIMARY KEY,
    file_size     BIGINT      NOT NULL DEFAULT 0,
    episode_id    BIGINT      NOT NULL,
    title_hint    TEXT        NOT NULL DEFAULT '',
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
