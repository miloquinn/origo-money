import AVFoundation
import CoreTransferable
import ImageIO
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// 记账助手。对话只在内存里，草稿交给编辑页，保存后才入账。
struct ChatView: View {
    @Environment(Store.self) private var store
    @State private var chat = ChatSession()
    @State private var picking = false
    @State private var camera = false
    @State private var files = false
    @State private var cameraDenied = false
    @State private var item: PhotosPickerItem?
    @State private var setting = false
    @State private var clearing = false
    @State private var match: DraftMatch?
    @FocusState private var typing: Bool

    private static let bottom = "bottom"

    var body: some View {
        NavigationStack {
            ScrollViewReader { reader in
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        if chat.messages.isEmpty { empty } else { conversation }
                        Color.clear.frame(height: 1).id(Self.bottom).accessibilityHidden(true)
                    }
                    .padding(.horizontal, 16).padding(.top, 12)
                    .frame(maxWidth: 720).frame(maxWidth: .infinity)
                }
                .defaultScrollAnchor(.bottom)
                .defaultScrollAnchor(chat.messages.isEmpty ? .center : .top, for: .alignment)
                .scrollDismissesKeyboard(.interactively)
                .background(Color.page)
                .safeAreaInset(edge: .bottom, spacing: 0) { composer }
                .onChange(of: chat.revision) { withAnimation(.snappy) { reader.scrollTo(Self.bottom, anchor: .bottom) } }
            }
            .navigationTitle("").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    Button(action: openSettings) {
                        HStack(spacing: 5) {
                            Text(verbatim: chat.config.map(ChatTarget.name) ?? "记账助手")
                                .font(.headline).lineLimit(1).truncationMode(.middle)
                            Image(systemName: "chevron.down").font(.caption.weight(.semibold)).foregroundStyle(Color.quiet)
                        }
                        .frame(maxWidth: 210, minHeight: 44).contentShape(.rect)
                    }
                    .buttonStyle(.plain).foregroundStyle(Color.ink).accessibilityHint("打开模型设置")
                }
                if !chat.messages.isEmpty {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("清空对话", systemImage: "trash") { clearing = true }
                            .confirmationDialog("清空这次对话？已保存的流水不受影响。", isPresented: $clearing, titleVisibility: .visible) {
                                Button("清空对话", role: .destructive) { withAnimation(.snappy) { chat.clear() } }
                            }
                    }
                }
            }
        }
        .tint(.clay)
        .fullScreenCover(isPresented: $camera) {
            ChatCamera { image in
                camera = false
                if let image { chat.load(image) }
            }.ignoresSafeArea()
        }
        .alert("无法使用相机", isPresented: $cameraDenied) {
            Button("取消", role: .cancel) {}
            Button("打开设置") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
        } message: { Text("请在系统设置中允许记元使用相机。") }
        .fileImporter(isPresented: $files, allowedContentTypes: [.image] + ImportView.types) { result in
            do {
                let url = try result.get()
                if UTType(filenameExtension: url.pathExtension)?.conforms(to: .image) == true {
                    chat.load(url)
                } else {
                    store.receive(try readBill(url))
                }
            } catch {
                store.toast = (error as? APIError)?.message ?? "没有读出这个文件，请重新选择。"
            }
        }
        .photosPicker(isPresented: $picking, selection: $item, matching: .images)
        .onChange(of: item) {
            guard let picked = item else { return }
            item = nil
            chat.load(picked)
        }
        .sheet(isPresented: $setting) {
            ChatSettings(config: store.chatConfig(), talking: !chat.messages.isEmpty || chat.photo != nil || chat.loadingPhoto) { chat.config = store.chatConfig() }
        }
        .onAppear { chat.config = store.chatConfig() }
        .alert(match.map { $0.original == nil } == true ? "原流水已变化" : "可能已有这笔", isPresented: Binding(get: { match != nil }, set: { if !$0 { match = nil } }), presenting: match) { item in
            if item.original != nil { Button("修改原笔") { review(item, asNew: false) } }
            Button("另记一笔") { review(item, asNew: true) }
            Button("取消", role: .cancel) {}
        } message: { item in
            if let old = item.original {
                Text(verbatim: "\(old.merchant) · \(old.fields.signed)\n\(Day.name(old.day, year: true)) \(old.clock)\n来源：\(old.origin)\n\n同一笔就修改原笔，另一次付款就另记一笔。保存后才生效。")
            } else { Text("关联的流水已修改或删除，可以先核对明细，或另记一笔。") }
        }
    }

    /// 草稿对应到已有流水时，先由用户选择。
    private struct DraftMatch { let message: UUID, index: Int, draft: ChatDraft, original: Entry? }
    private func review(_ item: DraftMatch, asNew: Bool) {
        chat.open(item.message, item.index)
        store.reviewChat(item.draft, asNew: asNew)
    }

    private func openSettings() { typing = false; setting = true }
    private func send() {
        guard let config = chat.config else { return }
        if ChatTarget.problem(config) != nil { return openSettings() }
        chat.send(store)
    }

    // MARK: 空状态

    private var empty: some View {
        VStack(spacing: 20) {
            Text("花了什么，说一句就好").font(.system(.title2, design: .serif, weight: .medium)).foregroundStyle(Color.ink)
                .accessibilityAddTraits(.isHeader)
            Button { chat.text = Self.example; typing = true } label: {
                Text(Self.example).font(.callout).foregroundStyle(Color.quiet).lineSpacing(3)
                    .padding(.horizontal, 18).padding(.vertical, 12)
                    .background(Color.track, in: .rect(cornerRadius: 20, style: .continuous)).contentShape(.rect)
            }
            .buttonStyle(.plain).accessibilityLabel("示例：\(Self.example)").accessibilityHint("填入输入框，不会发送")
        }
        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity).padding(.horizontal, 12).padding(.vertical, 20)
    }
    private static let example = "买相机花了 3800，旧机卖了 1500 还没到账"

    // MARK: 对话

    @ViewBuilder private var conversation: some View {
        ForEach(chat.messages) { message in
            if message.mine { mine(message) } else { reply(message) }
        }
        if chat.sending {
            HStack(spacing: 10) { ProgressView(); Text("正在等待回复").foregroundStyle(Color.quiet) }
                .font(.subheadline).accessibilityElement(children: .combine)
        }
    }

    private func mine(_ message: ChatSession.Message) -> some View {
        VStack(alignment: .trailing, spacing: 8) {
            if let thumb = message.thumb {
                Image(uiImage: thumb).resizable().scaledToFit().frame(maxWidth: 200, maxHeight: 220)
                    .clipShape(.rect(cornerRadius: 18, style: .continuous))
                    .overlay { RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
                    .accessibilityLabel("已选的图片")
            }
            Text(verbatim: message.text).foregroundStyle(Color.ink).textSelection(.enabled)
                .padding(.horizontal, 16).padding(.vertical, 11)
                .background(Color.track, in: .rect(cornerRadius: 20, style: .continuous))
            if case .failed(let reason) = message.state {
                VStack(alignment: .trailing, spacing: 0) {
                    Label(reason, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(Color.danger)
                    HStack(spacing: 20) {
                        Button("删除") { withAnimation(.snappy) { chat.remove(message.id) } }.foregroundStyle(Color.quiet)
                        Button("重试") { retry(message.id) }.fontWeight(.semibold).foregroundStyle(Color.clayText).disabled(chat.sending)
                    }.font(.subheadline).buttonStyle(ChatTextButton())
                }
            }
        }
        .padding(.leading, 44).frame(maxWidth: .infinity, alignment: .trailing)
    }
    private func retry(_ id: UUID) {
        guard let config = chat.config else { return }
        if ChatTarget.problem(config) != nil { return openSettings() }
        chat.retry(id, store)
    }

    private func reply(_ message: ChatSession.Message) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            if !message.text.isEmpty {
                Text(verbatim: message.text).foregroundStyle(Color.ink).lineSpacing(3).textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true).padding(.horizontal, 4)
            }
            if !message.drafts.isEmpty {
                DraftList(drafts: message.drafts, opened: message.opened) { index in
                    typing = false
                    let draft = message.drafts[index]
                    if let linked = store.matchedDraft(draft) {
                        match = DraftMatch(message: message.id, index: index, draft: linked, original: store.originalEntry(linked))
                    } else {
                        chat.open(message.id, index)
                        store.reviewChat(draft)
                    }
                }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: 输入

    private var composer: some View {
        HStack(alignment: .bottom, spacing: 10) {
            Menu {
                Button("相机", systemImage: "camera") {
                    guard UIImagePickerController.isSourceTypeAvailable(.camera) else {
                        store.toast = "当前设备没有可用的相机。"
                        return
                    }
                    Task {
                        if await AVCaptureDevice.requestAccess(for: .video) { camera = true }
                        else { cameraDenied = true }
                    }
                }
                Button("照片", systemImage: "photo") { picking = true }
                Button("文件", systemImage: "paperclip") { files = true }
            } label: {
                Image(systemName: "plus")
                    .font(.title3).foregroundStyle(Color.ink)
                    .frame(width: 48, height: 48).contentShape(.circle)
            }
            .menuOrder(.fixed)
            .buttonStyle(.plain)
            .glassEffect(.regular.interactive(), in: .circle)
            .accessibilityLabel("添加附件")

            VStack(alignment: .leading, spacing: 0) {
                if let error = chat.photoError {
                    Label(error, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(Color.danger)
                        .padding(.horizontal, 16).padding(.top, 12)
                }
                if chat.loadingPhoto || chat.photo != nil { attachment.padding(.leading, 12).padding(.top, 12) }
                HStack(alignment: .bottom, spacing: 4) {
                    TextField("记一笔…", text: $chat.text, prompt: Text("记一笔…").foregroundStyle(Color.quiet), axis: .vertical)
                        .textFieldStyle(.plain).font(.body).foregroundStyle(Color.ink).tint(Color.clayText)
                        .lineLimit(1...5).focused($typing)
                        .padding(.vertical, 10).frame(minHeight: 44)
                    if chat.sending {
                        round("stop.fill", "停止等待", on: true) { chat.stop() }
                    } else {
                        round("arrow.up", "发送", on: chat.ready, action: send).disabled(!chat.ready)
                    }
                }.padding(.leading, 17)
            }
            .padding(.trailing, 2).padding(.vertical, 2)
            .buttonStyle(.plain)
            .glassEffect(.regular, in: .rect(cornerRadius: 24))
        }
        .frame(maxWidth: 720).padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 10)
        .frame(maxWidth: .infinity)
        .background {
            LinearGradient(stops: [.init(color: .page.opacity(0), location: 0), .init(color: .page, location: 0.3)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea(edges: .bottom).allowsHitTesting(false)
        }
    }

    private var attachment: some View {
        HStack(spacing: 12) {
            Group {
                if let photo = chat.photo { Image(uiImage: photo.thumb).resizable().scaledToFill() } else { ProgressView() }
            }
            .frame(width: 60, height: 60).background(Color.track).clipShape(.rect(cornerRadius: 14, style: .continuous)).accessibilityHidden(true)
            Text(chat.photo == nil ? "正在处理图片" : chat.config?.custom == true ? "图片会一并发送" : "只发送识别出的文字").font(.footnote).foregroundStyle(Color.quiet)
            Spacer(minLength: 0)
            Button { withAnimation(.snappy) { chat.dropPhoto() } } label: {
                Image(systemName: "xmark").font(.footnote.weight(.semibold)).foregroundStyle(Color.quiet).frame(width: 44, height: 44).contentShape(.rect)
            }.accessibilityLabel("移除图片")
        }
    }

    private func round(_ icon: String, _ label: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 16, weight: .semibold)).foregroundStyle(on ? Color.page : .quiet)
                .frame(width: 34, height: 34).background(on ? Color.clayText : .track, in: .circle)
                .frame(width: 44, height: 44).contentShape(.rect)
        }.accessibilityLabel(label)
        .animation(.easeOut(duration: 0.16), value: on)
    }
}

