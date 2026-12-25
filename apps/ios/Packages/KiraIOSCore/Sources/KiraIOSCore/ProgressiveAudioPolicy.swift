import Foundation

public enum ProgressiveAudioFormatSupport: Equatable, Sendable {
    case supported(uti: String, fileExtension: String)
    case unsupported(fileExtension: String, userMessage: String)
}

public enum ProgressiveDeliveryStrategy: Equatable, Sendable {
    case byteRangeCached(totalLength: Int64)
    case sequentialStreamFallback(knownLength: Int64?)
}

/// Pure-Swift policy for iOS AVPlayer progressive audio streaming:
/// - Maps MP3/M4A/AAC/FLAC/WAV/AIFF to exact Apple UTIs (including `org.xiph.flac` for FLAC)
/// - Explicitly detects AVPlayer-unsupported formats (`.ogg`/`.oga`/`.opus`/`.ape`/`.wma`)
///   so the UI can show a clear switch-source/retry notice instead of opaque AVFoundation errors
/// - Selects byte-range caching vs `200 OK` / unknown-length sequential streaming fallback
public enum ProgressiveAudioPolicy {
    public static let customScheme = "kira-audio"

    public static let unsupportedExtensions: Set<String> = ["ogg", "oga", "opus", "ape", "wma"]

    public static func inspectFormat(urlString: String, mimeType: String? = nil) -> ProgressiveAudioFormatSupport {
        let lowerMime = mimeType?.lowercased().split(separator: ";").first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? ""
        let pathExt = extractPathExtension(urlString)

        if unsupportedExtensions.contains(pathExt) ||
            lowerMime.contains("ogg") ||
            lowerMime.contains("opus") ||
            lowerMime.contains("ape") ||
            lowerMime.contains("x-ms-wma") {
            let extLabel = pathExt.isEmpty ? lowerMime : ".\(pathExt)"
            return .unsupported(
                fileExtension: pathExt,
                userMessage: "iOS 系统播放器暂不支持 \(extLabel) 音频格式，请尝试切换音质或手动换源"
            )
        }

        if pathExt == "flac" || lowerMime.contains("flac") {
            return .supported(uti: "org.xiph.flac", fileExtension: "flac")
        }
        if pathExt == "m4a" || pathExt == "mp4" || pathExt == "aac" || lowerMime.contains("mp4") || lowerMime.contains("aac") {
            return .supported(uti: "public.mpeg-4-audio", fileExtension: "m4a")
        }
        if pathExt == "wav" || lowerMime.contains("wav") {
            return .supported(uti: "com.microsoft.waveform-audio", fileExtension: "wav")
        }
        if pathExt == "aiff" || pathExt == "aif" || lowerMime.contains("aiff") {
            return .supported(uti: "public.aiff-audio", fileExtension: "aiff")
        }
        // Default progressive audio container (MP3)
        return .supported(uti: "public.mp3", fileExtension: pathExt.isEmpty ? "mp3" : pathExt)
    }

    public static func decideDelivery(
        statusCode: Int,
        contentRangeHeader: String?,
        contentLengthHeader: Int64?,
        acceptRangesHeader: String?
    ) -> ProgressiveDeliveryStrategy {
        if statusCode == 206 {
            if let total = parseContentRangeTotal(contentRangeHeader), total > 0 {
                return .byteRangeCached(totalLength: total)
            }
            if let len = contentLengthHeader, len > 0 {
                return .byteRangeCached(totalLength: len)
            }
            return .sequentialStreamFallback(knownLength: nil)
        }
        if statusCode == 200 {
            let supportsBytes = acceptRangesHeader?.lowercased().contains("bytes") == true
            if supportsBytes, let len = contentLengthHeader, len > 0 {
                return .byteRangeCached(totalLength: len)
            }
            let known = (contentLengthHeader ?? -1) > 0 ? contentLengthHeader : nil
            return .sequentialStreamFallback(knownLength: known)
        }
        return .sequentialStreamFallback(knownLength: nil)
    }

    public static func parseContentRangeTotal(_ header: String?) -> Int64? {
        guard let raw = header?.trimmingCharacters(in: .whitespacesAndNewlines),
              let slash = raw.lastIndex(of: "/") else {
            return nil
        }
        let totalStr = String(raw[raw.index(after: slash)...]).trimmingCharacters(in: .whitespaces)
        if totalStr == "*" { return nil }
        return Int64(totalStr)
    }

    public static func rewriteToCustomScheme(_ originalUrlString: String) -> URL? {
        guard var comps = URLComponents(string: originalUrlString),
              let scheme = comps.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            return nil
        }
        comps.scheme = "\(customScheme)-\(scheme)"
        return comps.url
    }

    public static func restoreOriginalUrl(from customUrl: URL) -> URL? {
        guard var comps = URLComponents(url: customUrl, resolvingAgainstBaseURL: false),
              let scheme = comps.scheme?.lowercased() else {
            return nil
        }
        if scheme == "\(customScheme)-https" {
            comps.scheme = "https"
            return comps.url
        }
        if scheme == "\(customScheme)-http" {
            comps.scheme = "http"
            return comps.url
        }
        return nil
    }

    private static func extractPathExtension(_ urlString: String) -> String {
        if let url = URL(string: urlString) {
            return url.pathExtension.lowercased()
        }
        let stripped = urlString.split(separator: "?").first.map(String.init) ?? urlString
        return URL(fileURLWithPath: stripped).pathExtension.lowercased()
    }
}
