import Foundation

/// Pure-Swift Kazumi video source URL decoder & ad-URL filter.
/// Shared between the browser stream sniffer bridge and local `KiraIOSCoreTests`.
public enum VideoSourceUrlDecoder {
    private static let adKeywords: [String] = [
        "googleads",
        "googlesyndication",
        "doubleclick",
        "adtrafficquality",
        "prestrain.html",
        "prestrain%2ehtml",
        "about:blank",
    ]

    private static let mediaUrlRegex: NSRegularExpression? = try? NSRegularExpression(
        pattern: #"(https?://[^\s"'<>]*?\.m3u8[^\s"'<>]*)|(https?://[^\s"'<>]*?\.mp4[^\s"'<>]*)"#,
        options: [.caseInsensitive]
    )

    public static func isAdOrIgnoredURL(_ raw: String) -> Bool {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return true }
        let lower = trimmed.lowercased()
        return adKeywords.contains { lower.contains($0) }
    }

    public static func isDirectMediaStreamURL(_ raw: String) -> Bool {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = trimmed.lowercased()
        guard (lower.hasPrefix("http://") || lower.hasPrefix("https://")),
              !isAdOrIgnoredURL(trimmed) else {
            return false
        }
        return lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".m4s")
    }

    /// Port of Kazumi's `decodeVideoSource(iframeUrl)`: extracts embedded direct `.m3u8`/`.mp4`
    /// URLs from wrapper iframe query parameters or percent-encoded strings without navigating main frame.
    public static func decodeVideoSource(iframeURL: String) -> String? {
        let trimmed = iframeURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !isAdOrIgnoredURL(trimmed) else { return nil }

        if let comps = URLComponents(string: trimmed), let items = comps.queryItems {
            for item in items {
                let value = (item.value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                guard !value.isEmpty else { continue }
                if isDirectMediaStreamURL(value) {
                    return value
                }
                if let matched = firstMediaMatch(in: value), !isAdOrIgnoredURL(matched) {
                    return matched
                }
            }
        }

        if let decoded = trimmed.removingPercentEncoding,
           let matched = firstMediaMatch(in: decoded),
           matched != trimmed,
           !isAdOrIgnoredURL(matched) {
            return matched
        }
        return nil
    }

    private static func firstMediaMatch(in text: String) -> String? {
        guard let regex = mediaUrlRegex else { return nil }
        let ns = text as NSString
        let range = NSRange(location: 0, length: ns.length)
        guard let match = regex.firstMatch(in: text, range: range) else { return nil }
        return ns.substring(with: match.range).trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