private struct ChatCamera: UIViewControllerRepresentable {
    let finish: (UIImage?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(finish: finish) }
    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.delegate = context.coordinator
        return picker
    }
    func updateUIViewController(_ picker: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let finish: (UIImage?) -> Void
        init(finish: @escaping (UIImage?) -> Void) { self.finish = finish }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { finish(nil) }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            finish(info[.originalImage] as? UIImage)
        }
    }
}

private struct ChatTextButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.frame(minWidth: 44, minHeight: 44).contentShape(.rect).opacity(configuration.isPressed ? 0.5 : 1)
    }
}

/// 一次回复里的草稿合成一张卡，每笔一行。只负责打开编辑页，本身不写账本。
private struct DraftList: View {
    let drafts: [ChatDraft]
    let opened: Set<Int>
    let review: (Int) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            VStack(spacing: 0) {
                ForEach(Array(drafts.enumerated()), id: \.offset) { index, draft in
                    if index > 0 { Divider().overlay(Color.hairline).padding(.horizontal, 18) }
                    Button { review(index) } label: { DraftRow(draft: draft, opened: opened.contains(index)) }
                        .buttonStyle(.plain).accessibilityHint("打开编辑页核对")
                }
            }
            .background(Color.card, in: .rect(cornerRadius: 24, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
            Text("核对并保存后才生效").font(.footnote).foregroundStyle(Color.quiet).padding(.horizontal, 18)
        }
    }
}

