import CoreGraphics
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers
@testable import KiraIOSCore

@Suite("KiraIOSCore Pure-Swift Verification Suite")
struct KiraIOSCoreTests {
    private func withTempDir(_ prefix: String, _ body: (URL) throws -> Void) throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(prefix)_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        try body(dir)
    }

    // MARK: - V-2.a: Pure Swift boundary scan

    @Test("V-19.a: KiraIOSCore has zero UIKit, KiraStreamKit, AVAudioSession, AVKit, WebKit, or SwiftUI imports")
    func boundary_zeroUIKitKiraStreamKitOrAVAudioSessionImports() throws {
        let packageRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent() // KiraIOSCoreTests
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // KiraIOSCore
        let sourcesDir = packageRoot.appendingPathComponent("Sources", isDirectory: true)
        let enumerator = FileManager.default.enumerator(at: sourcesDir, includingPropertiesForKeys: nil)
        var scannedCount = 0
        let forbiddenTokens = [
            "import UIKit",
            "import KiraStreamKit",
            "AVAudioSession",
            "import AVKit",
            "import WebKit",
            "import SwiftUI",
            "WKWebView",
            "AVPictureInPictureController",
        ]
        while let fileURL = enumerator?.nextObject() as? URL {
            guard fileURL.pathExtension == "swift" else { continue }
            scannedCount += 1
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            for token in forbiddenTokens {
                #expect(
                    !content.contains(token),
                    "Forbidden token '\(token)' found in pure-Swift KiraIOSCore source: \(fileURL.path)"
                )
            }
        }
        #expect(scannedCount >= 12)
    }

    // MARK: - V-6.a: Libxml2HtmlParser isolation, malformed HTML & self-hidden challenge

    @Test("V-6.a: Libxml2HtmlParser multi-card isolation, roads, malformed HTML, and hidden challenge guards")
    func libxml2_multiCardIsolation_roads_malformedHtml_andHiddenChallengeGuards() {
        let html = """
        <html><body>
          <div class="search-card"><a href="/anime/1">Anime One</a><span class="badge">HD</span></div>
          <div class="search-card"><a href="/anime/2">Anime Two</a><span class="badge">4K</div>
          <ul class="road"><li><a href="/ep/1-1">EP 1</a></li><li><a href="/ep/1-2">EP 2</a></li></ul>
          <ul class="road"><li><a href="/ep/2-1">Alt EP 1</a></li></ul>
          <form>
            <input id="h1" type="hidden" name="captcha" value="ignored" />
            <div hidden><button id="h2" name="captcha">Hidden Captcha</button></div>
            <template><input id="h3" name="captcha" /></template>
            <button id="v1" name="smart-verify">点击验证</button>
          </form>
        </body></html>
        """

        let doc = Libxml2HtmlNode.parse(html: html, baseUri: "https://anime.example.com")

        // 1. Multi-card isolation with `(//a)[1]` MUST NOT escape to card 1!
        let cards = doc.selectXpath("//div[@class='search-card']")
        #expect(cards.count == 2)
        let isolated1 = cards[0].isolate(baseUri: "https://anime.example.com")
        let isolated2 = cards[1].isolate(baseUri: "https://anime.example.com")
        #expect(isolated1.selectXpath("(//a)[1]").first?.attr("href") == "/anime/1")
        #expect(isolated1.selectXpath("(//a)[1]").first?.text() == "Anime One")
        #expect(isolated2.selectXpath("(//a)[1]").first?.attr("href") == "/anime/2")
        #expect(isolated2.selectXpath("(//a)[1]").first?.text() == "Anime Two")

        // 2. Multi-road isolation
        let roads = doc.selectXpath("//ul[@class='road']")
        #expect(roads.count == 2)
        #expect(roads[0].isolate(baseUri: "").selectXpath(".//a").count == 2)
        #expect(roads[1].isolate(baseUri: "").selectXpath(".//a").count == 1)
        #expect(roads[1].isolate(baseUri: "").selectXpath("(//a)[1]").first?.text() == "Alt EP 1")

        // 3. Challenge hidden-node checks (`ancestor-or-self::*` matching Jsoup `closest()`)
        let hiddenSelector = "[hidden], [type=hidden], template"
        let inputsAndButtons = doc.selectCss("button, input, iframe")
        let byId = Dictionary(uniqueKeysWithValues: inputsAndButtons.map { ($0.id(), $0) })
        #expect(byId["h1"]?.hasAncestorMatching(hiddenSelector) == true)
        #expect(byId["h2"]?.hasAncestorMatching(hiddenSelector) == true)
        #expect(byId["h3"]?.hasAncestorMatching(hiddenSelector) == true)
        #expect(byId["v1"]?.hasAncestorMatching(hiddenSelector) == false)
    }

    // MARK: - V-6.a: ThreadSafeCookieJar concurrent 8-thread read/write & domain isolation

    @Test("V-6.a: ThreadSafeCookieJar domain isolation, expiry, and 8-thread concurrency")
    func threadSafeCookieJar_domainIsolation_expiry_and8ThreadConcurrency() {
        let jar = ThreadSafeCookieJar()
        let now = Date()
        jar.saveSetCookies(
            ["sid=secretA; Path=/; Max-Age=3600", "expired=gone; Path=/; Max-Age=-10"],
            for: "https://a.example.com/search",
            now: now
        )
        #expect(jar.loadCookieHeader(for: "https://a.example.com/detail", now: now) == "sid=secretA")
        #expect(jar.loadCookieHeader(for: "https://b.example.com/detail", now: now) == "")
        jar.setVerifiedUserAgent("KiraTestUA/1.0", for: "https://a.example.com/page")
        #expect(jar.getVerifiedUserAgent(for: "https://a.example.com/other") == "KiraTestUA/1.0")
        #expect(jar.getVerifiedUserAgent(for: "https://b.example.com/other") == nil)

        let group = DispatchGroup()
        let q = DispatchQueue(label: "cookie.stress", attributes: .concurrent)
        for worker in 0..<8 {
            group.enter()
            q.async {
                defer { group.leave() }
                for i in 0..<100 {
                    let url = "https://site\(worker).example.com/p/\(i)"
                    jar.saveSetCookies(["tok\(worker)=v\(i); Path=/"], for: url)
                    _ = jar.loadCookieHeader(for: url)
                    jar.setVerifiedUserAgent("UA-\(worker)", for: url)
                    _ = jar.getVerifiedUserAgent(for: url)
                }
            }
        }
        #expect(group.wait(timeout: .now() + 10) == .success)
        #expect(jar.loadCookieHeader(for: "https://site0.example.com/").contains("tok0="))
        #expect(!jar.loadCookieHeader(for: "https://site0.example.com/").contains("tok1="))
    }

    // MARK: - V-7.a & V-8.a: SQLiteLocalStore 3-tier playlists, ON DELETE CASCADE & 16-thread concurrency

    @Test("V-7.a & V-8.a: SQLiteLocalStore 3-tier playlist guards, FK ON DELETE CASCADE, and 16-thread concurrency")
    func sqliteLocalStore_threeTierGuards_cascadeDelete_and16ThreadConcurrency() throws {
        try withTempDir("kira_sqlite") { dir in
            let dbPath = dir.appendingPathComponent("kira_local.sqlite").path
            let store = try SQLiteLocalStore(path: dbPath)

            // 1. System favorites seeded idempotently & protected from rename/delete
            try store.ensureSystemFavorites()
            let initial = try store.loadAllPlaylists()
            #expect(initial.filter { $0.id == SQLiteLocalStore.systemFavoritesId }.count == 1)

            #expect(throws: SQLiteLocalStoreError.protectedSystemPlaylist("默认红心歌单不可删除")) {
                try store.deletePlaylist(id: SQLiteLocalStore.systemFavoritesId)
            }
            #expect(throws: SQLiteLocalStoreError.protectedSystemPlaylist("默认红心歌单不可重命名")) {
                try store.savePlaylist(StoredPlaylist(
                    id: SQLiteLocalStore.systemFavoritesId,
                    name: "Hacked Name",
                    kind: "FAVORITES"
                ))
            }

            // 2. Imported read-only guards + non-empty refresh rollback protection
            let t1 = StoredAudioTrack(key: StoredAudioTrackKey(sourceCode: "wy", trackId: "1"), title: "Song 1")
            let t2 = StoredAudioTrack(key: StoredAudioTrackKey(sourceCode: "wy", trackId: "2"), title: "Song 2")
            let imported = StoredPlaylist(
                id: "imported:wy:999",
                name: "Imported List",
                kind: "IMPORTED_READONLY",
                sourceCode: "wy",
                externalPlaylistId: "999",
                tracks: [t1]
            )
            try store.savePlaylist(imported)
            #expect(throws: SQLiteLocalStoreError.readOnlyPlaylist("导入歌单为只读同步，不可加歌")) {
                try store.addTrack(playlistId: imported.id, track: t2)
            }
            #expect(throws: SQLiteLocalStoreError.readOnlyPlaylist("导入歌单为只读同步，不可删歌")) {
                try store.removeTrack(playlistId: imported.id, trackKeySerialized: t1.key.serialized)
            }
            var emptyRefresh = imported
            emptyRefresh.tracks = []
            #expect(throws: SQLiteLocalStoreError.invalidInput("导入歌单刷新结果为空，拒绝覆盖旧快照")) {
                try store.savePlaylist(emptyRefresh)
            }
            #expect(try store.countTracksInPlaylist(playlistId: imported.id) == 1)

            // 3. Delete custom playlist -> ON DELETE CASCADE clears tracks while keeping offline & favorites intact
            try store.addTrack(playlistId: SQLiteLocalStore.systemFavoritesId, track: t1)
            try store.upsertOfflineItem(StoredOfflineItem(
                id: "music:off:1",
                domainId: "music",
                groupId: "wy",
                groupTitle: "网易云",
                itemKey: t1.key.serialized,
                title: t1.title,
                state: "COMPLETED"
            ))
            let custom = StoredPlaylist(id: "custom_1", name: "My List", kind: "CUSTOM", tracks: [t1, t2])
            try store.savePlaylist(custom)
            #expect(try store.countTracksInPlaylist(playlistId: "custom_1") == 2)

            try store.deletePlaylist(id: "custom_1")
            #expect(try store.countTracksInPlaylist(playlistId: "custom_1") == 0)
            #expect(try store.countTracksInPlaylist(playlistId: SQLiteLocalStore.systemFavoritesId) == 1)
            #expect(try store.loadAllOfflineItems().count == 1)

            // 4. 16-thread concurrent mixed transactions -> zero SQLITE_BUSY failure
            let group = DispatchGroup()
            let concurrentQueue = DispatchQueue(label: "sqlite.16threads", attributes: .concurrent)
            let errLock = NSLock()
            var errors: [Error] = []
            for worker in 0..<16 {
                group.enter()
                concurrentQueue.async {
                    defer { group.leave() }
                    do {
                        for iter in 0..<25 {
                            let item = StoredOfflineItem(
                                id: "item_\(worker)_\(iter)",
                                domainId: "music",
                                groupId: "wy",
                                groupTitle: "WY",
                                itemKey: "lx_script:wy:\(worker)_\(iter)",
                                title: "T \(worker)-\(iter)",
                                state: "QUEUED",
                                updatedAtEpochMs: Int64(worker * 1000 + iter)
                            )
                            try store.upsertOfflineItem(item)
                            _ = try store.loadAllOfflineItems()
                        }
                    } catch {
                        errLock.lock()
                        errors.append(error)
                        errLock.unlock()
                    }
                }
            }
            #expect(group.wait(timeout: .now() + 20) == .success)
            #expect(errors.isEmpty)
            #expect(try store.loadAllOfflineItems().count == 1 + 16 * 25)

            store.close()
            store.close()
            #expect(throws: SQLiteLocalStoreError.openFailed("Database closed")) {
                try store.loadAllOfflineItems()
            }
            let reopened = try SQLiteLocalStore(path: dbPath)
            defer { reopened.close() }
            #expect(try reopened.loadAllOfflineItems().count == 1 + 16 * 25)
        }
    }

    // MARK: - V-10.a / V-11.a / V-12.a: ProgressiveAudioPolicy

    @Test("V-10.a / V-11.a / V-12.a: ProgressiveAudioPolicy UTIs, unsupported formats, and 200 OK fallback")
    func progressiveAudioPolicy_utis_unsupportedFormats_andDeliveryStrategy() {
        #expect(
            ProgressiveAudioPolicy.inspectFormat(urlString: "https://cdn.example.com/song.flac?sig=1")
                == .supported(uti: "org.xiph.flac", fileExtension: "flac")
        )
        #expect(
            ProgressiveAudioPolicy.inspectFormat(urlString: "https://cdn.example.com/song.mp3")
                == .supported(uti: "public.mp3", fileExtension: "mp3")
        )
        #expect(
            ProgressiveAudioPolicy.inspectFormat(urlString: "https://cdn.example.com/song.m4a")
                == .supported(uti: "public.mpeg-4-audio", fileExtension: "m4a")
        )
        if case .unsupported(let ext, let msg) = ProgressiveAudioPolicy.inspectFormat(urlString: "https://cdn.example.com/song.ogg") {
            #expect(ext == "ogg")
            #expect(msg.contains("ogg"))
        } else {
            Issue.record("Expected .ogg to be classified as unsupported on AVPlayer")
        }
        if case .unsupported(let ext, _) = ProgressiveAudioPolicy.inspectFormat(urlString: "https://cdn.example.com/lossless.ape") {
            #expect(ext == "ape")
        } else {
            Issue.record("Expected .ape to be classified as unsupported on AVPlayer")
        }

        #expect(
            ProgressiveAudioPolicy.decideDelivery(
                statusCode: 206,
                contentRangeHeader: "bytes 0-1023/4096",
                contentLengthHeader: 1024,
                acceptRangesHeader: "bytes"
            ) == .byteRangeCached(totalLength: 4096)
        )
        #expect(
            ProgressiveAudioPolicy.decideDelivery(
                statusCode: 200,
                contentRangeHeader: nil,
                contentLengthHeader: nil,
                acceptRangesHeader: nil
            ) == .sequentialStreamFallback(knownLength: nil)
        )

        let rewritten = ProgressiveAudioPolicy.rewriteToCustomScheme("https://cdn.example.com/a.flac?k=1")
        #expect(rewritten?.scheme == "kira-audio-https")
        #expect(rewritten.flatMap(ProgressiveAudioPolicy.restoreOriginalUrl)?.absoluteString == "https://cdn.example.com/a.flac?k=1")
    }

    // MARK: - V-10.a: CoverColorExtractor downsampling <= 128x128, WCAG contrast & fallback

    @Test("V-10.a: CoverColorExtractor downsamples <=128x128, enforces >=4.5:1 contrast, and falls back safely")
    func coverColorExtractor_downsamplesMax128_enforcesWhiteContrast_andFallbacksSafely() throws {
        // 1. Large 600x600 bright cover -> must downsample <=128 and enforce >=4.5:1 contrast
        let brightPng = try makeSolidPngData(width: 600, height: 600, r: 255, g: 245, b: 190)
        let brightPalette = CoverColorExtractor.extract(from: brightPng)
        #expect(!brightPalette.isFallback)
        #expect(brightPalette.sampledWidth <= 128)
        #expect(brightPalette.sampledHeight <= 128)
        #expect(brightPalette.effectiveTopAgainstWhiteContrast >= 4.5)

        // 2. Rich deep blue 512x256 cover -> dominant blue channel > red channel
        let bluePng = try makeSolidPngData(width: 512, height: 256, r: 30, g: 90, b: 220)
        let bluePalette = CoverColorExtractor.extract(from: bluePng)
        #expect(!bluePalette.isFallback)
        #expect(bluePalette.sampledWidth <= 128)
        #expect(bluePalette.sampledHeight <= 128)
        #expect(bluePalette.dominant.blue > bluePalette.dominant.red)
        #expect(bluePalette.effectiveTopAgainstWhiteContrast >= 4.5)

        // 3. Nil / empty / corrupt data falls back deterministically
        #expect(CoverColorExtractor.extract(from: nil) == .defaultFallback)
        #expect(CoverColorExtractor.extract(from: Data()) == .defaultFallback)
        #expect(CoverColorExtractor.extract(from: Data([0xDE, 0xAD, 0xBE, 0xEF])) == .defaultFallback)
    }

    // MARK: - V-13.a & V-14.a: DomainStorageLayout protected tiers, quota clamping, LRU eviction & backup exclusion

    @Test("V-13.a & V-14.a: DomainStorageLayout protected tiers, quota LRU eviction, and backup exclusion")
    func domainStorageLayout_protectedTiers_quotaLruEviction_andExcludeFromBackup() throws {
        try withTempDir("kira_storage") { root in
            let support = root.appendingPathComponent("ApplicationSupport", isDirectory: true)
            let caches = root.appendingPathComponent("Caches", isDirectory: true)
            let layout = DomainStorageLayout(appSupportRoot: support, cachesRoot: caches)

            // 1. Offline directory must set NSURLIsExcludedFromBackupKey = true
            let musicOffline = layout.offlineDir(domainId: "music")
            #expect(layout.isExcludedFromBackup(url: layout.offlineRootDir))
            #expect(layout.isExcludedFromBackup(url: musicOffline))

            // 2. Protected tiers reject clearTemporaryCache without deleting files
            let offlineTrackFile = musicOffline.appendingPathComponent("song.mp3")
            try Data(repeating: 7, count: 1024).write(to: offlineTrackFile)
            let libraryFile = URL(fileURLWithPath: layout.libraryJsonPath)
            try Data("{\"favorites\":[]}".utf8).write(to: libraryFile)

            #expect(throws: DomainStorageError.protectedTier(.userLibrary)) {
                try layout.clearTemporaryCache(domainId: "music", tier: .userLibrary)
            }
            #expect(throws: DomainStorageError.protectedTier(.offlineMedia)) {
                try layout.clearTemporaryCache(domainId: "music", tier: .offlineMedia)
            }
            #expect(FileManager.default.fileExists(atPath: offlineTrackFile.path))
            #expect(FileManager.default.fileExists(atPath: libraryFile.path))

            // 3. Quota clamping (128MB..1GB)
            #expect(StreamCacheQuotaPolicy.clamp(1024) == StreamCacheQuotaPolicy.defaultBytes)
            #expect(StreamCacheQuotaPolicy.clamp(2 * 1024 * 1024 * 1024) == StreamCacheQuotaPolicy.defaultBytes)
            #expect(StreamCacheQuotaPolicy.clamp(StreamCacheQuotaPolicy.minBytes) == StreamCacheQuotaPolicy.minBytes)

            // 4. LruDiskCache immediate eviction when quota is lowered
            let lruDir = caches.appendingPathComponent("lru_unit_test", isDirectory: true)
            let lru = LruDiskCache(directoryURL: lruDir, maxBytes: 10_000)
            let t0 = Date(timeIntervalSince1970: 1_000)
            try lru.write(key: "oldest", data: Data(repeating: 1, count: 4_000), timestamp: t0)
            try lru.write(key: "middle", data: Data(repeating: 2, count: 4_000), timestamp: t0.addingTimeInterval(10))
            try lru.write(key: "newest", data: Data(repeating: 3, count: 1_500), timestamp: t0.addingTimeInterval(20))
            #expect(lru.totalSizeBytes() == 9_500)

            lru.updateQuotaBytes(5_500)
            #expect(lru.totalSizeBytes() <= 5_500)
            #expect(lru.read(key: "oldest") == nil)
            #expect(lru.read(key: "newest") != nil)

            // 5. Clearing temporary stream & cover caches preserves offline media & user library
            _ = try layout.streamCache(domainId: "music").write(key: "k1", data: Data(repeating: 5, count: 2048))
            let coverFile = layout.metaCoverDir(domainId: "music").appendingPathComponent("c1.jpg")
            try Data(repeating: 6, count: 512).write(to: coverFile)

            let freedStream = try layout.clearTemporaryCache(domainId: "music", tier: .streamCache)
            let freedMeta = try layout.clearTemporaryCache(domainId: "music", tier: .metaCoverCache)
            #expect(freedStream == 2048)
            #expect(freedMeta == 512)
            #expect(FileManager.default.fileExists(atPath: offlineTrackFile.path))
            #expect(FileManager.default.fileExists(atPath: libraryFile.path))
        }
    }

    // MARK: - Helper

    private func makeSolidPngData(width: Int, height: Int, r: UInt8, g: UInt8, b: UInt8) throws -> Data {
        var bytes = [UInt8](repeating: 0, count: width * height * 4)
        for i in stride(from: 0, to: bytes.count, by: 4) {
            bytes[i] = r
            bytes[i + 1] = g
            bytes[i + 2] = b
            bytes[i + 3] = 255
        }
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
        guard let ctx = CGContext(
            data: &bytes,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width * 4,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ), let cgImage = ctx.makeImage() else {
            throw NSError(domain: "KiraIOSCoreTests", code: 1)
        }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out as CFMutableData, UTType.png.identifier as CFString, 1, nil) else {
            throw NSError(domain: "KiraIOSCoreTests", code: 2)
        }
        CGImageDestinationAddImage(dest, cgImage, nil)
        guard CGImageDestinationFinalize(dest) else {
            throw NSError(domain: "KiraIOSCoreTests", code: 3)
        }
        return out as Data
    }
}
