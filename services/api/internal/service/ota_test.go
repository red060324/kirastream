//go:build unix

package service

import (
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/red060324/kirastream/services/api/internal/repository"
)

func otaJSON(t *testing.T, v any) []byte {
	t.Helper()
	body, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return body
}

func otaPut(t *testing.T, dir, name string, body []byte) {
	t.Helper()
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path+".tmp", body, 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(path+".tmp", path); err != nil {
		t.Fatal(err)
	}
}

func otaFixture(t *testing.T, f repository.OTAFiles, n int64, version, prefix, notes string) (otaIdentity, AppVersion) {
	t.Helper()
	id := otaIdentity{Generation: n, SHA: strings.Repeat("a", 40), Tag: prefix + version, Version: version}
	snap := otaSnapshot{notes, id.downloadURL(), 1, n, version, "0.1.0", id.SHA, id.Tag}
	body := otaJSON(t, snap)
	id.Digest = fmt.Sprintf("%x", sha256.Sum256(body))
	otaPut(t, f.Data, fmt.Sprintf("%d.json", n), body)
	otaPut(t, f.Data, fmt.Sprintf("%d.recovery.json", n), body)
	return id, AppVersion{version, "0.1.0", id.downloadURL(), notes}
}

func assertOTA(t *testing.T, s *OTAService, want AppVersion) {
	t.Helper()
	got, err := s.Current(context.Background())
	if got != want || (want == AppVersion{}) != (err == ErrOTAUnavailable) {
		t.Fatalf("Current() = %+v, %v, want %+v", got, err, want)
	}
}

func TestOTARecoveryAndFloor(t *testing.T) {
	f := repository.OTAFiles{Records: t.TempDir(), Data: t.TempDir(), Owner: uint32(os.Getuid())}
	a, old := otaFixture(t, f, 1, "1.8.0", "v", "旧说明")
	b, next := otaFixture(t, f, 2, "1.8.10", "android-v", "新说明")
	unavailable := AppVersion{}
	warm := NewOTAService(f)
	state := func(floor otaIdentity, pending *otaIdentity) {
		otaPut(t, f.Records, "state.json", otaJSON(t, otaState{floor, 1, pending}))
	}
	pointer := func(id otaIdentity) { otaPut(t, f.Data, "active.json", otaJSON(t, id)) }
	pointer(a)
	assertOTA(t, warm, unavailable) // never rebuild a missing floor from the pointer
	state(a, nil)
	assertOTA(t, warm, old)
	pointer(b)
	assertOTA(t, warm, unavailable) // unproven pointer ahead of the record
	pointer(a)
	state(a, &b)
	assertOTA(t, warm, next) // pending is the only cutover, even with the old pointer
	assertOTA(t, NewOTAService(f), next)
	pointer(b)
	state(b, nil)
	assertOTA(t, warm, next)
	pointer(a)
	assertOTA(t, NewOTAService(f), next) // valid old pointer replay after restart
	forged := b
	forged.Digest = strings.Repeat("b", 64)
	pointer(forged)
	assertOTA(t, warm, unavailable)
	pointer(b)
	otaPut(t, f.Data, "2.json", []byte("{"))
	assertOTA(t, NewOTAService(f), next)
	otaPut(t, f.Data, "2.recovery.json", []byte("damaged"))
	assertOTA(t, warm, next)
	assertOTA(t, NewOTAService(f), unavailable)
	otaPut(t, f.Records, "state.json", []byte("{}"))
	assertOTA(t, warm, unavailable)
	state(a, nil)
	pointer(a)
	assertOTA(t, warm, unavailable) // even a replayed state cannot roll a warm process back
	cold := NewOTAService(f)
	assertOTA(t, cold, old)
	state(a, &b)
	assertOTA(t, cold, unavailable) // higher intent plus two damaged copies cannot use A
	otaFixture(t, f, 2, "1.8.10", "android-v", "新说明")
	assertOTA(t, cold, next)
	bad, _ := otaFixture(t, f, 3, "1.8.9", "android-v", "低版本")
	state(b, &bad)
	assertOTA(t, NewOTAService(f), unavailable)
}

