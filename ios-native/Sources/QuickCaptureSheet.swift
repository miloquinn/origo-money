import SwiftUI

struct QuickCaptureImage: Identifiable {
    let id = UUID()
    let jpeg: Data?
    let thumb: UIImage?
    /// 若来自灵动岛点开已识别缓存，直接展示识别结果，无需重新调用 AI。
    let preloadedRecord: CaptureCache.Record?

    init(jpeg: Data, thumb: UIImage?) {
        self.jpeg = jpeg
        self.thumb = thumb
        self.preloadedRecord = nil
    }

    init(record: CaptureCache.Record, jpeg: Data?) {
        self.jpeg = jpeg
        self.thumb = jpeg.flatMap { VisionImageCoder.thumbnail(from: $0) }
        self.preloadedRecord = record
    }
}

/// 方案 C App 内液态玻璃浮卡：自适应内容高度、无笨重底部黑块与多余留白；
/// 完整展示 AI 识别结果，整张结果卡可点击直达 EditorView 修改。
struct QuickCaptureOverlay: View {
    let capture: QuickCaptureImage
    let onClose: () -> Void
    @Environment(Store.self) private var store

    private struct DuplicateSummary {
        let entryID: Int
        let signed: String
        let merchant: String
        let category: String
        let clock: String
    }

    private enum Phase {
        case analyzing(modelName: String)
        case recorded(entry: Entry, result: VisionCaptureResult)
        case duplicate(existing: DuplicateSummary, confirmation: String, submittedFields: Fields, draft: ChatDraft, result: VisionCaptureResult)
        case review(result: VisionCaptureResult)
        case failed(String)
    }

    @State private var phase: Phase = .analyzing(modelName: "")
    @State private var savingDraftID: String?
    @State private var savedDraftIDs = Set<String>()
    @State private var undoing = false
    @State private var actionError: String?
    @State private var showModelSettings = false
    @State private var previewThumb = false
    @State private var forceRerun = false
    @State private var runID = UUID()

    private var isMutating: Bool { undoing || savingDraftID != nil }

