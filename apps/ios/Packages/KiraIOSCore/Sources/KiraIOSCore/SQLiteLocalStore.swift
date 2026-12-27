import Foundation
import SQLite3

public enum SQLiteLocalStoreError: Error, LocalizedError, Equatable {
    case openFailed(String)
    case statementFailed(String)
    case protectedSystemPlaylist(String)
    case readOnlyPlaylist(String)
    case invalidInput(String)

    public var errorDescription: String? {
        switch self {
        case .openFailed(let msg): return "SQLite open failed: \(msg)"
        case .statementFailed(let msg): return "SQLite statement failed: \(msg)"
        case .protectedSystemPlaylist(let msg): return msg
        case .readOnlyPlaylist(let msg): return msg
        case .invalidInput(let msg): return msg
        }
    }
}

public struct StoredOfflineItem: Codable, Equatable, Sendable {
    public var id: String
    public var domainId: String
    public var groupId: String
    public var groupTitle: String
    public var itemKey: String
    public var title: String
    public var subtitle: String
    public var coverUrl: String
    public var state: String
    public var downloadedBytes: Int64
    public var totalBytes: Int64
    public var localRef: String
    public var errorReason: String?
    public var updatedAtEpochMs: Int64

    public init(
        id: String,
        domainId: String,
        groupId: String,
        groupTitle: String,
        itemKey: String,
        title: String,
        subtitle: String = "",
        coverUrl: String = "",
        state: String = "QUEUED",
        downloadedBytes: Int64 = 0,
        totalBytes: Int64 = 0,
        localRef: String = "",
        errorReason: String? = nil,
        updatedAtEpochMs: Int64 = 0
    ) {
        self.id = id
        self.domainId = domainId
        self.groupId = groupId
        self.groupTitle = groupTitle
        self.itemKey = itemKey
        self.title = title
        self.subtitle = subtitle
        self.coverUrl = coverUrl
        self.state = state
        self.downloadedBytes = downloadedBytes
        self.totalBytes = totalBytes
        self.localRef = localRef
        self.errorReason = errorReason
        self.updatedAtEpochMs = updatedAtEpochMs
    }
}

public struct StoredAudioTrackKey: Codable, Equatable, Sendable {
    public var providerId: String
    public var sourceCode: String
    public var trackId: String

    public var serialized: String {
        "\(providerId):\(sourceCode):\(trackId)"
    }

    public init(providerId: String = "lx_script", sourceCode: String, trackId: String) {
        self.providerId = providerId
        self.sourceCode = sourceCode
        self.trackId = trackId
    }
}

public struct StoredAudioTrack: Codable, Equatable, Sendable {
    public var key: StoredAudioTrackKey
    public var title: String
    public var artist: String
    public var album: String
    public var coverUrl: String
    public var durationMs: Int64
    public var extra: [String: String]

    public init(
        key: StoredAudioTrackKey,
        title: String,
        artist: String = "",
        album: String = "",
        coverUrl: String = "",
        durationMs: Int64 = 0,
        extra: [String: String] = [:]
    ) {
        self.key = key
        self.title = title
        self.artist = artist
        self.album = album
        self.coverUrl = coverUrl
        self.durationMs = durationMs
        self.extra = extra
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.key = try c.decode(StoredAudioTrackKey.self, forKey: .key)
        self.title = try c.decode(String.self, forKey: .title)
        self.artist = try c.decodeIfPresent(String.self, forKey: .artist) ?? ""
        self.album = try c.decodeIfPresent(String.self, forKey: .album) ?? ""
        self.coverUrl = try c.decodeIfPresent(String.self, forKey: .coverUrl) ?? ""
        self.durationMs = try c.decodeIfPresent(Int64.self, forKey: .durationMs) ?? 0
        self.extra = try c.decodeIfPresent([String: String].self, forKey: .extra) ?? [:]
    }
}

