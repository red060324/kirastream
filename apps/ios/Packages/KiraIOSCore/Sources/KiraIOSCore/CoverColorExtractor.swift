import CoreGraphics
import Foundation
import ImageIO

public struct RGBColor: Equatable, Sendable {
    public let red: Double
    public let green: Double
    public let blue: Double

    public init(red: Double, green: Double, blue: Double) {
        self.red = min(max(red, 0.0), 1.0)
        self.green = min(max(green, 0.0), 1.0)
        self.blue = min(max(blue, 0.0), 1.0)
    }

    /// WCAG 2.1 relative luminance in `[0, 1]`.
    public var relativeLuminance: Double {
        func linearize(_ c: Double) -> Double {
            c <= 0.03928 ? (c / 12.92) : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linearize(red) + 0.7152 * linearize(green) + 0.0722 * linearize(blue)
    }

    /// WCAG 2.1 contrast ratio against another RGB color (`[1.0, 21.0]`).
    public func contrastRatio(with other: RGBColor) -> Double {
        let l1 = max(relativeLuminance, other.relativeLuminance)
        let l2 = min(relativeLuminance, other.relativeLuminance)
        return (l1 + 0.05) / (l2 + 0.05)
    }

    public func blendedWithBlack(scrimOpacity: Double) -> RGBColor {
        let keep = min(max(1.0 - scrimOpacity, 0.0), 1.0)
        return RGBColor(red: red * keep, green: green * keep, blue: blue * keep)
    }

    public static let white = RGBColor(red: 1.0, green: 1.0, blue: 1.0)
}

public struct CoverThemePalette: Equatable, Sendable {
    public let dominant: RGBColor
    public let backgroundTop: RGBColor
    public let backgroundBottom: RGBColor
    public let accent: RGBColor
    public let darkScrimOpacity: Double
    public let sampledWidth: Int
    public let sampledHeight: Int
    public let isFallback: Bool

    /// Effective top background color after applying dark scrim; guaranteed >= 4.5:1 against white text.
    public var effectiveTopAgainstWhiteContrast: Double {
        backgroundTop.blendedWithBlack(scrimOpacity: darkScrimOpacity).contrastRatio(with: .white)
    }

    public static let defaultFallback = CoverThemePalette(
        dominant: RGBColor(red: 0.22, green: 0.34, blue: 0.56),
        backgroundTop: RGBColor(red: 0.13, green: 0.19, blue: 0.31),
        backgroundBottom: RGBColor(red: 0.06, green: 0.08, blue: 0.13),
        accent: RGBColor(red: 0.45, green: 0.68, blue: 0.98),
        darkScrimOpacity: 0.35,
        sampledWidth: 0,
        sampledHeight: 0,
        isFallback: true
    )
}

/// CPU-only, ImageIO-downsampled (`<= 128x128`) cover dominant color extractor for full-screen music player.
/// Guarantees dark-surface readability (WCAG >= 4.5:1 contrast with white lyrics/controls) by
/// converging bright/saturated covers with a dark gradient and scrim.
public enum CoverColorExtractor {
    public static let maxSamplePixelSize: Int = 128
    public static let minimumWhiteContrastRatio: Double = 4.5

    public static func extract(from imageData: Data?) -> CoverThemePalette {
        guard let imageData, !imageData.isEmpty else {
            return .defaultFallback
        }
        guard let source = CGImageSourceCreateWithData(imageData as CFData, nil) else {
            return .defaultFallback
        }

        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: false,
            kCGImageSourceThumbnailMaxPixelSize: maxSamplePixelSize,
        ]
        guard let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return .defaultFallback
        }

        let width = min(thumbnail.width, maxSamplePixelSize)
        let height = min(thumbnail.height, maxSamplePixelSize)
        guard width > 0, height > 0 else {
            return .defaultFallback
        }

        let bytesPerPixel = 4
        let bytesPerRow = width * bytesPerPixel
        var rawBytes = [UInt8](repeating: 0, count: height * bytesPerRow)

        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
        guard let ctx = CGContext(
            data: &rawBytes,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: bytesPerRow,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            return .defaultFallback
        }
        ctx.draw(thumbnail, in: CGRect(x: 0, y: 0, width: width, height: height))

