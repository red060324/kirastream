package transport

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	DefaultImageCacheMaxBytes = 500 * 1024 * 1024 // 500 MiB
	DefaultImageCacheTTL      = 30 * 24 * time.Hour
)

type cachedImageMeta struct {
	ContentType  string `json:"contentType"`
	ETag         string `json:"etag,omitempty"`
	CacheControl string `json:"cacheControl,omitempty"`
	CachedAtNano int64  `json:"cachedAtNano"`
	Size         int64  `json:"size"`
}

type cachedImageEntry struct {
	Data         []byte
	ContentType  string
	ETag         string
	CacheControl string
}

type cachedIndexEntry struct {
	size         int64
	cachedAtNano int64
	lastAccess   int64
}

// ImageDiskCache stores validated public Bangumi cover images on local disk with
// atomic writes, TTL expiration, an in-memory metadata index, and bounded LRU eviction.
type ImageDiskCache struct {
	dir           string
	maxBytes      int64
	ttl           time.Duration
	maxEntryBytes int64
	nowFn         func() time.Time

	mu           sync.Mutex
	entries      map[string]cachedIndexEntry
	totalBytes   int64
	accessTicker int64
}

// NewImageDiskCache creates a bounded disk cache at dir. Returns nil when dir is
// empty or maxBytes <= 0 (explicitly disabled). If dir cannot be initialized, the
// returned cache degrades gracefully on Get/Put without blocking requests.
func NewImageDiskCache(dir string, maxBytes int64, ttl time.Duration) *ImageDiskCache {
	trimmed := strings.TrimSpace(dir)
	if trimmed == "" || maxBytes <= 0 {
		return nil
	}
	if ttl <= 0 {
		ttl = DefaultImageCacheTTL
	}
	_ = os.MkdirAll(trimmed, 0o755)
	c := &ImageDiskCache{
		dir:           trimmed,
		maxBytes:      maxBytes,
		ttl:           ttl,
		maxEntryBytes: maxImageProxyBytes,
		nowFn:         time.Now,
		entries:       make(map[string]cachedIndexEntry),
	}
	c.loadIndexLocked(c.nowFn())
	return c
}

func (c *ImageDiskCache) keyHash(imgPath string) string {
	sum := sha256.Sum256([]byte(imgPath))
	return hex.EncodeToString(sum[:])
}

func (c *ImageDiskCache) entryPaths(hash string) (binPath, metaPath string) {
	return filepath.Join(c.dir, hash+".bin"), filepath.Join(c.dir, hash+".meta.json")
}

func (c *ImageDiskCache) nextAccessOrderLocked(prev int64, now time.Time) int64 {
	c.accessTicker++
	ts := now.UnixNano()
	if ts <= prev {
		ts = prev + 1
	}
	if ts <= c.accessTicker {
		ts = c.accessTicker
	} else {
		c.accessTicker = ts
	}
	return ts
}

