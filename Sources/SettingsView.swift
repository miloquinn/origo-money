import SwiftUI
import UniformTypeIdentifiers

/// 读取账单文件，只在需要时借用文件权限。
func readBill(_ url: URL) throws -> IncomingFile {
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
    guard size <= 5_242_880 else { throw APIError(status: 413, message: "文件不能超过 5 MB。") }
    return IncomingFile(name: url.lastPathComponent, data: try Data(contentsOf: url))
}

/// 设置里的页面。外部跳转走 store.path，其余页面不能再往下跳，只叠在当前路径的最上面。
enum SettingsPage: Hashable { case route(Route), look, ai, mcp, shortcut, server, email, devices, activity }

/// 设置里的一行：单色线图标、标题和可选的当前状态。
struct SettingRow: View {
    let title: String, icon: String
    var value: String?
    /// 图标依次出现的次序，留空则直接显示。
    var order: Int?
    init(_ title: String, icon: String, value: String? = nil, order: Int? = nil) { self.title = title; self.icon = icon; self.value = value; self.order = order }
    var body: some View {
        HStack(spacing: 12) {
            Label {
                Text(title).foregroundStyle(Color.ink).alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
            } icon: { SettingIcon(name: icon, order: order) }
                .layoutPriority(1)
            Spacer(minLength: 0)
            if let value { Text(verbatim: value).foregroundStyle(Color.quiet).monospacedDigit().lineLimit(1).truncationMode(.middle) }
        }
    }
}
/// 图标统一占一列宽度，标题和分隔线随之对齐。
struct SettingIcon: View {
    let name: String
    var order: Int?
    @Environment(\.accessibilityReduceMotion) private var still
    @ScaledMetric(relativeTo: .body) private var width: CGFloat = 28
    @State private var settled = false
    private var waiting: Bool { order != nil && !settled && !still }
    var body: some View {
        Image(systemName: name).fontWeight(.light).foregroundStyle(Color.ink).frame(width: width)
            .scaleEffect(waiting ? 0.6 : 1).opacity(waiting ? 0 : 1)
            .onAppear {
                guard let order, !settled else { return }
                withAnimation(still ? nil : .snappy(duration: 0.35).delay(0.08 + Double(order) * 0.035)) { settled = true }
            }
    }
}

private let appearances = ["跟随系统", "浅色", "深色"]

struct SettingsView: View {
    @Environment(Store.self) private var store
    @AppStorage("appearance") private var appearance = 0
    @State private var leaving = false
    @State private var syncing = false
    @State private var local: Local?
    /// 账号管理和登录设备共用一份，返回时数量保持一致。
    @State private var devices = DeviceList()

    /// 叠在 base 之上的页面。store.path 被外部改掉后，base 对不上就不再显示。
    private struct Local { let base: [Route], page: SettingsPage }

    private var pages: Binding<[SettingsPage]> {
        Binding {
            let routes = store.path.map(SettingsPage.route)
            guard let local, local.base == store.path else { return routes }
            return routes + [local.page]
        } set: { next in
            let routes = next.compactMap { page -> Route? in if case .route(let route) = page { route } else { nil } }
            local = next.count > routes.count ? next.last.map { Local(base: routes, page: $0) } : nil
            if store.path != routes { store.path = routes }
        }
    }

