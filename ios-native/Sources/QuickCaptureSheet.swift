import SwiftUI

struct QuickCaptureImage: Identifiable {
    let id = UUID()
    let jpeg: Data
    let thumb: UIImage?
}

/// 收到快捷指令截屏或相册图片后，以原生半屏形式展示纯视觉 AI 识图进度与结果。
struct QuickCaptureSheet: View {
    let capture: QuickCaptureImage
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss

    private enum Phase {
        case analyzing(modelName: String)
        case recorded(entry: Entry, result: VisionCaptureResult)
        case duplicate(existing: Entry, confirmation: String, draft: ChatDraft, result: VisionCaptureResult)
        case review(result: VisionCaptureResult)
        case failed(String)
    }

    private static let compactDetent = PresentationDetent.height(316)

    @State private var phase: Phase = .analyzing(modelName: "")
    @State private var detent: PresentationDetent = compactDetent
    @State private var savingDraftID: String?
    @State private var savedDraftIDs = Set<String>()
    @State private var actionError: String?
    @State private var showModelSettings = false
    @State private var runID = UUID()

    var body: some View {
        VStack(spacing: 0) {
            topBar

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    switch phase {
                    case .analyzing(let modelName):
                        analyzingBody(modelName)
                    case let .recorded(entry, result):
                        recordedBody(entry: entry, result: result)
                    case let .duplicate(existing, confirmation, draft, result):
                        duplicateBody(existing: existing, confirmation: confirmation, draft: draft, result: result)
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
                .padding(.horizontal, 22)
                .padding(.top, 6)
                .padding(.bottom, 24)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background(Color.page)
        .tint(.clay)
        .presentationDetents([Self.compactDetent, .medium, .large], selection: $detent)
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(Color.page)
        .task(id: "\(capture.id)-\(runID)") { await runRecognition() }
        .sheet(isPresented: $showModelSettings) {
            NavigationStack {
                AISettingsView(presentedInSheet: true)
            }
            .tint(.clay)
        }
    }

    // MARK: 极简顶栏

    private var topBar: some View {
        HStack(spacing: 10) {
            statusHeader
            Spacer(minLength: 8)
            Button {
                showModelSettings = true
            } label: {
                Image(systemName: "sparkles")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Color.quiet)
                    .frame(width: 32, height: 32)
                    .background(Color.track, in: Circle())
            }
            .accessibilityLabel("AI 模型设置")

            Button {
                dismiss()
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Color.quiet)
                    .frame(width: 32, height: 32)
                    .background(Color.track, in: Circle())
            }
            .accessibilityLabel("关闭")
        }
        .padding(.horizontal, 22)
        .padding(.top, 20)
        .padding(.bottom, 12)
    }

