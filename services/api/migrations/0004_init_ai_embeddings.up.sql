-- Phase 4: pgvector semantic search embeddings with HNSW cosine index

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS anime_embeddings (
    bgm_id        BIGINT      PRIMARY KEY,
    document_text TEXT        NOT NULL,
    embedding     vector(1536),
    model_name    VARCHAR(64) NOT NULL DEFAULT 'local-hybrid-v1',
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_anime_embeddings_hnsw
    ON anime_embeddings USING hnsw (embedding vector_cosine_ops);
