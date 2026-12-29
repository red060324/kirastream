import AVFoundation
import AVKit
import KiraIOSCore
import KiraStreamKit
import SwiftUI
import UIKit

/// Root-hosted native iOS 17.0+ Anime Video Player (`AVPlayerLayer` + `AVPictureInPictureController`).
/// Never owns or destroys `AVPlayer` / `AVPlayerLayer` so Picture-in-Picture survives view dismissal across tabs.
struct AnimePlayerView: View {
    @Bindable var container: KiraIOSContainer
    let initialPayload: AnimePlaybackLaunchPayload

    @State private var showControls: Bool = true
    @State private var isScrubbing: Bool = false
    @State private var scrubPositionMs: Double = 0
    @State private var isFillAspect: Bool = false
    @State private var showEpisodeSheet: Bool = false

    private var controller: AnimePlayerController { container.animePlayerController }
    private var activePayload: AnimePlaybackLaunchPayload { controller.currentPayload ?? initialPayload }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            AnimePlayerLayerHostView(
                playerLayer: controller.playerLayer,
                videoGravity: isFillAspect ? .resizeAspectFill : .resizeAspect
            )
            .ignoresSafeArea()
            .contentShape(Rectangle())
            .onTapGesture {
                withAnimation(.easeInOut(duration: 0.2)) {
                    showControls.toggle()
                }
            }

            centerOverlay

