import SwiftUI

// MARK: 共用

private extension String {
    var tidy: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

/// 离开前台时盖住密码和一次性的码，不留在多任务画面里。
private struct Shield: ViewModifier {
    @Environment(\.scenePhase) private var scene
    func body(content: Content) -> some View {
        content.overlay {
            if scene != .active {
                ZStack {
                    Color.page
                    Image(systemName: "lock").font(.title).fontWeight(.light).foregroundStyle(Color.quiet)
                }
                .ignoresSafeArea().accessibilityHidden(true)
            }
        }
    }
}

/// 复制后短暂显示结果，可以重复复制。
private struct CopyButton: View {
    let title: String, done: String
    let copy: () -> Void
    @State private var count = 0
    @State private var copied = false
    var body: some View {
        Button {
            copy()
            count += 1
            withAnimation(.snappy) { copied = true }
            AccessibilityNotification.Announcement(done).post()
        } label: {
            Label { Text(copied ? done : title).foregroundStyle(Color.clayText) } icon: {
                SettingIcon(name: copied ? "checkmark" : "doc.on.doc").contentTransition(.symbolEffect(.replace))
            }
        }
        .sensoryFeedback(.success, trigger: count)
        .task(id: count) {
            guard count > 0 else { return }
            try? await Task.sleep(for: .seconds(3))
            if !Task.isCancelled { withAnimation(.snappy) { copied = false } }
        }
    }
}

/// 服务地址和复制按钮。地址不含凭证，可以正常复制。
private struct AddressRows: View {
    let title: String, url: URL
    var body: some View {
        Label {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.footnote).foregroundStyle(Color.quiet)
                Text(verbatim: url.absoluteString).foregroundStyle(Color.ink).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
            }.alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
        } icon: { SettingIcon(name: "link") }
        CopyButton(title: "复制地址", done: "地址已复制") { UIPasteboard.general.string = url.absoluteString }
    }
}

/// 默认收起的步骤说明。
private struct Guide: View {
    let title: String, icon: String
    let steps: [String]
    var body: some View {
        DisclosureGroup {
            VStack(alignment: .leading, spacing: 12) {
                ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                    HStack(alignment: .firstTextBaseline, spacing: 10) {
                        Text(verbatim: "\(index + 1)").monospacedDigit().foregroundStyle(Color.quiet)
                        Text(step).foregroundStyle(Color.ink).fixedSize(horizontal: false, vertical: true)
                    }.accessibilityElement(children: .combine)
                }
            }
            .font(.subheadline).padding(.vertical, 6)
        } label: { SettingRow(title, icon: icon) }
    }
}

/// 元知账号填元知密码和可不填的二步验证码，自建服务器填本地密码。
private struct IdentityFields: View {
    let origo: Bool
    @Binding var password: String
    @Binding var code: String
    var focus: FocusState<AccountField?>.Binding
    let tried: Bool
    let submit: () -> Void
    var body: some View {
        AccountInput(title: origo ? "元知密码" : "当前密码", text: $password, field: .current, focus: focus, secret: true, content: .password,
                     error: tried ? AccountRule.filled(password, origo ? "请填写元知密码" : "请填写当前密码") : nil, next: origo ? .otp : nil, submit: submit)
        if origo {
            AccountInput(title: "二步验证码（未开启可不填）", text: $code, field: .otp, focus: focus, content: .oneTimeCode, submit: submit)
        }
    }
}

/// 只显示这一次的码。只留在内存，关闭即清除。
private struct SecretView: View {
    let title: String, code: String, copy: String, intro: String, note: String
    var template: URL? = nil
    let close: () -> Void
    var body: some View {
        Form {
            Section {
                Text(verbatim: code).font(.body.monospaced().weight(.medium)).privacySensitive()
                    .fixedSize(horizontal: false, vertical: true).padding(.vertical, 8)
                CopyButton(title: copy, done: "已复制，5 分钟后清除") {
                    // 只留在本机剪贴板，不经通用剪贴板同步。
                    UIPasteboard.general.setItems([["public.utf8-plain-text": code]], options: [.localOnly: true, .expirationDate: Date.now.addingTimeInterval(300)])
                }
                if let template {
                    ShareLink(item: template, preview: SharePreview("付款记账")) {
                        SettingRow("保存付款记账模板", icon: "square.and.arrow.up")
                    }
                }
            } header: {
                Text(intro).font(.body).foregroundStyle(Color.quiet).textCase(nil).padding(.bottom, 8)
            } footer: { Text(note) }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            Section {
                Button(action: close) { Text("我已填好，关闭").fontWeight(.semibold).frame(maxWidth: .infinity, minHeight: 38) }.buttonStyle(.glassProminent)
            }.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
        }
        .ledgerList().navigationTitle(title).navigationBarTitleDisplayMode(.inline)
    }
}

