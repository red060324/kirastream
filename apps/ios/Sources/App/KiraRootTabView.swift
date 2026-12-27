import KiraStreamKit
import SwiftUI

struct KiraRootTabView: View {
    @Bindable var container: KiraIOSContainer
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: Binding(
                get: { container.activeTab },
                set: { container.selectTab($0) }
            )) {
                NavigationStack {
                    AnimeHubView(container: container)
                }
                .tabItem {
                    Label("番剧", systemImage: "tv")
                }
                .tag(KiraRootTab.anime)

                NavigationStack {
                    MusicHubView(container: container)
                }
                .tabItem {
                    Label("音乐", systemImage: "music.note.list")
                }
                .tag(KiraRootTab.music)

                NavigationStack {
                    LibraryHubView(container: container)
                }
                .tabItem {
                    Label("收藏", systemImage: "heart.text.square")
                }
                .tag(KiraRootTab.library)

                NavigationStack {
                    ProfileView(container: container)
                }
                .tabItem {
                    Label("我的", systemImage: "person.crop.circle")
                }
                .tag(KiraRootTab.profile)
            }

            VStack(spacing: 8) {
                if let toast = container.toastMessage {
                    Text(toast)
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(.black.opacity(0.82), in: Capsule())
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }

                MiniPlayerOverlayView(container: container)
            }
            .padding(.bottom, 54)
            .animation(.spring(duration: 0.28), value: container.miniPlayerMode)
            .animation(.easeInOut(duration: 0.2), value: container.toastMessage)
        }
        .fullScreenCover(item: $container.presentedFullScreenMedia) { media in
            switch media {
            case .music:
                MusicPlayerFullView(container: container)
            case .anime(let payload):
                AnimePlayerView(container: container, initialPayload: payload)
            }
        }
        .onChange(of: scenePhase) { _, newPhase in
            switch newPhase {
            case .active:
                container.handleAppDidBecomeActive()
            case .background:
                container.handleAppDidEnterBackground()
            default:
                break
            }
        }
    }
}
