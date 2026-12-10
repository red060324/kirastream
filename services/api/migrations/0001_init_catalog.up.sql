-- Phase 1: Catalog tables (animes & episodes)
-- Managed via SQL migrations; safe for PostgreSQL 16 (with pgvector ready for Phase 4).

CREATE TABLE IF NOT EXISTS animes (
    id              BIGSERIAL PRIMARY KEY,
    bgm_id          BIGINT       NOT NULL UNIQUE,
    title           TEXT         NOT NULL,
    title_cn        TEXT         NOT NULL DEFAULT '',
    cover_url       TEXT         NOT NULL DEFAULT '',
    summary         TEXT         NOT NULL DEFAULT '',
    air_weekday     SMALLINT     NOT NULL DEFAULT 0 CHECK (air_weekday BETWEEN 0 AND 7),
    air_date        TEXT         NOT NULL DEFAULT '',
    rating          DOUBLE PRECISION NOT NULL DEFAULT 0,
    rating_count    INTEGER      NOT NULL DEFAULT 0,
    tags            JSONB        NOT NULL DEFAULT '[]'::jsonb,
    official_sites  JSONB        NOT NULL DEFAULT '[]'::jsonb,
    synced_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_animes_air_weekday ON animes (air_weekday, rating DESC);
CREATE INDEX IF NOT EXISTS idx_animes_title_cn ON animes (title_cn);

CREATE TABLE IF NOT EXISTS episodes (
    id              BIGSERIAL PRIMARY KEY,
    anime_id        BIGINT       NOT NULL REFERENCES animes(id) ON DELETE CASCADE,
    bgm_ep_id       BIGINT       NOT NULL UNIQUE,
    ep_number       DOUBLE PRECISION NOT NULL,
    sort_order      DOUBLE PRECISION NOT NULL DEFAULT 0,
    title           TEXT         NOT NULL DEFAULT '',
    title_cn        TEXT         NOT NULL DEFAULT '',
    air_date        TEXT         NOT NULL DEFAULT '',
    duration        TEXT         NOT NULL DEFAULT '',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_episodes_anime_ep ON episodes (anime_id, ep_number);