/// 还没有登录账号时没有密码可以验证，先去设置。
private struct SetupFirst: View {
    @Environment(Store.self) private var store
    var body: some View {
        Section {
            Button { store.openSetup() } label: { SettingRow("设置登录账号", icon: "person.crop.circle.badge.plus") }
        } footer: { Text("生成前需要验证密码，请先设置登录账号。") }
            .listRowBackground(Color.card)
    }
}

// MARK: MCP 接入

private enum GrantTimeScope: Int, CaseIterable, Identifiable {
    case month, year, all
    var id: Self { self }
    var name: String { switch self { case .month: "指定月份"; case .year: "指定年份"; case .all: "不限时间" } }
}

private enum GrantPreset: Int, CaseIterable, Identifiable {
    case read, create, categorize, manage, full, custom
    var id: Self { self }
    var name: String {
        switch self {
        case .read: "只读"
        case .create: "记账"
        case .categorize: "整理分类"
        case .manage: "记账与改账"
        case .full: "完全读写"
        case .custom: "自定义"
        }
    }
    var perms: AgentPermissions? {
        switch self {
        case .read: AgentPermissions()
        case .create: AgentPermissions(canCreate: true)
        case .categorize: AgentPermissions(canCategorize: true)
        case .manage: AgentPermissions(canCreate: true, canCategorize: true, canEdit: true)
        case .full: AgentPermissions(canCreate: true, canCategorize: true, canEdit: true, canDelete: true, canReadNotes: true)
        case .custom: nil
        }
    }
    static func match(_ p: AgentPermissions) -> GrantPreset {
        for preset in [GrantPreset.read, .create, .categorize, .manage, .full] where preset.perms == p {
            return preset
        }
        return .custom
    }
}

private func grantPeriodLabel(_ period: String) -> String {
    if period == "all" { return "全部时间" }
    if period.count == 4 { return "\(period)年" }
    return Day.monthName(period)
}

struct MCPView: View {
    @Environment(Store.self) private var store
    // 换账本或会话就重建，旧列表和在途结果不再显示。
    var body: some View { MCPPage(book: store.book).id("\(store.session)-\(store.book.id)") }
}

private struct MCPPage: View {
    let book: Book
    @Environment(Store.self) private var store
    @State private var grants: [AgentGrant]?
    @State private var loader = Submission()
    @State private var job = Submission()
    @State private var adding = false
    @State private var removing: AgentGrant?