func TestOTASnapshotValidation(t *testing.T) {
	id := otaIdentity{Generation: 1, SHA: strings.Repeat("1", 40), Tag: "android-v1.8.10", Version: "1.8.10"}
	original := string(otaJSON(t, otaSnapshot{"说明", id.downloadURL(), 1, 1, id.Version, "0.1.0", id.SHA, id.Tag}))
	for _, edit := range [][2]string{
		{"说明", ""}, {"说明", "bad$"}, {"说明", strings.Repeat("文", 1201)}, {"说明", "\\ud800"},
		{"0.1.0", "9.9.9"}, {"1.8.10", "1.8.9"}, {id.downloadURL(), "https://evil.invalid/"},
		{"\"format\":1", "\"format\":1,\"format\":1"}, {"\"format\":1", "\"format\":false"},
		{"\"generation\":1", "\"generation\":2"}, {"\"sha\"", "\"other\""},
	} {
		body := []byte(strings.Replace(original, edit[0], edit[1], 1))
		id.Digest = fmt.Sprintf("%x", sha256.Sum256(body))
		if _, ok := id.verify(body); ok {
			t.Fatalf("accepted mutation of %q", edit[0])
		}
	}
	if !newerOTA("1.8.10", "1.8.9") || newerOTA("1.8.9", "1.8.10") {
		t.Fatal("version comparison")
	}
}

type delayOTA struct {
	repository.OTAFiles
	start, resume chan struct{}
	once          sync.Once
}

func (f *delayOTA) Snapshot(ctx context.Context, n int64, recovery bool) ([]byte, error) {
	body, err := f.OTAFiles.Snapshot(ctx, n, recovery)
	if n == 1 {
		f.once.Do(func() {
			close(f.start)
			select {
			case <-f.resume:
			case <-ctx.Done():
			}
		})
	}
	return body, err
}

func TestOTAConcurrentCutover(t *testing.T) {
	f := repository.OTAFiles{Records: t.TempDir(), Data: t.TempDir(), Owner: uint32(os.Getuid())}
	a, old := otaFixture(t, f, 1, "1.8.9", "android-v", "A")
	b, next := otaFixture(t, f, 2, "1.8.10", "android-v", "B")
	otaPut(t, f.Records, "state.json", otaJSON(t, otaState{a, 1, nil}))
	otaPut(t, f.Data, "active.json", otaJSON(t, a))
	delay := &delayOTA{OTAFiles: f, start: make(chan struct{}), resume: make(chan struct{})}
	s := NewOTAService(delay)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	result := make(chan AppVersion, 1)
	go func() { v, _ := s.Current(ctx); result <- v }()
	select {
	case <-delay.start:
	case <-ctx.Done():
		t.Fatal("late read not started")
	}
	otaPut(t, f.Records, "state.json", otaJSON(t, otaState{a, 1, &b}))
	assertOTA(t, s, next)
	close(delay.resume)
	if v := <-result; v != next {
		t.Fatalf("late request restored %+v", v)
	}
	assertOTA(t, s, next)

	// Exercise actual directory renames while many independent requests run.
	otaPut(t, f.Records, "state.json", otaJSON(t, otaState{a, 1, nil}))
	s = NewOTAService(f)
	assertOTA(t, s, old)
	var readers sync.WaitGroup
	for range 12 {
		readers.Add(1)
		go func() {
			defer readers.Done()
			for range 20 {
				v, err := s.Current(ctx)
				if err != nil || (v != old && v != next) {
					t.Errorf("torn result %+v %v", v, err)
					return
				}
			}
		}()
	}
	otaPut(t, f.Records, "state.json", otaJSON(t, otaState{a, 1, &b}))
	otaPut(t, f.Data, "active.json", otaJSON(t, b))
	otaPut(t, f.Records, "state.json", otaJSON(t, otaState{b, 1, nil}))
	readers.Wait()
	assertOTA(t, s, next)
}