    var body: some View {
        NavigationStack(path: pages) {
            Form {
                if let user = store.user {
                    Section { AccountEntry(user: user) }
                }
                Section {
                    NavigationLink(value: SettingsPage.route(.bills)) { SettingRow("导入账单", icon: "square.and.arrow.down") }
                    Button(action: sync) {
                        HStack(spacing: 12) {
                            SettingRow("立即刷新", icon: "arrow.clockwise", value: syncing ? nil : "\(store.syncedAt) 已同步")
                            if syncing { ProgressView().controlSize(.small) }
                        }.contentShape(.rect)
                    }.disabled(syncing)
                }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
                Section {
                    NavigationLink(value: SettingsPage.look) {
                        SettingRow("外观与图标", icon: "circle.lefthalf.filled", value: appearances[min(max(appearance, 0), 2)])
                    }
                    if store.origoAccount {
                        NavigationLink(value: SettingsPage.ai) {
                            SettingRow("元知 AI", icon: "bubble.left.and.text.bubble.right", value: "可直接使用")
                        }
                    }
                    NavigationLink(value: SettingsPage.server) {
                        SettingRow("服务器", icon: "server.rack", value: store.official ? "官方" : "自建")
                    }
                }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
                Section {
                    NavigationLink(value: SettingsPage.mcp) { SettingRow("MCP 接入", icon: "point.3.connected.trianglepath.dotted") }
                    NavigationLink(value: SettingsPage.shortcut) { SettingRow("快捷指令", icon: "square.2.layers.3d") }
                }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
                Section {
                    Button { leaving = true } label: {
                        Text("退出登录").foregroundStyle(Color.danger).frame(maxWidth: .infinity, minHeight: 44).contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .confirmationDialog(store.needsSetup ? "退出后需要重新输入原访问码，流水仍保存在账本中。" : "退出后需要重新登录，流水仍保存在账本中。", isPresented: $leaving, titleVisibility: .visible) {
                        Button("退出登录", role: .destructive) { store.logout() }
                    }
                }.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
            }
            .ledgerList().listSectionSpacing(20).navigationTitle("设置")
            .navigationDestination(for: SettingsPage.self) { page in
                switch page {
                case .look: LookView()
                case .ai: AIView()
                case .mcp: MCPView()
                case .shortcut: ShortcutView()
                case .server: ServerView()
                case .email: EmailView()
                case .devices: DevicesView(list: devices)
                case .activity: ActivityView(list: devices)
                case .route(let route):
                    switch route {
                    case .bills: ImportView()
                    case .setup: SetupView()
                    case .account: AccountView(devices: devices)
                    case .profile: ProfileView()
                    case .password: PasswordView()
                    case .recovery: RenewRecoveryView()
                    }
                }
            }
        }
        // 外部跳转接管后，不再回到之前打开的页面。
        .onChange(of: pages.wrappedValue) { if let local, local.base != store.path { self.local = nil } }
    }

    private func sync() {
        syncing = true
        Task { if await store.refresh(profile: store.origoAccount) { store.toast = "已是最新" }; syncing = false }
    }
}

private struct LookView: View {
    @AppStorage("appearance") private var appearance = 0
    var body: some View {
        Form {
            Section("主题") {
                Picker("主题", selection: $appearance) {
                    ForEach(appearances.indices, id: \.self) { Text(appearances[$0]).tag($0) }
                }.pickerStyle(.inline).labelsHidden()
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            IconSection()
        }
        .ledgerList().navigationTitle("外观与图标").navigationBarTitleDisplayMode(.inline)
    }
}

struct ImportView: View {
    private enum Stage {
        case pick, reading, preview(ImportResult), done(ImportResult, String?), failed(String)
        /// 正在核对或等待确认，期间不能换账本。
        var active: Bool { switch self { case .reading, .preview: true; case .pick, .done, .failed: false } }
    }
    @Environment(Store.self) private var store
    @State private var stage: Stage = .pick
    @State private var file: IncomingFile?
    @State private var choosing = false
    @State private var include = Set<Int>()
    @State private var busy = false
    @State private var error: String?
    /// 本页的标识。换账本或重新打开页面后，之前的核对结果不再属于这里。
    @State private var me = UUID()
    static let types = [UTType.commaSeparatedText, UTType("org.openxmlformats.spreadsheetml.sheet")].compactMap { $0 }

    var body: some View {
        Form {
            Section { LabeledContent("导入到", value: store.book.name) }.listRowBackground(Color.card)
            switch stage {
            case .pick:
                ContentUnavailableView {
                    Label("选择账单文件", systemImage: "doc.text")
                } description: { Text("支持微信支付、支付宝等账单的 CSV 和 XLSX，也可以从“文件”分享过来。先预览，确认后再导入。") } actions: {
                    Button("选择文件") { choosing = true }.buttonStyle(.glassProminent)
                }.listRowBackground(Color.clear)
            case .reading:
                HStack(spacing: 12) { ProgressView(); Text("正在核对账单") }.listRowBackground(Color.card)
            case .failed(let message):
                Section {
                    Label(message, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger)
                    if let file { Button("重试") { read(file) } }
                    Button("换一个文件") { choosing = true }
                }.listRowBackground(Color.card)
            case .preview(let result): preview(result)
            case .done(let result, let month):
                Section {
                    Label("已导入 \(result.added) 笔", systemImage: "checkmark.circle.fill").font(.headline)
                    if result.skipped > 0 { Text("跳过 \(result.skipped) 笔，没有重复计入。").foregroundStyle(Color.quiet) }
                    if let month { Button("查看明细") { store.month = month; store.filter = LedgerFilter(); store.page = .ledger } }
                    Button("继续导入") { move(.pick); choosing = true }
                }.listRowBackground(Color.card)
                notes(result.warnings)
            }
        }
        .ledgerList().navigationTitle("导入账单").navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(busy)
        .fileImporter(isPresented: $choosing, allowedContentTypes: Self.types) { result in
            do { read(try readBill(result.get())) } catch { move(.failed((error as? APIError)?.message ?? "没有读出这个文件，请重新选择。")) }
        }
        .onAppear { if store.importOwner != me { store.importOwner = nil } }
        .onChange(of: store.incoming, initial: true) {
            guard let incoming = store.incoming, !busy else { return }
            store.incoming = nil
            read(incoming)
        }
    }

