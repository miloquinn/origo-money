import SwiftUI

/// 高自由度 AI 模型设置页：支持合并/分开设置、元知 AI 官方额度与选模、自定义多 API、拖拽排序与自动回退。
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
    @State private var editingProvider: AIProvider?
    @State private var addingCustom = false
    @State private var saveError: String?
    @State private var confirmingResetUnavailable = false
    @State private var testingID: String?
    @State private var testFeedback: [String: (ok: Bool, text: String)] = [:]

    private var activeSlot: AISlot? { settings.separateModes ? selectedSlot : nil }
    private var ordered: [AIProvider] { settings.displayedProviders(for: activeSlot, origoAccount: store.origoAccount) }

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
                modeSection

                if store.origoAccount {
                    origoSection
                }

                priorityListSection

                quickCaptureSection
            }
            .disabled(settings.unavailable)
        }
        .ledgerList()
        .listSectionSpacing(20)
        .environment(\.editMode, $editMode)
        .navigationTitle("AI 模型")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if presentedInSheet {
                ToolbarItem(placement: .cancellationAction) {
                    Button("完成") { dismiss() }
                }
            }
            if ordered.count > 1 {
                ToolbarItem(placement: .primaryAction) {
                    Button(editMode == .active ? "完成排序" : "排序") {
                        withAnimation(.snappy) {
                            editMode = editMode == .active ? .inactive : .active
                        }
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
        .sheet(isPresented: $addingCustom) {
            AIProviderEditorSheet(provider: nil, existing: settings.providers) { created in
                addProvider(created)
            }
        }
        .sheet(item: $editingProvider) { item in
            AIProviderEditorSheet(provider: item, existing: settings.providers) { updated in
                updateProvider(updated)
            } onDelete: {
                deleteProvider(item.id)
            }
        }
        .confirmationDialog("确认清空原有模型配置？", isPresented: $confirmingResetUnavailable, titleVisibility: .visible) {
            Button("清空并重置", role: .destructive) {
                let fresh = AIModelSettings.initial(origoAccount: store.origoAccount)
                persist(fresh)
            }
        } message: {
            Text("原有无法读取的自定义模型和 Key 将被移除，无法恢复。")
        }
    }

    // MARK: 合并 / 分开设置

    private var modeSection: some View {
        Section {
            Toggle(isOn: Binding(
                get: { settings.separateModes },
                set: { next in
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
                    persist(updated)
                }
            )) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("识图与对话分开设置").foregroundStyle(Color.ink)
                    Text(settings.separateModes ? "识图模型与对话模型各自独立排序" : "识图与对话共用同一套优先级")
                        .font(.footnote)
                        .foregroundStyle(Color.quiet)
                }
            }

            if settings.separateModes {
                Picker("当前配置", selection: $selectedSlot) {
                    ForEach(AISlot.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
                .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
            }
        } footer: {
            Text(activeSlot?.subtitle ?? "截屏快记和对话传图统一使用支持视觉的模型；合并模式下按下方顺序共用。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    // MARK: 官方元知 AI 额度与模型选择

    private var origoSection: some View {
        let modelBinding = Binding<String>(
            get: {
                if let slot = activeSlot {
                    return slot == .vision ? settings.origoVisionModel : settings.origoChatModel
                }
                return settings.providers.first(where: \.isOrigo)?.model ?? "auto"
            },
            set: { next in
                var updated = settings
                if let slot = activeSlot {
                    if slot == .vision { updated.origoVisionModel = next } else { updated.origoChatModel = next }
                } else if let idx = updated.providers.firstIndex(where: \.isOrigo) {
                    updated.providers[idx].model = next
                }
                persist(updated)
            }
        )

        let selectableModels: [OrigoAIModel] = {
            guard let models = origoStatus?.models else { return [] }
            if activeSlot == .vision || !settings.separateModes {
                return models.filter(\.vision)
            }
            return models
        }()

        return Section {
            HStack(spacing: 12) {
                SettingIcon(name: "sparkles")
                VStack(alignment: .leading, spacing: 3) {
                    Text("元知 AI 额度").foregroundStyle(Color.ink)
                    if let status = origoStatus {
                        Text(status.hasQuota
                             ? "剩余 \(String(format: "%.2f", status.availablePoints)) 积分"
                             : "积分已用完，将自动回退至下方模型")
                            .font(.footnote)
                            .foregroundStyle(status.hasQuota ? Color.quiet : Color.warnInk)
                            .monospacedDigit()
                    } else if loadingOrigo {
                        Text("正在查询额度…").font(.footnote).foregroundStyle(Color.quiet)
                    } else if let origoError {
                        Text(origoError).font(.footnote).foregroundStyle(Color.danger)
                    } else {
                        Text("使用当前元知账号自有额度").font(.footnote).foregroundStyle(Color.quiet)
                    }
                }
                Spacer(minLength: 0)
                Button {
                    Task { await refreshOrigo() }
                } label: {
                    if loadingOrigo {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.subheadline)
                            .foregroundStyle(Color.clayText)
                            .frame(width: 32, height: 32)
                    }
                }
                .buttonStyle(.plain)
                .disabled(loadingOrigo)
                .accessibilityLabel("刷新元知 AI 额度")
            }

            Picker(activeSlot == nil ? "元知 AI 模型" : "元知 AI（\(activeSlot!.title)）", selection: modelBinding) {
                Text("自动选择（推荐）").tag("auto")
                ForEach(selectableModels) { item in
                    Text(item.label).tag(item.id)
                }
                if modelBinding.wrappedValue != "auto",
                   !selectableModels.contains(where: { $0.id == modelBinding.wrappedValue }) {
                    Text(modelBinding.wrappedValue).tag(modelBinding.wrappedValue)
                }
            }
        } header: {
            Text("官方服务")
        } footer: {
            Text("官方服务器登录后默认优先使用元知 AI；额度不足（402）时自动切到列表中的下一个自定义模型。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    // MARK: 优先级与自动回退列表

    private var priorityListSection: some View {
        let headerTitle = activeSlot.map { "\($0.title)顺序（自动回退）" } ?? "模型调用顺序（自动回退）"
        return Section {
            if ordered.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text("还没有配置任何模型").foregroundStyle(Color.ink)
                    Text("添加自己的 OpenAI 兼容 API（如视觉大模型），即可使用截屏识图和对话记账。")
                        .font(.footnote)
                        .foregroundStyle(Color.quiet)
                }
                .padding(.vertical, 6)
            } else {
                ForEach(Array(ordered.enumerated()), id: \.element.id) { index, provider in
                    providerRow(provider, rank: index)
                }
                .onMove(perform: moveProviders)
            }

            Button { addingCustom = true } label: {
                SettingRow("添加自定义模型", icon: "plus.circle")
            }
        } header: {
            Text(headerTitle)
        } footer: {
            Text("从上到下依次尝试。首位无额度、限流或请求失败时自动回退到下一项；点右上角「排序」可拖动调整顺序。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    private func providerRow(_ provider: AIProvider, rank: Int) -> some View {
        let on = settings.isEnabled(provider.id, for: activeSlot, origoAccount: store.origoAccount)
        let visionBlocked = activeSlot == .vision && !provider.supportsVision
        let feedback = testFeedback[provider.id]

        return HStack(spacing: 12) {
            Text(rank == 0 ? "主" : "备\(rank)")
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(rank == 0 && on ? Color.page : Color.quiet)
                .padding(.horizontal, 7)
                .padding(.vertical, 3)
                .background(rank == 0 && on ? Color.clayText : Color.track, in: .capsule)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(verbatim: provider.displayName)
                        .foregroundStyle(on ? Color.ink : Color.quiet)
                        .lineLimit(1)
                    if visionBlocked {
                        Text("仅对话")
                            .font(.caption2)
                            .foregroundStyle(Color.warnInk)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 1)
                            .background(Color.warnSoft, in: .capsule)
                    }
                }
                Text(verbatim: provider.detailSubtitle)
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
                    .lineLimit(1)
                    .truncationMode(.middle)
                if let feedback {
                    Text(verbatim: feedback.text)
                        .font(.caption)
                        .foregroundStyle(feedback.ok ? Color.clayText : Color.danger)
                        .lineLimit(2)
                }
            }
            .contentShape(.rect)
            .onTapGesture {
                if !provider.isOrigo && editMode != .active {
                    editingProvider = provider
                }
            }

            Spacer(minLength: 4)

            if editMode != .active {
                if testingID == provider.id {
                    ProgressView().controlSize(.small)
                } else {
                    Toggle("", isOn: Binding(
                        get: { on },
                        set: { toggleProvider(provider.id, enabled: $0) }
                    ))
                    .labelsHidden()
                    .disabled(visionBlocked)
                }
            }
        }
        .contextMenu {
            if rank > 0 {
                Button("移至首位", systemImage: "arrow.up.to.line") { moveToTop(provider.id) }
            }
            Button("测试连接", systemImage: "bolt.horizontal") {
                Task { await test(provider) }
            }
            if !provider.isOrigo {
                Button("编辑", systemImage: "pencil") { editingProvider = provider }
                Button("删除", systemImage: "trash", role: .destructive) { deleteProvider(provider.id) }
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if !provider.isOrigo {
                Button("删除", role: .destructive) { deleteProvider(provider.id) }
                Button("编辑") { editingProvider = provider }.tint(.clay)
            }
            Button("测试") { Task { await test(provider) } }.tint(.blue)
        }
    }

    // MARK: 截屏识图行为

    private var quickCaptureSection: some View {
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
                    Text("已付款单笔自动入账").foregroundStyle(Color.ink)
                    Text("快捷截屏确认已付款时直接入账并弹卡片，随时点开修改；待支付与退款永不自动入账。")
                        .font(.footnote)
                        .foregroundStyle(Color.quiet)
                }
            }
        } header: {
            Text("识图记账行为")
        }
        .listRowBackground(Color.card)
    }

    // MARK: 状态修改与持久化

    private func persist(_ next: AIModelSettings) {
        saveError = nil
        let clean = next.normalized(origoAccount: store.origoAccount)
        do {
            try store.saveAISettings(clean)
            settings = clean
            onChanged?()
        } catch {
            saveError = (error as? APIError)?.message ?? "保存失败，请重试。"
        }
    }

    private func toggleProvider(_ id: String, enabled: Bool) {
        var updated = settings
        if let slot = activeSlot {
            if slot == .vision {
                if enabled { updated.visionDisabled.remove(id) } else { updated.visionDisabled.insert(id) }
            } else {
                if enabled { updated.chatDisabled.remove(id) } else { updated.chatDisabled.insert(id) }
            }
        } else if let idx = updated.providers.firstIndex(where: { $0.id == id }) {
            updated.providers[idx].enabled = enabled
        }
        persist(updated)
    }

    private func moveProviders(from source: IndexSet, to destination: Int) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        if let slot = activeSlot {
            if slot == .vision {
                updated.visionOrder.move(fromOffsets: source, toOffset: destination)
            } else {
                updated.chatOrder.move(fromOffsets: source, toOffset: destination)
            }
        } else {
            updated.providers.move(fromOffsets: source, toOffset: destination)
            updated.visionOrder = updated.providers.map(\.id)
            updated.chatOrder = updated.providers.map(\.id)
        }
        persist(updated)
    }

    private func moveToTop(_ id: String) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        if let slot = activeSlot {
            if slot == .vision {
                updated.visionOrder.removeAll { $0 == id }
                updated.visionOrder.insert(id, at: 0)
            } else {
                updated.chatOrder.removeAll { $0 == id }
                updated.chatOrder.insert(id, at: 0)
            }
        } else if let idx = updated.providers.firstIndex(where: { $0.id == id }) {
            let item = updated.providers.remove(at: idx)
            updated.providers.insert(item, at: 0)
            updated.visionOrder = updated.providers.map(\.id)
            updated.chatOrder = updated.providers.map(\.id)
        }
        persist(updated)
    }

    private func addProvider(_ provider: AIProvider) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        updated.providers.append(provider)
        updated.visionOrder.append(provider.id)
        updated.chatOrder.append(provider.id)
        if !provider.supportsVision { updated.visionDisabled.insert(provider.id) }
        persist(updated)
    }

    private func updateProvider(_ provider: AIProvider) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        if let idx = updated.providers.firstIndex(where: { $0.id == provider.id }) {
            updated.providers[idx] = provider
        }
        if !provider.supportsVision { updated.visionDisabled.insert(provider.id) }
        persist(updated)
    }

    private func deleteProvider(_ id: String) {
        var updated = settings.normalized(origoAccount: store.origoAccount)
        updated.providers.removeAll { $0.id == id && !$0.isOrigo }
        updated.visionOrder.removeAll { $0 == id }
        updated.chatOrder.removeAll { $0 == id }
        updated.visionDisabled.remove(id)
        updated.chatDisabled.remove(id)
        testFeedback.removeValue(forKey: id)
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

    private func test(_ provider: AIProvider) async {
        testingID = provider.id
        defer { if testingID == provider.id { testingID = nil } }
        do {
            let message = try await store.testAIProvider(provider)
            testFeedback[provider.id] = (true, message)
        } catch {
            testFeedback[provider.id] = (false, (error as? APIError)?.message ?? "连接测试失败")
        }
    }
}

