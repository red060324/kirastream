# Verified KiraStream Multi-Platform Footguns

Production-verified traps mined from KiraStream's real codebase and dependency bytecode. Check every relevant item before designing or implementing changes.

## 1. KMP Packaging, R8 Release & Module Extraction
- **Module-scoped `consumer-rules.pro` gap**: `:core-anime/consumer-rules.pro` and `:app/proguard-rules.pro` only keep `io.github.red060324.kirastream.data.**`. Every KMP module (`:core-common`, `:core-music`, or future `:core-*`) containing `@Serializable` classes or enums **must** ship its own `consumer-rules.pro` protecting its package's `$$serializer`, `Companion`, `serializer(...)`, and enums.
- **Preserve original package when moving `KtorApiSupport.kt`**: `KtorApiSupport.kt` resides in `io.github.red060324.kirastream.data.remote` (not `core`). Keep its package intact and promote its 3 helpers to `public` to avoid import churn across API clients.
- **Global settings trapped in `:core-anime`**: Legacy `DeviceSettingsStore` mixes app-global preferences (`profileId`, `apiBaseUrl`, theme, `onboardingCompleted`) with anime preferences across 25 persisted `SharedPreferences` keys (`KEY_*`). When splitting `AppPreferences` into `:core-common`, keep reading/writing the **exact same `SharedPreferences` file and key names** for 100% zero-loss upgrade compatibility.
- **Explicit Ktor engine passing**: Always pass the engine explicitly (`HttpClient(OkHttp)` / `HttpClient(Darwin)`) rather than relying on `ServiceLoader` (which R8 can strip).
- **Release DEX URL gate**: `.agents/scripts/release.py` scans Release APK `classes*.dex` for the injected `BuildConfig.API_BASE_URL`. Keep `BuildConfig` inside `:app` and inject `defaultApiBaseUrl` into `:core-*`.

## 2. Ktor 3.1.0 & Networking
- **OkHttp WS HTTP 404 & ping traps**: `ktor-client-okhttp` 3.1.0 drops the HTTP `Response` on WS 404 (throwing `ProtocolException`) and ignores the `WebSockets` plugin's `pingIntervalMillis`. Always configure engine-level `pingInterval(...)` in `jvmCommonMain` and normalize 404 via `isWebSocketHandshakeNotFound`.
- **Restricted headers & dual timeout**: Never send `Connection: keep-alive` in Ktor (`UnsafeHeaderException`). Slow scraping requests must set **both** `requestTimeoutMillis` and `socketTimeoutMillis`.
- **Cancellation safety**: Every Repository catch block must rethrow `kotlinx.coroutines.CancellationException` before error normalization.

## 3. Room 2.7.0 + KSP + Legacy Data Preservation
- **Kotlin 2.1.0 compatibility**: Pair **Room `2.7.0+`** with **KSP `2.1.0-1.0.29`** (avoid Room `2.6.1` metadata mismatches under Kotlin 2.1.0).
- **Legacy store preservation**: Keep `filesDir/kirastream_library_v1.json` (`LocalLibraryStore`), `filesDir/installed-rules.db` (`KazumiRuleStore`), and `SharedPreferences` 25 keys untouched; store new-domain tables in `kira_local.db`.

## 4. Media3 1.5.1 Offline Downloads & Caching (`targetSdk = 35`)
- **Android 15 FGS `dataSync` crash**: Bytecode confirms `DownloadService$ForegroundNotificationUpdater` hardcodes `FOREGROUND_SERVICE_TYPE_DATA_SYNC`. Declare `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, and `android:foregroundServiceType="dataSync"`, and handle Android 15's 6-hour `dataSync` timeout and `ForegroundServiceStartNotAllowedException`.
- **`DefaultDownloaderFactory` reflection & static header trap**: Do not use `DefaultDownloaderFactory` when downloads need per-item `Referer`/`User-Agent`/`Cookie`. Build a custom `DownloaderFactory` that decodes headers from `DownloadRequest.data`, wraps `OkHttpDataSource.Factory` in `DefaultDataSource.Factory` (required to read `file:///` local manifests), and directly constructs `HlsDownloader` / `ProgressiveDownloader` (zero reflection).
- **Persist local `.m3u8` manifests before enqueueing**: `M3u8LocalRewriter` writes to `cacheDir/kira_sniffed_playlists/` with a 6-hour auto-eviction TTL. Always copy local `file:///` playlists into persistent `filesDir/offline/<domain>/manifests/` before enqueueing a `DownloadRequest`.
- **Single `StandaloneDatabaseProvider` & single `SimpleCache` lock**: `StandaloneDatabaseProvider` always opens `exoplayer_internal.db` — share **one** singleton instance across online `SimpleCache`, offline `SimpleCache`, and `DefaultDownloadIndex`. Never open two `SimpleCache` instances on the same directory; implement public `CacheEvictor` (`DynamicLruCacheEvictor`) for live quota changes.
- **Offline playback bypasses online shortcuts**: Offline MP4/HLS playback must read from the offline `SimpleCache` (`upstreamDataSourceFactory = null`), bypassing `ParallelRangeDataSource`, disabling `HlsParallelPrefetcher`, and disabling online `autoFallbackStep` retries.

## 5. Coil 3 Multi-Domain Cover Caching
- **Prevent N× heap OOM**: When isolating cover disk caches per registered domain (`cacheDir/meta_cover/<domain>/covers`), all domain `ImageLoader`s **must share one `MemoryCache` instance** (keeping total bitmap heap capped at 25%).

## 6. Go Backend & Upstream API Quirks
- **Bangumi `rank` dual location**: `/v0/search/subjects` places `rank` at the **top level**, while `/v0/subjects/{id}` exposes `rating.rank` — decode both and take the first positive value; also add `rank: Int = 0` to `CatalogTtlCache.CachedAnime` so cached hits don't drop rankings.
- **Provider chain order**: Default `KIRASTREAM_CATALOG_ORDER = "bangumi_dataset,bangumi,anilist"` puts `BangumiDatasetProvider` before `BangumiClient`; route `relations`, `characters`, and `tag` searches via `MultiCatalogProvider` optional capability interfaces, prioritize `BangumiClient` for detail (fallback to dataset), and never inject default `tag=["日本"]` or `rank` bounds into general tag searches.
- **Explicit Redis TTL**: Every new Redis key must declare a named non-zero `time.Duration` TTL.

## 7. iOS & Web Forward-Compatibility Guards
- **iOS**: Never expose `okio.Path`, unchecked exceptions, `Locale.ROOT`, or JVM `String.format` in `commonMain`; keep `HtmlXpathEngine` explicitly throwing `UnsupportedOperationException` on iOS until native XPath lands.
- **Web**: Browser CORS restricts cross-origin scraping and arbitrary JS source scripts; never hardcode `if (isWeb)` inside core modules — simply omit unsupported Adapters/Providers at shell assembly time (`null` / empty list).
