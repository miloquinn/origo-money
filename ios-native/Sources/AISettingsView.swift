import SwiftUI

/// AI 模型设置：正在用哪个，用不了时换哪个。单个模型的开关、选模、测试和删除都在它自己的页面里。
struct AISettingsView: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    var presentedInSheet: Bool = false
    var onChanged: (() -> Void)? = nil

    @State private var settings = AIModelSettings()
    @State private var selectedSlot: AISlot = .vision
    @State private var origoStatus: OrigoAIStatus?
    @State private var loadingOrigo = false
    @State private var origoError: String?
    @State private var editMode: EditMode = .inactive
    @State private var sheet: Panel?
    @State private var saveError: String?
    @State private var confirmingResetUnavailable = false

    private enum Panel: Identifiable {
        case origo, add, edit(AIProvider)
        var id: String {
            switch self {
            case .origo: "origo"
            case .add: "add"
            case .edit(let item): "edit-" + item.id
            }
        }
    }

    private var slot: AISlot? { settings.separateModes ? selectedSlot : nil }
    private var ordered: [AIProvider] { settings.displayedProviders(for: slot, origoAccount: store.origoAccount) }
    private var current: AIProvider? { settings.current(for: slot, origoAccount: store.origoAccount) }
    private var sorting: Bool { editMode == .active && ordered.count > 1 }

    var body: some View {
        Form {
            if settings.unavailable {
                Section {
                    Label("无法读取原模型设置，请解锁手机后点下方重新读取。", systemImage: "exclamationmark.triangle")
                        .font(.subheadline)
                        .foregroundStyle(Color.danger)
                    Button("重新读取原配置") {
                        saveError = nil
                        settings = store.aiSettings()
                    }
                    Button("重置并覆盖原配置", role: .destructive) {
                        confirmingResetUnavailable = true
                    }
                }.listRowBackground(Color.card)
            }

            if let saveError {
                Section {
                    Label(saveError, systemImage: "exclamationmark.circle")
                        .font(.subheadline)
                        .foregroundStyle(Color.danger)
                }.listRowBackground(Color.card)
            }

            Group {
                if settings.separateModes {
                    Section {
                        Picker("当前配置", selection: $selectedSlot) {
                            ForEach(AISlot.allCases) { Text($0.title).tag($0) }
                        }
                        .pickerStyle(.segmented)
                        .listRowInsets(EdgeInsets())
                    }
                    .listRowBackground(Color.clear)
                }
                if sorting {
                    sortSection
                } else {
                    currentSection
                    backupSection
                    moreSection
                }
            }
            .disabled(settings.unavailable)
        }
        .ledgerList()
        .listSectionSpacing(20)
        .environment(\.editMode, $editMode)
        .navigationTitle("AI 模型")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if presentedInSheet, !sorting {
                ToolbarItem(placement: .cancellationAction) {
                    Button("完成") { dismiss() }
                }
            }
            if ordered.count > 1, !settings.unavailable {
                ToolbarItem(placement: .primaryAction) {
                    Button(sorting ? "排好了" : "排序") {
                        withAnimation(.snappy) { editMode = sorting ? .inactive : .active }
                    }
                }
            }
        }
        .onAppear {
            settings = store.aiSettings()
            if store.origoAccount, origoStatus == nil {
                Task { await refreshOrigo() }
            }
        }
        .sheet(item: $sheet) { panel in
            switch panel {
            case .origo:
                OrigoModelSheet(
                    slot: slot,
                    status: origoStatus,
                    loading: loadingOrigo,
                    loadError: origoError,
                    saveError: saveError,
                    enabled: settings.isEnabled(AIProvider.origoID, for: slot, origoAccount: store.origoAccount),
                    model: origoModel,
                    onRefresh: { Task { await refreshOrigo() } },
                    onEnable: { persist(settings.normalized(origoAccount: store.origoAccount).settingEnabled($0, id: AIProvider.origoID, for: slot)) },
                    onSelect: selectOrigoModel
                )
            case .add:
                AddModelSheet { created, _ in
                    commit(settings.adding(created, origoAccount: store.origoAccount))
                }
            case .edit(let item):
                NavigationStack {
                    AIProviderForm(
                        mode: .edit(item),
                        slot: slot,
                        enabled: settings.isEnabled(item.id, for: slot, origoAccount: store.origoAccount),
                        close: { sheet = nil },
                        onSave: { commit(settings.updating($0, enabled: $1, for: slot, origoAccount: store.origoAccount)) },
                        onDelete: { commit(settings.removing(item.id, origoAccount: store.origoAccount)) }
                    )
                }
                .tint(.clay)
            }
        }
        .confirmationDialog("确认清空原有模型配置？", isPresented: $confirmingResetUnavailable, titleVisibility: .visible) {
            Button("清空并重置", role: .destructive) {
                persist(AIModelSettings.initial(origoAccount: store.origoAccount))
            }
        } message: {
            Text("原有无法读取的自定义模型和 Key 将被移除，无法恢复。")
        }
    }

    // MARK: 正在使用

    private var currentSection: some View {
        Section {
            if let current {
                row(current)
            } else {
                VStack(alignment: .leading, spacing: 3) {
                    Text("没有可用的模型").foregroundStyle(Color.ink)
                    Text("添加或启用一个，才能截屏识图和对话记账。").font(.footnote).foregroundStyle(Color.quiet)
                }
                .padding(.vertical, 4)
            }
        } header: {
            Text("正在使用")
        } footer: {
            // 合并设置时，排在最前的模型可能只会文字，截图其实交给了后面的。
            if slot == nil, let current, !current.supportsVision {
                if let eyes = settings.current(for: .vision, origoAccount: store.origoAccount) {
                    Text("\(current.displayName) 不能识图，截图会交给「\(eyes.displayName)」。")
                } else {
                    Text("\(current.displayName) 不能识图，截屏记账还需要一个能识图的模型。")
                }
            }
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    // MARK: 备用

    private var backupSection: some View {
        let others = ordered.filter { $0.id != current?.id }
        return Section {
            ForEach(others) { row($0) }
            Button { sheet = .add } label: {
                HStack(spacing: 12) {
                    ModelBadge(symbol: "plus", accent: true)
                    Text(current == nil ? "添加模型" : "添加备用模型").foregroundStyle(Color.clayText)
                }
            }
        } header: {
            Text(current == nil ? "全部模型" : "备用")
        } footer: {
            if let current {
                let spare = settings.runnableProviders(for: slot ?? .chat, origoAccount: store.origoAccount).count > 1
                Text(spare ? "\(current.displayName) 用不了时，自动换备用模型。" : "添加后，\(current.displayName) 用不了时会自动换过去。")
            }
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    private func row(_ provider: AIProvider) -> some View {
        let on = settings.isEnabled(provider.id, for: slot, origoAccount: store.origoAccount)
        let note = provider.isOrigo ? origoNote(enabled: on) : (text: provider.note(enabled: on || (slot == .vision && !provider.supportsVision)), color: Color.quiet)
        return Button {
            saveError = nil
            sheet = provider.isOrigo ? .origo : .edit(provider)
        } label: {
            ModelRow(
                badge: provider.isOrigo ? ModelBadge(symbol: "sparkles", accent: on) : ModelBadge(letterOf: provider.displayName),
                title: provider.displayName, note: note.text, noteColor: note.color, dimmed: !on
            )
        }
    }

    private var origoModel: String {
        ordered.first(where: \.isOrigo)?.model ?? "auto"
    }

    private func origoNote(enabled: Bool) -> (text: String, color: Color) {
        guard enabled else { return ("已停用", .quiet) }
        let id = origoModel
        let name = id == "auto" ? "自动选择" : origoStatus?.models.first { $0.id == id }?.label ?? id
        guard let status = origoStatus else {
            if loadingOrigo { return ("正在查询额度…", .quiet) }
            return origoError == nil ? (name, .quiet) : ("\(name) · 没查到额度", .quiet)
        }
        if status.hasQuota { return ("\(name) · 剩余 \(status.pointsText) 积分", .quiet) }
        return (settings.spentNote(for: slot, origoAccount: store.origoAccount), .warnInk)
    }

    // MARK: 排序

    private var sortSection: some View {
        Section {
            ForEach(ordered) { provider in
                Text(verbatim: provider.displayName).foregroundStyle(Color.ink).padding(.vertical, 6)
            }
            .onMove(perform: moveProviders)
        } footer: {
            Text("拖动调整，从上到下依次使用。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    // MARK: 更多

    private var moreSection: some View {
        Section {
            Toggle(isOn: Binding(
                get: { settings.autoRecordQuickCapture },
                set: { next in
                    var updated = settings
                    updated.autoRecordQuickCapture = next
                    persist(updated)
                }
            )) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("已付款的单笔自动入账").foregroundStyle(Color.ink)
                    Text("待支付和退款仍要你确认").font(.footnote).foregroundStyle(Color.quiet)
                }
            }
            Toggle(isOn: Binding(get: { settings.separateModes }, set: setSeparate)) {
                Text("识图和对话用不同模型").foregroundStyle(Color.ink)
            }
        } header: {
            Text("更多")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    // MARK: 状态修改与持久化

    private func persist(_ next: AIModelSettings) { saveError = commit(next) }

    /// 保存成功返回 nil，失败返回原因。填写页用它决定要不要留在原处，不在主页面留下提示。
    private func commit(_ next: AIModelSettings) -> String? {
        let clean = next.normalized(origoAccount: store.origoAccount)
        do {
            try store.saveAISettings(clean)
            settings = clean
            onChanged?()
            return nil
        } catch {
            return (error as? APIError)?.message ?? "保存失败，请重试。"
        }
    }

    private func setSeparate(_ next: Bool) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        updated.separateModes = next
        if next {
            let baseOrder = updated.providers.map(\.id)
            if updated.visionOrder.isEmpty { updated.visionOrder = baseOrder }
            if updated.chatOrder.isEmpty { updated.chatOrder = baseOrder }
            // 继承合并模式下被禁用的渠道，避免切换时静默重新开启已关闭模型。
            let globallyDisabled = Set(updated.providers.filter { !$0.enabled }.map(\.id))
            updated.visionDisabled.formUnion(globallyDisabled)
            updated.chatDisabled.formUnion(globallyDisabled)
            if let origo = updated.providers.first(where: \.isOrigo) {
                if updated.origoVisionModel == "auto" { updated.origoVisionModel = origo.model }
                if updated.origoChatModel == "auto" { updated.origoChatModel = origo.model }
            }
        }
        withAnimation(.snappy) { persist(updated) }
    }

    private func selectOrigoModel(_ id: String) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        switch slot {
        case .vision: updated.origoVisionModel = id
        case .chat: updated.origoChatModel = id
        case nil: if let index = updated.providers.firstIndex(where: \.isOrigo) { updated.providers[index].model = id }
        }
        persist(updated)
    }

    private func moveProviders(from source: IndexSet, to destination: Int) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        switch slot {
        case .vision: updated.visionOrder.move(fromOffsets: source, toOffset: destination)
        case .chat: updated.chatOrder.move(fromOffsets: source, toOffset: destination)
        case nil:
            updated.providers.move(fromOffsets: source, toOffset: destination)
            updated.visionOrder = updated.providers.map(\.id)
            updated.chatOrder = updated.providers.map(\.id)
        }
        persist(updated)
    }

    private func refreshOrigo() async {
        guard !loadingOrigo else { return }
        loadingOrigo = true
        origoError = nil
        defer { loadingOrigo = false }
        do {
            origoStatus = try await store.api.origoAIStatus()
        } catch {
            origoError = (error as? APIError)?.message ?? "暂时无法查询元知 AI 额度"
        }
    }
}

private extension OrigoAIStatus {
    var pointsText: String { String(format: "%.2f", availablePoints) }
}

// MARK: 列表行

private struct ModelBadge: View {
    var symbol: String?
    var letter = ""
    var accent = false
    @ScaledMetric(relativeTo: .body) private var side: CGFloat = 34

    init(symbol: String, accent: Bool) { self.symbol = symbol; self.accent = accent }
    init(letterOf name: String, accent: Bool = false) { letter = String(name.prefix(1)).uppercased(); self.accent = accent }

    var body: some View {
        Group {
            if let symbol { Image(systemName: symbol) } else { Text(verbatim: letter) }
        }
        .font(.subheadline.weight(.medium))
        .foregroundStyle(accent ? Color.clayText : Color.quiet)
        .frame(width: side, height: side)
        .background(accent ? Color.clay.opacity(0.15) : Color.track, in: .circle)
        .accessibilityHidden(true)
    }
}

private struct ModelRow: View {
    let badge: ModelBadge
    let title: String, note: String
    var tag: String?
    var noteColor = Color.quiet
    var dimmed = false
    /// 放进 NavigationLink 时系统自带箭头。
    var chevron = true

    var body: some View {
        HStack(spacing: 12) {
            badge
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(verbatim: title).foregroundStyle(dimmed ? Color.quiet : Color.ink).lineLimit(2)
                    if let tag {
                        Text(tag)
                            .font(.caption)
                            .foregroundStyle(Color.clayText)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Color.clay.opacity(0.15), in: .capsule)
                    }
                }
                Text(verbatim: note).font(.footnote).foregroundStyle(noteColor).monospacedDigit().lineLimit(2)
            }
            if chevron {
                Spacer(minLength: 4)
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Color.rest)
                    .accessibilityHidden(true)
            }
        }
        .padding(.vertical, 2)
        .contentShape(.rect)
    }
}