func (c *ImageDiskCache) loadIndexLocked(now time.Time) {
	dirEntries, err := os.ReadDir(c.dir)
	if err != nil {
		return
	}

	seenBins := make(map[string]struct{})
	for _, de := range dirEntries {
		name := de.Name()
		if strings.Contains(name, ".tmp.") {
			_ = os.Remove(filepath.Join(c.dir, name))
			continue
		}
		if !strings.HasSuffix(name, ".bin") {
			continue
		}
		hash := strings.TrimSuffix(name, ".bin")
		seenBins[hash] = struct{}{}

		info, err := de.Info()
		if err != nil {
			c.removeLocked(hash)
			continue
		}

		_, metaPath := c.entryPaths(hash)
		rawMeta, mErr := os.ReadFile(metaPath)
		if mErr != nil {
			c.removeLocked(hash)
			continue
		}

		var meta cachedImageMeta
		if json.Unmarshal(rawMeta, &meta) != nil ||
			meta.Size <= 0 ||
			meta.Size != info.Size() ||
			meta.CachedAtNano <= 0 ||
			!isImageContentType(meta.ContentType) ||
			now.Sub(time.Unix(0, meta.CachedAtNano)) > c.ttl {
			c.removeLocked(hash)
			continue
		}

		lastAcc := info.ModTime().UnixNano()
		if lastAcc > c.accessTicker {
			c.accessTicker = lastAcc
		}
		c.entries[hash] = cachedIndexEntry{
			size:         meta.Size,
			cachedAtNano: meta.CachedAtNano,
			lastAccess:   lastAcc,
		}
		c.totalBytes += meta.Size
	}

	// Clean up orphaned .meta.json files that have no corresponding .bin file.
	for _, de := range dirEntries {
		name := de.Name()
		if !strings.HasSuffix(name, ".meta.json") {
			continue
		}
		hash := strings.TrimSuffix(name, ".meta.json")
		if _, ok := seenBins[hash]; !ok {
			_ = os.Remove(filepath.Join(c.dir, name))
		}
	}

	c.evictOverflowLocked(now)
}

// Get retrieves a valid, non-expired cached cover image and refreshes its LRU timestamp.
// Corrupted or expired entries are cleaned up and reported as a cache miss.
func (c *ImageDiskCache) Get(imgPath string) (*cachedImageEntry, bool) {
	if c == nil {
		return nil, false
	}
	hash := c.keyHash(imgPath)
	binPath, metaPath := c.entryPaths(hash)

	c.mu.Lock()
	defer c.mu.Unlock()

	rawMeta, err := os.ReadFile(metaPath)
	if err != nil {
		if !errors.Is(err, os.ErrNotExist) {
			c.removeLocked(hash)
		} else if _, indexed := c.entries[hash]; indexed {
			c.removeLocked(hash)
		}
		return nil, false
	}

	var meta cachedImageMeta
	if err := json.Unmarshal(rawMeta, &meta); err != nil || meta.Size <= 0 || !isImageContentType(meta.ContentType) {
		c.removeLocked(hash)
		return nil, false
	}

	now := c.nowFn()
	if meta.CachedAtNano <= 0 || now.Sub(time.Unix(0, meta.CachedAtNano)) > c.ttl {
		c.removeLocked(hash)
		return nil, false
	}

	data, err := os.ReadFile(binPath)
	if err != nil || int64(len(data)) != meta.Size {
		c.removeLocked(hash)
		return nil, false
	}

	prev, exists := c.entries[hash]
	if exists {
		c.totalBytes -= prev.size
	}
	lastAcc := c.nextAccessOrderLocked(prev.lastAccess, now)
	c.entries[hash] = cachedIndexEntry{
		size:         meta.Size,
		cachedAtNano: meta.CachedAtNano,
		lastAccess:   lastAcc,
	}
	c.totalBytes += meta.Size
	_ = os.Chtimes(metaPath, now, now)
	_ = os.Chtimes(binPath, now, now)

	return &cachedImageEntry{
		Data:         data,
		ContentType:  meta.ContentType,
		ETag:         meta.ETag,
		CacheControl: meta.CacheControl,
	}, true
}