public struct StoredPlaylist: Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var kind: String
    public var coverUrl: String
    public var sourceCode: String?
    public var externalPlaylistId: String?
    public var externalUrl: String?
    public var lastSyncedAtEpochMs: Int64?
    public var createdAtEpochMs: Int64
    public var updatedAtEpochMs: Int64
    public var tracks: [StoredAudioTrack]

    public init(
        id: String,
        name: String,
        kind: String,
        coverUrl: String = "",
        sourceCode: String? = nil,
        externalPlaylistId: String? = nil,
        externalUrl: String? = nil,
        lastSyncedAtEpochMs: Int64? = nil,
        createdAtEpochMs: Int64 = 0,
        updatedAtEpochMs: Int64 = 0,
        tracks: [StoredAudioTrack] = []
    ) {
        self.id = id
        self.name = name
        self.kind = kind
        self.coverUrl = coverUrl
        self.sourceCode = sourceCode
        self.externalPlaylistId = externalPlaylistId
        self.externalUrl = externalUrl
        self.lastSyncedAtEpochMs = lastSyncedAtEpochMs
        self.createdAtEpochMs = createdAtEpochMs
        self.updatedAtEpochMs = updatedAtEpochMs
        self.tracks = tracks
    }
}

public struct StoredLxScriptMetadata: Codable, Equatable, Sendable {
    public var name: String
    public var description: String
    public var version: String
    public var author: String
    public var homepage: String

    public init(
        name: String,
        description: String = "",
        version: String = "",
        author: String = "",
        homepage: String = ""
    ) {
        self.name = name
        self.description = description
        self.version = version
        self.author = author
        self.homepage = homepage
    }
}

public struct StoredLxPlatformCapability: Codable, Equatable, Sendable {
    public var sourceCode: String
    public var qualities: [String]

    public init(sourceCode: String, qualities: [String]) {
        self.sourceCode = sourceCode
        self.qualities = qualities
    }
}

public struct StoredLxScriptRecord: Codable, Equatable, Sendable {
    public var id: String
    public var metadata: StoredLxScriptMetadata
    public var rawScript: String
    public var supportedSources: [StoredLxPlatformCapability]
    public var isActive: Bool
    public var updatedAtEpochMs: Int64

    public init(
        id: String,
        metadata: StoredLxScriptMetadata,
        rawScript: String,
        supportedSources: [StoredLxPlatformCapability] = [],
        isActive: Bool = false,
        updatedAtEpochMs: Int64 = 0
    ) {
        self.id = id
        self.metadata = metadata
        self.rawScript = rawScript
        self.supportedSources = supportedSources
        self.isActive = isActive
        self.updatedAtEpochMs = updatedAtEpochMs
    }
}

/// Thread-safe SQLite store mirroring Android Room `kira_local.db` v2 (4 tables):
/// - `offline_downloads`
/// - `music_playlists`
/// - `music_playlist_tracks` (`FOREIGN KEY(playlistId) REFERENCES music_playlists(id) ON DELETE CASCADE` + index `(playlistId, position)`)
/// - `music_lx_scripts`
///
/// All statements and explicit `BEGIN IMMEDIATE ... COMMIT/ROLLBACK` transactions execute on
/// a single dedicated serial `DispatchQueue`, with `PRAGMA foreign_keys=ON`, `WAL`, and `busy_timeout=5000`.
public final class SQLiteLocalStore: @unchecked Sendable {
    public static let systemFavoritesId = "system:favorites"
    public static let systemFavoritesName = "我喜欢的音乐"

    private let queue = DispatchQueue(label: "io.github.red060324.kirastream.sqlite.serial")
    private var db: OpaquePointer?
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public let path: String

    public init(path: String) throws {
        self.path = path
        if path != ":memory:" {
            let parent = URL(fileURLWithPath: path).deletingLastPathComponent()
            try FileManager.default.createDirectory(at: parent, withIntermediateDirectories: true)
        }
        try queue.sync {
            var handle: OpaquePointer?
            let flags = SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX
            let rc = sqlite3_open_v2(path, &handle, flags, nil)
            guard rc == SQLITE_OK, let opened = handle else {
                let err = handle.flatMap { String(cString: sqlite3_errmsg($0)) } ?? "rc=\(rc)"
                if let h = handle { sqlite3_close_v2(h) }
                throw SQLiteLocalStoreError.openFailed(err)
            }
            self.db = opened
            sqlite3_busy_timeout(opened, 5_000)
            try execUnlocked("PRAGMA foreign_keys = ON;")
            try execUnlocked("PRAGMA journal_mode = WAL;")
            try migrateSchemaUnlocked()
            try ensureSystemFavoritesUnlocked()
        }
    }

    deinit {
        close()
    }