    @ViewBuilder private func preview(_ result: ImportResult) -> some View {
        let count = result.added + include.count
        Section {
            VStack(alignment: .leading, spacing: 6) {
                Text(count > 0 ? "将新增 \(count) 笔流水" : (result.similar.isEmpty ? "没有需要新增的流水" : "请核对相似流水")).font(.title3.weight(.semibold))
                Text(file?.name ?? "").font(.footnote).foregroundStyle(Color.quiet)
                if result.skipped > include.count { Text("跳过 \(result.skipped - include.count) 笔。").font(.subheadline) }
            }
            if let error { Text(error).foregroundStyle(Color.danger) }
            if count > 0 {
                Button { commit(result) } label: { HStack { Text("导入 \(count) 笔").fontWeight(.semibold); if busy { Spacer(); ProgressView() } } }.disabled(busy)
            }
            Button("换一个文件") { choosing = true }.disabled(busy)
        }.listRowBackground(Color.card)
        if !result.similar.isEmpty {
            Section {
                ForEach(result.similar) { pair in
                    Toggle(isOn: Binding(get: { include.contains(pair.id) }, set: { selected in
                        if selected { include.insert(pair.id) } else { include.remove(pair.id) }
                    })) {
                        VStack(alignment: .leading, spacing: 5) {
                            Text("\(pair.item.kind.name) \(Money.full(pair.item.cents))").fontWeight(.medium)
                            Text("导入 · \(pair.item.merchant) · \(pair.item.time.prefix(16).replacingOccurrences(of: "T", with: " "))")
                            Text("\(sourceLabel(pair.previous.source)) · \(deviceLabel(pair.previous.device)) · \(pair.previous.merchant) · \(pair.previous.time.prefix(16).replacingOccurrences(of: "T", with: " "))").foregroundStyle(Color.quiet)
                        }.font(.subheadline)
                    }.disabled(busy)
                }
            } header: { Text("金额相同、时间相近，确认是另一笔才开启导入。") }
            .listRowBackground(Color.card)
        }
        notes(result.warnings)
        if !result.rows.isEmpty {
            Section(result.added > result.rows.count ? "待新增的前 \(result.rows.count) 笔" : "待新增的流水") {
                ForEach(Array(result.rows.enumerated()), id: \.offset) { _, row in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(alignment: .firstTextBaseline) { Text(row.merchant); Spacer(); Text(row.signed).monospacedDigit().layoutPriority(1) }
                        Text("\(row.day) \(row.clock) · \(row.kind.name) · \(row.category)").font(.footnote).foregroundStyle(Color.quiet)
                    }
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
        }
    }
    @ViewBuilder private func notes(_ list: [String]) -> some View {
        if !list.isEmpty {
            Section("\(list.count) 条提醒，不影响导入") { ForEach(Array(list.enumerated()), id: \.offset) { Text($1).font(.subheadline) } }
                .listRowBackground(Color.warnSoft)
        }
    }

    private func move(_ next: Stage) {
        stage = next
        if next.active { store.importOwner = me } else if store.importOwner == me { store.importOwner = nil }
    }
    private func read(_ next: IncomingFile, notice: String? = nil) {
        file = next; error = nil; include.removeAll(); move(.reading)
        let ticket = store.session, api = store.api
        Task {
            do {
                let result = try await api.importFile(next.data, name: next.name, commit: false)
                guard ticket == store.session, store.importOwner == me else { return }
                if file == next { error = notice; move(.preview(result)) }
            } catch let e as APIError {
                guard ticket == store.session else { return }
                if e.status == 401 { store.unauthorized() } else if file == next, store.importOwner == me { move(.failed(e.message)) }
            } catch { if ticket == store.session, store.importOwner == me { move(.failed("没有读出这个文件，请重新选择。")) } }
        }
    }
    private func commit(_ preview: ImportResult) {
        // 仍持有核对权，说明从核对到提交没有换过账本。
        guard let file, !busy, store.importOwner == me else { return }
        busy = true; error = nil
        store.writes += 1
        let ticket = store.session, api = store.api, include = include
        Task {
            defer { busy = false; store.writes -= 1 }
            do {
                let result = try await api.importFile(file.data, name: file.name, commit: true, revision: preview.revision, include: include)
                guard ticket == store.session else { return }
                await store.refresh()
                guard ticket == store.session else { return }
                move(.done(result, result.month))
            } catch let e as APIError {
                guard ticket == store.session else { return }
                if e.status == 401 { return store.unauthorized() }
                if e.status == 409 {
                    read(file, notice: "账本已更新，已重新预览。请再次核对后导入。")
                } else { error = e.message + " 可重试，已导入的不会重复。" }
                await store.refresh()
            } catch { if ticket == store.session { self.error = "导入没有完成，请重试。" } }
        }
    }
}
