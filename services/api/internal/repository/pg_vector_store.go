package repository

import (
	"context"
	"fmt"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/red060324/kirastream/services/api/internal/domain"
	"github.com/red060324/kirastream/services/api/internal/pkg/rag"
)

// PgVectorStore persists 256-dim anime embeddings in PostgreSQL using pgvector + HNSW index.
type PgVectorStore struct {
	pool *pgxpool.Pool
}

func NewPgVectorStore(pool *pgxpool.Pool) *PgVectorStore {
	return &PgVectorStore{pool: pool}
}

func (s *PgVectorStore) EnsureSchema(ctx context.Context) error {
	stmts := []string{
		`CREATE EXTENSION IF NOT EXISTS vector`,
		`CREATE TABLE IF NOT EXISTS anime_embeddings (
			bgm_id       BIGINT PRIMARY KEY,
			title        TEXT NOT NULL,
			title_cn     TEXT NOT NULL DEFAULT '',
			cover_url    TEXT NOT NULL DEFAULT '',
			air_weekday  INT NOT NULL DEFAULT 0,
			air_date     TEXT NOT NULL DEFAULT '',
			rating       DOUBLE PRECISION NOT NULL DEFAULT 0,
			rating_count INT NOT NULL DEFAULT 0,
			tags         TEXT[] NOT NULL DEFAULT '{}',
			summary      TEXT NOT NULL DEFAULT '',
			embed_model  TEXT NOT NULL,
			content_hash TEXT NOT NULL,
			embedding    vector(256) NOT NULL,
			updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
		)`,
		`CREATE INDEX IF NOT EXISTS idx_anime_embeddings_model ON anime_embeddings (embed_model)`,
		`CREATE INDEX IF NOT EXISTS idx_anime_embeddings_hnsw ON anime_embeddings USING hnsw (embedding vector_cosine_ops)`,
	}
	for _, stmt := range stmts {
		if _, err := s.pool.Exec(ctx, stmt); err != nil {
			return fmt.Errorf("pgvector ensure schema (%s): %w", stmt[:minInt(len(stmt), 40)], err)
		}
	}
	return nil
}