private struct DraftRow: View {
    let draft: ChatDraft
    let opened: Bool
    @ScaledMetric(relativeTo: .title2) private var size = 26

    private var receivable: Bool { draft.kind == "receivable" }
    private var label: String {
        if receivable { return "待收款" }
        let kind = Kind(rawValue: draft.kind)
        return kind == .expense ? "已付" : kind?.name ?? "类型待选"
    }
    private var detail: String {
        [draft.merchant.isEmpty ? "对象待填" : draft.merchant, draft.category.isEmpty ? "分类待填" : draft.category, draft.date.hasPrefix(Day.today) ? String(draft.date.suffix(5)) : draft.date]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    Text(label).fontWeight(.semibold).foregroundStyle(receivable ? Color.warnInk : .ink)
                        .padding(.horizontal, 9).padding(.vertical, 3).background(receivable ? Color.warnSoft : .track, in: .capsule)
                    if receivable { Text("不计入收入").foregroundStyle(Color.quiet) }
                }.font(.footnote)
                Text(Money.parse(draft.amount).map(Money.full) ?? "金额待填")
                    .font(.system(size: size, weight: .medium, design: .serif)).lineLimit(1).minimumScaleFactor(0.5).foregroundStyle(Color.ink)
                Text(verbatim: detail).font(.footnote).foregroundStyle(Color.quiet).lineLimit(2)
                if draft.existingID != nil {
                    Label("可能已有这笔，打开后选择", systemImage: "doc.on.doc")
                        .font(.footnote.weight(.semibold)).foregroundStyle(Color.clayText)
                }
            }
            Spacer(minLength: 0)
            HStack(spacing: 4) {
                Text(opened ? "已打开" : "核对").font(.subheadline.weight(opened ? .regular : .semibold))
                Image(systemName: "chevron.right").font(.caption2.weight(.semibold))
            }.foregroundStyle(opened ? Color.quiet : .clayText).fixedSize()
        }
        .multilineTextAlignment(.leading)
        .padding(.horizontal, 18).padding(.vertical, 14).contentShape(.rect)
    }
}

