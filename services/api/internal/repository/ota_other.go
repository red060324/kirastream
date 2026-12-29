//go:build !unix

package repository

// Host snapshots require POSIX ownership and no-follow file opens. The
// environment-backed endpoint remains available on other platforms.
func readProtectedOTA(string, string, uint32) ([]byte, bool) {
	return nil, false
}
