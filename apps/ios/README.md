# KiraStream iOS native client

The app targets iOS 17 and later. SwiftUI owns the four tabs (番剧, 音乐, 收藏, 我的). The static `KiraStreamKit.xcframework` exposes `:core-common`, `:core-anime` and `:core-music` through `:shared-ios`.

## Where the code lives

- [KiraIOSCore](Packages/KiraIOSCore/Sources/KiraIOSCore) contains the Swift package shared by the iOS app and the macOS test runner. It owns SQLite storage, HTML parsing, cookie matching, playback rules, the loopback media proxy, streaming cache and anime downloads. It builds with macOS Command Line Tools. `SQLiteLocalStore` serializes access to four tables with foreign keys and WAL enabled. `DomainStorageLayout` keeps offline media separate from temporary caches.
- [Bridge](Sources/Bridge) connects Swift storage and the KMP facade to WebKit, AVFoundation, AVKit and MediaPlayer. `AnimePlayerController` retains the player and picture-in-picture layer across tab changes. `MediaRemoteCommandRouter` routes commands to the owner of playback focus. `ProgressiveAssetResourceLoader` forwards seek cancellation to the upstream request. `AVMusicPlayerBackend` handles audio interruptions, route changes and playback of local files. Images share a memory cache and use separate disk directories for anime and music.
- [App](Sources/App) hosts the SwiftUI screens. The hidden stream sniffer and the visible verification sheet have separate WebKit configurations. Users complete site challenges on the visible page, which has no injected scripts. Both the episode picker and the library can open completed downloads when no rule is installed. The music tab includes source management, a floating player, a full-screen player and three playlist types.

[Stage 1](../../specs/archive/20261224-ios-client-shell/report.md) covers the shared framework, navigation and music features. [Stage 2](../../specs/archive/20261226-ios-client-stage2/report.md) covers anime playback, picture-in-picture lifecycle, manual verification, proxy behavior and offline recovery. The reports distinguish simulator coverage from physical-device checks.

## Local checks with Command Line Tools

Run the following commands from the repository root on an Apple silicon Mac with JDK 17 and Gradle 8.10.2.

```bash
bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh
gradle -p apps/android \
  :core-common:compileKotlinIosArm64 :core-common:compileKotlinIosSimulatorArm64 \
  :core-anime:compileKotlinIosArm64 :core-anime:compileKotlinIosSimulatorArm64 \
  :core-music:compileKotlinIosArm64 :core-music:compileKotlinIosSimulatorArm64 \
  :shared-ios:compileKotlinIosArm64 :shared-ios:compileKotlinIosSimulatorArm64 --no-daemon

clt=/Library/Developer/CommandLineTools/Library/Developer
swift test --package-path apps/ios/Packages/KiraIOSCore --enable-swift-testing --disable-xctest \
  -Xswiftc -F -Xswiftc "$clt/Frameworks" \
  -Xlinker -F -Xlinker "$clt/Frameworks" \
  -Xlinker -rpath -Xlinker "$clt/Frameworks" \
  -Xlinker -rpath -Xlinker "$clt/usr/lib"
```

## Xcode and the iOS simulator

The [iOS workflow](../../.github/workflows/ci-ios.yml) runs `ios-gate` on macOS 15 for changes to the app, Apple source sets or shared build inputs. A managed PR affecting iOS needs a passing run for its current head and base. For a local run, select full Xcode, install XcodeGen and choose an available iOS 17+ simulator. These commands also start at the repository root.

```bash
gradle -p apps/android \
  :core-common:iosSimulatorArm64Test \
  :core-anime:iosSimulatorArm64Test \
  :core-music:iosSimulatorArm64Test \
  :shared-ios:assembleKiraStreamKitXCFramework --no-daemon

swift test --package-path apps/ios/Packages/KiraIOSCore
(cd apps/ios && xcodegen generate)
xcodebuild test -project apps/ios/KiraStreamIOS.xcodeproj -scheme KiraStreamIOS \
  -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=NO
```

The XCTest target generates a temporary self-signed identity for a loopback HTTPS server. The identity is confined to the test bundle. The app keeps the system trust policy. A physical device is still needed to check the floating PiP window, extended background suspension, thermal behavior and memory pressure.