// MARK: 元知 AI

private struct OrigoModelSheet: View {
    @Environment(\.dismiss) private var dismiss
    let slot: AISlot?
    let status: OrigoAIStatus?
    let loading: Bool
    let loadError: String?
    let saveError: String?
    let enabled: Bool
    let model: String
    let onRefresh: () -> Void
    let onEnable: (Bool) -> Void
    let onSelect: (String) -> Void

    /// 合并设置时截图也走这里，只列能识图的。
    private var models: [OrigoAIModel] {
        (status?.models ?? []).filter { slot == .chat || $0.vision }
    }

    var body: some View {
        NavigationStack {
            Form {
                if let saveError {
                    Section {
                        Label(saveError, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger)
                    }.listRowBackground(Color.card)
                }
                Section {
                    HStack {
                        Text("剩余积分").foregroundStyle(Color.ink)
                        Spacer()
                        if let status {
                            Text(verbatim: status.pointsText)
                                .foregroundStyle(status.hasQuota ? Color.quiet : Color.warnInk)
                                .monospacedDigit()
                        }
                        Button(action: onRefresh) {
                            Group {
                                if loading { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise").foregroundStyle(Color.clayText) }
                            }
                            .frame(width: 32, height: 32)
                        }
                        .buttonStyle(.plain)
                        .disabled(loading)
                        .accessibilityLabel("刷新剩余积分")
                    }
                    Toggle(isOn: Binding(get: { enabled }, set: onEnable)) {
                        Text(slot?.toggleTitle ?? "启用").foregroundStyle(Color.ink)
                    }
                } footer: {
                    if let loadError { Text(loadError).foregroundStyle(Color.danger) }
                }
                .listRowBackground(Color.card)
                .listRowSeparatorTint(.hairline)

                Section("使用的模型") {
                    choice("自动选择", id: "auto", tag: "推荐")
                    ForEach(models) { choice($0.label, id: $0.id) }
                    if model != "auto", !models.contains(where: { $0.id == model }) { choice(model, id: model) }
                }
                .listRowBackground(Color.card)
                .listRowSeparatorTint(.hairline)
            }
            .ledgerList()
            .navigationTitle("元知 AI")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
        }
        .tint(.clay)
    }

    private func choice(_ title: String, id: String, tag: String? = nil) -> some View {
        Button { onSelect(id) } label: {
            HStack(spacing: 8) {
                Text(verbatim: title).foregroundStyle(Color.ink)
                if let tag { Text(tag).font(.footnote).foregroundStyle(Color.quiet) }
                Spacer()
                if model == id { Image(systemName: "checkmark").foregroundStyle(Color.clayText) }
            }
            .contentShape(.rect)
        }
        .accessibilityAddTraits(model == id ? .isSelected : [])
    }
}

// MARK: 添加模型

private struct AddModelSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onSave: (AIProvider, Bool) -> String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    // 两条路各有自己的表单，填过的 Key 不会带到另一家服务。
                    NavigationLink { form(.deepSeek) } label: {
                        ModelRow(badge: ModelBadge(letterOf: "DeepSeek", accent: true), title: "DeepSeek", note: "识图和对话都能用，只需填 Key", tag: "推荐", chevron: false)
                    }
                    NavigationLink { form(.other) } label: {
                        ModelRow(badge: ModelBadge(symbol: "ellipsis", accent: false), title: "其他服务", note: "自己填地址、Key 和模型", chevron: false)
                    }
                }
                .listRowBackground(Color.card)
                .listRowSeparatorTint(.hairline)
            }
            .ledgerList()
            .navigationTitle("添加模型")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
            }
        }
        .tint(.clay)
    }

    private func form(_ mode: AIProviderForm.Mode) -> some View {
        AIProviderForm(mode: mode, slot: nil, enabled: true, close: { dismiss() }, onSave: onSave)
    }
}

