package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.core.randomUuid
import io.github.red060324.kirastream.data.rule.RuleSnapshot
import io.github.red060324.kirastream.data.rule.RuleSnapshotStorage
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.Playlist
import io.github.red060324.kirastream.music.domain.PlaylistKind
import io.github.red060324.kirastream.music.domain.PlaylistMutationResult
import io.github.red060324.kirastream.music.domain.PlaylistPolicy
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPlaylistStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.sqlite.SQLiteConfig
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Unified single-file SQLite database (`kira_local.db`) powered by pure-Java `org.xerial:sqlite-jdbc`.
 *
 * Guarantees:
 * - Zero `installed-rules.db` secondary database (all 5 tables live in `kira_local.db`).
 * - `org.sqlite.tmpdir` pointed to `<cacheRoot>/sqlite-native` before native extraction.
 * - Every connection opened via [SQLiteConfig] enforcing `PRAGMA foreign_keys=ON`,
 *   `PRAGMA busy_timeout=5000`, `PRAGMA journal_mode=WAL`, and explicit `PRAGMA user_version = 1`.
 * - Single [ReentrantLock] serializes all reads/writes; write transactions use `BEGIN IMMEDIATE`.
 * - All suspend DAO operations execute on [Dispatchers.IO]; synchronous [RuleSnapshotStorage]
 *   reuses the same lock directly without ever invoking external locks while holding it.
 * - Monotonic [MutableStateFlow]<Long> invalidation bus prevents dropped table-change notifications.
 * - [close] executes `PRAGMA wal_checkpoint(TRUNCATE)` before closing JDBC connection.
 */
