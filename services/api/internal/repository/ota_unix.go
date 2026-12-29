//go:build unix

package repository

import (
	"io"
	"os"
	"path/filepath"
	"syscall"
)

func trustedOTAFile(info os.FileInfo, owner uint32, dir bool) bool {
	stat, ok := info.Sys().(*syscall.Stat_t)
	if !ok || stat.Uid != owner || info.Mode().Perm()&0022 != 0 {
		return false
	}
	if dir {
		return info.IsDir()
	}
	// A descriptor opened immediately before an atomic rename may already
	// have lost its last name. It still refers to a complete trusted record.
	return info.Mode().IsRegular() && stat.Nlink <= 1 && info.Size() > 0 && info.Size() <= MaxOTABytes
}

func readProtectedOTA(dir, name string, owner uint32) ([]byte, bool) {
	parent, err := os.Lstat(dir)
	if err != nil || !trustedOTAFile(parent, owner, true) {
		return nil, false
	}
	path := filepath.Join(dir, name)
	before, err := os.Lstat(path)
	if err != nil || !trustedOTAFile(before, owner, false) {
		return nil, false
	}
	// Re-check the descriptor. A FIFO switched in after Lstat must not hang a request.
	f, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, false
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || !trustedOTAFile(info, owner, false) {
		return nil, false
	}
	body, err := io.ReadAll(io.LimitReader(f, MaxOTABytes+1))
	return body, err == nil && len(body) == int(info.Size()) && len(body) <= MaxOTABytes
}