// Put atomically writes a validated cover image and enforces maxBytes via LRU eviction.
// Errors are returned to callers for optional logging, but callers should degrade gracefully.
func (c *ImageDiskCache) Put(imgPath string, entry *cachedImageEntry) error {
	if c == nil || entry == nil {
		return nil
	}
	size := int64(len(entry.Data))
	if size <= 0 || size > c.maxEntryBytes || size > c.maxBytes || !isImageContentType(entry.ContentType) {
		return nil
	}

	hash := c.keyHash(imgPath)
	binPath, metaPath := c.entryPaths(hash)

	c.mu.Lock()
	defer c.mu.Unlock()

	if err := os.MkdirAll(c.dir, 0o755); err != nil {
		return err
	}

	now := c.nowFn()
	meta := cachedImageMeta{
		ContentType:  entry.ContentType,
		ETag:         entry.ETag,
		CacheControl: entry.CacheControl,
		CachedAtNano: now.UnixNano(),
		Size:         size,
	}
	rawMeta, err := json.Marshal(meta)
	if err != nil {
		return err
	}

	if err := atomicWriteFile(binPath, entry.Data); err != nil {
		return err
	}
	if err := atomicWriteFile(metaPath, rawMeta); err != nil {
		_ = os.Remove(binPath)
		return err
	}

	prev, exists := c.entries[hash]
	if exists {
		c.totalBytes -= prev.size
	}
	lastAcc := c.nextAccessOrderLocked(prev.lastAccess, now)
	c.entries[hash] = cachedIndexEntry{
		size:         size,
		cachedAtNano: meta.CachedAtNano,
		lastAccess:   lastAcc,
	}
	c.totalBytes += size
	_ = os.Chtimes(binPath, now, now)
	_ = os.Chtimes(metaPath, now, now)

	c.evictOverflowLocked(now)
	return nil
}

// TotalBytes returns the currently tracked cached payload bytes.
func (c *ImageDiskCache) TotalBytes() int64 {
	if c == nil {
		return 0
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.totalBytes
}

func (c *ImageDiskCache) removeLocked(hash string) {
	binPath, metaPath := c.entryPaths(hash)
	_ = os.Remove(metaPath)
	_ = os.Remove(binPath)
	if prev, ok := c.entries[hash]; ok {
		c.totalBytes -= prev.size
		if c.totalBytes < 0 {
			c.totalBytes = 0
		}
		delete(c.entries, hash)
	}
}

type diskEntryStat struct {
	hash       string
	size       int64
	lastAccess int64
}

func (c *ImageDiskCache) evictOverflowLocked(now time.Time) {
	if c.totalBytes <= c.maxBytes {
		return
	}

	// First drop expired entries tracked in memory.
	for hash, item := range c.entries {
		if item.cachedAtNano <= 0 || now.Sub(time.Unix(0, item.cachedAtNano)) > c.ttl {
			c.removeLocked(hash)
		}
	}
	if c.totalBytes <= c.maxBytes {
		return
	}

	items := make([]diskEntryStat, 0, len(c.entries))
	for hash, item := range c.entries {
		items = append(items, diskEntryStat{
			hash:       hash,
			size:       item.size,
			lastAccess: item.lastAccess,
		})
	}

	sort.Slice(items, func(i, j int) bool {
		if items[i].lastAccess == items[j].lastAccess {
			return items[i].hash < items[j].hash
		}
		return items[i].lastAccess < items[j].lastAccess
	})

	for _, it := range items {
		if c.totalBytes <= c.maxBytes {
			break
		}
		c.removeLocked(it.hash)
	}
}

func atomicWriteFile(targetPath string, data []byte) error {
	suffix := randomHexSuffix()
	tmpPath := targetPath + ".tmp." + suffix
	f, err := os.OpenFile(tmpPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
	if err != nil {
		return err
	}
	if _, err := f.Write(data); err != nil {
		_ = f.Close()
		_ = os.Remove(tmpPath)
		return err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(tmpPath)
		return err
	}
	if err := os.Rename(tmpPath, targetPath); err != nil {
		_ = os.Remove(tmpPath)
		return err
	}
	return nil
}

func randomHexSuffix() string {
	var b [6]byte
	if _, err := rand.Read(b[:]); err == nil {
		return hex.EncodeToString(b[:])
	}
	return "fallback"
}

func isImageContentType(ct string) bool {
	trimmed := strings.TrimSpace(strings.ToLower(ct))
	if idx := strings.IndexByte(trimmed, ';'); idx >= 0 {
		trimmed = strings.TrimSpace(trimmed[:idx])
	}
	return strings.HasPrefix(trimmed, "image/")
}
