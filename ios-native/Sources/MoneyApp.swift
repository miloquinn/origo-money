import SwiftUI
import UniformTypeIdentifiers
import UserNotifications

private final class CaptureNotificationDelegate: NSObject, UNUserNotificationCenterDelegate {
    static let shared = CaptureNotificationDelegate()
    @MainActor private var pendingURL: URL?
    @MainActor var onOpenURL: (@MainActor (URL) -> Void)? {
        didSet {
            if let handler = onOpenURL, let url = pendingURL {
                pendingURL = nil
                handler(url)
            }
        }
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        guard let raw = response.notification.request.content.userInfo["url"] as? String,
              let url = URL(string: raw) else { return }
        await MainActor.run {
            if let handler = self.onOpenURL {
                handler(url)
            } else {
                self.pendingURL = url
            }
        }
    }
}

@main
struct MoneyApp: App {
    @State private var store = Store()
    @AppStorage("appearance") private var appearance = 0
    @Environment(\.scenePhase) private var scene

    init() {
        PaymentIsland.start()
        UNUserNotificationCenter.current().delegate = CaptureNotificationDelegate.shared
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(store)
                .environment(\.locale, Locale(identifier: "zh_CN"))
                .preferredColorScheme([nil, .light, .dark][min(max(appearance, 0), 2)])
                .task {
                    CaptureNotificationDelegate.shared.onOpenURL = { [store] url in
                        Task { await store.handleQuickLink(url) }
                    }
                    await store.boot()
                }
                .onChange(of: scene) { if scene == .active { Task { await store.wake() } } }
                .onOpenURL { url in
                    if url.scheme == "jiyuan-money" {
                        Task { await store.handleQuickLink(url) }
                        return
                    }
                    guard url.isFileURL else { return }
                    let extType = UTType(filenameExtension: url.pathExtension)
                    let contentType = try? url.resourceValues(forKeys: [.contentTypeKey]).contentType
                    if extType?.conforms(to: .image) == true || contentType?.conforms(to: .image) == true {
                        store.receiveVisionImage(url: url)
                        return
                    }
                    guard let file = try? readBill(url) else { store.toast = "没有读出这个文件。"; return }
                    store.receive(file)
                }
        }
    }
}

struct RootView: View {
    @Environment(Store.self) private var store
    var body: some View {
        ZStack {
            Color.page.ignoresSafeArea()
            switch store.phase {
            case .boot: ProgressView("正在打开账本")
            case .failed(let message):
                ContentUnavailableView {
                    Label("账本没有打开", systemImage: "wifi.exclamationmark")
                } description: { Text(message) } actions: {
                    Button("重试") { Task { await store.boot() } }.buttonStyle(.glassProminent)
                    Button("退出并换账号") { store.logout() }
                }
            case .login(let hint): LoginView(hint: hint)
            case .ready: MainView()
            }
        }
        .tint(.clay)
        .sheet(item: Binding(get: { store.recoveryCode }, set: { store.recoveryCode = $0 })) { RecoveryCodeView(code: $0.id) }
    }
}

struct MainView: View {
    @Environment(Store.self) private var store
    // 系统提供的独立悬浮标签：iOS 27 有专用角色，iOS 26 用搜索位的同款样式。
    private var addRole: TabRole { if #available(iOS 27, *) { .prominent } else { .search } }

    var body: some View {
        @Bindable var store = store
        TabView(selection: Binding(get: { store.page }, set: { if $0 == .add { store.compose() } else { store.page = $0 } })) {
            Tab("总览", systemImage: "chart.bar.xaxis", value: Page.overview) { OverviewView() }
            Tab("明细", systemImage: "list.bullet.rectangle", value: Page.ledger) { LedgerView() }
            Tab("对话", systemImage:"bubble.left.and.text.bubble.right", value: Page.chat) { ChatView().id("\(store.session)-\(store.book.id)") }
            Tab("设置", systemImage: "slider.horizontal.3", value: Page.settings) { SettingsView() }
            Tab("记一笔", systemImage: "plus", value: Page.add, role: addRole) { Color.page.ignoresSafeArea() }
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .task(id: store.session) { await store.quick.watch(store.api) }
        .sheet(item: $store.editor, onDismiss: {
            store.deliverQueuedVisionCapture()
        }) { EditorView(model: $0) }
        .sheet(isPresented: $store.showAISettingsFromLink) {
            NavigationStack { AISettingsView(presentedInSheet: true) }.tint(.clay)
        }
        .overlay {
            if let capture = store.pendingVisionCapture {
                QuickCaptureOverlay(capture: capture) {
                    withAnimation(.snappy(duration: 0.22)) {
                        store.pendingVisionCapture = nil
                    }
                    Task { await store.runPostCaptureAction() }
                }
                .id(capture.id)
                .zIndex(50)
            }
        }
        .animation(.snappy(duration: 0.24), value: store.pendingVisionCapture?.id)
        .overlay(alignment: .bottom) { ToastView() }
        .sensoryFeedback(.selection, trigger: store.month)
    }
}

private struct ToastView: View {
    @Environment(Store.self) private var store
    var body: some View {
        ZStack {
            if let text = store.toast {
                Text(text).font(.subheadline.weight(.medium)).padding(.horizontal, 20).padding(.vertical, 12)
                    .glassEffect(.regular, in: .capsule)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .task(id: text) {
                        AccessibilityNotification.Announcement(text).post()
                        try? await Task.sleep(for: .seconds(2.6))
                        if !Task.isCancelled { store.toast = nil }
                    }
            }
        }
        .padding(.horizontal, 24).padding(.bottom, 76)
        .animation(.snappy, value: store.toast)
        .allowsHitTesting(false)
    }
}