        // Quantize into 4x4x4 RGB buckets (64 bins), favoring vibrant non-extreme pixels
        struct Bucket {
            var rSum: Double = 0
            var gSum: Double = 0
            var bSum: Double = 0
            var weight: Double = 0
        }
        var buckets = [Bucket](repeating: Bucket(), count: 64)
        var fallbackRSum = 0.0
        var fallbackGSum = 0.0
        var fallbackBSum = 0.0
        var visiblePixels = 0.0

        for y in 0..<height {
            let rowOffset = y * bytesPerRow
            for x in 0..<width {
                let offset = rowOffset + x * bytesPerPixel
                let a = Double(rawBytes[offset + 3]) / 255.0
                if a < 0.25 { continue }
                let r = Double(rawBytes[offset]) / 255.0
                let g = Double(rawBytes[offset + 1]) / 255.0
                let b = Double(rawBytes[offset + 2]) / 255.0

                fallbackRSum += r
                fallbackGSum += g
                fallbackBSum += b
                visiblePixels += 1.0

                let maxC = max(r, g, b)
                let minC = min(r, g, b)
                let sat = maxC > 0 ? (maxC - minC) / maxC : 0.0
                let lum = 0.2126 * r + 0.7152 * g + 0.0722 * b

                let rBin = min(Int(r * 4.0), 3)
                let gBin = min(Int(g * 4.0), 3)
                let bBin = min(Int(b * 4.0), 3)
                let binIdx = (rBin << 4) | (gBin << 2) | bBin

                // Mildly boost saturated mid-tone pixels while still respecting monochrome covers
                let midToneBonus = (lum > 0.08 && lum < 0.92) ? 1.0 : 0.35
                let weight = (0.35 + sat * 1.65) * midToneBonus

                buckets[binIdx].rSum += r * weight
                buckets[binIdx].gSum += g * weight
                buckets[binIdx].bSum += b * weight
                buckets[binIdx].weight += weight
            }
        }

        guard visiblePixels > 0 else {
            return .defaultFallback
        }

        let dominant: RGBColor
        if let best = buckets.max(by: { $0.weight < $1.weight }), best.weight > 0 {
            dominant = RGBColor(
                red: best.rSum / best.weight,
                green: best.gSum / best.weight,
                blue: best.bSum / best.weight
            )
        } else {
            dominant = RGBColor(
                red: fallbackRSum / visiblePixels,
                green: fallbackGSum / visiblePixels,
                blue: fallbackBSum / visiblePixels
            )
        }

        return buildReadableDarkPalette(
            dominant: dominant,
            sampledWidth: width,
            sampledHeight: height
        )
    }

    private static func buildReadableDarkPalette(
        dominant: RGBColor,
        sampledWidth: Int,
        sampledHeight: Int
    ) -> CoverThemePalette {
        // Darken dominant into a rich backdrop, then adjust darkScrimOpacity so contrast with white >= 4.5:1
        var top = RGBColor(
            red: dominant.red * 0.62,
            green: dominant.green * 0.62,
            blue: dominant.blue * 0.62
        )
        let bottom = RGBColor(
            red: dominant.red * 0.16 + 0.03,
            green: dominant.green * 0.16 + 0.03,
            blue: dominant.blue * 0.18 + 0.05
        )
        var scrimOpacity = 0.28
        while top.blendedWithBlack(scrimOpacity: scrimOpacity).contrastRatio(with: .white) < minimumWhiteContrastRatio {
            if scrimOpacity < 0.72 {
                scrimOpacity = min(scrimOpacity + 0.06, 0.72)
            } else {
                top = RGBColor(red: top.red * 0.85, green: top.green * 0.85, blue: top.blue * 0.85)
                if top.relativeLuminance < 0.01 { break }
            }
        }

        // Lift accent luminance slightly so pills & active lyric highlights stay vibrant on dark surface
        let accent = RGBColor(
            red: min(dominant.red * 0.65 + 0.35, 0.96),
            green: min(dominant.green * 0.65 + 0.35, 0.96),
            blue: min(dominant.blue * 0.65 + 0.35, 0.96)
        )

        return CoverThemePalette(
            dominant: dominant,
            backgroundTop: top,
            backgroundBottom: bottom,
            accent: accent,
            darkScrimOpacity: scrimOpacity,
            sampledWidth: sampledWidth,
            sampledHeight: sampledHeight,
            isFallback: false
        )
    }
}