class DesktopLocalDatabase(
    val dbFile: Path,
    val sqliteTmpDir: Path,
) : AutoCloseable {
    private val dbLock = ReentrantLock()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var closed = false
    private val connection: Connection

    private val offlineVersion = MutableStateFlow(0L)
    private val playlistVersion = MutableStateFlow(0L)
    private val scriptVersion = MutableStateFlow(0L)

    init {
        Files.createDirectories(sqliteTmpDir.toAbsolutePath().normalize())
        dbFile.toAbsolutePath().normalize().parent?.let { Files.createDirectories(it) }
        System.setProperty("org.sqlite.tmpdir", sqliteTmpDir.toAbsolutePath().normalize().toString())

        val config = SQLiteConfig().apply {
            enforceForeignKeys(true)
            setBusyTimeout(BUSY_TIMEOUT_MS)
            setJournalMode(SQLiteConfig.JournalMode.WAL)
            setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
        }
        val jdbcUrl = "jdbc:sqlite:${dbFile.toAbsolutePath().normalize()}"
        connection = DriverManager.getConnection(jdbcUrl, config.toProperties())
        connection.autoCommit = true

        dbLock.withLock {
            initializeSchemaLocked()
        }
    }

    val offlineDownloadStore: OfflineDownloadStore = DesktopOfflineDownloadStore()
    val musicPlaylistStore: MusicPlaylistStore = DesktopMusicPlaylistStore()
    val lxScriptStore: LxScriptStore = DesktopLxScriptStore()
    val ruleSnapshotStorage: RuleSnapshotStorage = DesktopRuleSnapshotStorage()

    fun currentUserVersion(): Int = withDbLock {
        querySingleIntLocked("PRAGMA user_version")
    }

    fun isForeignKeysEnabled(): Boolean = withDbLock {
        querySingleIntLocked("PRAGMA foreign_keys") == 1
    }

    fun isClosed(): Boolean = dbLock.withLock { closed }

    override fun close() {
        dbLock.withLock {
            if (closed) return
            closed = true
            runCatching {
                connection.createStatement().use { st ->
                    st.execute("PRAGMA wal_checkpoint(TRUNCATE)")
                }
            }
            runCatching { connection.close() }
        }
    }

    private fun <T> withDbLock(block: (Connection) -> T): T = dbLock.withLock {
        check(!closed) { "DesktopLocalDatabase is closed" }
        block(connection)
    }

    private fun <T> withWriteTransactionLocked(conn: Connection, block: (Connection) -> T): T {
        conn.createStatement().use { it.execute("BEGIN IMMEDIATE") }
        return try {
            val result = block(conn)
            conn.createStatement().use { it.execute("COMMIT") }
            result
        } catch (t: Throwable) {
            runCatching { conn.createStatement().use { it.execute("ROLLBACK") } }
            throw t
        }
    }

    private fun querySingleIntLocked(sql: String): Int {
        connection.createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }

    private fun initializeSchemaLocked() {
        // Reinforce connection-level PRAGMAs on open
        connection.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
            st.execute("PRAGMA busy_timeout=$BUSY_TIMEOUT_MS")
            st.execute("PRAGMA journal_mode=WAL")
        }
        val version = querySingleIntLocked("PRAGMA user_version")
        if (version < CURRENT_SCHEMA_VERSION) {
            withWriteTransactionLocked(connection) { conn ->
                conn.createStatement().use { st ->
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS offline_downloads (
                            id TEXT NOT NULL PRIMARY KEY,
                            domainId TEXT NOT NULL,
                            groupId TEXT NOT NULL,
                            groupTitle TEXT NOT NULL,
                            itemKey TEXT NOT NULL,
                            title TEXT NOT NULL,
                            subtitle TEXT NOT NULL,
                            coverUrl TEXT NOT NULL,
                            state TEXT NOT NULL,
                            downloadedBytes INTEGER NOT NULL,
                            totalBytes INTEGER NOT NULL,
                            localRef TEXT NOT NULL,
                            errorReason TEXT,
                            updatedAtEpochMs INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    st.execute(
                        "CREATE INDEX IF NOT EXISTS index_offline_downloads_domainId_state ON offline_downloads (domainId, state)",
                    )
                    st.execute(
                        "CREATE INDEX IF NOT EXISTS index_offline_downloads_domainId_groupId ON offline_downloads (domainId, groupId)",
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS music_playlists (
                            id TEXT NOT NULL PRIMARY KEY,
                            name TEXT NOT NULL,
                            kind TEXT NOT NULL,
                            coverUrl TEXT NOT NULL,
                            sourceCode TEXT,
                            externalPlaylistId TEXT,
                            externalUrl TEXT,
                            lastSyncedAtEpochMs INTEGER,
                            createdAtEpochMs INTEGER NOT NULL,
                            updatedAtEpochMs INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS music_playlist_tracks (
                            playlistId TEXT NOT NULL,
                            trackKey TEXT NOT NULL,
                            position INTEGER NOT NULL,
                            providerId TEXT NOT NULL,
                            sourceCode TEXT NOT NULL,
                            trackId TEXT NOT NULL,
                            title TEXT NOT NULL,
                            artist TEXT NOT NULL,
                            album TEXT NOT NULL,
                            coverUrl TEXT NOT NULL,
                            durationMs INTEGER NOT NULL,
                            extraJson TEXT NOT NULL,
                            addedAtEpochMs INTEGER NOT NULL,
                            PRIMARY KEY (playlistId, trackKey),
                            FOREIGN KEY (playlistId) REFERENCES music_playlists(id) ON UPDATE NO ACTION ON DELETE CASCADE
                        )
                        """.trimIndent(),
                    )
                    st.execute(
                        "CREATE INDEX IF NOT EXISTS index_music_playlist_tracks_playlistId_position ON music_playlist_tracks (playlistId, position)",
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS music_lx_scripts (
                            id TEXT NOT NULL PRIMARY KEY,
                            name TEXT NOT NULL,
                            description TEXT NOT NULL,
                            version TEXT NOT NULL,
                            author TEXT NOT NULL,
                            homepage TEXT NOT NULL,
                            rawScript TEXT NOT NULL,
                            supportedSourcesJson TEXT NOT NULL,
                            isActive INTEGER NOT NULL,
                            updatedAtEpochMs INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS kazumi_rule_snapshot (
                            id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
                            snapshot_json TEXT NOT NULL,
                            updated_at_ms INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    seedSystemFavoritesLocked(conn)
                    st.execute("PRAGMA user_version = $CURRENT_SCHEMA_VERSION")
                }
            }
        } else {
            withWriteTransactionLocked(connection) { conn ->
                seedSystemFavoritesLocked(conn)
            }
        }
    }

    private fun seedSystemFavoritesLocked(conn: Connection) {
        val now = currentTimeMillis()
        conn.prepareStatement(
            """
            INSERT OR IGNORE INTO music_playlists
            (id, name, kind, coverUrl, sourceCode, externalPlaylistId, externalUrl, lastSyncedAtEpochMs, createdAtEpochMs, updatedAtEpochMs)
            VALUES (?, ?, ?, '', NULL, NULL, NULL, NULL, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, PlaylistPolicy.SYSTEM_FAVORITES_ID)
            ps.setString(2, PlaylistPolicy.SYSTEM_FAVORITES_NAME)
            ps.setString(3, PlaylistKind.FAVORITES.name)
            ps.setLong(4, now)
            ps.setLong(5, now)
            ps.executeUpdate()
        }
    }

    private fun bump(flow: MutableStateFlow<Long>) {
        flow.value = flow.value + 1L
    }

    // =========================================================================
    // OfflineDownloadStore
    // =========================================================================

    private inner class DesktopOfflineDownloadStore : OfflineDownloadStore {
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
            offlineVersion.map {
                withContext(Dispatchers.IO) {
                    withDbLock { conn ->
                        val sql = if (domainId == null) {
                            "SELECT * FROM offline_downloads ORDER BY updatedAtEpochMs DESC"
                        } else {
                            "SELECT * FROM offline_downloads WHERE domainId = ? ORDER BY updatedAtEpochMs DESC"
                        }
                        conn.prepareStatement(sql).use { ps ->
                            if (domainId != null) ps.setString(1, domainId.value)
                            ps.executeQuery().use { rs -> readOfflineItems(rs) }
                        }
                    }
                }
            }

        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
            offlineVersion.map {
                withContext(Dispatchers.IO) {
                    withDbLock { conn ->
                        conn.prepareStatement(
                            "SELECT * FROM offline_downloads WHERE domainId = ? AND groupId = ? ORDER BY itemKey ASC",
                        ).use { ps ->
                            ps.setString(1, domainId.value)
                            ps.setString(2, groupId)
                            ps.executeQuery().use { rs -> readOfflineItems(rs) }
                        }
                    }
                }
            }

        override suspend fun findById(id: String): OfflineDownloadItem? = withContext(Dispatchers.IO) {
            withDbLock { conn ->
                conn.prepareStatement("SELECT * FROM offline_downloads WHERE id = ? LIMIT 1").use { ps ->
                    ps.setString(1, id)
                    ps.executeQuery().use { rs -> readOfflineItems(rs).firstOrNull() }
                }
            }
        }

        override suspend fun findByItemKey(
            domainId: DomainId,
            groupId: String,
            itemKey: String,
        ): OfflineDownloadItem? = withContext(Dispatchers.IO) {
            withDbLock { conn ->
                conn.prepareStatement(
                    "SELECT * FROM offline_downloads WHERE domainId = ? AND groupId = ? AND itemKey = ? LIMIT 1",
                ).use { ps ->
                    ps.setString(1, domainId.value)
                    ps.setString(2, groupId)
                    ps.setString(3, itemKey)
                    ps.executeQuery().use { rs -> readOfflineItems(rs).firstOrNull() }
                }
            }
        }

        override suspend fun upsert(item: OfflineDownloadItem) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    withWriteTransactionLocked(conn) { tx ->
                        tx.prepareStatement(
                            """
                            INSERT INTO offline_downloads
                            (id, domainId, groupId, groupTitle, itemKey, title, subtitle, coverUrl, state, downloadedBytes, totalBytes, localRef, errorReason, updatedAtEpochMs)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(id) DO UPDATE SET
                                domainId = excluded.domainId,
                                groupId = excluded.groupId,
                                groupTitle = excluded.groupTitle,
                                itemKey = excluded.itemKey,
                                title = excluded.title,
                                subtitle = excluded.subtitle,
                                coverUrl = excluded.coverUrl,
                                state = excluded.state,
                                downloadedBytes = excluded.downloadedBytes,
                                totalBytes = excluded.totalBytes,
                                localRef = excluded.localRef,
                                errorReason = excluded.errorReason,
                                updatedAtEpochMs = excluded.updatedAtEpochMs
                            """.trimIndent(),
                        ).use { ps ->
                            ps.setString(1, item.id)
                            ps.setString(2, item.domainId.value)
                            ps.setString(3, item.groupId)
                            ps.setString(4, item.groupTitle)
                            ps.setString(5, item.itemKey)
                            ps.setString(6, item.title)
                            ps.setString(7, item.subtitle)
                            ps.setString(8, item.coverUrl)
                            ps.setString(9, item.state.name)
                            ps.setLong(10, item.downloadedBytes)
                            ps.setLong(11, item.totalBytes)
                            ps.setString(12, item.localRef)
                            if (item.errorReason == null) ps.setNull(13, Types.VARCHAR) else ps.setString(13, item.errorReason)
                            ps.setLong(14, item.updatedAtEpochMs)
                            ps.executeUpdate()
                        }
                    }
                    bump(offlineVersion)
                }
            }
        }

        override suspend fun deleteById(id: String) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    withWriteTransactionLocked(conn) { tx ->
                        tx.prepareStatement("DELETE FROM offline_downloads WHERE id = ?").use { ps ->
                            ps.setString(1, id)
                            ps.executeUpdate()
                        }
                    }
                    bump(offlineVersion)
                }
            }
        }

        private fun readOfflineItems(rs: ResultSet): List<OfflineDownloadItem> {
            val out = mutableListOf<OfflineDownloadItem>()
            while (rs.next()) {
                out += OfflineDownloadItem(
                    id = rs.getString("id"),
                    domainId = DomainId(rs.getString("domainId")),
                    groupId = rs.getString("groupId"),
                    groupTitle = rs.getString("groupTitle"),
                    itemKey = rs.getString("itemKey"),
                    title = rs.getString("title"),
                    subtitle = rs.getString("subtitle"),
                    coverUrl = rs.getString("coverUrl"),
                    state = runCatching { DownloadState.valueOf(rs.getString("state")) }.getOrDefault(DownloadState.FAILED),
                    downloadedBytes = rs.getLong("downloadedBytes"),
                    totalBytes = rs.getLong("totalBytes"),
                    localRef = rs.getString("localRef"),
                    errorReason = rs.getString("errorReason"),
                    updatedAtEpochMs = rs.getLong("updatedAtEpochMs"),
                )
            }
            return out
        }
    }

    // =========================================================================
    // MusicPlaylistStore (strictly enforces PlaylistPolicy + CASCADE FK)
    // =========================================================================

    private inner class DesktopMusicPlaylistStore : MusicPlaylistStore {
        override fun observePlaylists(): Flow<List<Playlist>> = playlistVersion.map {
            withContext(Dispatchers.IO) { withDbLock { loadAllPlaylistsLocked(it) } }
        }

        override fun observePlaylist(playlistId: String): Flow<Playlist?> = playlistVersion.map {
            withContext(Dispatchers.IO) { withDbLock { loadPlaylistLocked(it, playlistId) } }
        }

        override suspend fun ensureSystemFavorites() {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    withWriteTransactionLocked(conn) { seedSystemFavoritesLocked(it) }
                    bump(playlistVersion)
                }
            }
        }

        override suspend fun getPlaylist(playlistId: String): Playlist? = withContext(Dispatchers.IO) {
            withDbLock { loadPlaylistLocked(it, playlistId) }
        }

        override suspend fun createCustomPlaylist(name: String, coverUrl: String): Playlist {
            val cleanName = name.trim()
            require(cleanName.isNotEmpty()) { "歌单名称不能为空" }
            return withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    val now = currentTimeMillis()
                    val playlist = Playlist(
                        id = "pl_${randomUuid()}",
                        name = cleanName,
                        kind = PlaylistKind.CUSTOM,
                        coverUrl = coverUrl,
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now,
                    )
                    withWriteTransactionLocked(conn) { tx ->
                        insertOrReplacePlaylistLocked(tx, playlist)
                    }
                    bump(playlistVersion)
                    playlist
                }
            }
        }

        override suspend fun renameCustomPlaylist(playlistId: String, newName: String) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    val existing = loadPlaylistLocked(conn, playlistId)
                        ?: throw IllegalArgumentException("歌单不存在: $playlistId")
                    requireAllowed(PlaylistPolicy.canRename(existing, newName))
                    val now = currentTimeMillis()
                    withWriteTransactionLocked(conn) { tx ->
                        tx.prepareStatement("UPDATE music_playlists SET name = ?, updatedAtEpochMs = ? WHERE id = ?").use { ps ->
                            ps.setString(1, newName.trim())
                            ps.setLong(2, now)
                            ps.setString(3, playlistId)
                            ps.executeUpdate()
                        }
                    }
                    bump(playlistVersion)
                }
            }
        }

        override suspend fun deletePlaylist(playlistId: String) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    val existing = loadPlaylistLocked(conn, playlistId) ?: return@withDbLock
                    requireAllowed(PlaylistPolicy.canDelete(existing))
                    withWriteTransactionLocked(conn) { tx ->
                        tx.prepareStatement("DELETE FROM music_playlists WHERE id = ?").use { ps ->
                            ps.setString(1, playlistId)
                            ps.executeUpdate()
                        }
                    }
                    bump(playlistVersion)
                }
            }
        }

        override suspend fun addTrack(playlistId: String, track: AudioTrack) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    val existing = loadPlaylistLocked(conn, playlistId)
                        ?: throw IllegalArgumentException("歌单不存在: $playlistId")
                    requireAllowed(PlaylistPolicy.canAddTrack(existing))
                    val now = currentTimeMillis()
                    withWriteTransactionLocked(conn) { tx ->
                        val nextPos = nextTrackPositionLocked(tx, playlistId)
                        upsertTrackLocked(tx, playlistId, track, nextPos, now)
                        touchPlaylistLocked(tx, playlistId, now)
                    }
                    bump(playlistVersion)
                }
            }
        }

        override suspend fun removeTrack(playlistId: String, trackKey: AudioTrackKey) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    val existing = loadPlaylistLocked(conn, playlistId)
                        ?: throw IllegalArgumentException("歌单不存在: $playlistId")
                    requireAllowed(PlaylistPolicy.canRemoveTrack(existing))
                    val now = currentTimeMillis()
                    withWriteTransactionLocked(conn) { tx ->
                        tx.prepareStatement("DELETE FROM music_playlist_tracks WHERE playlistId = ? AND trackKey = ?").use { ps ->
                            ps.setString(1, playlistId)
                            ps.setString(2, trackKey.serialized)
                            ps.executeUpdate()
                        }
                        touchPlaylistLocked(tx, playlistId, now)
                    }
                    bump(playlistVersion)
                }
            }
        }

        override suspend fun isFavorite(trackKey: AudioTrackKey): Boolean = withContext(Dispatchers.IO) {
            withDbLock { conn ->
                conn.prepareStatement(
                    "SELECT 1 FROM music_playlist_tracks WHERE playlistId = ? AND trackKey = ? LIMIT 1",
                ).use { ps ->
                    ps.setString(1, PlaylistPolicy.SYSTEM_FAVORITES_ID)
                    ps.setString(2, trackKey.serialized)
                    ps.executeQuery().use { it.next() }
                }
            }
        }

        override fun observeFavoriteTrackKeys(): Flow<Set<String>> = playlistVersion.map {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    conn.prepareStatement(
                        "SELECT trackKey FROM music_playlist_tracks WHERE playlistId = ?",
                    ).use { ps ->
                        ps.setString(1, PlaylistPolicy.SYSTEM_FAVORITES_ID)
                        ps.executeQuery().use { rs ->
                            val keys = linkedSetOf<String>()
                            while (rs.next()) keys += rs.getString(1)
                            keys
                        }
                    }
                }
            }
        }

        override suspend fun toggleFavorite(track: AudioTrack): Boolean = withContext(Dispatchers.IO) {
            withDbLock { conn ->
                val now = currentTimeMillis()
                val added = withWriteTransactionLocked(conn) { tx ->
                    seedSystemFavoritesLocked(tx)
                    val exists = tx.prepareStatement(
                        "SELECT 1 FROM music_playlist_tracks WHERE playlistId = ? AND trackKey = ? LIMIT 1",
                    ).use { ps ->
                        ps.setString(1, PlaylistPolicy.SYSTEM_FAVORITES_ID)
                        ps.setString(2, track.key.serialized)
                        ps.executeQuery().use { it.next() }
                    }
                    if (exists) {
                        tx.prepareStatement(
                            "DELETE FROM music_playlist_tracks WHERE playlistId = ? AND trackKey = ?",
                        ).use { ps ->
                            ps.setString(1, PlaylistPolicy.SYSTEM_FAVORITES_ID)
                            ps.setString(2, track.key.serialized)
                            ps.executeUpdate()
                        }
                        touchPlaylistLocked(tx, PlaylistPolicy.SYSTEM_FAVORITES_ID, now)
                        false
                    } else {
                        val pos = nextTrackPositionLocked(tx, PlaylistPolicy.SYSTEM_FAVORITES_ID)
                        upsertTrackLocked(tx, PlaylistPolicy.SYSTEM_FAVORITES_ID, track, pos, now)
                        touchPlaylistLocked(tx, PlaylistPolicy.SYSTEM_FAVORITES_ID, now)
                        true
                    }
                }
                bump(playlistVersion)
                added
            }
        }

        override suspend fun importOrRefreshReadOnly(
            sourceCode: String,
            externalPlaylistId: String,
            externalUrl: String,
            name: String,
            coverUrl: String,
            tracks: List<AudioTrack>,
            syncedAtEpochMs: Long,
        ): Playlist = withContext(Dispatchers.IO) {
            require(tracks.isNotEmpty()) { "空歌单不能替换本地快照" }
            withDbLock { conn ->
                val id = "imported:${sourceCode.trim().lowercase()}:${externalPlaylistId.trim()}"
                val existing = loadPlaylistLocked(conn, id)
                val playlist = Playlist(
                    id = id,
                    name = name.trim().ifEmpty { "导入歌单" },
                    kind = PlaylistKind.IMPORTED_READONLY,
                    coverUrl = coverUrl,
                    sourceCode = sourceCode.trim().lowercase(),
                    externalPlaylistId = externalPlaylistId.trim(),
                    externalUrl = externalUrl,
                    lastSyncedAtEpochMs = syncedAtEpochMs,
                    createdAtEpochMs = existing?.createdAtEpochMs ?: syncedAtEpochMs,
                    updatedAtEpochMs = syncedAtEpochMs,
                    tracks = tracks,
                )
                withWriteTransactionLocked(conn) { tx ->
                    insertOrReplacePlaylistLocked(tx, playlist)
                    replacePlaylistTracksLocked(tx, id, tracks, syncedAtEpochMs)
                }
                bump(playlistVersion)
                playlist
            }
        }

        override suspend fun refreshImportedPlaylist(
            playlistId: String,
            name: String,
            coverUrl: String,
            tracks: List<AudioTrack>,
            syncedAtEpochMs: Long,
        ): Playlist = withContext(Dispatchers.IO) {
            require(tracks.isNotEmpty()) { "空歌单不能替换本地快照" }
            withDbLock { conn ->
                val existing = loadPlaylistLocked(conn, playlistId)
                    ?: throw IllegalArgumentException("歌单不存在: $playlistId")
                requireAllowed(PlaylistPolicy.canRefresh(existing))
                val updated = existing.copy(
                    name = name.trim().ifEmpty { existing.name },
                    coverUrl = coverUrl.ifBlank { existing.coverUrl },
                    lastSyncedAtEpochMs = syncedAtEpochMs,
                    updatedAtEpochMs = syncedAtEpochMs,
                    tracks = tracks,
                )
                withWriteTransactionLocked(conn) { tx ->
                    insertOrReplacePlaylistLocked(tx, updated)
                    replacePlaylistTracksLocked(tx, playlistId, tracks, syncedAtEpochMs)
                }
                bump(playlistVersion)
                updated
            }
        }

        override suspend fun forkImportedAsCustom(playlistId: String, customName: String?): Playlist =
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    val source = loadPlaylistLocked(conn, playlistId)
                        ?: throw IllegalArgumentException("歌单不存在: $playlistId")
                    requireAllowed(PlaylistPolicy.canForkAsCustom(source))
                    val now = currentTimeMillis()
                    val forked = PlaylistPolicy.createForkedPlaylist(
                        source = source,
                        newId = "pl_${randomUuid()}",
                        nowEpochMs = now,
                        customName = customName,
                    )
                    withWriteTransactionLocked(conn) { tx ->
                        insertOrReplacePlaylistLocked(tx, forked)
                        replacePlaylistTracksLocked(tx, forked.id, forked.tracks, now)
                    }
                    bump(playlistVersion)
                    forked
                }
            }

        private fun requireAllowed(result: PlaylistMutationResult) {
            when (result) {
                PlaylistMutationResult.Allowed -> Unit
                is PlaylistMutationResult.ReadOnlyDenied -> throw IllegalStateException(result.reason)
                is PlaylistMutationResult.SystemProtectedDenied -> throw IllegalStateException(result.reason)
                is PlaylistMutationResult.InvalidInput -> throw IllegalArgumentException(result.reason)
            }
        }

        private fun loadAllPlaylistsLocked(conn: Connection): List<Playlist> {
            val headers = mutableListOf<Playlist>()
            conn.prepareStatement("SELECT * FROM music_playlists ORDER BY CASE WHEN id = ? THEN 0 ELSE 1 END, updatedAtEpochMs DESC").use { ps ->
                ps.setString(1, PlaylistPolicy.SYSTEM_FAVORITES_ID)
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        headers += readPlaylistHeader(rs)
                    }
                }
            }
            return headers.map { it.copy(tracks = loadPlaylistTracksLocked(conn, it.id)) }
        }

        private fun loadPlaylistLocked(conn: Connection, playlistId: String): Playlist? {
            val header = conn.prepareStatement("SELECT * FROM music_playlists WHERE id = ? LIMIT 1").use { ps ->
                ps.setString(1, playlistId)
                ps.executeQuery().use { rs -> if (rs.next()) readPlaylistHeader(rs) else null }
            } ?: return null
            return header.copy(tracks = loadPlaylistTracksLocked(conn, playlistId))
        }

        private fun readPlaylistHeader(rs: ResultSet): Playlist = Playlist(
            id = rs.getString("id"),
            name = rs.getString("name"),
            kind = runCatching { PlaylistKind.valueOf(rs.getString("kind")) }.getOrDefault(PlaylistKind.CUSTOM),
            coverUrl = rs.getString("coverUrl"),
            sourceCode = rs.getString("sourceCode"),
            externalPlaylistId = rs.getString("externalPlaylistId"),
            externalUrl = rs.getString("externalUrl"),
            lastSyncedAtEpochMs = rs.getObject("lastSyncedAtEpochMs")?.let { (it as Number).toLong() },
            createdAtEpochMs = rs.getLong("createdAtEpochMs"),
            updatedAtEpochMs = rs.getLong("updatedAtEpochMs"),
        )

        private fun loadPlaylistTracksLocked(conn: Connection, playlistId: String): List<AudioTrack> {
            val tracks = mutableListOf<AudioTrack>()
            conn.prepareStatement(
                "SELECT * FROM music_playlist_tracks WHERE playlistId = ? ORDER BY position ASC, addedAtEpochMs ASC",
            ).use { ps ->
                ps.setString(1, playlistId)
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        val extraRaw = rs.getString("extraJson").orEmpty()
                        val extra = runCatching { json.decodeFromString<Map<String, String>>(extraRaw) }.getOrDefault(emptyMap())
                        tracks += AudioTrack(
                            key = AudioTrackKey(
                                providerId = SourceProviderId(rs.getString("providerId")),
                                sourceCode = rs.getString("sourceCode"),
                                trackId = rs.getString("trackId"),
                            ),
                            title = rs.getString("title"),
                            artist = rs.getString("artist"),
                            album = rs.getString("album"),
                            coverUrl = rs.getString("coverUrl"),
                            durationMs = rs.getLong("durationMs"),
                            extra = extra,
                        )
                    }
                }
            }
            return tracks
        }

        private fun insertOrReplacePlaylistLocked(conn: Connection, playlist: Playlist) {
            conn.prepareStatement(
                """
                INSERT INTO music_playlists
                (id, name, kind, coverUrl, sourceCode, externalPlaylistId, externalUrl, lastSyncedAtEpochMs, createdAtEpochMs, updatedAtEpochMs)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    name = excluded.name,
                    kind = excluded.kind,
                    coverUrl = excluded.coverUrl,
                    sourceCode = excluded.sourceCode,
                    externalPlaylistId = excluded.externalPlaylistId,
                    externalUrl = excluded.externalUrl,
                    lastSyncedAtEpochMs = excluded.lastSyncedAtEpochMs,
                    updatedAtEpochMs = excluded.updatedAtEpochMs
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, playlist.id)
                ps.setString(2, playlist.name)
                ps.setString(3, playlist.kind.name)
                ps.setString(4, playlist.coverUrl)
                if (playlist.sourceCode == null) ps.setNull(5, Types.VARCHAR) else ps.setString(5, playlist.sourceCode)
                if (playlist.externalPlaylistId == null) ps.setNull(6, Types.VARCHAR) else ps.setString(6, playlist.externalPlaylistId)
                if (playlist.externalUrl == null) ps.setNull(7, Types.VARCHAR) else ps.setString(7, playlist.externalUrl)
                if (playlist.lastSyncedAtEpochMs == null) ps.setNull(8, Types.BIGINT) else ps.setLong(8, playlist.lastSyncedAtEpochMs!!)
                ps.setLong(9, playlist.createdAtEpochMs)
                ps.setLong(10, playlist.updatedAtEpochMs)
                ps.executeUpdate()
            }
        }

        private fun replacePlaylistTracksLocked(conn: Connection, playlistId: String, tracks: List<AudioTrack>, now: Long) {
            conn.prepareStatement("DELETE FROM music_playlist_tracks WHERE playlistId = ?").use { ps ->
                ps.setString(1, playlistId)
                ps.executeUpdate()
            }
            tracks.forEachIndexed { idx, track ->
                upsertTrackLocked(conn, playlistId, track, idx, now)
            }
        }

        private fun nextTrackPositionLocked(conn: Connection, playlistId: String): Int =
            conn.prepareStatement("SELECT COALESCE(MAX(position), -1) + 1 FROM music_playlist_tracks WHERE playlistId = ?").use { ps ->
                ps.setString(1, playlistId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }

        private fun upsertTrackLocked(conn: Connection, playlistId: String, track: AudioTrack, position: Int, now: Long) {
            conn.prepareStatement(
                """
                INSERT INTO music_playlist_tracks
                (playlistId, trackKey, position, providerId, sourceCode, trackId, title, artist, album, coverUrl, durationMs, extraJson, addedAtEpochMs)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(playlistId, trackKey) DO UPDATE SET
                    position = excluded.position,
                    title = excluded.title,
                    artist = excluded.artist,
                    album = excluded.album,
                    coverUrl = excluded.coverUrl,
                    durationMs = excluded.durationMs,
                    extraJson = excluded.extraJson
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, playlistId)
                ps.setString(2, track.key.serialized)
                ps.setInt(3, position)
                ps.setString(4, track.key.providerId.value)
                ps.setString(5, track.key.sourceCode)
                ps.setString(6, track.key.trackId)
                ps.setString(7, track.title)
                ps.setString(8, track.artist)
                ps.setString(9, track.album)
                ps.setString(10, track.coverUrl)
                ps.setLong(11, track.durationMs)
                ps.setString(12, json.encodeToString(track.extra))
                ps.setLong(13, now)
                ps.executeUpdate()
            }
        }

        private fun touchPlaylistLocked(conn: Connection, playlistId: String, now: Long) {
            conn.prepareStatement("UPDATE music_playlists SET updatedAtEpochMs = ? WHERE id = ?").use { ps ->
                ps.setLong(1, now)
                ps.setString(2, playlistId)
                ps.executeUpdate()
            }
        }
    }

    // =========================================================================
    // LxScriptStore
    // =========================================================================

    private inner class DesktopLxScriptStore : LxScriptStore {
        override fun observeScripts(): Flow<List<LxScriptRecord>> = scriptVersion.map {
            withContext(Dispatchers.IO) { withDbLock { loadScriptsLocked(it) } }
        }

        override fun observeActiveScript(): Flow<LxScriptRecord?> = scriptVersion.map {
            withContext(Dispatchers.IO) { withDbLock { loadScriptsLocked(it).firstOrNull { s -> s.isActive } } }
        }

        override suspend fun getScripts(): List<LxScriptRecord> = withContext(Dispatchers.IO) {
            withDbLock { loadScriptsLocked(it) }
        }

        override suspend fun getActiveScript(): LxScriptRecord? = withContext(Dispatchers.IO) {
            withDbLock { loadScriptsLocked(it).firstOrNull { s -> s.isActive } }
        }

        override suspend fun getScriptById(id: String): LxScriptRecord? = withContext(Dispatchers.IO) {
            withDbLock { conn ->
                conn.prepareStatement("SELECT * FROM music_lx_scripts WHERE id = ? LIMIT 1").use { ps ->
                    ps.setString(1, id)
                    ps.executeQuery().use { rs -> if (rs.next()) readScript(rs) else null }
                }
            }
        }

        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    withWriteTransactionLocked(conn) { tx ->
                        if (activate || record.isActive) {
                            tx.createStatement().use { it.executeUpdate("UPDATE music_lx_scripts SET isActive = 0") }
                        }
                        val activeFlag = if (activate || record.isActive) 1 else 0
                        tx.prepareStatement(
                            """
                            INSERT INTO music_lx_scripts
                            (id, name, description, version, author, homepage, rawScript, supportedSourcesJson, isActive, updatedAtEpochMs)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(id) DO UPDATE SET
                                name = excluded.name,
                                description = excluded.description,
                                version = excluded.version,
                                author = excluded.author,
                                homepage = excluded.homepage,
                                rawScript = excluded.rawScript,
                                supportedSourcesJson = excluded.supportedSourcesJson,
                                isActive = excluded.isActive,
                                updatedAtEpochMs = excluded.updatedAtEpochMs
                            """.trimIndent(),
                        ).use { ps ->
                            ps.setString(1, record.id)
                            ps.setString(2, record.metadata.name)
                            ps.setString(3, record.metadata.description)
                            ps.setString(4, record.metadata.version)
                            ps.setString(5, record.metadata.author)
                            ps.setString(6, record.metadata.homepage)
                            ps.setString(7, record.rawScript)
                            ps.setString(8, json.encodeToString(record.supportedSources))
                            ps.setInt(9, activeFlag)
                            ps.setLong(10, record.updatedAtEpochMs)
                            ps.executeUpdate()
                        }
                    }
                    bump(scriptVersion)
                }
            }
        }

        override suspend fun setActiveScript(scriptId: String?) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    withWriteTransactionLocked(conn) { tx ->
                        tx.createStatement().use { it.executeUpdate("UPDATE music_lx_scripts SET isActive = 0") }
                        if (!scriptId.isNullOrBlank()) {
                            tx.prepareStatement("UPDATE music_lx_scripts SET isActive = 1 WHERE id = ?").use { ps ->
                                ps.setString(1, scriptId)
                                ps.executeUpdate()
                            }
                        }
                    }
                    bump(scriptVersion)
                }
            }
        }

        override suspend fun deleteScript(scriptId: String) {
            withContext(Dispatchers.IO) {
                withDbLock { conn ->
                    withWriteTransactionLocked(conn) { tx ->
                        tx.prepareStatement("DELETE FROM music_lx_scripts WHERE id = ?").use { ps ->
                            ps.setString(1, scriptId)
                            ps.executeUpdate()
                        }
                    }
                    bump(scriptVersion)
                }
            }
        }

        private fun loadScriptsLocked(conn: Connection): List<LxScriptRecord> {
            val out = mutableListOf<LxScriptRecord>()
            conn.prepareStatement("SELECT * FROM music_lx_scripts ORDER BY isActive DESC, updatedAtEpochMs DESC").use { ps ->
                ps.executeQuery().use { rs ->
                    while (rs.next()) out += readScript(rs)
                }
            }
            return out
        }

        private fun readScript(rs: ResultSet): LxScriptRecord {
            val sourcesRaw = rs.getString("supportedSourcesJson").orEmpty()
            val sources = runCatching { json.decodeFromString<List<LxPlatformCapability>>(sourcesRaw) }.getOrDefault(emptyList())
            return LxScriptRecord(
                id = rs.getString("id"),
                metadata = LxScriptMetadata(
                    name = rs.getString("name"),
                    description = rs.getString("description"),
                    version = rs.getString("version"),
                    author = rs.getString("author"),
                    homepage = rs.getString("homepage"),
                ),
                rawScript = rs.getString("rawScript"),
                supportedSources = sources,
                isActive = rs.getInt("isActive") != 0,
                updatedAtEpochMs = rs.getLong("updatedAtEpochMs"),
            )
        }
    }

    // =========================================================================
    // RuleSnapshotStorage (synchronous, reuses dbLock with zero external lock calls)
    // =========================================================================

    private inner class DesktopRuleSnapshotStorage : RuleSnapshotStorage {
        override fun load(): RuleSnapshot = withDbLock { conn ->
            conn.prepareStatement("SELECT snapshot_json FROM kazumi_rule_snapshot WHERE id = 1 LIMIT 1").use { ps ->
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return@withDbLock RuleSnapshot()
                    val raw = rs.getString(1).orEmpty()
                    if (raw.isBlank()) RuleSnapshot() else json.decodeFromString(raw)
                }
            }
        }

        override fun persist(snapshot: RuleSnapshot) {
            val payload = json.encodeToString(snapshot)
            val now = currentTimeMillis()
            withDbLock { conn ->
                withWriteTransactionLocked(conn) { tx ->
                    tx.prepareStatement(
                        """
                        INSERT INTO kazumi_rule_snapshot (id, snapshot_json, updated_at_ms)
                        VALUES (1, ?, ?)
                        ON CONFLICT(id) DO UPDATE SET
                            snapshot_json = excluded.snapshot_json,
                            updated_at_ms = excluded.updated_at_ms
                        """.trimIndent(),
                    ).use { ps ->
                        ps.setString(1, payload)
                        ps.setLong(2, now)
                        ps.executeUpdate()
                    }
                }
            }
        }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val BUSY_TIMEOUT_MS: Int = 5_000
    }
}
