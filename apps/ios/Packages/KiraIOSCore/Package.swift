// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "KiraIOSCore",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
    ],
    products: [
        .library(
            name: "KiraIOSCore",
            targets: ["KiraIOSCore"]
        ),
    ],
    targets: [
        .target(
            name: "KiraIOSCore",
            linkerSettings: [
                .linkedLibrary("sqlite3"),
                .linkedLibrary("xml2"),
            ]
        ),
        .testTarget(
            name: "KiraIOSCoreTests",
            dependencies: ["KiraIOSCore"]
        ),
    ],
    swiftLanguageModes: [.v5]
)