// MARK: 新增 / 编辑自定义模型弹窗

private struct AIProviderEditorSheet: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    let provider: AIProvider?
    let existing: [AIProvider]
    let onSave: (AIProvider) -> Void
    var onDelete: (() -> Void)? = nil

    @State private var name: String
    @State private var base: String
    @State private var model: String
    @State private var key: String
    @State private var supportsVision: Bool
    @State private var tried = false
    @State private var error: String?
    @State private var fetchingModels = false
    @State private var fetchedModels: [String] = []
    @State private var testing = false
    @State private var testStatus: (ok: Bool, text: String)?
    @State private var confirmingDelete = false
    @FocusState private var focus: Field?
    private enum Field { case name, base, key, model }

    init(provider: AIProvider?, existing: [AIProvider], onSave: @escaping (AIProvider) -> Void, onDelete: (() -> Void)? = nil) {
        self.provider = provider
        self.existing = existing
        self.onSave = onSave
        self.onDelete = onDelete
        _name = State(initialValue: provider?.name ?? "")
        _base = State(initialValue: provider?.base ?? "https://")
        _model = State(initialValue: provider?.model ?? "")
        _key = State(initialValue: provider?.key ?? "")
        _supportsVision = State(initialValue: provider?.supportsVision ?? true)
    }

    private var draft: AIProvider {
        AIProvider(
            id: provider?.id ?? UUID().uuidString.lowercased(),
            kind: .custom,
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            base: ServiceURL.clean(base),
            model: model.trimmingCharacters(in: .whitespacesAndNewlines),
            key: key.trimmingCharacters(in: .whitespacesAndNewlines),
            supportsVision: supportsVision,
            enabled: provider?.enabled ?? true
        )
    }

    var body: some View {
        NavigationStack {
            Form {
                if let error {
                    Section {
                        Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger)
                    }.listRowBackground(Color.card)
                }

                if provider == nil { presetSection }

                Section {
                    TextField("备注名称（选填，如主力视觉）", text: $name)
                        .focused($focus, equals: .name)
                        .submitLabel(.next)
                        .onSubmit { focus = .base }
                    TextField("API 根地址", text: $base, prompt: Text(verbatim: "https://…/v1"))
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focus, equals: .base)
                        .submitLabel(.next)
                        .onSubmit { focus = .key }
                    if tried, let err = ServiceURL.baseError(base) {
                        Text(err).font(.footnote).foregroundStyle(Color.danger)
                    }
                    SecureField("API Key", text: $key)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focus, equals: .key)
                        .submitLabel(.next)
                        .onSubmit { focus = .model }
                    if tried, key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text("请填写 Key").font(.footnote).foregroundStyle(Color.danger)
                    }
                } header: {
                    Text("OpenAI 兼容接口")
                } footer: {
                    Text("Key 仅加密保存在本机钥匙串，绝不上传给记元服务器。")
                }
                .listRowBackground(Color.card)
                .listRowSeparatorTint(.hairline)

                Section {
                    TextField("模型 ID（如 gemini-2.5-flash / gpt-4o-mini）", text: $model)
                        .keyboardType(.asciiCapable)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focus, equals: .model)
                        .submitLabel(.done)
                        .onSubmit { focus = nil }
                    if tried, model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text("请填写模型名").font(.footnote).foregroundStyle(Color.danger)
                    }
                    Button {
                        Task { await loadRemoteModels() }
                    } label: {
                        HStack {
                            Label("拉取可用模型列表", systemImage: "list.bullet.rectangle")
                                .foregroundStyle(Color.clayText)
                            Spacer()
                            if fetchingModels { ProgressView().controlSize(.small) }
                        }
                    }
                    .disabled(fetchingModels)

                    if !fetchedModels.isEmpty {
                        Picker("快速选用", selection: $model) {
                            Text("请选择模型").tag("")
                            ForEach(fetchedModels, id: \.self) { id in
                                Text(verbatim: id).tag(id)
                            }
                        }
                    }

                    Toggle(isOn: $supportsVision) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("支持识图（视觉输入）").foregroundStyle(Color.ink)
                            Text("关闭后仅用于文字对话，截屏识图时会自动跳过。")
                                .font(.footnote)
                                .foregroundStyle(Color.quiet)
                        }
                    }
                }
                .listRowBackground(Color.card)
                .listRowSeparatorTint(.hairline)

                Section {
                    Button {
                        Task { await runTest() }
                    } label: {
                        HStack {
                            Label("测试连接", systemImage: "bolt.horizontal.circle")
                                .foregroundStyle(Color.clayText)
                            Spacer()
                            if testing { ProgressView().controlSize(.small) }
                        }
                    }
                    .disabled(testing)

                    if let testStatus {
                        Label(testStatus.text, systemImage: testStatus.ok ? "checkmark.circle.fill" : "xmark.circle.fill")
                            .font(.footnote)
                            .foregroundStyle(testStatus.ok ? Color.clayText : Color.danger)
                    }
                }
                .listRowBackground(Color.card)

                if onDelete != nil {
                    Section {
                        Button(role: .destructive) {
                            confirmingDelete = true
                        } label: {
                            Text("删除这个模型")
                                .frame(maxWidth: .infinity, alignment: .center)
                        }
                    }
                    .listRowBackground(Color.card)
                }
            }
            .ledgerList()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(provider == nil ? "添加自定义模型" : "编辑模型")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") { save() }
                        .buttonStyle(.glassProminent)
                }
            }
            .confirmationDialog("删除“\(draft.displayName)”？", isPresented: $confirmingDelete, titleVisibility: .visible) {
                Button("删除", role: .destructive) {
                    onDelete?()
                    dismiss()
                }
            }
        }
        .tint(.clay)
    }

    private var presetSection: some View {
        let preset = AIPreset.deepSeek
        let chosen = preset.matches(base: base, model: model)
        return Section {
            Button { apply(preset) } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(preset.name).foregroundStyle(Color.ink)
                        Text(chosen ? "地址和模型已填好，粘贴 Key 就能用" : "识图和对话都能用，只需填 Key")
                            .font(.footnote)
                            .foregroundStyle(Color.quiet)
                    }
                    Spacer()
                    if chosen {
                        Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.clayText)
                    } else {
                        Text("选用").foregroundStyle(Color.clayText)
                    }
                }
            }
            .accessibilityAddTraits(chosen ? .isSelected : [])
            // 旧地址的测试结果不能显示在新地址下。
            .disabled(testing || fetchingModels)
            Button { openURL(preset.keyPage) } label: {
                HStack {
                    Text("去 DeepSeek 开放平台创建 Key").foregroundStyle(Color.clayText)
                    Spacer()
                    Image(systemName: "arrow.up.right").font(.footnote).foregroundStyle(Color.quiet)
                }
            }
        } header: {
            Text("推荐")
        } footer: {
            Text("费用由 DeepSeek 收取。识图和对话的内容会从手机直接发给 DeepSeek。")
        }
        .listRowBackground(Color.card)
        .listRowSeparatorTint(.hairline)
    }

    private func apply(_ preset: AIPreset) {
        if !preset.keepsKey(from: base) { key = "" }
        name = preset.name
        base = preset.base
        model = preset.model
        supportsVision = true
        fetchedModels = []
        testStatus = nil
        error = nil
        tried = false
        focus = .key
    }

    private var keyReusedError: String? {
        guard let prev = provider,
              !prev.key.isEmpty,
              ServiceURL.clean(prev.base) != ServiceURL.clean(base),
              prev.key == key.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
        return "更换地址后请改用对应服务的 Key"
    }

    private func loadRemoteModels() async {
        focus = nil
        error = nil
        if let baseErr = ServiceURL.baseError(base) { error = baseErr; return }
        if key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { error = "请先填写 API Key 再拉取模型列表"; return }
        if let reused = keyReusedError { error = reused; return }
        fetchingModels = true
        defer { fetchingModels = false }
        do {
            fetchedModels = try await ServiceURL.fetchModels(base: base, key: key)
            if model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, let first = fetchedModels.first {
                model = first
            }
        } catch {
            self.error = (error as? APIError)?.message ?? "拉取模型列表失败，请手动输入模型 ID"
        }
    }

    private func runTest() async {
        tried = true
        focus = nil
        error = nil
        testStatus = nil
        if let err = draft.validationError { error = err; return }
        if let reused = keyReusedError { error = reused; return }
        testing = true
        defer { testing = false }
        do {
            let msg = try await store.testAIProvider(draft)
            testStatus = (true, msg)
        } catch {
            testStatus = (false, (error as? APIError)?.message ?? "连接失败")
        }
    }

    private func save() {
        tried = true
        focus = nil
        error = nil
        let item = draft
        if let err = item.validationError {
            error = err
            return
        }
        if let reused = keyReusedError {
            error = reused
            return
        }
        onSave(item)
        dismiss()
    }
}