    var body: some View {
        Form {
            Section {
                AddressRows(title: "服务地址", url: store.api.mcpURL)
                Guide(title: "接入说明", icon: "info.circle", steps: [
                    "在支持远程 MCP 的应用里新建连接，传输方式选 Streamable HTTP，填入服务地址。",
                    "认证方式选 Bearer Token，填入授权码。需要手写请求头时，用 Authorization: Bearer 加空格和授权码。",
                    "记元不使用 OAuth。只支持 OAuth 或本地命令的应用暂时不能接入。",
                    "每个应用单独授权。授权码只填在密钥栏，不要发到对话里。"
                ])
            } footer: { Text("让你信任的智能体查询、记账或整理账本。") }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            if store.needsSetup { SetupFirst() } else {
                Section {
                    Button { adding = true } label: { SettingRow("新建授权", icon: "plus") }
                }.listRowBackground(Color.card).disabled(job.busy)
            }
            Section {
                if let error = job.error { Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger) }
                if let grants {
                    ForEach(grants, id: \.id) { row($0) }
                    if grants.isEmpty, loader.error == nil { Text("还没有有效授权。").foregroundStyle(Color.quiet) }
                }
                if let error = loader.error {
                    Text(error).foregroundStyle(Color.danger)
                    Button("重试", action: reload)
                } else if grants == nil {
                    HStack(spacing: 12) { ProgressView(); Text("正在读取授权").foregroundStyle(Color.quiet) }
                }
            } header: { Text("“\(store.latest(book).name)”及全账本授权") } footer: {
                if store.origoAccount { Text("在元知修改密码不会撤销这些授权，需要在这里撤销。") }
            }
            .listRowBackground(Color.card).listRowSeparatorTint(.hairline).disabled(job.busy)
        }
        .ledgerList().listSectionSpacing(20).navigationTitle("MCP 接入").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("刷新授权", systemImage: "arrow.clockwise", action: reload).disabled(loader.busy || job.busy)
            }
        }
        .onAppear(perform: reload)
        // 没收到结果时授权也可能已经生成，关闭后总是重新读取。
        .sheet(isPresented: $adding, onDismiss: reload) { GrantSheet(book: book) }
        .confirmationDialog("撤销“\(removing?.name ?? "")”的授权？", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible, presenting: removing) { item in
            Button("撤销授权", role: .destructive) { revoke(item) }
        } message: { _ in Text("授权码立即失效，再次使用需要重新授权。") }
    }

    private func row(_ item: AgentGrant) -> some View {
        let prefix = item.allBooks ? "全部账本 · " : ""
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: item.name).foregroundStyle(Color.ink)
                Text("\(prefix)\(grantPeriodLabel(item.month)) · \(item.permissions.summary)").font(.footnote).foregroundStyle(Color.quiet)
                Text("\(Day.text(Date(timeIntervalSince1970: Double(item.expiresAt))).prefix(16).replacingOccurrences(of: "T", with: " ")) 到期")
                    .font(.footnote).monospacedDigit().foregroundStyle(Color.quiet)
            }.accessibilityElement(children: .combine)
            Spacer(minLength: 0)
            Button { removing = item } label: {
                Text("撤销").foregroundStyle(Color.danger).fixedSize().frame(minWidth: 44, minHeight: 44).contentShape(.rect)
            }.buttonStyle(.borderless).accessibilityLabel("撤销\(item.name)的授权")
        }
    }
    private func reload() {
        loader.cancel()
        loader.run(store) { try await $0.grants() } done: { list in
            guard store.book.id == book.id else { return }
            withAnimation(UIAccessibility.isReduceMotionEnabled ? nil : .snappy) { grants = list.filter { $0.allBooks || $0.bookId == book.id } }
        }
    }
    private func revoke(_ item: AgentGrant) {
        job.run(store, unsure: "授权可能已撤销，请刷新核对。") { try await $0.revokeGrant(item.id) } done: {
            guard store.book.id == book.id else { return }
            grants?.removeAll { $0.id == item.id }
            store.toast = "授权已撤销"
            reload()
        }
    }
}

private struct GrantSheet: View {
    let book: Book
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var allBooks = false
    @State private var timeScope = GrantTimeScope.month
    @State private var month = ""
    @State private var year = ""
    @State private var preset = GrantPreset.read
    @State private var perms = AgentPermissions()
    @State private var hours = 24
    @State private var password = ""
    @State private var code = ""
    @State private var token: String?
    @State private var tried = false
    @State private var picking = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    private var periodValue: String {
        switch timeScope {
        case .month: month
        case .year: year
        case .all: "all"
        }
    }

    private var nameError: String? {
        name.tidy.isEmpty ? "请填写应用名" : name.tidy.unicodeScalars.count > 40 ? "最多 40 个字" : nil
    }

    private var yearInt: Int { Int(year) ?? Int(store.month.prefix(4)) ?? 2026 }

    var body: some View {
        NavigationStack {
            if let token {
                let scopeText = "\(allBooks ? "全部账本" : store.latest(book).name) · \(grantPeriodLabel(periodValue)) · \(perms.summary)"
                SecretView(title: "保存授权码", code: token, copy: "复制授权码",
                           intro: "把授权码填进“\(name.tidy)”的 Bearer Token 栏。只显示这一次。",
                           note: "\(scopeText)。丢失后请撤销，再重新授权。") { dismiss() }
            } else { form }
        }
        .modifier(Shield()).tint(.clay)
        .interactiveDismissDisabled(job.busy || token != nil)
        .onAppear {
            if month.isEmpty { month = store.month }
            if year.isEmpty { year = String(store.month.prefix(4)) }
        }
        // 验证码只能用一次，失败后重新填写。
        .onChange(of: job.error) { if job.error != nil { code = "" } }
        .onChange(of: preset) {
            if let p = preset.perms { perms = p }
        }
    }