            if showControls {
                controlsOverlay
                    .transition(.opacity)
            }
        }
        .statusBarHidden(!showControls)
        .onAppear {
            container.currentRoute = .animePlayer(activePayload.bgmId)
        }
        .sheet(isPresented: $showEpisodeSheet) {
            episodeAndRoadPickerSheet
        }
    }

    @ViewBuilder
    private var centerOverlay: some View {
        switch controller.phase {
        case .sniffing:
            VStack(spacing: 12) {
                ProgressView()
                    .tint(.white)
                    .scaleEffect(1.2)
                Text("正在解析视频流…")
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.9))
            }
            .padding(20)
            .background(.black.opacity(0.65), in: RoundedRectangle(cornerRadius: 14, style: .continuous))

        case .loading:
            VStack(spacing: 12) {
                ProgressView()
                    .tint(.white)
                    .scaleEffect(1.2)
                Text(controller.isPlayingOffline ? "正在加载本地离线剧集…" : "正在缓冲视频流…")
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.9))
            }
            .padding(20)
            .background(.black.opacity(0.65), in: RoundedRectangle(cornerRadius: 14, style: .continuous))

        case .failed(let message):
            VStack(spacing: 14) {
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.largeTitle)
                    .foregroundStyle(.orange)
                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                HStack(spacing: 12) {
                    Button("重试") {
                        controller.retryCurrent()
                    }
                    .buttonStyle(.borderedProminent)

                    if !activePayload.roads.isEmpty {
                        Button("切换线路/剧集") {
                            showEpisodeSheet = true
                        }
                        .buttonStyle(.bordered)
                        .tint(.white)
                    } else {
                        Button("返回换源") {
                            controller.dismissFullScreenView()
                        }
                        .buttonStyle(.bordered)
                        .tint(.white)
                    }
                }
            }
            .padding(22)
            .frame(maxWidth: 340)
            .background(.black.opacity(0.82), in: RoundedRectangle(cornerRadius: 16, style: .continuous))

        case .unsupportedFormat(let message):
            VStack(spacing: 14) {
                Image(systemName: "film.stack")
                    .font(.largeTitle)
                    .foregroundStyle(.yellow)
                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                HStack(spacing: 12) {
                    if !activePayload.roads.isEmpty {
                        Button("切换线路") {
                            showEpisodeSheet = true
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    Button("关闭并换源") {
                        controller.dismissFullScreenView()
                    }
                    .buttonStyle(.bordered)
                    .tint(.white)
                }
            }
            .padding(22)
            .frame(maxWidth: 340)
            .background(.black.opacity(0.84), in: RoundedRectangle(cornerRadius: 16, style: .continuous))

        case .offlineCorrupted(let itemId, let reason):
            VStack(spacing: 14) {
                Image(systemName: "externaldrive.badge.xmark")
                    .font(.largeTitle)
                    .foregroundStyle(.red)
                Text("离线文件损坏或缺失")
                    .font(.headline)
                    .foregroundStyle(.white)
                Text(reason)
                    .font(.footnote)
                    .foregroundStyle(.white.opacity(0.85))
                    .multilineTextAlignment(.center)
                HStack(spacing: 10) {
                    Button("重新下载") {
                        Task {
                            let ok = await container.animeOfflineManager.redownload(id: itemId)
                            container.showToast(ok ? "已清理损坏文件并重新加入离线队列" : "无法重新下载，请检查网络或关联规则")
                            controller.dismissFullScreenView()
                        }
                    }
                    .buttonStyle(.borderedProminent)

                    Button("删除记录", role: .destructive) {
                        Task {
                            await container.animeOfflineManager.remove(id: itemId)
                            container.showToast("已删除损坏的离线记录")
                            controller.dismissFullScreenView()
                        }
                    }
                    .buttonStyle(.bordered)

                    Button("关闭") {
                        controller.dismissFullScreenView()
                    }
                    .buttonStyle(.bordered)
                    .tint(.white)
                }
            }
            .padding(22)
            .frame(maxWidth: 360)
            .background(.black.opacity(0.88), in: RoundedRectangle(cornerRadius: 16, style: .continuous))

        case .idle, .playing, .paused:
            EmptyView()
        }
    }

    private var controlsOverlay: some View {
        VStack {
            // Top bar
            HStack(spacing: 12) {
                Button {
                    controller.dismissFullScreenView()
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.title3.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(10)
                        .background(.black.opacity(0.45), in: Circle())
                }
                .accessibilityLabel("关闭播放器")

                VStack(alignment: .leading, spacing: 2) {
                    Text(activePayload.animeTitle)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    HStack(spacing: 6) {
                        Text(activePayload.episodeTitle)
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.8))
                            .lineLimit(1)
                        if controller.isPlayingOffline {
                            Text("纯离线")
                                .font(.caption2.weight(.semibold))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 1)
                                .background(.green.opacity(0.85), in: Capsule())
                                .foregroundStyle(.white)
                        }
                    }
                }

                Spacer()

                if controller.isPictureInPictureSupported {
                    Button {
                        controller.startPictureInPicture()
                    } label: {
                        Image(systemName: "pip.enter")
                            .font(.body.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(10)
                            .background(.black.opacity(0.45), in: Circle())
                    }
                    .accessibilityLabel("画中画")
                }

                Button {
                    isFillAspect.toggle()
                } label: {
                    Image(systemName: isFillAspect ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(10)
                        .background(.black.opacity(0.45), in: Circle())
                }
                .accessibilityLabel("切换画面填充")
            }
            .padding(.horizontal, 16)
            .padding(.top, 12)
            .background(
                LinearGradient(colors: [.black.opacity(0.75), .clear], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(edges: .top)
            )

            Spacer()

            // Bottom transport bar
            VStack(spacing: 10) {
                let effectiveDuration = max(Double(controller.durationMs), 1.0)
                let sliderValue = Binding<Double>(
                    get: { isScrubbing ? scrubPositionMs : min(Double(controller.positionMs), effectiveDuration) },
                    set: { scrubPositionMs = $0 }
                )

                HStack(spacing: 10) {
                    Text(KiraFormatters.duration(isScrubbing ? Int64(scrubPositionMs) : controller.positionMs))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.white.opacity(0.9))

                    Slider(
                        value: sliderValue,
                        in: 0...effectiveDuration,
                        onEditingChanged: { editing in
                            isScrubbing = editing
                            if !editing {
                                controller.seek(toMs: Int64(scrubPositionMs))
                            }
                        }
                    )
                    .tint(.white)

                    Text(KiraFormatters.duration(controller.durationMs))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.white.opacity(0.9))
                }

                HStack(spacing: 16) {
                    Button {
                        controller.togglePlayPause()
                    } label: {
                        Image(systemName: controller.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title2)
                            .foregroundStyle(.white)
                    }
                    .accessibilityLabel(controller.isPlaying ? "暂停" : "播放")

                    Spacer()

                    Menu {
                        ForEach(AnimePlaybackPolicy.supportedSpeeds, id: \.self) { speed in
                            Button {
                                controller.setPlaybackSpeed(speed)
                            } label: {
                                let label = formatSpeed(speed)
                                if abs(controller.selectedSpeed - speed) < 0.01 {
                                    Label(label, systemImage: "checkmark")
                                } else {
                                    Text(label)
                                }
                            }
                        }
                    } label: {
                        Text(formatSpeed(controller.selectedSpeed))
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(.white.opacity(0.18), in: Capsule())
                    }

                    if activePayload.roads.count > 1 {
                        Menu {
                            ForEach(activePayload.roads) { road in
                                Button {
                                    controller.switchRoad(to: road.id)
                                } label: {
                                    if road.id == activePayload.roadIndex {
                                        Label(road.name, systemImage: "checkmark")
                                    } else {
                                        Text(road.name)
                                    }
                                }
                            }
                        } label: {
                            Text(activePayload.roads.indices.contains(activePayload.roadIndex) ? activePayload.roads[activePayload.roadIndex].name : "线路")
                                .font(.footnote.weight(.medium))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(.white.opacity(0.18), in: Capsule())
                        }
                    }

                    if !activePayload.roads.isEmpty {
                        Button {
                            showEpisodeSheet = true
                        } label: {
                            Text("选集")
                                .font(.footnote.weight(.medium))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(.white.opacity(0.18), in: Capsule())
                        }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 16)
            .padding(.top, 12)
            .background(
                LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(edges: .bottom)
            )
        }
    }

    private var episodeAndRoadPickerSheet: some View {
        NavigationStack {
            List {
                if activePayload.roads.count > 1 {
                    Section("播放线路") {
                        ForEach(activePayload.roads) { road in
                            Button {
                                controller.switchRoad(to: road.id)
                                showEpisodeSheet = false
                            } label: {
                                HStack {
                                    Text(road.name)
                                    Spacer()
                                    if road.id == activePayload.roadIndex {
                                        Image(systemName: "checkmark").foregroundStyle(Color.accentColor)
                                    }
                                }
                            }
                        }
                    }
                }

                if activePayload.roads.indices.contains(activePayload.roadIndex) {
                    let currentRoad = activePayload.roads[activePayload.roadIndex]
                    Section("剧集列表（\(currentRoad.episodes.count)）") {
                        ForEach(currentRoad.episodes) { ep in
                            Button {
                                controller.switchEpisode(ep, roadIndex: activePayload.roadIndex)
                                showEpisodeSheet = false
                            } label: {
                                HStack {
                                    Text(ep.title)
                                        .foregroundStyle(.primary)
                                    Spacer()
                                    if ep.offlineItemId != nil {
                                        Text("已离线")
                                            .font(.caption2)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(.green.opacity(0.18), in: Capsule())
                                            .foregroundStyle(.green)
                                    }
                                    if ep.id == activePayload.episodeId || ep.episodeIndex == activePayload.episodeIndex {
                                        Image(systemName: "speaker.wave.2.fill")
                                            .foregroundStyle(Color.accentColor)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("选集与线路")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { showEpisodeSheet = false }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func formatSpeed(_ speed: Float) -> String {
        if speed == floor(speed) {
            return String(format: "%.1fx", speed)
        }
        return "\(speed)x"
    }
}

/// Hosts `AnimePlayerController`'s single retained `AVPlayerLayer` without ever taking ownership or tearing it down.
private struct AnimePlayerLayerHostView: UIViewRepresentable {
    let playerLayer: AVPlayerLayer
    let videoGravity: AVLayerVideoGravity

    func makeUIView(context: Context) -> PlayerLayerHostUIView {
        let view = PlayerLayerHostUIView()
        view.attach(playerLayer: playerLayer)
        playerLayer.videoGravity = videoGravity
        return view
    }

    func updateUIView(_ uiView: PlayerLayerHostUIView, context: Context) {
        uiView.attach(playerLayer: playerLayer)
        playerLayer.videoGravity = videoGravity
    }

    static func dismantleUIView(_ uiView: PlayerLayerHostUIView, coordinator: ()) {
        uiView.detachHostReferenceOnly()
    }
}

private final class PlayerLayerHostUIView: UIView {
    private weak var hostedLayer: AVPlayerLayer?

    func attach(playerLayer: AVPlayerLayer) {
        if hostedLayer !== playerLayer || playerLayer.superlayer !== layer {
            hostedLayer = playerLayer
            layer.addSublayer(playerLayer)
        }
        playerLayer.frame = bounds
    }

    func detachHostReferenceOnly() {
        hostedLayer = nil
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        hostedLayer?.frame = bounds
    }
}