// MARK: 模型设置

private enum ChatTarget {
    static func clean(_ text: String) -> String {
        var out = text.trimmingCharacters(in: .whitespacesAndNewlines)
        while out.hasSuffix("/") { out.removeLast() }
        return out
    }
    static func name(_ config: ChatConfig) -> String {
        if config.unavailable { return "检查模型设置" }
        guard config.custom else { return config.yuan ? "元知 AI" : "手机识图" }
        guard problem(config) == nil, let host = host(config.base) else { return "配置模型" }
        return "\(host) · \(config.model)"
    }
    static func host(_ base: String) -> String? {
        guard let url = URLComponents(string: clean(base)), let host = url.host, !host.isEmpty else { return nil }
        return url.port.map { "\(host):\($0)" } ?? host
    }
    static func baseError(_ base: String) -> String? {
        let text = clean(base)
        if text.isEmpty { return "请填写 API 根地址" }
        guard let url = URLComponents(string: text), url.scheme?.lowercased() == "https", host(text) != nil else { return "请填写以 https:// 开头的完整地址" }
        if url.user != nil || url.password != nil || url.query != nil || url.fragment != nil { return "地址里不能带账号、参数或 #" }
        if url.path.hasSuffix("/chat/completions") { return "只填根地址，去掉末尾的 /chat/completions" }
        return nil
    }
    static func problem(_ config: ChatConfig) -> String? {
        if config.unavailable { return "无法读取模型设置，请解锁后重试或重新配置。" }
        guard config.custom else { return nil }
        if let error = baseError(config.base) { return error }
        if clean(config.model).isEmpty { return "请填写模型名" }
        return clean(config.key).isEmpty ? "请填写 Key" : nil
    }
}