    private var form: some View {
        Form {
            Section {
                AccountInput(title: "应用名", text: $name, field: .name, focus: $focus, error: tried ? nameError : nil, next: .current, submit: submit)
                Picker("账本范围", selection: $allBooks) {
                    Text("仅“\(store.latest(book).name)”").tag(false)
                    Text("全部账本").tag(true)
                }
                Picker("时间范围", selection: $timeScope) {
                    ForEach(GrantTimeScope.allCases) { Text($0.name).tag($0) }
                }
                if timeScope == .month {
                    Button { focus = nil; picking = true } label: {
                        LabeledContent { Text(month.isEmpty ? "" : Day.monthName(month)).foregroundStyle(Color.clayText) } label: { Text("月份").foregroundStyle(Color.ink) }
                            .contentShape(.rect)
                    }
                    .popover(isPresented: $picking) { MonthPicker(current: month) { month = $0 }.presentationCompactAdaptation(.popover) }
                } else if timeScope == .year {
                    Stepper("\(yearInt) 年", value: Binding(get: { yearInt }, set: { year = String(max(1000, min(9999, $0))) }), in: 2000...2100)
                }
                Picker("有效期", selection: $hours) {
                    Text("24 小时").tag(24); Text("7 天").tag(168); Text("30 天").tag(720); Text("90 天").tag(2160); Text("365 天").tag(8760)
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            Section {
                Picker("权限预设", selection: $preset) { ForEach(GrantPreset.allCases) { Text($0.name).tag($0) } }
                Toggle("新增流水", isOn: permBinding(\.canCreate))
                Toggle("整理分类", isOn: permBinding(\.canCategorize))
                Toggle("修改流水与确认到账", isOn: permBinding(\.canEdit))
                Toggle("软删除流水", isOn: permBinding(\.canDelete))
                Toggle("读取和修改备注", isOn: permBinding(\.canReadNotes))
                if perms.hasWrite {
                    Label("智能体持有写入授权后可直接提交，记元不会逐次弹窗，所有写入均记入安全记录。", systemImage: "exclamationmark.triangle")
                        .font(.subheadline).foregroundStyle(Color.warnInk).listRowBackground(Color.warnSoft)
                } else {
                    Text(perms.canReadNotes
                         ? "只读权限，可查看授权范围内的汇总、明细、备注、分类和待收款。"
                         : "只读权限，可查看授权范围内的汇总、明细、分类和待收款，看不到备注。")
                        .font(.subheadline).foregroundStyle(Color.quiet)
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            Section {
                IdentityFields(origo: store.origoAccount, password: $password, code: $code, focus: $focus, tried: tried, submit: submit)
            } footer: { Text("密码仅用于本次验证。") }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            Section {
                if let error = job.error { Text(error).font(.subheadline).foregroundStyle(Color.danger) }
                Button(action: submit) {
                    ZStack { if job.busy { ProgressView() } else { Text("生成授权码").fontWeight(.semibold) } }.frame(maxWidth: .infinity, minHeight: 38)
                }.buttonStyle(.glassProminent)
            }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
        }
        .disabled(job.busy)
        .ledgerList().listSectionSpacing(20).scrollDismissesKeyboard(.interactively)
        .navigationTitle("新建授权").navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(job.busy) } }
    }

    private func permBinding(_ keyPath: WritableKeyPath<AgentPermissions, Bool>) -> Binding<Bool> {
        Binding(
            get: { perms[keyPath: keyPath] },
            set: { val in
                var next = perms
                next[keyPath: keyPath] = val
                if keyPath == \.canEdit && val { next.canCategorize = true }
                if keyPath == \.canCategorize && !val { next.canEdit = false }
                perms = next
                preset = GrantPreset.match(next)
            }
        )
    }

    private func submit() {
        guard !job.busy else { return }
        tried = true
        if nameError != nil { focus = .name; return }
        if password.isEmpty { focus = .current; return }
        if !allBooks, store.book.id != book.id { job.error = "账本已切换，请关闭后重新授权。"; return }
        focus = nil
        let name = name.tidy, period = periodValue, allBooks = allBooks, perms = perms, hours = hours, bookId = book.id
        let password = password, code = store.origoAccount ? code.tidy : ""
        job.run(store, unsure: "授权可能已生成，请关闭后核对列表，撤销多余的授权。") {
            try await $0.grant(name: name, month: period, bookId: bookId, allBooks: allBooks, hours: hours, perms: perms, password: password, code: code)
        } done: { value in
            self.password = ""; self.code = ""
            if !allBooks, store.book.id != bookId { job.error = "账本已切换，请关闭后核对授权。"; return }
            token = value
        }
    }
}

// MARK: 快捷指令

private enum ShortcutAction: Identifiable {
    case create, rotate, stop
    var id: Self { self }
    var title: String { switch self { case .create: "生成专用码"; case .rotate: "轮换专用码"; case .stop: "停用快捷指令" } }
    var action: String { switch self { case .create: "生成"; case .rotate: "轮换"; case .stop: "停用" } }
    var note: String {
        switch self {
        case .create: "专用码只能记入个人账本，不能查看流水。如果在别处生成过，旧码会立即失效。"
        case .rotate: "旧码会立即失效。已经添加的快捷指令要换成新码才能继续记账。"
        case .stop: "旧码会立即失效，快捷指令不能再记账。已有流水不受影响。"
        }
    }
}

struct ShortcutView: View {
    @Environment(Store.self) private var store
    var body: some View { ShortcutPage().id(store.session) }
}

private struct ShortcutPage: View {
    @Environment(Store.self) private var store
    @Environment(\.openURL) private var openURL
    @State private var enabled: Bool?
    @State private var deviceId: Int?
    @State private var loader = Submission()
    @State private var sheet: ShortcutAction?

    private var personal: String { store.latest(.personal).name }
    private var status: String? {
        if let enabled { return enabled ? "已启用" : "未启用" }
        return loader.error == nil ? nil : "未读取"
    }

    var body: some View {
        Form {
            Section {
                HStack(spacing: 12) {
                    SettingRow("状态", icon: "checkmark.circle", value: status)
                    if status == nil { ProgressView().controlSize(.small) }
                }
                SettingRow("记入", icon: "book.closed", value: personal)
                if store.api.shortcutTemplate == nil, let deviceId {
                    Button {
                        UIPasteboard.general.string = String(deviceId)
                        store.toast = "已复制本机编号"
                    } label: {
                        SettingRow("本机编号", icon: "iphone", value: String(deviceId))
                    }.accessibilityHint("复制本机编号")
                }
                if let error = loader.error {
                    Text(error).foregroundStyle(Color.danger)
                    Button("重试", action: reload)
                }
            } footer: { Text("付款成功时轻点背面。只发送截图文字，退款先核对。") }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            if store.needsSetup { SetupFirst() } else { setup }
            Section {
                if store.api.shortcutTemplate == nil { Guide(title: "手动配置", icon: "list.number", steps: steps) }
                Guide(title: "轻点背面记账", icon: "hand.tap", steps: [
                    "在 iPhone 打开“设置 → 辅助功能 → 触控 → 轻点背面”。",
                    "选“轻点两下”，再选“付款记账”。",
                    "付款成功页还在屏幕上时，轻点两下手机背面。"
                ])
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            if enabled == true, !store.needsSetup {
                Section {
                    if store.api.shortcutTemplate != nil {
                        Button { sheet = .rotate } label: { SettingRow("更换配置码", icon: "key") }
                            .disabled(deviceId == nil)
                    }
                    Button(role: .destructive) { sheet = .stop } label: { Text("停用快捷指令").foregroundStyle(Color.danger) }
                } footer: { if store.origoAccount { Text("在元知修改密码不会停用专用码，需要在这里停用。") } }
                    .listRowBackground(Color.card)
            }
        }
        .ledgerList().listSectionSpacing(20).navigationTitle("快捷指令").navigationBarTitleDisplayMode(.inline)
        .onAppear(perform: reload)
        .sheet(item: $sheet, onDismiss: reload) { ShortcutSheet(kind: $0, device: store.api.shortcutTemplate == nil ? nil : deviceId) }
    }

    @ViewBuilder private var setup: some View {
        Section {
            if let template = store.api.shortcutTemplate {
                if enabled == false {
                    Button { sheet = .create } label: { SettingRow("配置付款记账", icon: "wand.and.stars") }
                        .disabled(deviceId == nil)
                } else if enabled == true {
                    ShareLink(item: template, preview: SharePreview("付款记账")) { SettingRow("保存付款记账模板", icon: "square.and.arrow.up") }
                }
            } else {
                AddressRows(title: "记账地址", url: store.api.shortcutURL)
                Button { sheet = enabled == true ? .rotate : .create } label: {
                    SettingRow(enabled == true ? "轮换专用码" : "生成专用码", icon: "key")
                }.disabled(enabled == nil)
            }
            Button {
                openURL(URL(string: "shortcuts://")!) { if !$0 { store.toast = "没有打开快捷指令，请确认已安装。" } }
            } label: {
                HStack(spacing: 12) {
                    SettingRow("打开快捷指令 App", icon: "square.2.layers.3d")
                    Image(systemName: "arrow.up.right").font(.footnote).foregroundStyle(Color.quiet).accessibilityHidden(true)
                }.contentShape(.rect)
            }
        } footer: {
            if store.api.shortcutTemplate != nil, enabled == true {
                Text("已安装的指令可继续用。新模板只需粘贴一次配置码。")
            }
        }
        .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
    }

    private var steps: [String] {
        [
            "在快捷指令 App 新建“付款记账”，依次添加“截屏”和“从图像中提取文本”。",
            "添加“获取 URL 内容”，填入记账地址，方法选 POST。",
            "添加头部 Authorization，值为 Bearer 加空格和专用码。",
            "请求体选 JSON。device_id 填本机编号，text 填提取的文本，request_id 填每次不同的编号，6 至 100 位，只用字母、数字、下划线或短横线。",
            "添加“显示通知”，内容用返回结果里的 message。"
        ]
    }
    private func reload() {
        loader.cancel()
        loader.run(store) { try await $0.shortcutStatus() } done: { enabled = $0.0; deviceId = $0.1 }
    }
}

private struct ShortcutSheet: View {
    let kind: ShortcutAction
    let device: Int?
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var code = ""
    @State private var secret: String?
    @State private var tried = false
    @State private var confirming = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    var body: some View {
        NavigationStack {
            if let secret {
                if let device, let template = store.api.shortcutTemplate {
                    SecretView(title: "添加付款记账", code: secret + "." + String(device), copy: "复制配置码",
                               intro: "复制配置码，保存模板到“文件”。打开模板，粘贴一次即可。",
                               note: "已包含本机编号。配置码只显示这一次，请勿转发。", template: template) { dismiss() }
                } else {
                    SecretView(title: "保存专用码", code: secret, copy: "复制专用码",
                               intro: "把专用码填进“付款记账”快捷指令。只显示这一次。",
                               note: "请勿转发已配置的快捷指令。") { dismiss() }
                }
            } else {
                AccountForm(title: kind.title, action: kind.action, note: kind.note, job: job, submit: submit) {
                    IdentityFields(origo: store.origoAccount, password: $password, code: $code, focus: $focus, tried: tried, submit: submit)
                }
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(job.busy) } }
                .alert(kind == .stop ? "停用快捷指令？" : "轮换专用码？", isPresented: $confirming) {
                    Button("取消", role: .cancel) {}
                    Button(kind == .stop ? "停用" : "轮换", role: .destructive, action: send)
                } message: { Text(kind.note) }
            }
        }
        .modifier(Shield()).tint(.clay)
        .interactiveDismissDisabled(job.busy || secret != nil)
        .onChange(of: job.error) { if job.error != nil { code = "" } }
    }

    private func submit() {
        guard !job.busy else { return }
        tried = true
        if password.isEmpty { focus = .current; return }
        focus = nil
        if kind == .create { send() } else { confirming = true }
    }
    private func send() {
        let revoke = kind == .stop, password = password, code = store.origoAccount ? code.tidy : ""
        job.run(store, unsure: revoke ? "专用码可能已停用，请关闭后核对状态。" : "旧码可能已失效，请重新生成一次。") { api in
            let value = try await api.changeShortcut(revoke: revoke, password: password, code: code)
            guard revoke || value?.isEmpty == false else { throw APIError(status: nil, message: "没有收到专用码。") }
            return value
        } done: { value in
            self.password = ""; self.code = ""
            if revoke { store.toast = "快捷指令已停用"; dismiss() } else { secret = value }
        }
    }
}