    /// Drain outstanding queries before the storage owner removes or replaces the database.
    /// The Kotlin bridge may keep a reference until its next collection.
    public func close() {
        queue.sync {
            if let handle = db {
                sqlite3_close_v2(handle)
                db = nil
            }
        }
    }

    // MARK: - Schema & Transactions

    private func migrateSchemaUnlocked() throws {
        try inTransactionUnlocked {
            try execUnlocked("""
                CREATE TABLE IF NOT EXISTS offline_downloads (
                    id TEXT PRIMARY KEY NOT NULL,
                    domainId TEXT NOT NULL,
                    groupId TEXT NOT NULL,
                    groupTitle TEXT NOT NULL,
                    itemKey TEXT NOT NULL,
                    title TEXT NOT NULL,
                    subtitle TEXT NOT NULL DEFAULT '',
                    coverUrl TEXT NOT NULL DEFAULT '',
                    state TEXT NOT NULL,
                    downloadedBytes INTEGER NOT NULL DEFAULT 0,
                    totalBytes INTEGER NOT NULL DEFAULT 0,
                    localRef TEXT NOT NULL DEFAULT '',
                    errorReason TEXT,
                    updatedAtEpochMs INTEGER NOT NULL DEFAULT 0
                );
                """)
            try execUnlocked("""
                CREATE INDEX IF NOT EXISTS idx_offline_downloads_domain_group
                ON offline_downloads(domainId, groupId);
                """)
            try execUnlocked("""
                CREATE TABLE IF NOT EXISTS music_playlists (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    coverUrl TEXT NOT NULL DEFAULT '',
                    sourceCode TEXT,
                    externalPlaylistId TEXT,
                    externalUrl TEXT,
                    lastSyncedAtEpochMs INTEGER,
                    createdAtEpochMs INTEGER NOT NULL DEFAULT 0,
                    updatedAtEpochMs INTEGER NOT NULL DEFAULT 0
                );
                """)
            try execUnlocked("""
                CREATE TABLE IF NOT EXISTS music_playlist_tracks (
                    playlistId TEXT NOT NULL,
                    trackKeySerialized TEXT NOT NULL,
                    position INTEGER NOT NULL,
                    trackJson TEXT NOT NULL,
                    PRIMARY KEY(playlistId, trackKeySerialized),
                    FOREIGN KEY(playlistId) REFERENCES music_playlists(id) ON DELETE CASCADE
                );
                """)
            try execUnlocked("""
                CREATE INDEX IF NOT EXISTS idx_music_playlist_tracks_playlist_pos
                ON music_playlist_tracks(playlistId, position);
                """)
            try execUnlocked("""
                CREATE TABLE IF NOT EXISTS music_lx_scripts (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL DEFAULT '',
                    version TEXT NOT NULL DEFAULT '',
                    author TEXT NOT NULL DEFAULT '',
                    homepage TEXT NOT NULL DEFAULT '',
                    rawScript TEXT NOT NULL,
                    supportedSourcesJson TEXT NOT NULL DEFAULT '[]',
                    isActive INTEGER NOT NULL DEFAULT 0,
                    updatedAtEpochMs INTEGER NOT NULL DEFAULT 0
                );
                """)
        }
    }

    private func ensureSystemFavoritesUnlocked() throws {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        try execPreparedUnlocked("""
            INSERT OR IGNORE INTO music_playlists
            (id, name, kind, coverUrl, createdAtEpochMs, updatedAtEpochMs)
            VALUES (?, ?, 'FAVORITES', '', ?, ?);
            """) { stmt in
            bindText(stmt, 1, Self.systemFavoritesId)
            bindText(stmt, 2, Self.systemFavoritesName)
            sqlite3_bind_int64(stmt, 3, now)
            sqlite3_bind_int64(stmt, 4, now)
        }
    }

    private func inTransactionUnlocked<T>(_ body: () throws -> T) throws -> T {
        try execUnlocked("BEGIN IMMEDIATE TRANSACTION;")
        do {
            let result = try body()
            try execUnlocked("COMMIT TRANSACTION;")
            return result
        } catch {
            _ = try? execUnlocked("ROLLBACK TRANSACTION;")
            throw error
        }
    }

    // MARK: - Offline Downloads