    var body: some View {
        ZStack {
            Color.black.opacity(0.32)
                .ignoresSafeArea()
                .onTapGesture {
                    if case .analyzing = phase { return }
                    guard !isMutating else { return }
                    onClose()
                }

            ScrollView {
                cardContent
                    .frame(maxWidth: 420)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 24)
            }
            .scrollBounceBehavior(.basedOnSize)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .transition(.opacity.combined(with: .scale(scale: 0.96)))
        .tint(.clay)
        .task(id: "\(capture.id)-\(runID)") { await startOrLoad() }
        .sheet(isPresented: $showModelSettings) {
            NavigationStack {
                AISettingsView(presentedInSheet: true)
            }
            .tint(.clay)
        }
        .sheet(isPresented: $previewThumb) {
            if let thumb = capture.thumb {
                NavigationStack {
                    Image(uiImage: thumb)
                        .resizable()
                        .scaledToFit()
                        .padding(16)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(Color.page)
                        .navigationTitle("识别原图")
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("关闭") { previewThumb = false }
                            }
                        }
                }
            }
        }
    }

    private var cardContent: some View {
        VStack(alignment: .leading, spacing: 16) {
            headerBar

            switch phase {
            case .analyzing(let modelName):
                analyzingBody(modelName)
            case let .recorded(entry, result):
                recordedBody(entry: entry, result: result)
            case let .duplicate(existing, confirmation, submittedFields, draft, result):
                duplicateBody(existing: existing, confirmation: confirmation, submittedFields: submittedFields, draft: draft, result: result)
            case .review(let result):
                reviewBody(result)
            case .failed(let message):
                failedBody(message)
            }

            if let actionError {
                Text(actionError)
                    .font(.footnote)
                    .foregroundStyle(Color.danger)
            }
        }
        .padding(20)
        .background {
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .fill(Color.card.opacity(0.94))
                .glassEffect(.regular, in: .rect(cornerRadius: 28, style: .continuous))
        }
        .overlay {
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .strokeBorder(Color.hairline.opacity(0.9), lineWidth: 0.5)
        }
        .shadow(color: .black.opacity(0.18), radius: 28, y: 14)
    }

    // MARK: 顶栏（状态 + 真实模型名徽标 + 模型设置 + 关闭）

    private var currentModelBadge: String? {
        switch phase {
        case .analyzing(let name): return name.isEmpty ? nil : name
        case .recorded(_, let r): return r.usedModel
        case .duplicate(_, _, _, _, let r): return r.usedModel
        case .review(let r): return r.usedModel
        case .failed: return nil
        }
    }

    private var headerBar: some View {
        HStack(spacing: 8) {
            statusTitle
            if let badge = currentModelBadge, !badge.isEmpty {
                Text(badge)
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(Color.quiet)
                    .lineLimit(1)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Color.track, in: .capsule)
            }
            Spacer(minLength: 4)
            Button {
                showModelSettings = true
            } label: {
                Image(systemName: "sparkles")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Color.quiet)
                    .frame(width: 30, height: 30)
                    .background(Color.track, in: Circle())
            }
            .accessibilityLabel("AI 模型设置")

            Button(action: onClose) {
                Image(systemName: "xmark")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(Color.quiet)
                    .frame(width: 30, height: 30)
                    .background(Color.track, in: Circle())
            }
            .disabled(isMutating)
            .accessibilityLabel("关闭")
        }
    }

    @ViewBuilder
    private var statusTitle: some View {
        switch phase {
        case .analyzing:
            Text("AI 识图")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.ink)
        case .recorded:
            Label("已记账", systemImage: "checkmark.circle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.clayText)
        case .duplicate:
            Label("已有相近流水", systemImage: "doc.on.doc")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.warnInk)
        case .review(let result):
            switch result.status {
            case .pending:
                Label("待支付 · 未入账", systemImage: "clock")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.warnInk)
            case .refund:
                Label("退款记录", systemImage: "arrow.uturn.backward")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.warnInk)
            case .invalid:
                Text("未识别到交易")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.quiet)
            case .paid, .review:
                Text("核对并记账")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.ink)
            }
        case .failed:
            Label("识别未完成", systemImage: "exclamationmark.circle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.danger)
        }
    }

    @ViewBuilder
    private func receiptThumb(width: CGFloat = 44, height: CGFloat = 58) -> some View {
        if let thumb = capture.thumb {
            Button {
                previewThumb = true
            } label: {
                Image(uiImage: thumb)
                    .resizable()
                    .scaledToFill()
                    .frame(width: width, height: height)
                    .clipShape(.rect(cornerRadius: 10, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .strokeBorder(Color.hairline, lineWidth: 0.5)
                    }
            }
            .buttonStyle(.plain)
            .accessibilityLabel("查看识别原图")
        }
    }

    // MARK: 各状态内容

    private func analyzingBody(_ modelName: String) -> some View {
        HStack(spacing: 14) {
            receiptThumb(width: 44, height: 58)
            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("正在识图…")
                        .font(.body.weight(.medium))
                        .foregroundStyle(Color.ink)
                }
                Text(modelName.isEmpty ? store.aiSettings().summary(for: .vision, origoAccount: store.origoAccount) : modelName)
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
    }

    private func recordedBody(entry: Entry, result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            // 整张识别结果卡片直接可点进编辑页
            Button {
                store.postCaptureAction = .editEntry(entry.id)
                onClose()
            } label: {
                HStack(alignment: .center, spacing: 12) {
                    VStack(alignment: .leading, spacing: 5) {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(entry.fields.signed)
                                .font(.system(size: 32, weight: .semibold, design: .serif))
                                .monospacedDigit()
                                .foregroundStyle(Color.ink)
                            CategoryIcon(entry.category, size: 20)
                        }
                        Text(verbatim: entry.merchant)
                            .font(.body.weight(.medium))
                            .foregroundStyle(Color.ink)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                        Text([entry.category, entry.clock, entry.note].filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.footnote)
                            .foregroundStyle(Color.quiet)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                    }
                    Spacer(minLength: 4)
                    VStack(alignment: .trailing, spacing: 8) {
                        receiptThumb(width: 42, height: 54)
                        HStack(spacing: 2) {
                            Text("点此修改")
                                .font(.caption2.weight(.medium))
                            Image(systemName: "chevron.right")
                                .font(.system(size: 10, weight: .semibold))
                        }
                        .foregroundStyle(Color.clayText)
                    }
                }
                .padding(14)
                .background(Color.page.opacity(0.65), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            }
            .buttonStyle(.plain)
            .disabled(isMutating)

            if let note = result.fallbackNote {
                Text(note)
                    .font(.caption)
                    .foregroundStyle(Color.warnInk)
            }

            HStack(spacing: 10) {
                Button {
                    Task { await undoRecorded(entry) }
                } label: {
                    HStack(spacing: 5) {
                        if undoing { ProgressView().controlSize(.small) }
                        Text("撤回")
                            .fontWeight(.medium)
                    }
                    .frame(minWidth: 74, minHeight: 42)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .disabled(undoing)

                Button {
                    store.postCaptureAction = .editEntry(entry.id)
                    onClose()
                } label: {
                    Text("修改")
                        .fontWeight(.medium)
                        .frame(maxWidth: .infinity, minHeight: 42)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .disabled(undoing)

                Button(action: onClose) {
                    Text("完成")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity, minHeight: 42)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .disabled(undoing)
            }
        }
    }

    private func duplicateBody(existing: DuplicateSummary, confirmation: String, submittedFields: Fields, draft: ChatDraft, result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Button {
                store.postCaptureAction = .editEntry(existing.entryID)
                onClose()
            } label: {
                HStack(alignment: .center, spacing: 12) {
                    VStack(alignment: .leading, spacing: 5) {
                        Text(existing.signed)
                            .font(.system(size: 30, weight: .semibold, design: .serif))
                            .monospacedDigit()
                            .foregroundStyle(Color.ink)
                        Text(verbatim: existing.merchant)
                            .font(.body.weight(.medium))
                            .foregroundStyle(Color.ink)
                            .lineLimit(1)
                        Text("1 分钟内已记过 · \(existing.category) · \(existing.clock)")
                            .font(.footnote)
                            .foregroundStyle(Color.quiet)
                            .lineLimit(2)
                    }
                    Spacer(minLength: 4)
                    receiptThumb(width: 42, height: 54)
                }
                .padding(14)
                .background(Color.page.opacity(0.65), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            }
            .buttonStyle(.plain)
            .disabled(isMutating)

            HStack(spacing: 10) {
                Button {
                    store.postCaptureAction = .editEntry(existing.entryID)
                    onClose()
                } label: {
                    Text("修改原笔")
                        .fontWeight(.medium)
                        .frame(maxWidth: .infinity, minHeight: 42)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .disabled(isMutating)

                Button {
                    Task { await commitDraft(draft, result: result, confirmedDuplicate: confirmation, exactFields: submittedFields) }
                } label: {
                    HStack(spacing: 6) {
                        if savingDraftID != nil { ProgressView().controlSize(.small) }
                        Text("仍另记一笔")
                            .fontWeight(.semibold)
                    }
                    .frame(maxWidth: .infinity, minHeight: 42)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .disabled(isMutating)
            }
        }
    }

    private func reviewBody(_ result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if !result.summary.isEmpty || capture.thumb != nil {
                HStack(alignment: .center, spacing: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        if !result.summary.isEmpty {
                            Text(verbatim: result.summary)
                                .font(.subheadline)
                                .foregroundStyle(Color.ink)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        if let note = result.fallbackNote {
                            Text(note)
                                .font(.caption)
                                .foregroundStyle(Color.warnInk)
                        }
                    }
                    Spacer(minLength: 4)
                    receiptThumb(width: 40, height: 52)
                }
            }

            ScrollView {
                VStack(spacing: 10) {
                    ForEach(result.drafts) { draft in
                        draftRow(draft, result: result)
                    }
                }
            }
            .frame(maxHeight: 280)
            .scrollBounceBehavior(.basedOnSize)

            HStack(spacing: 16) {
                if capture.jpeg != nil {
                    Button {
                        handoffToChat(hint: result.summary.isEmpty ? "请帮我核对这张截图里的账目" : result.summary)
                    } label: {
                        Label("转对话", systemImage: "bubble.left")
                            .font(.footnote.weight(.medium))
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Color.clayText)

                    Button {
                        forceRerun = true
                        runID = UUID()
                    } label: {
                        Label("重新识别", systemImage: "arrow.clockwise")
                            .font(.footnote.weight(.medium))
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Color.quiet)
                }
                Spacer()
                if result.drafts.isEmpty || result.drafts.allSatisfy({ savedDraftIDs.contains($0.id) }) {
                    Button(action: onClose) {
                        Text("完成")
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 18)
                            .frame(minHeight: 36)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                }
            }
        }
    }

    private func draftRow(_ draft: ChatDraft, result: VisionCaptureResult) -> some View {
        let saved = savedDraftIDs.contains(draft.id)
        let busy = savingDraftID == draft.id
        return VStack(alignment: .leading, spacing: 10) {
            Button {
                openDraftInEditor(draft)
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline) {
                        Text(Money.parse(draft.amount).map(Money.full) ?? draft.amount)
                            .font(.system(size: 24, weight: .semibold, design: .serif))
                            .monospacedDigit()
                            .foregroundStyle(Color.ink)
                        Spacer(minLength: 8)
                        Text("\(draft.category) · \(shortTime(draft.date))")
                            .font(.caption)
                            .foregroundStyle(Color.quiet)
                        Image(systemName: "chevron.right")
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundStyle(Color.quiet)
                    }
                    Text(verbatim: draft.merchant)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(Color.ink)
                    if !draft.note.isEmpty {
                        Text(verbatim: draft.note)
                            .font(.caption)
                            .foregroundStyle(Color.quiet)
                            .lineLimit(2)
                    }
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .disabled(savingDraftID != nil)

            if saved {
                Label("已记入", systemImage: "checkmark.circle.fill")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Color.clayText)
            } else {
                HStack(spacing: 8) {
                    Button {
                        openDraftInEditor(draft)
                    } label: {
                        Text("编辑")
                            .font(.subheadline.weight(.medium))
                            .frame(maxWidth: .infinity, minHeight: 38)
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .disabled(savingDraftID != nil)

                    Button {
                        Task { await commitDraft(draft, result: result) }
                    } label: {
                        HStack(spacing: 5) {
                            if busy { ProgressView().controlSize(.small) }
                            Text(result.status == .pending ? "确认已付" : "记一笔")
                                .font(.subheadline.weight(.semibold))
                        }
                        .frame(maxWidth: .infinity, minHeight: 38)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                    .disabled(savingDraftID != nil)
                }
            }
        }
        .padding(14)
        .background(Color.page.opacity(0.65), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }

    private func failedBody(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .center, spacing: 12) {
                receiptThumb(width: 42, height: 54)
                Text(verbatim: message)
                    .font(.subheadline)
                    .foregroundStyle(Color.ink)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
            }

            HStack(spacing: 10) {
                Button {
                    showModelSettings = true
                } label: {
                    Text("模型设置")
                        .fontWeight(.medium)
                        .frame(maxWidth: .infinity, minHeight: 42)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)

                if capture.jpeg != nil {
                    Button {
                        forceRerun = true
                        runID = UUID()
                    } label: {
                        Text("重试")
                            .fontWeight(.semibold)
                            .frame(maxWidth: .infinity, minHeight: 42)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                }
            }
        }
    }

    // MARK: 执行逻辑

    private func startOrLoad() async {
        actionError = nil
        if !forceRerun, let pre = capture.preloadedRecord {
            let drafts = pre.drafts.map { $0.toChatDraft() }
            let status = VisionCaptureResult.Status(rawValue: pre.status) ?? .review
            let result = VisionCaptureResult(
                status: status,
                summary: pre.summary,
                drafts: drafts,
                usedModel: pre.usedModel,
                fallbackNote: pre.fallbackNote
            )
            if pre.status == "duplicate",
               let eid = pre.duplicateEntryID,
               let conf = pre.duplicateConfirmation,
               let draft = drafts.first {
                let summary: DuplicateSummary
                if let existing = store.entries.first(where: { $0.id == eid }) {
                    summary = DuplicateSummary(
                        entryID: existing.id,
                        signed: existing.fields.signed,
                        merchant: existing.merchant,
                        category: existing.category,
                        clock: existing.clock
                    )
                } else {
                    let kind = Kind(rawValue: pre.duplicateKind ?? "expense") ?? .expense
                    let cents = pre.duplicateCents ?? (Money.parse(draft.amount) ?? 0)
                    let signed = Fields(
                        time: Day.text(.now),
                        kind: kind,
                        cents: cents,
                        merchant: pre.duplicateMerchant ?? draft.merchant,
                        category: draft.category,
                        note: ""
                    ).signed
                    summary = DuplicateSummary(
                        entryID: eid,
                        signed: signed,
                        merchant: pre.duplicateMerchant ?? draft.merchant,
                        category: draft.category,
                        clock: pre.duplicateClock ?? shortTime(draft.date)
                    )
                }
                let exactFields = pre.submittedFields ?? VisionEngine.fields(from: draft)
                if let exactFields {
                    phase = .duplicate(existing: summary, confirmation: conf, submittedFields: exactFields, draft: draft, result: result)
                    return
                }
            }
            phase = .review(result: result)
            return
        }

        guard let jpeg = capture.jpeg else {
            phase = .failed("未读取到截图数据")
            return
        }
        phase = .analyzing(modelName: "")
        do {
            let result = try await store.recognizeScreenshotWithAI(jpeg: jpeg, bookKind: .personal) { modelName in
                phase = .analyzing(modelName: modelName)
            }
            let autoRecord = store.aiSettings().autoRecordQuickCapture
            if autoRecord,
               result.status == .paid,
               result.drafts.count == 1,
               let draft = result.drafts.first,
               draft.kind == "expense" || draft.kind == "transfer" {
                await commitDraft(draft, result: result, isAuto: true)
            } else {
                phase = .review(result: result)
            }
        } catch is CancellationError {
            return
        } catch {
            phase = .failed((error as? APIError)?.message ?? "识图失败，请检查模型设置后重试。")
        }
    }

    private func commitDraft(
        _ draft: ChatDraft,
        result: VisionCaptureResult,
        confirmedDuplicate: String? = nil,
        exactFields: Fields? = nil,
        isAuto: Bool = false
    ) async {
        guard let item = exactFields ?? VisionEngine.fields(from: draft) else {
            if isAuto {
                phase = .review(result: result)
            } else {
                actionError = "草稿金额或类型无效，请点「编辑」。"
            }
            return
        }
        let ticket = store.session
        savingDraftID = draft.id
        actionError = nil
        defer { savingDraftID = nil }
        let personalAPI = store.api.with(book: Book.personal.id)
        let reqID = "ios-vision-" + draft.requestID.lowercased()
        do {
            let entry = try await personalAPI.createReturningEntry(item, requestID: reqID, confirmed: confirmedDuplicate)
            guard ticket == store.session else { return }
            savedDraftIDs.insert(draft.id)
            // 零阻塞：立即写入本地内存，后台静默全量同步，不再卡住卡片展示。
            store.upsertEntryLocally(entry)
            if isAuto || result.drafts.count == 1 {
                phase = .recorded(entry: entry, result: result)
            } else {
                phase = .review(result: result)
                store.toast = "已记 \(entry.fields.signed)"
            }
        } catch let err as APIError {
            guard ticket == store.session else { return }
            if err.status == 401 {
                onClose()
                store.unauthorized()
                return
            }
            if let dup = err.duplicate {
                let summary = DuplicateSummary(
                    entryID: dup.duplicate.id,
                    signed: dup.duplicate.fields.signed,
                    merchant: dup.duplicate.merchant,
                    category: dup.duplicate.category,
                    clock: dup.duplicate.clock
                )
                phase = .duplicate(existing: summary, confirmation: dup.confirmation, submittedFields: item, draft: draft, result: result)
            } else if isAuto {
                actionError = err.message
                phase = .review(result: result)
            } else {
                actionError = err.message
            }
        } catch {
            guard ticket == store.session else { return }
            let msg = "保存未完成，请重试。"
            if isAuto {
                actionError = msg
                phase = .review(result: result)
            } else {
                actionError = msg
            }
        }
    }

    private func undoRecorded(_ entry: Entry) async {
        let ticket = store.session
        undoing = true
        actionError = nil
        defer { undoing = false }
        let personalAPI = store.api.with(book: Book.personal.id)
        do {
            try await personalAPI.delete(entry)
            guard ticket == store.session else { return }
            store.removeEntryLocally(id: entry.id)
            store.toast = "已撤回"
            onClose()
        } catch let err as APIError {
            guard ticket == store.session else { return }
            if err.status == 401 {
                onClose()
                store.unauthorized()
                return
            }
            actionError = err.message
        } catch {
            guard ticket == store.session else { return }
            actionError = "撤回未完成，请重试。"
        }
    }

    private func shortTime(_ raw: String) -> String {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.count >= 16 { return String(s.dropFirst(11).prefix(5)) }
        return String(s.suffix(5))
    }

    private func openDraftInEditor(_ draft: ChatDraft) {
        store.postCaptureAction = .reviewDraft(draft)
        onClose()
    }

    private func handoffToChat(hint: String) {
        guard let jpeg = capture.jpeg else { return }
        store.postCaptureAction = .handoffToChat(jpeg, hint)
        onClose()
    }
}