func (s *PgVectorStore) ExistingHashes(ctx context.Context, embedModel string) (map[int64]string, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT bgm_id, content_hash
		FROM anime_embeddings
		WHERE embed_model = $1
	`, embedModel)
	if err != nil {
		return nil, fmt.Errorf("pgvector existing hashes: %w", err)
	}
	defer rows.Close()

	hashes := make(map[int64]string)
	for rows.Next() {
		var bgmID int64
		var hash string
		if err := rows.Scan(&bgmID, &hash); err != nil {
			return nil, fmt.Errorf("pgvector scan hash: %w", err)
		}
		hashes[bgmID] = hash
	}
	return hashes, rows.Err()
}

func (s *PgVectorStore) UpsertBatch(ctx context.Context, embedModel string, docs []rag.IndexedAnime, hashes map[int64]string) error {
	if len(docs) == 0 {
		return nil
	}
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return fmt.Errorf("pgvector begin tx: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	const upsertSQL = `
		INSERT INTO anime_embeddings (
			bgm_id, title, title_cn, cover_url, air_weekday, air_date,
			rating, rating_count, tags, summary, embed_model, content_hash, embedding, updated_at
		) VALUES (
			$1, $2, $3, $4, $5, $6,
			$7, $8, $9, $10, $11, $12, $13::vector, NOW()
		)
		ON CONFLICT (bgm_id) DO UPDATE SET
			title        = EXCLUDED.title,
			title_cn     = EXCLUDED.title_cn,
			cover_url    = EXCLUDED.cover_url,
			air_weekday  = EXCLUDED.air_weekday,
			air_date     = EXCLUDED.air_date,
			rating       = EXCLUDED.rating,
			rating_count = EXCLUDED.rating_count,
			tags         = EXCLUDED.tags,
			summary      = EXCLUDED.summary,
			embed_model  = EXCLUDED.embed_model,
			content_hash = EXCLUDED.content_hash,
			embedding    = EXCLUDED.embedding,
			updated_at   = NOW()
	`

	for _, doc := range docs {
		if doc.Anime.BgmID <= 0 || len(doc.Vector) == 0 {
			continue
		}
		tags := doc.Tags
		if tags == nil {
			tags = []string{}
		}
		_, err := tx.Exec(ctx, upsertSQL,
			doc.Anime.BgmID,
			doc.Anime.Title,
			doc.Anime.TitleCn,
			doc.Anime.CoverURL,
			doc.Anime.AirWeekday,
			doc.Anime.AirDate,
			doc.Anime.Rating,
			doc.Anime.RatingCount,
			tags,
			doc.Summary,
			embedModel,
			hashes[doc.Anime.BgmID],
			formatVectorLiteral(doc.Vector),
		)
		if err != nil {
			return fmt.Errorf("pgvector upsert bgm_id=%d: %w", doc.Anime.BgmID, err)
		}
	}

	if err := tx.Commit(ctx); err != nil {
		return fmt.Errorf("pgvector commit tx: %w", err)
	}
	return nil
}

func (s *PgVectorStore) SearchDense(ctx context.Context, embedModel string, queryVec []float32, limit int) ([]rag.VectorSearchHit, error) {
	if limit <= 0 {
		limit = 10
	}
	rows, err := s.pool.Query(ctx, `
		SELECT bgm_id, title, title_cn, cover_url, air_weekday, air_date,
		       rating, rating_count, tags, summary,
		       1 - (embedding <=> $1::vector) AS similarity
		FROM anime_embeddings
		WHERE embed_model = $2
		ORDER BY embedding <=> $1::vector ASC
		LIMIT $3
	`, formatVectorLiteral(queryVec), embedModel, limit)
	if err != nil {
		return nil, fmt.Errorf("pgvector dense search: %w", err)
	}
	defer rows.Close()

	hits := make([]rag.VectorSearchHit, 0, limit)
	for rows.Next() {
		var d rag.IndexedAnime
		var sim float64
		if err := rows.Scan(
			&d.Anime.BgmID, &d.Anime.Title, &d.Anime.TitleCn, &d.Anime.CoverURL,
			&d.Anime.AirWeekday, &d.Anime.AirDate, &d.Anime.Rating, &d.Anime.RatingCount,
			&d.Tags, &d.Summary, &sim,
		); err != nil {
			return nil, fmt.Errorf("pgvector scan dense hit: %w", err)
		}
		hits = append(hits, rag.VectorSearchHit{Doc: d, Similarity: sim})
	}
	return hits, rows.Err()
}

func (s *PgVectorStore) SearchLexical(ctx context.Context, embedModel string, query string, limit int) ([]rag.IndexedAnime, error) {
	if limit <= 0 {
		limit = 10
	}
	pattern := "%" + strings.TrimSpace(query) + "%"
	rows, err := s.pool.Query(ctx, `
		SELECT bgm_id, title, title_cn, cover_url, air_weekday, air_date,
		       rating, rating_count, tags, summary
		FROM anime_embeddings
		WHERE embed_model = $1
		  AND (
		      title_cn ILIKE $2
		      OR title ILIKE $2
		      OR summary ILIKE $2
		      OR array_to_string(tags, ' ') ILIKE $2
		  )
		ORDER BY rating DESC
		LIMIT $3
	`, embedModel, pattern, limit)
	if err != nil {
		return nil, fmt.Errorf("pgvector lexical search: %w", err)
	}
	defer rows.Close()

	docs := make([]rag.IndexedAnime, 0, limit)
	for rows.Next() {
		var d rag.IndexedAnime
		if err := rows.Scan(
			&d.Anime.BgmID, &d.Anime.Title, &d.Anime.TitleCn, &d.Anime.CoverURL,
			&d.Anime.AirWeekday, &d.Anime.AirDate, &d.Anime.Rating, &d.Anime.RatingCount,
			&d.Tags, &d.Summary,
		); err != nil {
			return nil, fmt.Errorf("pgvector scan lexical hit: %w", err)
		}
		docs = append(docs, d)
	}
	return docs, rows.Err()
}

func (s *PgVectorStore) Count(ctx context.Context, embedModel string) (int, time.Time, error) {
	var count int
	var latest *time.Time
	err := s.pool.QueryRow(ctx, `
		SELECT COUNT(*), MAX(updated_at)
		FROM anime_embeddings
		WHERE embed_model = $1
	`, embedModel).Scan(&count, &latest)
	if err != nil {
		return 0, time.Time{}, fmt.Errorf("pgvector count: %w", err)
	}
	if latest == nil {
		return count, time.Time{}, nil
	}
	return count, latest.UTC(), nil
}

func formatVectorLiteral(vec []float32) string {
	var sb strings.Builder
	sb.Grow(len(vec)*10 + 2)
	sb.WriteByte('[')
	for i, v := range vec {
		if i > 0 {
			sb.WriteByte(',')
		}
		sb.WriteString(strconv.FormatFloat(float64(v), 'f', 6, 32))
	}
	sb.WriteByte(']')
	return sb.String()
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

// Compile-time interface check.
var _ rag.VectorStore = (*PgVectorStore)(nil)
var _ = domain.AnimeSummary{}