    public func loadAllOfflineItems() throws -> [StoredOfflineItem] {
        try queue.sync {
            try queryUnlocked("""
                SELECT id, domainId, groupId, groupTitle, itemKey, title, subtitle, coverUrl,
                       state, downloadedBytes, totalBytes, localRef, errorReason, updatedAtEpochMs
                FROM offline_downloads
                ORDER BY updatedAtEpochMs DESC, id ASC;
                """) { stmt in
                StoredOfflineItem(
                    id: colText(stmt, 0) ?? "",
                    domainId: colText(stmt, 1) ?? "",
                    groupId: colText(stmt, 2) ?? "",
                    groupTitle: colText(stmt, 3) ?? "",
                    itemKey: colText(stmt, 4) ?? "",
                    title: colText(stmt, 5) ?? "",
                    subtitle: colText(stmt, 6) ?? "",
                    coverUrl: colText(stmt, 7) ?? "",
                    state: colText(stmt, 8) ?? "QUEUED",
                    downloadedBytes: sqlite3_column_int64(stmt, 9),
                    totalBytes: sqlite3_column_int64(stmt, 10),
                    localRef: colText(stmt, 11) ?? "",
                    errorReason: colText(stmt, 12),
                    updatedAtEpochMs: sqlite3_column_int64(stmt, 13)
                )
            }
        }
    }

    public func loadAllOfflineItemsJson() -> String {
        let items = (try? loadAllOfflineItems()) ?? []
        return encodeJsonString(items) ?? "[]"
    }

    public func upsertOfflineItem(_ item: StoredOfflineItem) throws {
        try queue.sync {
            try inTransactionUnlocked {
                try execPreparedUnlocked("""
                    INSERT INTO offline_downloads
                    (id, domainId, groupId, groupTitle, itemKey, title, subtitle, coverUrl,
                     state, downloadedBytes, totalBytes, localRef, errorReason, updatedAtEpochMs)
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
                        updatedAtEpochMs = excluded.updatedAtEpochMs;
                    """) { stmt in
                    bindText(stmt, 1, item.id)
                    bindText(stmt, 2, item.domainId)
                    bindText(stmt, 3, item.groupId)
                    bindText(stmt, 4, item.groupTitle)
                    bindText(stmt, 5, item.itemKey)
                    bindText(stmt, 6, item.title)
                    bindText(stmt, 7, item.subtitle)
                    bindText(stmt, 8, item.coverUrl)
                    bindText(stmt, 9, item.state)
                    sqlite3_bind_int64(stmt, 10, item.downloadedBytes)
                    sqlite3_bind_int64(stmt, 11, item.totalBytes)
                    bindText(stmt, 12, item.localRef)
                    bindOptionalText(stmt, 13, item.errorReason)
                    sqlite3_bind_int64(stmt, 14, item.updatedAtEpochMs)
                }
            }
        }
    }

    public func upsertOfflineItemJson(_ json: String) throws {
        guard let data = json.data(using: .utf8) else {
            throw SQLiteLocalStoreError.invalidInput("Invalid UTF-8 offline item JSON")
        }
        let item = try decoder.decode(StoredOfflineItem.self, from: data)
        try upsertOfflineItem(item)
    }

    public func deleteOfflineItem(id: String) throws {
        try queue.sync {
            try inTransactionUnlocked {
                try execPreparedUnlocked("DELETE FROM offline_downloads WHERE id = ?;") { stmt in
                    bindText(stmt, 1, id)
                }
            }
        }
    }

    // MARK: - Music Playlists (3-Tier + FK ON DELETE CASCADE)

    public func ensureSystemFavorites() throws {
        try queue.sync {
            try inTransactionUnlocked {
                try ensureSystemFavoritesUnlocked()
            }
        }
    }

