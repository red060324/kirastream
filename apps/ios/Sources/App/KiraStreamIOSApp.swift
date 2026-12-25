import KiraIOSCore
import KiraStreamKit
import SwiftUI

@main
struct KiraStreamIOSApp: App {
    @State private var container = KiraIOSContainer()

    var body: some Scene {
        WindowGroup {
            KiraRootTabView(container: container)
        }
    }
}

/// Domain-isolated cover image view backed by process-shared `SharedMemoryImageCache`.
/// Always binds to an explicit `domainId` (`"anime"` or `"music"`) so disk caches never cross-contaminate.
struct DomainCachedImage: View {
    let urlString: String
    let domainId: String
    let cache: SharedMemoryImageCache
    var cornerRadius: CGFloat = 10

    @State private var uiImage: UIImage?

    var body: some View {
        Group {
            if let uiImage {
                Image(uiImage: uiImage)
                    .resizable()
                    .scaledToFill()
            } else {
                ZStack {
                    Color.secondary.opacity(0.15)
                    Image(systemName: domainId == "music" ? "music.note" : "film")
                        .foregroundStyle(.secondary)
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .task(id: "\(domainId)::\(urlString)") {
            guard !urlString.isEmpty else {
                uiImage = nil
                return
            }
            if let hit = cache.cachedImage(urlString: urlString, domainId: domainId) {
                uiImage = hit
                return
            }
            let loaded = await cache.loadImage(urlString: urlString, domainId: domainId)
            if !Task.isCancelled {
                uiImage = loaded
            }
        }
    }
}

enum KiraFormatters {
    static func duration(_ ms: Int64) -> String {
        let totalSec = max(Int(ms / 1000), 0)
        let m = totalSec / 60
        let s = totalSec % 60
        return String(format: "%d:%02d", m, s)
    }

    static func byteCount(_ bytes: Int64) -> String {
        let fmt = ByteCountFormatter()
        fmt.countStyle = .file
        return fmt.string(fromByteCount: max(bytes, 0))
    }

    static func color(from rgb: RGBColor) -> Color {
        Color(red: rgb.red, green: rgb.green, blue: rgb.blue)
    }
}
