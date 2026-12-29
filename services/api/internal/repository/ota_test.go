//go:build unix

package repository

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
)

func TestOTAFiles(t *testing.T) {
	files := OTAFiles{Records: t.TempDir(), Data: t.TempDir(), Owner: uint32(os.Getuid())}
	ctx := context.Background()
	file := filepath.Join(files.Records, "state.json")
	if err := os.WriteFile(file, []byte("ok"), 0600); err != nil {
		t.Fatal(err)
	}
	if got, err := files.State(ctx); err != nil || string(got) != "ok" {
		t.Fatal(got, err)
	}
	bad := files
	bad.Owner++
	if _, err := bad.State(ctx); !errors.Is(err, ErrOTARead) {
		t.Fatal(err)
	}
	cancelled, cancel := context.WithCancel(ctx)
	cancel()
	if _, err := files.State(cancelled); !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	for _, name := range []string{"missing", "empty", "oversize", "symlink", "hardlink", "fifo", "directory", "writable", "bad-root"} {
		t.Run(name, func(t *testing.T) {
			check := files
			check.Data = t.TempDir()
			path := filepath.Join(check.Data, "active.json")
			var err error
			switch name {
			case "empty":
				err = os.WriteFile(path, nil, 0600)
			case "oversize":
				err = os.WriteFile(path, []byte(strings.Repeat("a", MaxOTABytes+1)), 0600)
			case "symlink":
				err = os.Symlink(file, path)
			case "hardlink":
				err = os.Link(file, path)
			case "fifo":
				err = syscall.Mkfifo(path, 0600)
			case "directory":
				err = os.Mkdir(path, 0700)
			case "writable":
				err = os.WriteFile(path, []byte("ok"), 0600)
				if err == nil {
					err = os.Chmod(path, 0660)
				}
			case "bad-root":
				err = os.WriteFile(path, []byte("ok"), 0600)
				if err == nil {
					err = os.Chmod(check.Data, 0777)
				}
			}
			if err != nil {
				t.Fatal(err)
			}
			if _, err := check.Pointer(ctx); !errors.Is(err, ErrOTARead) || strings.Contains(err.Error(), check.Data) {
				t.Fatalf("unsafe file returned %v", err)
			}
		})
	}
}