    @ViewBuilder
    private var statusHeader: some View {
        switch phase {
        case .analyzing:
            Text("记一笔")
                .font(.headline)
                .foregroundStyle(Color.ink)
        case .recorded:
            Label("已记入\(store.latest(.personal).name)", systemImage: "checkmark.circle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.clayText)
        case .duplicate:
            Label("已有相近流水", systemImage: "doc.on.doc")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.warnInk)
        case .review(let result):
            switch result.status {
            case .pending:
                Label("待支付，未入账", systemImage: "clock")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.warnInk)
            case .refund:
                Label("退款记录，请核对", systemImage: "arrow.uturn.backward")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.warnInk)
            case .invalid:
                Text("未识别到交易")
                    .font(.headline)
                    .foregroundStyle(Color.quiet)
            case .paid, .review:
                Text("核对并记账")
                    .font(.headline)
                    .foregroundStyle(Color.ink)
            }
        case .failed:
            Label("识别未完成", systemImage: "exclamationmark.circle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.danger)
        }
    }

    // MARK: 缩略图

    @ViewBuilder
    private func receiptThumb(width: CGFloat = 48, height: CGFloat = 64) -> some View {
        if let thumb = capture.thumb {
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
    }

    // MARK: 各状态内容（无嵌套大框、清晰留白层级）

    private func analyzingBody(_ modelName: String) -> some View {
        HStack(spacing: 16) {
            receiptThumb(width: 54, height: 72)
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    ProgressView()
                        .controlSize(.small)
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
        .padding(.vertical, 12)
    }

    private func recordedBody(entry: Entry, result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(alignment: .top, spacing: 14) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(entry.fields.signed)
                        .font(.system(size: 34, weight: .semibold, design: .serif))
                        .monospacedDigit()
                        .foregroundStyle(Color.ink)
                    Text(verbatim: entry.merchant)
                        .font(.body.weight(.medium))
                        .foregroundStyle(Color.ink)
                        .lineLimit(2)
                    Text([entry.category, entry.clock, result.usedModel].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.footnote)
                        .foregroundStyle(Color.quiet)
                        .lineLimit(1)
                    if !entry.note.isEmpty {
                        Text(verbatim: entry.note)
                            .font(.footnote)
                            .foregroundStyle(Color.quiet)
                            .lineLimit(2)
                    }
                }
                Spacer(minLength: 8)
                receiptThumb()
            }

            if let note = result.fallbackNote {
                Text(note)
                    .font(.caption)
                    .foregroundStyle(Color.warnInk)
            }

            HStack(spacing: 10) {
                Button {
                    store.postCaptureAction = .editEntry(entry.id)
                    dismiss()
                } label: {
                    Text("修改")
                        .fontWeight(.medium)
                        .frame(maxWidth: .infinity, minHeight: 46)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)

                Button {
                    dismiss()
                } label: {
                    Text("完成")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity, minHeight: 46)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
            }
        }
    }

    private func duplicateBody(existing: Entry, confirmation: String, draft: ChatDraft, result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .top, spacing: 14) {
                VStack(alignment: .leading, spacing: 5) {
                    Text(existing.fields.signed)
                        .font(.system(size: 30, weight: .semibold, design: .serif))
                        .monospacedDigit()
                        .foregroundStyle(Color.ink)
                    Text("1 分钟内已记过：\(existing.merchant)（\(existing.clock)）")
                        .font(.subheadline)
                        .foregroundStyle(Color.quiet)
                }
                Spacer(minLength: 8)
                receiptThumb()
            }

            HStack(spacing: 10) {
                Button {
                    store.postCaptureAction = .editEntry(existing.id)
                    dismiss()
                } label: {
                    Text("修改原笔")
                        .fontWeight(.medium)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)

                Button {
                    Task { await commitDraft(draft, result: result, confirmedDuplicate: confirmation) }
                } label: {
                    Text("仍另记一笔")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .disabled(savingDraftID != nil)
            }

            if result.drafts.count > 1 {
                Button("返回继续核对其他笔") {
                    phase = .review(result: result)
                }
                .font(.footnote.weight(.medium))
                .foregroundStyle(Color.clayText)
                .frame(maxWidth: .infinity)
            }
        }
    }

    private func reviewBody(_ result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 14) {
                VStack(alignment: .leading, spacing: 4) {
                    if !result.summary.isEmpty {
                        Text(verbatim: result.summary)
                            .font(.subheadline)
                            .foregroundStyle(Color.ink)
                    }
                    Text(result.usedModel)
                        .font(.caption)
                        .foregroundStyle(Color.quiet)
                    if let note = result.fallbackNote {
                        Text(note)
                            .font(.caption)
                            .foregroundStyle(Color.warnInk)
                    }
                }
                Spacer(minLength: 8)
                receiptThumb(width: 44, height: 58)
            }

            ForEach(result.drafts) { draft in
                draftItem(draft, result: result)
            }

            HStack(spacing: 16) {
                Button {
                    handoffToChat(hint: result.summary.isEmpty ? "请帮我核对这张截图里的账目" : result.summary)
                } label: {
                    Label("转对话", systemImage: "bubble.left")
                        .font(.footnote.weight(.medium))
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.clayText)

                Button {
                    runID = UUID()
                } label: {
                    Label("重新识别", systemImage: "arrow.clockwise")
                        .font(.footnote.weight(.medium))
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.quiet)

                Spacer()
            }
            .padding(.top, 2)
        }
    }

    private func draftItem(_ draft: ChatDraft, result: VisionCaptureResult) -> some View {
        let saved = savedDraftIDs.contains(draft.id)
        let busy = savingDraftID == draft.id
        return VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text(Money.parse(draft.amount).map(Money.full) ?? draft.amount)
                    .font(.system(size: 26, weight: .semibold, design: .serif))
                    .monospacedDigit()
                    .foregroundStyle(Color.ink)
                Spacer(minLength: 8)
                Text("\(draft.category) · \(shortTime(draft.date))")
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
            }
            Text(verbatim: draft.merchant)
                .font(.body.weight(.medium))
                .foregroundStyle(Color.ink)
            if !draft.note.isEmpty {
                Text(verbatim: draft.note)
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
                    .lineLimit(2)
            }
            if saved {
                Label("已记入", systemImage: "checkmark.circle.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.clayText)
            } else {
                HStack(spacing: 10) {
                    Button {
                        openDraftInEditor(draft)
                    } label: {
                        Text("编辑")
                            .fontWeight(.medium)
                            .frame(maxWidth: .infinity, minHeight: 42)
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .disabled(savingDraftID != nil)

                    Button {
                        Task { await commitDraft(draft, result: result) }
                    } label: {
                        HStack(spacing: 6) {
                            if busy { ProgressView().controlSize(.small) }
                            Text(result.status == .pending ? "确认已付" : "记一笔")
                                .fontWeight(.semibold)
                        }
                        .frame(maxWidth: .infinity, minHeight: 42)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                    .disabled(savingDraftID != nil)
                }
            }
        }
        .padding(16)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .strokeBorder(Color.hairline, lineWidth: 0.5)
        }
    }

    private func failedBody(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(alignment: .top, spacing: 14) {
                receiptThumb(width: 48, height: 64)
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
                        .frame(maxWidth: .infinity, minHeight: 46)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)

                Button {
                    runID = UUID()
                } label: {
                    Text("重试")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity, minHeight: 46)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
            }

            Button {
                handoffToChat(hint: "请帮我识别这张付款截图")
            } label: {
                Text("带图转到对话")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Color.clayText)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.plain)
        }
    }

    // MARK: 执行逻辑

    private func runRecognition() async {
        actionError = nil
        phase = .analyzing(modelName: "")
        detent = Self.compactDetent
        do {
            let result = try await store.recognizeScreenshotWithAI(jpeg: capture.jpeg, bookKind: .personal) { modelName in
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
                detent = result.drafts.count > 1 ? .large : .medium
            }
        } catch is CancellationError {
            return
        } catch {
            phase = .failed((error as? APIError)?.message ?? "识图失败，请检查模型设置后重试。")
            detent = Self.compactDetent
        }
    }

    private func fields(from draft: ChatDraft) -> Fields? {
        let isReceivable = draft.kind == "receivable"
        let resolvedKind: Kind? = isReceivable ? .transfer : Kind(rawValue: draft.kind)
        guard let kind = resolvedKind,
              let cents = Money.parse(draft.amount) else { return nil }
        let normalized = draft.date.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: " ", with: "T")
        let candidate = normalized.count == 16 ? normalized + ":00" : normalized
        let parsedDate = Day.date(candidate)
        let now = Date.now
        let validDate = Day.text(parsedDate) == candidate
            && parsedDate >= now.addingTimeInterval(-365 * 86400)
            && parsedDate <= now.addingTimeInterval(86400)
        let time = validDate ? candidate : Day.text(now)
        let rawNote = String(draft.note.unicodeScalars.prefix(isReceivable ? 495 : 500))
        let note = isReceivable ? (Fields.dueMark + rawNote) : rawNote
        return Fields(
            time: time,
            kind: kind,
            cents: cents,
            merchant: String(draft.merchant.unicodeScalars.prefix(120)),
            category: String(draft.category.unicodeScalars.prefix(32)),
            note: note
        )
    }

    private func commitDraft(
        _ draft: ChatDraft,
        result: VisionCaptureResult,
        confirmedDuplicate: String? = nil,
        isAuto: Bool = false
    ) async {
        guard let item = fields(from: draft) else {
            if isAuto {
                phase = .review(result: result)
                detent = .medium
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
            if store.book.id == Book.personal.id {
                await store.refresh()
                guard ticket == store.session else { return }
            }
            if isAuto || result.drafts.count == 1 {
                phase = .recorded(entry: entry, result: result)
                detent = Self.compactDetent
            } else {
                phase = .review(result: result)
                store.toast = "已记 \(entry.fields.signed)"
            }
        } catch let err as APIError {
            guard ticket == store.session else { return }
            if err.status == 401 {
                dismiss()
                store.unauthorized()
                return
            }
            if let dup = err.duplicate {
                phase = .duplicate(existing: dup.duplicate, confirmation: dup.confirmation, draft: draft, result: result)
                detent = Self.compactDetent
            } else if isAuto {
                actionError = err.message
                phase = .review(result: result)
                detent = .medium
            } else {
                actionError = err.message
            }
        } catch {
            guard ticket == store.session else { return }
            let msg = "保存未完成，请重试。"
            if isAuto {
                actionError = msg
                phase = .review(result: result)
                detent = .medium
            } else {
                actionError = msg
            }
        }
    }

    private func shortTime(_ raw: String) -> String {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.count >= 16 { return String(s.dropFirst(11).prefix(5)) }
        return String(s.suffix(5))
    }

    private func openDraftInEditor(_ draft: ChatDraft) {
        store.postCaptureAction = .reviewDraft(draft)
        dismiss()
    }

    private func handoffToChat(hint: String) {
        store.postCaptureAction = .handoffToChat(capture.jpeg, hint)
        dismiss()
    }
}
