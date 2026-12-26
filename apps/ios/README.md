# KiraStream iOS Native Client (`apps/ios`) — Stage 1

> **Target**: iOS 17.0+ (`SwiftUI` + `@Observable` + `AVFoundation` + `MediaPlayer`)
> **Shared Core**: KMP Static Umbrella XCFramework `KiraStreamKit.xcframework` (`apps/android/shared-ios` exporting `:core-common`, `:core-anime`, `:core-music`)

## Three-Layer Architecture

1. **`Packages/KiraIOSCore` (Pure Swift SPM Package)**:
   - Zero `KiraStreamKit`, `UIKit`, or `AVAudioSession` imports — compiles and runs `swift test` locally on macOS even without Xcode installed.
   - Owns serial-queue `SQLiteLocalStore` (4 Room-symmetric tables with `PRAGMA foreign_keys=ON`, `WAL`, `busy_timeout=5000`), `Libxml2HtmlParser` (`XmlDocBox` + deep-copy `isolate()` + `ancestor-or-self`), `ThreadSafeCookieJar`, `ProgressiveAudioPolicy`, `CoverColorExtractor` (`<=128x128` downsampling + WCAG dark-surface contrast convergence), and `DomainStorageLayout` (`LruDiskCache` + protected tiers + `NSURLIsExcludedFromBackupKey`).
2. **`Sources/Bridge` (`KiraIOSBridge`)**:
   - Bridges `KiraIOSCore` into `:shared-ios` reverse reactive store adapters and `IosAppFacade`.
   - Provides `SharedMemoryImageCache` (single process-level 25% RAM pool + per-domain disk directories), `ProgressiveAssetResourceLoader` (`AVAssetResourceLoaderDelegate` with exact Apple UTIs including `org.xiph.flac` and `didCancel` task cancellation), and `AVMusicPlayerBackend` (`AVAudioSession(.playback)`, 3-state interruption matrix, headphone disconnect, `MPNowPlayingInfoCenter`/`MPRemoteCommandCenter`, offline `URL(fileURLWithPath:)` bypass, non-blocking cached progress, `REPEAT_ONE` async seek).
3. **`Sources/App` (`KiraStreamIOS`)**:
   - Thin SwiftUI 4-Tab navigation shell (`番剧` / `音乐` / `收藏` / `我的`) with context memory (`lastMediaDomain`), 4-Tab Anime Detail (including shell-bridged OP/ED/OST direct preview), 5-platform Music discovery/search/LX source repo & isolated probe, floating `MiniPlayer` (1:1 `MiniPlayerVisibilityPolicy`), dynamic cover-color Full-Screen Music Player, 3-tier playlists, music offline downloads, and per-domain storage management.

## Stage 1 vs Stage 2 Scope

- **Stage 1 (Implemented)**: KMP `iosMain` native crypto/zlib/offline/HTTP/HTML, concurrency-hardened `MusicPlaybackController`, `:shared-ios` XCFramework, 4-Tab shell, 4-Tab Anime Detail + OST preview, complete Music playback/offline/playlists/LX sources, and standalone `macos-15` CI `.github/workflows/ci-ios.yml` (`ios-gate`).
- **Stage 2 (Planned in a separate Spec)**: Anime video playback (`AVPlayerLayer` + PiP), controlled `127.0.0.1` loopback HLS proxy, anime offline downloads, and `WKWebView` hidden stream sniffing / interactive challenge verification page.

## Build & Verification Commands

### Local (No Xcode Required — macOS CommandLineTools + JDK 17)
```bash
# 1. KMP module boundary check & iOS klib compilation
bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh
cd apps/android && gradle :core-common:compileKotlinIosArm64 :core-common:compileKotlinIosSimulatorArm64 \
  :core-anime:compileKotlinIosArm64 :core-anime:compileKotlinIosSimulatorArm64 \
  :core-music:compileKotlinIosArm64 :core-music:compileKotlinIosSimulatorArm64 \
  :shared-ios:compileKotlinIosArm64 :shared-ios:compileKotlinIosSimulatorArm64 --no-daemon

# 2. Pure-Swift KiraIOSCore tests (Swift Testing)
cd apps/ios/Packages/KiraIOSCore && swift test --enable-swift-testing --disable-xctest \
  -Xswiftc -F -Xswiftc /Library/Developer/CommandLineTools/Library/Developer/Frameworks \
  -Xlinker -F -Xlinker /Library/Developer/CommandLineTools/Library/Developer/Frameworks \
  -Xlinker -rpath -Xlinker /Library/Developer/CommandLineTools/Library/Developer/Frameworks \
  -Xlinker -rpath -Xlinker /Library/Developer/CommandLineTools/Library/Developer/usr/lib
```

### Full Xcode / macOS 15 CI (`.github/workflows/ci-ios.yml` `ios-gate`)
```bash
# 1. Run KMP iOS simulator unit tests & assemble static XCFramework (requires Gradle 8.10.2 + Xcode)
cd apps/android && gradle \
  :core-common:iosSimulatorArm64Test \
  :core-anime:iosSimulatorArm64Test \
  :core-music:iosSimulatorArm64Test \
  :shared-ios:assembleKiraStreamKitXCFramework --no-daemon

# 2. Run pure-Swift KiraIOSCore suite
cd apps/ios/Packages/KiraIOSCore && swift test

# 3. Generate Xcode project and run iOS 17+ Simulator XCTests
cd apps/ios && xcodegen generate
xcodebuild test -project KiraStreamIOS.xcodeproj -scheme KiraStreamIOS \
  -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=NO
```