    public func loadAllPlaylists() throws -> [StoredPlaylist] {
        try queue.sync {
            let headers: [StoredPlaylist] = try queryUnlocked("""
                SELECT id, name, kind, coverUrl, sourceCode, externalPlaylistId, externalUrl,
                       lastSyncedAtEpochMs, createdAtEpochMs, updatedAtEpochMs
                FROM music_playlists
                ORDER BY CASE WHEN id = 'system:favorites' THEN 0 ELSE 1 END, updatedAtEpochMs DESC;
                """) { stmt in
                StoredPlaylist(
                    id: colText(stmt, 0) ?? "",
                    name: colText(stmt, 1) ?? "",
                    kind: colText(stmt, 2) ?? "CUSTOM",
                    coverUrl: colText(stmt, 3) ?? "",
                    sourceCode: colText(stmt, 4),
                    externalPlaylistId: colText(stmt, 5),
                    externalUrl: colText(stmt, 6),
                    lastSyncedAtEpochMs: colOptionalInt64(stmt, 7),
                    createdAtEpochMs: sqlite3_column_int64(stmt, 8),
                    updatedAtEpochMs: sqlite3_column_int64(stmt, 9),
                    tracks: []
                )
            }
            var tracksByPlaylist: [String: [StoredAudioTrack]] = [:]
            let rows: [(String, String)] = try queryUnlocked("""
                SELECT playlistId, trackJson
                FROM music_playlist_tracks
                ORDER BY playlistId ASC, position ASC;
                """) { stmt in
                (colText(stmt, 0) ?? "", colText(stmt, 1) ?? "")
            }
            for (pid, json) in rows {
                if let data = json.data(using: .utf8),
                   let track = try? decoder.decode(StoredAudioTrack.self, from: data) {
                    tracksByPlaylist[pid, default: []].append(track)
                }
            }
            return headers.map { header in
                var copy = header
                copy.tracks = tracksByPlaylist[header.id] ?? []
                return copy
            }
        }
    }

    public func loadAllPlaylistsJson() -> String {
        let playlists = (try? loadAllPlaylists()) ?? []
        return encodeJsonString(playlists) ?? "[]"
    }

    public func savePlaylist(_ playlist: StoredPlaylist) throws {
        try queue.sync {
            try inTransactionUnlocked {
                let existingKind = try playlistKindUnlocked(id: playlist.id)
                if playlist.id == Self.systemFavoritesId && playlist.name != Self.systemFavoritesName {
                    throw SQLiteLocalStoreError.protectedSystemPlaylist("默认红心歌单不可重命名")
                }
                if existingKind == "IMPORTED_READONLY" && playlist.kind == "IMPORTED_READONLY" && playlist.tracks.isEmpty {
                    throw SQLiteLocalStoreError.invalidInput("导入歌单刷新结果为空，拒绝覆盖旧快照")
                }
                try execPreparedUnlocked("""
                    INSERT INTO music_playlists
                    (id, name, kind, coverUrl, sourceCode, externalPlaylistId, externalUrl,
                     lastSyncedAtEpochMs, createdAtEpochMs, updatedAtEpochMs)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        name = excluded.name,
                        kind = excluded.kind,
                        coverUrl = excluded.coverUrl,
                        sourceCode = excluded.sourceCode,
                        externalPlaylistId = excluded.externalPlaylistId,
                        externalUrl = excluded.externalUrl,
                        lastSyncedAtEpochMs = excluded.lastSyncedAtEpochMs,
                        updatedAtEpochMs = excluded.updatedAtEpochMs;
                    """) { stmt in
                    bindText(stmt, 1, playlist.id)
                    bindText(stmt, 2, playlist.name)
                    bindText(stmt, 3, playlist.kind)
                    bindText(stmt, 4, playlist.coverUrl)
                    bindOptionalText(stmt, 5, playlist.sourceCode)
                    bindOptionalText(stmt, 6, playlist.externalPlaylistId)
                    bindOptionalText(stmt, 7, playlist.externalUrl)
                    bindOptionalInt64(stmt, 8, playlist.lastSyncedAtEpochMs)
                    sqlite3_bind_int64(stmt, 9, playlist.createdAtEpochMs)
                    sqlite3_bind_int64(stmt, 10, playlist.updatedAtEpochMs)
                }

                try execPreparedUnlocked("DELETE FROM music_playlist_tracks WHERE playlistId = ?;") { stmt in
                    bindText(stmt, 1, playlist.id)
                }
                for (idx, track) in playlist.tracks.enumerated() {
                    let trackJson = encodeJsonString(track) ?? "{}"
                    try execPreparedUnlocked("""
                        INSERT OR REPLACE INTO music_playlist_tracks
                        (playlistId, trackKeySerialized, position, trackJson)
                        VALUES (?, ?, ?, ?);
                        """) { stmt in
                        bindText(stmt, 1, playlist.id)
                        bindText(stmt, 2, track.key.serialized)
                        sqlite3_bind_int64(stmt, 3, Int64(idx))
                        bindText(stmt, 4, trackJson)
                    }
                }
            }
        }
    }