// MARK: 填写模型

private struct AIProviderForm: View {
    enum Mode { case deepSeek, other, edit(AIProvider) }

    @Environment(Store.self) private var store
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var typeSize

    let mode: Mode
    let slot: AISlot?
    let close: () -> Void
    let onSave: (AIProvider, Bool) -> String?
    var onDelete: (() -> String?)?

    @State private var id: String
    @State private var name: String
    @State private var base: String
    @State private var model: String
    @State private var key: String
    @State private var supportsVision: Bool
    @State private var enabled: Bool
    @State private var error: String?
    @State private var models: [String] = []
    @State private var choosing = false
    @State private var busy: Busy?
    @State private var work: Task<Void, Never>?
    @State private var testStatus: (ok: Bool, text: String)?
    @State private var unreachable: String?
    @State private var confirmingDelete = false
    /// 这个 Key 已经交给过哪个地址，换到别家时要拦下。
    @State private var trusted: (key: String, host: String?)?
    @FocusState private var focus: Field?
    private enum Field { case base, key, model, name }
    private enum Busy { case models, testing, saving }

    init(mode: Mode, slot: AISlot?, enabled: Bool, close: @escaping () -> Void,
         onSave: @escaping (AIProvider, Bool) -> String?, onDelete: (() -> String?)? = nil) {
        self.mode = mode
        self.slot = slot
        self.close = close
        self.onSave = onSave
        self.onDelete = onDelete
        var start = AIProvider(id: UUID().uuidString.lowercased(), kind: .custom, name: "", base: "", model: "", key: "", supportsVision: true, enabled: true)
        switch mode {
        case .deepSeek:
            let preset = AIPreset.deepSeek
            (start.name, start.base, start.model) = (preset.name, preset.base, preset.model)
        case .other: break
        case .edit(let item): start = item
        }
        _id = State(initialValue: start.id)
        _name = State(initialValue: start.name)
        _base = State(initialValue: start.base)
        _model = State(initialValue: start.model)
        _key = State(initialValue: start.key)
        _supportsVision = State(initialValue: start.supportsVision)
        // 不能识图的模型在识图列表里本来就关着，打开识图能力后默认启用。
        _enabled = State(initialValue: enabled || (slot == .vision && !start.supportsVision))
        _trusted = State(initialValue: start.key.isEmpty ? nil : (start.key, ServiceURL.host(start.base)))
    }