private struct ChatSettings: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    private let original: ChatConfig
    private let talking: Bool
    private let saved: () -> Void
    @State private var mode: Int
    private var custom: Bool { mode == 2 }
    @State private var base: String
    @State private var model: String
    @State private var key: String
    @State private var tried = false
    @State private var error: String?
    @State private var leaving = false
    @FocusState private var focus: Field?
    private enum Field { case base, model, key }

    init(config: ChatConfig, talking: Bool, saved: @escaping () -> Void) {
        original = config; self.talking = talking; self.saved = saved
        _mode = State(initialValue: config.custom ? 2 : config.yuan ? 1 : 0); _base = State(initialValue: config.base)
        _model = State(initialValue: config.model); _key = State(initialValue: config.key)
    }

    private var dirty: Bool { (mode == 1) != original.yuan || custom != original.custom || base != original.base || model != original.model || key != original.key }
    private var moved: Bool {
        original.unavailable || (mode == 1) != original.yuan || custom != original.custom ||
        (custom && (ChatTarget.clean(base) != ChatTarget.clean(original.base) || model != original.model || key != original.key))
    }
    private var note: String {
        if custom { return "图片、问题和近期对话会发到这里。" }
        guard mode == 1 else { return "截图在手机上识别，只发送识别文字和近期对话。" }
        return "截图仅发送文字。元知 AI 会计入用量并保存对话。"
    }
    private var modelError: String? { ChatTarget.clean(model).isEmpty ? "请填写模型名" : nil }
    private var keyError: String? { key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "请填写 Key" : nil }

    var body: some View {
        NavigationStack {
            Form {
                if original.unavailable { Text("无法读取原配置，请解锁后重试。保存会替换原配置。").foregroundStyle(Color.danger) }
                if let error { Section { Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger) }.listRowBackground(Color.card) }
                Section {
                    Picker("模型服务", selection: $mode) {
                        Text("手机识图").tag(0)
                        if store.origoAccount { Text("元知 AI").tag(1) }
                        Text("自定义").tag(2)
                    }.pickerStyle(.segmented)
                }.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
                if custom {
                    Section {
                        TextField("API 根地址", text: $base, prompt: Text(verbatim: "https://…/v1")).keyboardType(.URL).textContentType(.URL)
                            .focused($focus, equals: .base).submitLabel(.next).onSubmit { focus = .model }
                        hint(ChatTarget.baseError(base))
                        TextField("模型名", text: $model).keyboardType(.asciiCapable)
                            .focused($focus, equals: .model).submitLabel(.next).onSubmit { focus = .key }
                        hint(modelError)
                        SecureField("Key", text: $key).focused($focus, equals: .key).submitLabel(.done).onSubmit { focus = nil }
                        hint(keyError)
                    } footer: { Text("Key 加密保存在本机。") }
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
                }
                Section {
                    LabeledContent("发送到") {
                        Text(verbatim: custom ? ChatTarget.host(base) ?? "待填写" : (mode == 1 ? "元知 AI" : store.serverAddress)).lineLimit(2).truncationMode(.middle)
                    }
                } footer: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(note)
                        if talking, moved { Text("请先清空对话并移除图片，再更换模型。").foregroundStyle(Color.warnInk) }
                    }
                }.listRowBackground(Color.card)
            }
            .ledgerList().scrollDismissesKeyboard(.interactively)
            .navigationTitle("模型设置").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消", systemImage: "xmark") { if dirty { leaving = true } else { dismiss() } }
                        .confirmationDialog("还有没保存的修改。", isPresented: $leaving, titleVisibility: .visible) {
                            Button("放弃修改", role: .destructive) { dismiss() }
                            Button("继续编辑", role: .cancel) {}
                        }
                }
                ToolbarItem(placement: .confirmationAction) { Button("保存", systemImage: "checkmark", action: save).buttonStyle(.glassProminent) }
            }
        }
        .tint(.clay).interactiveDismissDisabled(dirty)
    }

    @ViewBuilder private func hint(_ text: String?) -> some View {
        if tried, let text { Text(text).font(.footnote).foregroundStyle(Color.danger) }
    }
    private func save() {
        tried = true; focus = nil; error = nil
        if talking && moved { error = "请先清空对话并移除图片，再更换模型。"; return }
        let next = ChatConfig(custom: custom, base: ChatTarget.clean(base), model: model.trimmingCharacters(in: .whitespacesAndNewlines),
                              key: key.trimmingCharacters(in: .whitespacesAndNewlines), yuan: mode == 1)
        guard ChatTarget.problem(next) == nil else { return }
        do { try store.saveChatConfig(next); saved(); dismiss() } catch { self.error = chatMessage(error, "没有保存，请重试。") }
    }
}

