package repository

import (
	"context"
	"errors"
	"fmt"
	"log"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/red060324/kirastream/services/api/internal/domain"
)

// PgSyncStore persists cross-device watch progress (with SQL-level CAS optimistic lock)
// and 16MB file fingerprints in PostgreSQL.
type PgSyncStore struct {
	pool *pgxpool.Pool
}

func NewPgSyncStore(pool *pgxpool.Pool) *PgSyncStore {
	return &PgSyncStore{pool: pool}
}

func (s *PgSyncStore) GetProgress(profileID string, episodeID int64) (domain.WatchProgress, error) {
	if episodeID <= 0 {
		return domain.WatchProgress{}, fmt.Errorf("%w: episodeId must be positive", domain.ErrInvalidParam)
	}
	profile := normalizeProfile(profileID)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var item domain.WatchProgress
	err := s.pool.QueryRow(ctx, `
		SELECT profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at
		FROM watch_progress
		WHERE profile_id = $1 AND episode_id = $2
	`, profile, episodeID).Scan(
		&item.ProfileID, &item.EpisodeID, &item.PositionMs, &item.DurationMs,
		&item.DeviceName, &item.Version, &item.UpdatedAt,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return domain.WatchProgress{}, domain.ErrNotFound
	}
	if err != nil {
		return domain.WatchProgress{}, err
	}
	item.UpdatedAt = item.UpdatedAt.UTC()
	return item, nil
}

