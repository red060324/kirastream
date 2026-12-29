package repository

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
)

const MaxOTABytes = 16 << 10

// OTAFiles reads the protected record separately from the replaceable data
// directory. Open names afresh for every request so renames are visible.
type OTAFiles struct {
	Records string
	Data    string
	Owner   uint32
}

var ErrOTARead = errors.New("OTA record unavailable")

func (s OTAFiles) State(ctx context.Context) ([]byte, error) {
	return s.read(ctx, s.Records, "state.json")
}

func (s OTAFiles) Pointer(ctx context.Context) ([]byte, error) {
	return s.read(ctx, s.Data, "active.json")
}

func (s OTAFiles) Snapshot(ctx context.Context, generation int64, recovery bool) ([]byte, error) {
	suffix := ""
	if recovery {
		suffix = ".recovery"
	}
	return s.read(ctx, s.Data, fmt.Sprintf("%d%s.json", generation, suffix))
}

func (s OTAFiles) read(ctx context.Context, dir, name string) ([]byte, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if !filepath.IsAbs(dir) || filepath.Clean(dir) != dir || s.Records == s.Data {
		return nil, ErrOTARead
	}
	body, ok := readProtectedOTA(dir, name, s.Owner)
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if !ok {
		return nil, ErrOTARead
	}
	return body, nil
}