private func chatMessage(_ error: Error, _ fallback: String) -> String {
    (error as? APIError)?.message ?? (error as? LocalizedError)?.errorDescription ?? fallback
}

// MARK: 会话

@MainActor @Observable
private final class ChatSession {
    struct Message: Identifiable {
        enum State { case done, waiting, failed(String) }
        let id = UUID()
        let mine: Bool
        let text: String
        var thumb: UIImage?
        /// 收到回复后就释放原图，只留缩略图。
        var jpeg: Data?
        var drafts: [ChatDraft] = []
        var opened = Set<Int>()
        var state = State.done

        /// 带进下一轮的文字。有草稿时沿用回复的 JSON 结构，方便接着说“金额改一下”。
        var turn: ChatTurn { ChatTurn(role: mine ? "user" : "assistant", text: drafts.isEmpty ? text : structured) }
        private var structured: String {
            var out = text
            // 每轮最多带 4000 字，放不下就先缩短备注，保证结构完整。
            for limit in [480, 120, 40, 0] {
                let rows = drafts.map { draft -> [String: Any] in
                    let row: [String: Any] = ["kind": draft.kind, "amount": draft.amount, "date": draft.date, "merchant": draft.merchant,
                                              "category": draft.category, "note": String(draft.note.prefix(limit))]
                    return row
                }
                let body: [String: Any] = ["text": String(text.prefix(600)), "drafts": rows]
                guard let data = try? JSONSerialization.data(withJSONObject: body, options: [.sortedKeys, .withoutEscapingSlashes]) else { return text }
                out = String(decoding: data, as: UTF8.self)
                if out.count <= 4000 { break }
            }
            return out
        }
    }

    var config: ChatConfig?
    var text = ""
    private(set) var messages: [Message] = []
    private(set) var sending = false
    private(set) var photo: ChatPhoto?
    private(set) var loadingPhoto = false
    private(set) var photoError: String?
    /// 有新内容时递增，界面据此滚到末尾。
    private(set) var revision = 0

    @ObservationIgnored private var job = 0
    @ObservationIgnored private var photoJob = 0
    @ObservationIgnored private var task: Task<Void, Never>?

    private var trimmed: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
    var ready: Bool { config != nil && !sending && !loadingPhoto && (!trimmed.isEmpty || photo != nil) }

    func send(_ store: Store) {
        guard ready else { return }
        let message = Message(mine: true, text: trimmed.isEmpty ? "识别这张图片里的账目" : trimmed, thumb: photo?.thumb, jpeg: photo?.jpeg)
        text = ""; dropPhoto()
        messages.append(message)
        run(message.id, store)
    }
    func retry(_ id: UUID, _ store: Store) {
        guard !sending, let index = messages.firstIndex(where: { $0.id == id }) else { return }
        messages.append(messages.remove(at: index))
        run(id, store)
    }
    func remove(_ id: UUID) { messages.removeAll { $0.id == id } }
    func open(_ id: UUID, _ draft: Int) { change(id) { $0.opened.insert(draft) } }
    func stop() {
        guard sending else { return }
        finish()
        for i in messages.indices { if case .waiting = messages[i].state { messages[i].state = .failed("已停止等待，内容可能已经发出。") } }
    }
    func clear() { finish(); messages = [] }

    private func finish() { job += 1; task?.cancel(); task = nil; sending = false }
    private func change(_ id: UUID, _ edit: (inout Message) -> Void) {
        if let index = messages.firstIndex(where: { $0.id == id }) { edit(&messages[index]) }
    }