    public func savePlaylistJson(_ json: String) throws {
        guard let data = json.data(using: .utf8) else {
            throw SQLiteLocalStoreError.invalidInput("Invalid UTF-8 playlist JSON")
        }
        let playlist = try decoder.decode(StoredPlaylist.self, from: data)
        try savePlaylist(playlist)
    }

    public func deletePlaylist(id: String) throws {
        if id == Self.systemFavoritesId {
            throw SQLiteLocalStoreError.protectedSystemPlaylist("默认红心歌单不可删除")
        }
        try queue.sync {
            try inTransactionUnlocked {
                try execPreparedUnlocked("DELETE FROM music_playlists WHERE id = ?;") { stmt in
                    bindText(stmt, 1, id)
                }
            }
        }
    }

    public func addTrack(playlistId: String, track: StoredAudioTrack) throws {
        try queue.sync {
            try inTransactionUnlocked {
                if playlistId == Self.systemFavoritesId {
                    try ensureSystemFavoritesUnlocked()
                }
                guard let kind = try playlistKindUnlocked(id: playlistId) else {
                    throw SQLiteLocalStoreError.invalidInput("歌单不存在: \(playlistId)")
                }
                if kind == "IMPORTED_READONLY" {
                    throw SQLiteLocalStoreError.readOnlyPlaylist("导入歌单为只读同步，不可加歌")
                }
                let nextPos = try nextTrackPositionUnlocked(playlistId: playlistId)
                let trackJson = encodeJsonString(track) ?? "{}"
                try execPreparedUnlocked("""
                    INSERT OR REPLACE INTO music_playlist_tracks
                    (playlistId, trackKeySerialized, position, trackJson)
                    VALUES (?, ?, ?, ?);
                    """) { stmt in
                    bindText(stmt, 1, playlistId)
                    bindText(stmt, 2, track.key.serialized)
                    sqlite3_bind_int64(stmt, 3, nextPos)
                    bindText(stmt, 4, trackJson)
                }
                let now = Int64(Date().timeIntervalSince1970 * 1000)
                try execPreparedUnlocked("UPDATE music_playlists SET updatedAtEpochMs = ? WHERE id = ?;") { stmt in
                    sqlite3_bind_int64(stmt, 1, now)
                    bindText(stmt, 2, playlistId)
                }
            }
        }
    }

    public func addTrackJson(playlistId: String, trackJson: String) throws {
        guard let data = trackJson.data(using: .utf8) else {
            throw SQLiteLocalStoreError.invalidInput("Invalid UTF-8 track JSON")
        }
        let track = try decoder.decode(StoredAudioTrack.self, from: data)
        try addTrack(playlistId: playlistId, track: track)
    }

    public func removeTrack(playlistId: String, trackKeySerialized: String) throws {
        try queue.sync {
            try inTransactionUnlocked {
                guard let kind = try playlistKindUnlocked(id: playlistId) else { return }
                if kind == "IMPORTED_READONLY" {
                    throw SQLiteLocalStoreError.readOnlyPlaylist("导入歌单为只读同步，不可删歌")
                }
                try execPreparedUnlocked("""
                    DELETE FROM music_playlist_tracks
                    WHERE playlistId = ? AND trackKeySerialized = ?;
                    """) { stmt in
                    bindText(stmt, 1, playlistId)
                    bindText(stmt, 2, trackKeySerialized)
                }
                let now = Int64(Date().timeIntervalSince1970 * 1000)
                try execPreparedUnlocked("UPDATE music_playlists SET updatedAtEpochMs = ? WHERE id = ?;") { stmt in
                    sqlite3_bind_int64(stmt, 1, now)
                    bindText(stmt, 2, playlistId)
                }
            }
        }
    }

    public func countTracksInPlaylist(playlistId: String) throws -> Int {
        try queue.sync {
            let counts: [Int] = try queryPreparedUnlocked(
                "SELECT COUNT(*) FROM music_playlist_tracks WHERE playlistId = ?;",
                bind: { stmt in bindText(stmt, 1, playlistId) },
                row: { stmt in Int(sqlite3_column_int64(stmt, 0)) }
            )
            return counts.first ?? 0
        }
    }

    // MARK: - LX Scripts

