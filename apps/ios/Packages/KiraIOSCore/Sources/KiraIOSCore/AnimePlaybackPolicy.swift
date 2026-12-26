import Foundation

public enum AnimeContainerSupport: Equatable, Sendable {
    case supported(fileExtension: String, contentType: String)
    case unsupported(label: String, userMessage: String)
}

/// Pure-Swift functional core policies for iOS native AVPlayer anime playback:
/// 5-speed picker, unsupported container classification (`.flv`/`.mkv`/`.webm` + `-11828`),
/// single-record-per-anime watch progress resume & ready-only persistence guard.
public enum AnimePlaybackPolicy {
    public static let supportedSpeeds: [Float] = [0.75, 1.0, 1.25, 1.5, 2.0]
    public static let minResumePositionMs: Int64 = 3_000
    public static let completionTailThresholdMs: Int64 = 5_000

    public static func inspectContainer(urlString: String, mimeType: String? = nil) -> AnimeContainerSupport {
        let lowerMime = (mimeType ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let pathExt = URL(string: urlString)?.pathExtension.lowercased() ?? ""

        if pathExt == "flv" || lowerMime.contains("flv") {
            return .unsupported(
                label: ".flv",
                userMessage: "iOS 原生播放器暂不支持 FLV 视频格式，请切换其他片源或线路"
            )
        }
        if pathExt == "mkv" || lowerMime.contains("matroska") || lowerMime.contains("mkv") {
            return .unsupported(
                label: ".mkv",
                userMessage: "iOS 原生播放器暂不支持 MKV 视频格式，请切换其他片源或线路"
            )
        }
        if pathExt == "webm" || lowerMime.contains("webm") {
            return .unsupported(
                label: ".webm",
                userMessage: "iOS 原生播放器暂不支持 WebM 视频格式，请切换其他片源或线路"
            )
        }

        if pathExt == "m3u8" || lowerMime.contains("mpegurl") {
            return .supported(fileExtension: "m3u8", contentType: "application/vnd.apple.mpegurl")
        }
        if pathExt == "ts" || lowerMime.contains("mp2t") {
            return .supported(fileExtension: "ts", contentType: "video/mp2t")
        }
        if pathExt == "m4s" {
            return .supported(fileExtension: "m4s", contentType: "video/iso.segment")
        }
        if pathExt == "mov" || lowerMime.contains("quicktime") {
            return .supported(fileExtension: "mov", contentType: "video/quicktime")
        }
        return .supported(fileExtension: pathExt.isEmpty ? "mp4" : pathExt, contentType: "video/mp4")
    }

    public static func classifyPlaybackError(domain: String, code: Int, underlyingCode: Int? = nil) -> String {
        if domain == "AVFoundationErrorDomain" && (code == -11828 || underlyingCode == -12847) {
            return "当前片源视频格式或编码不受 iOS 系统播放器支持，请尝试切换其他片源或线路"
        }
        if domain == NSURLErrorDomain && (code == NSURLErrorTimedOut || code == NSURLErrorCannotConnectToHost || code == NSURLErrorNotConnectedToInternet) {
            return "视频流连接失败或超时，请重试或切换其他片源线路"
        }
        return "视频加载失败（\(code)），请点击重试或切换其他片源线路"
    }

    /// Respects `LocalLibraryStore`'s single-latest-record-per-anime contract:
    /// ONLY resumes when the stored record matches `targetEpisodeIndex`.
    public static func resolveResumePositionMs(
        savedEpisodeIndex: Int?,
        targetEpisodeIndex: Int,
        savedPositionMs: Int64,
        savedDurationMs: Int64
    ) -> Int64? {
        guard let savedEpisodeIndex, savedEpisodeIndex == targetEpisodeIndex else {
            return nil
        }
        guard savedPositionMs >= minResumePositionMs else {
            return nil
        }
        if savedDurationMs > 0 && savedPositionMs >= max(savedDurationMs - completionTailThresholdMs, 0) {
            return nil
        }
        return savedPositionMs
    }

    /// Prevents load failures, unready states, or pending resume seeks from overwriting valid history with 0s.
    public static func shouldPersistWatchProgress(
        isPlayerReady: Bool,
        hasPendingResumeSeek: Bool,
        positionMs: Int64
    ) -> Bool {
        isPlayerReady && !hasPendingResumeSeek && positionMs > 0
    }

    /// iOS 16+ safe speed update: always sets `defaultRate`, only sets active `rate` when currently playing
    /// so changing playback speed while paused never auto-resumes playback.
    public static func computeSpeedUpdate(
        selectedSpeed: Float,
        isCurrentlyPlaying: Bool
    ) -> (defaultRate: Float, immediateRate: Float?) {
        let nearest = supportedSpeeds.min(by: { abs($0 - selectedSpeed) < abs($1 - selectedSpeed) }) ?? 1.0
        return (defaultRate: nearest, immediateRate: isCurrentlyPlaying ? nearest : nil)
    }
}