    private func run(_ id: UUID, _ store: Store) {
        guard let config, let message = messages.first(where: { $0.id == id }) else { return }
        // 没成功的消息不算上下文，剩下的总是一问一答，按双数截取。
        let history = messages.filter { if case .done = $0.state { $0.id != id } else { false } }.suffix(20).map(\.turn)
        change(id) { $0.state = .waiting }
        job += 1; sending = true; revision += 1
        let mine = job
        task = Task {
            do {
                let reply = try await store.chat(config, history: history, text: message.text, jpeg: message.jpeg)
                guard mine == job else { return }
                let words = reply.text.trimmingCharacters(in: .whitespacesAndNewlines)
                if words.isEmpty, reply.drafts.isEmpty {
                    change(id) { $0.state = .failed("没有收到内容，请重试。") }
                } else {
                    change(id) { $0.state = .done; $0.jpeg = nil }
                    messages.append(Message(mine: false, text: words, drafts: reply.drafts))
                    AccessibilityNotification.Announcement(reply.drafts.isEmpty ? "收到回复" : "收到回复，有 \(reply.drafts.count) 份草稿待核对").post()
                }
            } catch {
                guard mine == job else { return }
                change(id) { $0.state = .failed(chatMessage(error, "没有收到回复，请重试。")) }
            }
            sending = false; task = nil; revision += 1
        }
    }

    // MARK: 图片

    func dropPhoto() { photoJob += 1; photo = nil; loadingPhoto = false; photoError = nil }
    func load(_ item: PhotosPickerItem) {
        prepare { try? await item.loadTransferable(type: ChatPhoto.self) }
    }
    func load(_ url: URL) {
        prepare {
            await Task.detached(priority: .userInitiated) {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                return try? ChatPhoto(file: url)
            }.value
        }
    }
    func load(_ image: UIImage) {
        prepare {
            await Task.detached(priority: .userInitiated) {
                guard let data = image.jpegData(compressionQuality: 0.95),
                      let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil as ChatPhoto? }
                return try? ChatPhoto(source: source)
            }.value
        }
    }
    private func prepare(_ read: @escaping () async -> ChatPhoto?) {
        dropPhoto()
        loadingPhoto = true
        let mine = photoJob
        Task {
            let picked = await read()
            guard mine == photoJob else { return }
            loadingPhoto = false
            if let picked { photo = picked } else { photoError = "没有读出这张图片，请换一张。" }
        }
    }
}

/// 从文件直接降采样，不把原图整张解码进内存。重新编码后不带拍摄地点等信息。
private struct ChatPhoto: Transferable, Sendable {
    let jpeg: Data
    let thumb: UIImage

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { try ChatPhoto(file: $0.file) }
    }

    init(file: URL) throws {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary)
        else { throw CocoaError(.fileReadCorruptFile) }
        try self.init(source: source)
    }
    init(source: CGImageSource) throws {
        guard let image = Self.sample(source, 1600), let data = Self.encode(image),
              let small = CGImageSourceCreateWithData(data as CFData, nil).flatMap({ Self.sample($0, 600) })
        else { throw CocoaError(.fileReadCorruptFile) }
        jpeg = data
        thumb = UIImage(cgImage: small)
    }

    private static func sample(_ source: CGImageSource, _ side: Int) -> CGImage? {
        CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: side, kCGImageSourceShouldCacheImmediately: true
        ] as CFDictionary)
    }
    private static func encode(_ image: CGImage) -> Data? {
        for side in [1600, 1280, 1024, 768] {
            guard let flat = flatten(image, side) else { return nil }
            for quality in [0.82, 0.68, 0.5] {
                let out = NSMutableData()
                guard let target = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
                CGImageDestinationAddImage(target, flat, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
                if CGImageDestinationFinalize(target), out.length <= 1_500_000 { return out as Data }
            }
        }
        return nil
    }
    /// JPEG 没有透明，先铺白底。
    private static func flatten(_ image: CGImage, _ side: Int) -> CGImage? {
        let scale = min(1, Double(side) / Double(max(image.width, image.height)))
        let width = max(1, Int(Double(image.width) * scale)), height = max(1, Int(Double(image.height) * scale))
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
        else { return nil }
        let box = CGRect(x: 0, y: 0, width: width, height: height)
        context.interpolationQuality = .high
        context.setFillColor(red: 1, green: 1, blue: 1, alpha: 1)
        context.fill(box)
        context.draw(image, in: box)
        return context.makeImage()
    }
}