    private var original: AIProvider? { if case .edit(let item) = mode { item } else { nil } }
    private var isDeepSeek: Bool { if case .deepSeek = mode { true } else { false } }
    private var title: String {
        switch mode {
        case .deepSeek: "DeepSeek"
        case .other: "其他服务"
        case .edit(let item): item.displayName
        }
    }

    private var draft: AIProvider {
        AIProvider(
            id: id,
            kind: .custom,
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            base: ServiceURL.typed(base),
            model: model.trimmingCharacters(in: .whitespacesAndNewlines),
            key: key.trimmingCharacters(in: .whitespacesAndNewlines),
            supportsVision: supportsVision,
            enabled: slot == nil ? enabled : original?.enabled ?? true
        )
    }

    var body: some View {
        Form {
            if let error {
                Section {
                    Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger)
                }.listRowBackground(Color.card)
            }
            Group {
                if isDeepSeek { deepSeekSection } else { fieldsSection; switchSection }
                if original != nil { testSection }
                if onDelete != nil {
                    Section {
                        Button(role: .destructive) { confirmingDelete = true } label: {
                            Text("删除这个模型").frame(maxWidth: .infinity, alignment: .center)
                        }
                    }
                    .listRowBackground(Color.card)
                }
            }
            .disabled(busy != nil)
        }
        .ledgerList()
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            // 保存前的连接测试可以中途停下，停下后留在本页，不会保存。
            if original != nil || busy == .saving {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { if busy == .saving { stop() } else { stop(); close() } }
                }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(action: save) {
                    if busy == .saving { ProgressView().controlSize(.small) } else { Text("保存") }
                }
                .buttonStyle(.glassProminent)
                .disabled(busy != nil)
                .accessibilityLabel(busy == .saving ? "正在测试连接" : "保存")
            }
        }
        .navigationBarBackButtonHidden(busy == .saving)
        .interactiveDismissDisabled(busy == .saving)
        .onChange(of: [base, key, model]) {
            error = nil
            testStatus = nil
        }
        .navigationDestination(isPresented: $choosing) {
            ModelChooser(models: models, selected: model) { model = $0; choosing = false }
        }
        .alert("没有连上", isPresented: Binding(get: { unreachable != nil }, set: { if !$0 { unreachable = nil } }), presenting: unreachable) { _ in
            Button("返回修改", role: .cancel) {}
            Button("仍然保存") { finish(draft) }
        } message: { Text($0) }
        .confirmationDialog("删除“\(original?.displayName ?? "")”？", isPresented: $confirmingDelete, titleVisibility: .visible) {
            Button("删除", role: .destructive) {
                if let failed = onDelete?() { error = failed } else { close() }
            }
        } message: { Text("保存的 Key 会一起删除。") }
        .onDisappear { stop() }
    }

    // MARK: 各组内容

    private var deepSeekSection: some View {
        Section {
            SecureField("API Key", text: $key, prompt: Text("粘贴 API Key"))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($focus, equals: .key)
                .submitLabel(.done)
                .onSubmit { focus = nil }
            Button { openURL(AIPreset.deepSeek.keyPage) } label: {
                HStack {
                    Text("去 DeepSeek 创建 Key").foregroundStyle(Color.clayText)
                    Spacer()
                    Image(systemName: "arrow.up.right").font(.footnote).foregroundStyle(Color.quiet)
                }
            }
        } footer: {
            Text("Key 只加密存在这台手机。费用由 DeepSeek 收取，识图和对话内容会直接发给 DeepSeek。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    private var fieldsSection: some View {
        Section {
            field("地址") {
                TextField("地址", text: $base, prompt: Text(verbatim: "https://…/v1"))
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($focus, equals: .base)
                    .submitLabel(.next)
                    .onSubmit { focus = .key }
            }
            field("Key") {
                SecureField("Key", text: $key, prompt: Text("粘贴 API Key"))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($focus, equals: .key)
                    .submitLabel(.next)
                    .onSubmit { focus = .model }
            }
            field("模型") {
                HStack {
                    TextField("模型", text: $model, prompt: Text("填写或选择"))
                        .keyboardType(.asciiCapable)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focus, equals: .model)
                        .submitLabel(.next)
                        .onSubmit { focus = .name }
                    Button(action: chooseModel) {
                        if busy == .models { ProgressView().controlSize(.small) } else { Text("选择").foregroundStyle(Color.clayText) }
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(busy == .models ? "正在读取模型" : "选择模型")
                }
            }
            field("名称") {
                TextField("名称", text: $name, prompt: Text("可不填"))
                    .focused($focus, equals: .name)
                    .submitLabel(.done)
                    .onSubmit { focus = nil }
            }
        } footer: {
            Text("需兼容 OpenAI 接口。Key 只加密存在这台手机。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    private var switchSection: some View {
        Section {
            Toggle(isOn: $supportsVision) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("能识别图片").foregroundStyle(Color.ink)
                    Text("关闭后只用于文字对话").font(.footnote).foregroundStyle(Color.quiet)
                }
            }
            if original != nil {
                Toggle(isOn: Binding(get: { enabled && (slot != .vision || supportsVision) }, set: { enabled = $0 })) {
                    Text(slot?.toggleTitle ?? "启用").foregroundStyle(Color.ink)
                }
                .disabled(slot == .vision && !supportsVision)
            }
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    private var testSection: some View {
        Section {
            Button(action: test) {
                HStack {
                    Text("测试连接").foregroundStyle(Color.clayText)
                    Spacer()
                    if busy == .testing { ProgressView().controlSize(.small) }
                }
            }
        } footer: {
            if let testStatus {
                Text(testStatus.text).foregroundStyle(testStatus.ok ? Color.clayText : Color.danger)
            }
        }
        .listRowBackground(Color.card)
    }

    /// 字号很大时标签放到输入框上方，免得把内容挤没。
    private func field(_ label: String, @ViewBuilder content: () -> some View) -> some View {
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            Text(label).foregroundStyle(Color.ink).frame(minWidth: 40, alignment: .leading).accessibilityHidden(true)
            content()
        }
    }

    // MARK: 操作

    /// 换了服务还留着旧 Key 时拦下，免得把它发给另一家。
    private var keyReusedError: String? {
        guard let trusted, trusted.key == draft.key,
              trusted.host?.lowercased() != ServiceURL.host(draft.base)?.lowercased() else { return nil }
        return "更换地址后请改用对应服务的 Key"
    }

    private func trust(_ item: AIProvider) { trusted = (item.key, ServiceURL.host(item.base)) }

    private func stop() {
        work?.cancel()
        work = nil
        busy = nil
    }

    private func start(_ kind: Busy, _ action: @escaping @MainActor () async -> Void) {
        focus = nil
        busy = kind
        work = Task {
            await action()
            if !Task.isCancelled { busy = nil }
        }
    }

    private func chooseModel() {
        error = nil
        if let bad = ServiceURL.baseError(draft.base) { error = bad; return }
        if draft.key.isEmpty { error = "先填 Key，才能读取可选的模型"; return }
        if let reused = keyReusedError { error = reused; return }
        let item = draft
        start(.models) {
            do {
                let found = try await ServiceURL.fetchModels(base: item.base, key: item.key)
                guard !Task.isCancelled else { return }
                trust(item)
                models = found
                choosing = true
            } catch {
                guard !Task.isCancelled else { return }
                self.error = (error as? APIError)?.message ?? "没读到模型列表，请手动填写"
            }
        }
    }

    private func checked() -> AIProvider? {
        error = nil
        testStatus = nil
        let item = draft
        error = item.validationError ?? keyReusedError
        return error == nil ? item : nil
    }

    private func test() {
        guard let item = checked() else { return }
        start(.testing) {
            do {
                let text = try await store.testAIProvider(item)
                guard !Task.isCancelled else { return }
                trust(item)
                testStatus = (true, text)
            } catch {
                if !Task.isCancelled { testStatus = (false, (error as? APIError)?.message ?? "连接失败") }
            }
        }
    }

    private func save() {
        guard let item = checked() else { return }
        // 只改名称或开关时不用再连一次。
        if let original, original.base == item.base, original.model == item.model, original.key == item.key {
            finish(item)
            return
        }
        start(.saving) {
            do {
                _ = try await store.testAIProvider(item)
                if !Task.isCancelled { finish(item) }
            } catch {
                if !Task.isCancelled { unreachable = (error as? APIError)?.message ?? "连接失败" }
            }
        }
    }

    private func finish(_ item: AIProvider) {
        if let failed = onSave(item, enabled) { error = failed } else { close() }
    }
}

private struct ModelChooser: View {
    let models: [String]
    let selected: String
    let onPick: (String) -> Void
    @State private var query = ""

    private var shown: [String] {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? models : models.filter { $0.localizedCaseInsensitiveContains(text) }
    }

    var body: some View {
        List(shown, id: \.self) { id in
            Button { onPick(id) } label: {
                HStack {
                    Text(verbatim: id).foregroundStyle(Color.ink)
                    Spacer()
                    if id == selected { Image(systemName: "checkmark").foregroundStyle(Color.clayText) }
                }
                .contentShape(.rect)
            }
            .accessibilityAddTraits(id == selected ? .isSelected : [])
            .listRowBackground(Color.card)
            .listRowSeparatorTint(.hairline)
        }
        .ledgerList()
        .overlay { if shown.isEmpty { ContentUnavailableView.search(text: query) } }
        .searchable(text: $query, prompt: "搜索模型")
        .navigationTitle("选择模型")
        .navigationBarTitleDisplayMode(.inline)
    }
}