    public func loadAllScripts() throws -> [StoredLxScriptRecord] {
        try queue.sync {
            try queryUnlocked("""
                SELECT id, name, description, version, author, homepage,
                       rawScript, supportedSourcesJson, isActive, updatedAtEpochMs
                FROM music_lx_scripts
                ORDER BY isActive DESC, updatedAtEpochMs DESC;
                """) { stmt in
                let sourcesJson = colText(stmt, 7) ?? "[]"
                let sources: [StoredLxPlatformCapability] = sourcesJson.data(using: .utf8)
                    .flatMap { try? decoder.decode([StoredLxPlatformCapability].self, from: $0) } ?? []
                return StoredLxScriptRecord(
                    id: colText(stmt, 0) ?? "",
                    metadata: StoredLxScriptMetadata(
                        name: colText(stmt, 1) ?? "",
                        description: colText(stmt, 2) ?? "",
                        version: colText(stmt, 3) ?? "",
                        author: colText(stmt, 4) ?? "",
                        homepage: colText(stmt, 5) ?? ""
                    ),
                    rawScript: colText(stmt, 6) ?? "",
                    supportedSources: sources,
                    isActive: sqlite3_column_int(stmt, 8) != 0,
                    updatedAtEpochMs: sqlite3_column_int64(stmt, 9)
                )
            }
        }
    }

    public func loadAllScriptsJson() -> String {
        let scripts = (try? loadAllScripts()) ?? []
        return encodeJsonString(scripts) ?? "[]"
    }

    public func saveScript(_ record: StoredLxScriptRecord, activate: Bool) throws {
        try queue.sync {
            try inTransactionUnlocked {
                if activate {
                    try execUnlocked("UPDATE music_lx_scripts SET isActive = 0;")
                }
                let sourcesJson = encodeJsonString(record.supportedSources) ?? "[]"
                try execPreparedUnlocked("""
                    INSERT INTO music_lx_scripts
                    (id, name, description, version, author, homepage,
                     rawScript, supportedSourcesJson, isActive, updatedAtEpochMs)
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
                        updatedAtEpochMs = excluded.updatedAtEpochMs;
                    """) { stmt in
                    bindText(stmt, 1, record.id)
                    bindText(stmt, 2, record.metadata.name)
                    bindText(stmt, 3, record.metadata.description)
                    bindText(stmt, 4, record.metadata.version)
                    bindText(stmt, 5, record.metadata.author)
                    bindText(stmt, 6, record.metadata.homepage)
                    bindText(stmt, 7, record.rawScript)
                    bindText(stmt, 8, sourcesJson)
                    sqlite3_bind_int(stmt, 9, (activate || record.isActive) ? 1 : 0)
                    sqlite3_bind_int64(stmt, 10, record.updatedAtEpochMs)
                }
            }
        }
    }

    public func saveScriptJson(_ json: String, activate: Bool) throws {
        guard let data = json.data(using: .utf8) else {
            throw SQLiteLocalStoreError.invalidInput("Invalid UTF-8 script JSON")
        }
        let rec = try decoder.decode(StoredLxScriptRecord.self, from: data)
        try saveScript(rec, activate: activate)
    }

    public func setActiveScript(id: String?) throws {
        try queue.sync {
            try inTransactionUnlocked {
                try execUnlocked("UPDATE music_lx_scripts SET isActive = 0;")
                if let target = id, !target.isEmpty {
                    try execPreparedUnlocked("UPDATE music_lx_scripts SET isActive = 1 WHERE id = ?;") { stmt in
                        bindText(stmt, 1, target)
                    }
                }
            }
        }
    }

    public func deleteScript(id: String) throws {
        try queue.sync {
            try inTransactionUnlocked {
                try execPreparedUnlocked("DELETE FROM music_lx_scripts WHERE id = ?;") { stmt in
                    bindText(stmt, 1, id)
                }
            }
        }
    }

    // MARK: - Low-level SQLite helpers

    private func playlistKindUnlocked(id: String) throws -> String? {
        let rows: [String] = try queryPreparedUnlocked(
            "SELECT kind FROM music_playlists WHERE id = ?;",
            bind: { stmt in bindText(stmt, 1, id) },
            row: { stmt in colText(stmt, 0) ?? "" }
        )
        return rows.first
    }