func (s *PgSyncStore) UpsertProgress(in domain.UpsertProgressInput) (domain.WatchProgress, error) {
	if in.EpisodeID <= 0 || in.PositionMs < 0 || in.DurationMs < 0 || in.ExpectedVersion < 0 {
		return domain.WatchProgress{}, fmt.Errorf("%w: invalid progress payload", domain.ErrInvalidParam)
	}
	profile := normalizeProfile(in.ProfileID)
	device := strings.TrimSpace(in.DeviceName)
	if device == "" {
		device = "unknown"
	}

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return domain.WatchProgress{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var curr domain.WatchProgress
	err = tx.QueryRow(ctx, `
		SELECT profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at
		FROM watch_progress
		WHERE profile_id = $1 AND episode_id = $2
		FOR UPDATE
	`, profile, in.EpisodeID).Scan(
		&curr.ProfileID, &curr.EpisodeID, &curr.PositionMs, &curr.DurationMs,
		&curr.DeviceName, &curr.Version, &curr.UpdatedAt,
	)

	if errors.Is(err, pgx.ErrNoRows) {
		if in.ExpectedVersion != 0 {
			return domain.WatchProgress{}, domain.ErrVersionConflict
		}
		var saved domain.WatchProgress
		err = tx.QueryRow(ctx, `
			INSERT INTO watch_progress (profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at)
			VALUES ($1, $2, $3, $4, $5, 1, NOW())
			RETURNING profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at
		`, profile, in.EpisodeID, in.PositionMs, in.DurationMs, device).Scan(
			&saved.ProfileID, &saved.EpisodeID, &saved.PositionMs, &saved.DurationMs,
			&saved.DeviceName, &saved.Version, &saved.UpdatedAt,
		)
		if err != nil {
			return domain.WatchProgress{}, err
		}
		if err := tx.Commit(ctx); err != nil {
			return domain.WatchProgress{}, err
		}
		saved.UpdatedAt = saved.UpdatedAt.UTC()
		return saved, nil
	}
	if err != nil {
		return domain.WatchProgress{}, err
	}

	if curr.Version != in.ExpectedVersion {
		curr.UpdatedAt = curr.UpdatedAt.UTC()
		return curr, domain.ErrVersionConflict
	}

	var saved domain.WatchProgress
	err = tx.QueryRow(ctx, `
		UPDATE watch_progress
		SET position_ms = $3, duration_ms = $4, device_name = $5, version = version + 1, updated_at = NOW()
		WHERE profile_id = $1 AND episode_id = $2 AND version = $6
		RETURNING profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at
	`, profile, in.EpisodeID, in.PositionMs, in.DurationMs, device, in.ExpectedVersion).Scan(
		&saved.ProfileID, &saved.EpisodeID, &saved.PositionMs, &saved.DurationMs,
		&saved.DeviceName, &saved.Version, &saved.UpdatedAt,
	)
	if err != nil {
		return domain.WatchProgress{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.WatchProgress{}, err
	}
	saved.UpdatedAt = saved.UpdatedAt.UTC()
	return saved, nil
}

func (s *PgSyncStore) ListHistory(profileID string, limit int) []domain.WatchProgress {
	profile := normalizeProfile(profileID)
	if limit <= 0 || limit > 100 {
		limit = 30
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var rows pgx.Rows
	var err error
	if profile == "*" {
		rows, err = s.pool.Query(ctx, `
			SELECT profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at
			FROM watch_progress
			ORDER BY updated_at DESC
			LIMIT $1
		`, limit)
	} else {
		rows, err = s.pool.Query(ctx, `
			SELECT profile_id, episode_id, position_ms, duration_ms, device_name, version, updated_at
			FROM watch_progress
			WHERE profile_id = $1
			ORDER BY updated_at DESC
			LIMIT $2
		`, profile, limit)
	}
	if err != nil {
		log.Printf("[pg-sync] list history error: %v", err)
		return []domain.WatchProgress{}
	}
	defer rows.Close()

	out := make([]domain.WatchProgress, 0)
	for rows.Next() {
		var item domain.WatchProgress
		if err := rows.Scan(
			&item.ProfileID, &item.EpisodeID, &item.PositionMs, &item.DurationMs,
			&item.DeviceName, &item.Version, &item.UpdatedAt,
		); err == nil {
			item.UpdatedAt = item.UpdatedAt.UTC()
			out = append(out, item)
		}
	}
	return out
}

func (s *PgSyncStore) PutFingerprint(fp domain.FileFingerprint) (domain.FileFingerprint, error) {
	hash := strings.ToLower(strings.TrimSpace(fp.FileHash16m))
	if !md5HexPattern.MatchString(hash) || fp.EpisodeID <= 0 {
		return domain.FileFingerprint{}, fmt.Errorf("%w: invalid 32-hex MD5 hash or episodeId", domain.ErrInvalidParam)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var saved domain.FileFingerprint
	err := s.pool.QueryRow(ctx, `
		INSERT INTO file_fingerprints (file_hash_16m, file_size, episode_id, title_hint, created_at)
		VALUES ($1, $2, $3, $4, NOW())
		ON CONFLICT (file_hash_16m) DO UPDATE
		SET file_size = EXCLUDED.file_size, episode_id = EXCLUDED.episode_id, title_hint = EXCLUDED.title_hint
		RETURNING file_hash_16m, file_size, episode_id, title_hint, created_at
	`, hash, fp.FileSize, fp.EpisodeID, fp.TitleHint).Scan(
		&saved.FileHash16m, &saved.FileSize, &saved.EpisodeID, &saved.TitleHint, &saved.CreatedAt,
	)
	if err != nil {
		return domain.FileFingerprint{}, err
	}
	saved.FileHash16m = strings.TrimSpace(saved.FileHash16m)
	saved.CreatedAt = saved.CreatedAt.UTC()
	return saved, nil
}

func (s *PgSyncStore) GetFingerprint(rawHash string) (domain.FileFingerprint, error) {
	hash := strings.ToLower(strings.TrimSpace(rawHash))
	if !md5HexPattern.MatchString(hash) {
		return domain.FileFingerprint{}, fmt.Errorf("%w: invalid 32-hex MD5 hash", domain.ErrInvalidParam)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var fp domain.FileFingerprint
	err := s.pool.QueryRow(ctx, `
		SELECT file_hash_16m, file_size, episode_id, title_hint, created_at
		FROM file_fingerprints
		WHERE file_hash_16m = $1
	`, hash).Scan(&fp.FileHash16m, &fp.FileSize, &fp.EpisodeID, &fp.TitleHint, &fp.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return domain.FileFingerprint{}, domain.ErrNotFound
	}
	if err != nil {
		return domain.FileFingerprint{}, err
	}
	fp.FileHash16m = strings.TrimSpace(fp.FileHash16m)
	fp.CreatedAt = fp.CreatedAt.UTC()
	return fp, nil
}

func (s *PgSyncStore) Counts() (progressCount, fingerprintCount int) {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	_ = s.pool.QueryRow(ctx, `SELECT COUNT(*)::int FROM watch_progress`).Scan(&progressCount)
	_ = s.pool.QueryRow(ctx, `SELECT COUNT(*)::int FROM file_fingerprints`).Scan(&fingerprintCount)
	return progressCount, fingerprintCount
}
