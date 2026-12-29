import SwiftUI

struct QuickCaptureImage: Identifiable {
    let id = UUID()
    let jpeg: Data
    let thumb: UIImage?
}

/// 收到快捷指令截屏或相册测试图片后，按用户配置的 AI 识图模型排序（含自动回退）直接视觉识别，展示清晰结果并支持一键修改。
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

    @State private var phase: Phase = .analyzing(modelName: "")
    @State private var savingDraftID: String?
    @State private var savedDraftIDs = Set<String>()
    @State private var actionError: String?
    @State private var showModelSettings = false
    @State private var visionSummary = ""
    @State private var runID = UUID()

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    headerPreview

                    switch phase {
                    case .analyzing(let modelName):
                        analyzingCard(modelName)
                    case let .recorded(entry, result):
                        recordedCard(entry: entry, result: result)
                    case let .duplicate(existing, confirmation, draft, result):
                        duplicateCard(existing: existing, confirmation: confirmation, draft: draft, result: result)
                    case .review(let result):
                        reviewCard(result)
                    case .failed(let message):
                        failedCard(message)
                    }

                    if let actionError {
                        Label(actionError, systemImage: "exclamationmark.circle")
                            .font(.footnote)
                            .foregroundStyle(Color.danger)
                            .padding(.horizontal, 4)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
                .frame(maxWidth: 520)
                .frame(maxWidth: .infinity)
            }
            .background(Color.page.ignoresSafeArea())
            .navigationTitle("AI 识图记账")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("模型", systemImage: "sparkles") { showModelSettings = true }
                }
            }
        }
        .tint(.clay)
        .onAppear { visionSummary = store.aiSettings().summary(for: .vision, origoAccount: store.origoAccount) }
        .task(id: "\(capture.id)-\(runID)") { await runRecognition() }
        .sheet(isPresented: $showModelSettings) {
            NavigationStack {
                AISettingsView(presentedInSheet: true) {
                    visionSummary = store.aiSettings().summary(for: .vision, origoAccount: store.origoAccount)
                }
            }
            .tint(.clay)
        }
    }

    private var headerPreview: some View {
        HStack(spacing: 14) {
            if let thumb = capture.thumb {
                Image(uiImage: thumb)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 58, height: 78)
                    .clipShape(.rect(cornerRadius: 12, style: .continuous))
                    .overlay { RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
            }
            VStack(alignment: .leading, spacing: 4) {
                Text("记入「\(store.latest(.personal).name)」")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(Color.ink)
                Text("识图链路：\(visionSummary.isEmpty ? store.aiSettings().summary(for: .vision, origoAccount: store.origoAccount) : visionSummary)")
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
                    .lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
    }

    private func analyzingCard(_ modelName: String) -> some View {
        HStack(spacing: 12) {
            ProgressView()
            VStack(alignment: .leading, spacing: 3) {
                Text(modelName.isEmpty ? "正在准备 AI 识图…" : "正在用 \(modelName) 识别截图…")
                    .font(.body.weight(.medium))
                    .foregroundStyle(Color.ink)
                Text("直接视觉识别，额度不足或异常时自动切换兜底模型。")
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
            }
            Spacer(minLength: 0)
        }
        .padding(18)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }

    private func modelBadge(_ result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Image(systemName: "sparkles").font(.caption2)
                Text("识别模型：\(result.usedModel)")
            }
            .font(.caption.weight(.medium))
            .foregroundStyle(Color.quiet)
            if let note = result.fallbackNote {
                Text(note)
                    .font(.caption)
                    .foregroundStyle(Color.warnInk)
            }
        }
    }

    private func recordedCard(entry: Entry, result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("已自动记入个人账本", systemImage: "checkmark.circle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.clayText)

            HStack(alignment: .firstTextBaseline) {
                Text(entry.fields.signed)
                    .font(.system(.title, design: .serif, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(Color.ink)
                Spacer(minLength: 8)
                Text("\(entry.category) · \(entry.clock)")
                    .font(.subheadline)
                    .foregroundStyle(Color.quiet)
            }

            Text(verbatim: entry.merchant)
                .font(.body.weight(.medium))
                .foregroundStyle(Color.ink)

            if !entry.note.isEmpty {
                Text(verbatim: entry.note)
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
            }

            modelBadge(result)

            HStack(spacing: 12) {
                Button {
                    store.postCaptureAction = .editEntry(entry.id)
                    dismiss()
                } label: {
                    Label("手动修改", systemImage: "square.and.pencil")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity, minHeight: 40)
                }
                .buttonStyle(.glassProminent)

                Button {
                    dismiss()
                } label: {
                    Text("完成")
                        .fontWeight(.medium)
                        .frame(minWidth: 76, minHeight: 40)
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(18)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 22, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
    }

    private func duplicateCard(existing: Entry, confirmation: String, draft: ChatDraft, result: VisionCaptureResult) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("1 分钟内已有同额流水，未重复记入", systemImage: "doc.on.doc.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.warnInk)

            Text("已有记录：\(existing.merchant) · \(existing.fields.signed)（\(existing.clock)）")
                .font(.subheadline)
                .foregroundStyle(Color.ink)

            modelBadge(result)

            HStack(spacing: 10) {
                Button {
                    store.postCaptureAction = .editEntry(existing.id)
                    dismiss()
                } label: {
                    Text("修改原笔").fontWeight(.semibold).frame(maxWidth: .infinity, minHeight: 38)
                }
                .buttonStyle(.glassProminent)

                Button {
                    Task { await commitDraft(draft, result: result, confirmedDuplicate: confirmation) }
                } label: {
                    Text("仍另记一笔").frame(maxWidth: .infinity, minHeight: 38)
                }
                .buttonStyle(.bordered)
                .disabled(savingDraftID != nil)
            }
            if result.drafts.count > 1 {
                Button("返回继续核对其他笔") {
                    phase = .review(result: result)
                }
                .font(.subheadline)
                .foregroundStyle(Color.clayText)
                .frame(maxWidth: .infinity, minHeight: 34)
            }
        }
        .padding(18)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    private func reviewCard(_ result: VisionCaptureResult) -> some View {
        let title: String
        let icon: String
        let accent: Color
        switch result.status {
        case .pending:
            title = "待支付订单，未自动入账"
            icon = "clock.badge.exclamationmark"
            accent = .warnInk
        case .refund:
            title = "识别到退款记录，请核对"
            icon = "arrow.uturn.backward.circle"
            accent = .warnInk
        case .invalid:
            title = "未识别为有效付款"
            icon = "xmark.circle"
            accent = .quiet
        case .paid, .review:
            title = result.drafts.isEmpty ? "请核对截图内容" : "识别完成，请确认后记账"
            icon = "checkmark.seal"
            accent = .clayText
        }

        return VStack(alignment: .leading, spacing: 14) {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(accent)

            if !result.summary.isEmpty {
                Text(verbatim: result.summary)
                    .font(.subheadline)
                    .foregroundStyle(Color.ink)
            }

            modelBadge(result)

            ForEach(result.drafts) { draft in
                draftRow(draft, result: result)
            }

            HStack(spacing: 10) {
                Button {
                    handoffToChat(hint: result.summary.isEmpty ? "请帮我核对这张截图里的账目" : result.summary)
                } label: {
                    Label("转到对话核对", systemImage: "bubble.left.and.text.bubble.right")
                        .frame(maxWidth: .infinity, minHeight: 38)
                }
                .buttonStyle(.bordered)

                Button {
                    runID = UUID()
                } label: {
                    Label("重新识别", systemImage: "arrow.clockwise")
                        .frame(minHeight: 38)
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(18)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: 22, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
    }

    private func draftRow(_ draft: ChatDraft, result: VisionCaptureResult) -> some View {
        let saved = savedDraftIDs.contains(draft.id)
        let busy = savingDraftID == draft.id
        return VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(Money.parse(draft.amount).map(Money.full) ?? draft.amount)
                    .font(.system(.title3, design: .serif, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(Color.ink)
                Spacer(minLength: 8)
                Text("\(draft.category) · \(draft.date)")
                    .font(.caption)
                    .foregroundStyle(Color.quiet)
            }
            Text(verbatim: draft.merchant)
                .font(.body.weight(.medium))
                .foregroundStyle(Color.ink)
            if !draft.note.isEmpty {
                Text(verbatim: draft.note)
                    .font(.footnote)
                    .foregroundStyle(Color.quiet)
            }
            HStack(spacing: 10) {
                if saved {
                    Label("已记入", systemImage: "checkmark.circle.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.clayText)
                } else {
                    Button {
                        Task { await commitDraft(draft, result: result) }
                    } label: {
                        HStack(spacing: 6) {
                            if busy { ProgressView().controlSize(.small) }
                            Text(result.status == .pending ? "仍要记入" : "确认记入")
                                .fontWeight(.semibold)
                        }
                        .frame(maxWidth: .infinity, minHeight: 36)
                    }
                    .buttonStyle(.glassProminent)
                    .disabled(savingDraftID != nil)

                    Button {
                        openDraftInEditor(draft)
                    } label: {
                        Text("修改后保存")
                            .frame(minHeight: 36)
                    }
                    .buttonStyle(.bordered)
                    .disabled(savingDraftID != nil)
                }
            }
        }
        .padding(14)
        .background(Color.page, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    private func failedCard(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("识图未完成", systemImage: "exclamationmark.triangle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.danger)
            Text(verbatim: message)
                .font(.subheadline)
                .foregroundStyle(Color.ink)
            HStack(spacing: 10) {
                Button {
                    showModelSettings = true
                } label: {
                    Label("检查 AI 模型设置", systemImage: "sparkles")
                        .fontWeight(.semibold)
                        .frame(maxWidth: .infinity, minHeight: 38)
                }
                .buttonStyle(.glassProminent)

                Button("重试") { runID = UUID() }
                    .buttonStyle(.bordered)
            }
            Button {
                handoffToChat(hint: "请帮我识别这张付款截图")
            } label: {
                Text("带图转到对话页")
                    .frame(maxWidth: .infinity, minHeight: 36)
            }
            .buttonStyle(.plain)
            .foregroundStyle(Color.clayText)
        }
        .padding(18)
        .background(Color.card, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    // MARK: 执行逻辑

    private func runRecognition() async {
        actionError = nil
        phase = .analyzing(modelName: "")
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
            }
        } catch is CancellationError {
            return
        } catch {
            phase = .failed((error as? APIError)?.message ?? "识图失败，请检查 AI 模型配置后重试。")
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
            if isAuto { phase = .review(result: result) } else { actionError = "草稿金额或类型无效，请点「修改后保存」。" }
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

    private func openDraftInEditor(_ draft: ChatDraft) {
        store.postCaptureAction = .reviewDraft(draft)
        dismiss()
    }

    private func handoffToChat(hint: String) {
        store.postCaptureAction = .handoffToChat(capture.jpeg, hint)
        dismiss()
    }
}