    private func nextTrackPositionUnlocked(playlistId: String) throws -> Int64 {
        let rows: [Int64] = try queryPreparedUnlocked(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM music_playlist_tracks WHERE playlistId = ?;",
            bind: { stmt in bindText(stmt, 1, playlistId) },
            row: { stmt in sqlite3_column_int64(stmt, 0) }
        )
        return rows.first ?? 0
    }

    private func execUnlocked(_ sql: String) throws {
        guard let db else { throw SQLiteLocalStoreError.openFailed("Database closed") }
        var errMsg: UnsafeMutablePointer<CChar>?
        let rc = sqlite3_exec(db, sql, nil, nil, &errMsg)
        if rc != SQLITE_OK {
            let msg = errMsg.map { String(cString: $0) } ?? String(cString: sqlite3_errmsg(db))
            sqlite3_free(errMsg)
            throw SQLiteLocalStoreError.statementFailed(msg)
        }
    }

    private func execPreparedUnlocked(_ sql: String, bind: (OpaquePointer) -> Void) throws {
        guard let db else { throw SQLiteLocalStoreError.openFailed("Database closed") }
        var stmt: OpaquePointer?
        let rc = sqlite3_prepare_v2(db, sql, -1, &stmt, nil)
        guard rc == SQLITE_OK, let prepared = stmt else {
            throw SQLiteLocalStoreError.statementFailed(String(cString: sqlite3_errmsg(db)))
        }
        defer { sqlite3_finalize(prepared) }
        bind(prepared)
        let stepRc = sqlite3_step(prepared)
        guard stepRc == SQLITE_DONE || stepRc == SQLITE_ROW else {
            throw SQLiteLocalStoreError.statementFailed(String(cString: sqlite3_errmsg(db)))
        }
    }

    private func queryUnlocked<T>(_ sql: String, row: (OpaquePointer) -> T) throws -> [T] {
        try queryPreparedUnlocked(sql, bind: { _ in }, row: row)
    }

    private func queryPreparedUnlocked<T>(
        _ sql: String,
        bind: (OpaquePointer) -> Void,
        row: (OpaquePointer) -> T
    ) throws -> [T] {
        guard let db else { throw SQLiteLocalStoreError.openFailed("Database closed") }
        var stmt: OpaquePointer?
        let rc = sqlite3_prepare_v2(db, sql, -1, &stmt, nil)
        guard rc == SQLITE_OK, let prepared = stmt else {
            throw SQLiteLocalStoreError.statementFailed(String(cString: sqlite3_errmsg(db)))
        }
        defer { sqlite3_finalize(prepared) }
        bind(prepared)
        var results: [T] = []
        while true {
            let stepRc = sqlite3_step(prepared)
            if stepRc == SQLITE_ROW {
                results.append(row(prepared))
            } else if stepRc == SQLITE_DONE {
                break
            } else {
                throw SQLiteLocalStoreError.statementFailed(String(cString: sqlite3_errmsg(db)))
            }
        }
        return results
    }

    private func bindText(_ stmt: OpaquePointer, _ index: Int32, _ value: String) {
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, index, value, -1, transient)
    }

    private func bindOptionalText(_ stmt: OpaquePointer, _ index: Int32, _ value: String?) {
        if let v = value {
            bindText(stmt, index, v)
        } else {
            sqlite3_bind_null(stmt, index)
        }
    }

    private func bindOptionalInt64(_ stmt: OpaquePointer, _ index: Int32, _ value: Int64?) {
        if let v = value {
            sqlite3_bind_int64(stmt, index, v)
        } else {
            sqlite3_bind_null(stmt, index)
        }
    }

    private func colText(_ stmt: OpaquePointer, _ col: Int32) -> String? {
        guard sqlite3_column_type(stmt, col) != SQLITE_NULL,
              let ptr = sqlite3_column_text(stmt, col) else {
            return nil
        }
        return String(cString: ptr)
    }

    private func colOptionalInt64(_ stmt: OpaquePointer, _ col: Int32) -> Int64? {
        guard sqlite3_column_type(stmt, col) != SQLITE_NULL else { return nil }
        return sqlite3_column_int64(stmt, col)
    }

    private func encodeJsonString<T: Encodable>(_ value: T) -> String? {
        guard let data = try? encoder.encode(value) else { return nil }
        return String(data: data, encoding: .utf8)
    }
}
