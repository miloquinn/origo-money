import ActivityKit
import AppIntents
import Foundation
import UIKit
import UniformTypeIdentifiers
import UserNotifications

// MARK: - 快捷指令原生后台动作（2 步：截屏 → AI 识图记账，全程不跳出微信/支付宝/美团）

struct QuickCaptureIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "AI 识图记账"
    static var description = IntentDescription("后台用视觉 AI 识别付款截图，并在灵动岛弹出结果，支持一键修改或撤回。")
    static var isDiscoverable: Bool = true
    static var supportedModes: IntentModes = .background
    static var authenticationPolicy: IntentAuthenticationPolicy = .requiresLocalDeviceAuthentication

    @Parameter(title: "截图", supportedContentTypes: [.image], inputConnectionBehavior: .connectToPreviousIntentResult)
    var image: IntentFile?

    static var parameterSummary: some ParameterSummary {
        Summary("用 AI 识别 \(\.$image) 并记账")
    }

    init() {}

    init(image: IntentFile?) {
        self.image = image
    }

    func perform() async throws -> some IntentResult {
        guard let image else {
            throw $image.needsValueError("请先截取付款画面或选择一张图片")
        }
        // 优先走 fileURL 流式缩图，避免把 5–15 MB 原始 PNG 全量加载进堆内存。
        await QuickCaptureRunner.shared.captureInBackground(fileURL: image.fileURL, fallbackData: image.fileURL == nil ? image.data : nil)
        return .result()
    }
}

// MARK: - 后台识图与灵动岛调度器

@MainActor
final class QuickCaptureRunner {
    static let shared = QuickCaptureRunner()

    weak var activeStore: Store?
    private var dismissTask: Task<Void, Never>?
    private var currentActivityID: String?
    private var captureSeq = 0
    private var actionBusy = false

    private init() {}

    private enum AuthRead {
        case ready(api: API, token: String, serverAddress: String)
        case locked
        case signedOut
    }

    private func makePersonalAPI() -> AuthRead {
        let state = Token.readWithState()
        if state.locked { return .locked }
        guard let token = state.token, !token.isEmpty else { return .signedOut }
        let api = API(token: token, book: Book.personal.id)
        let serverAddress = api.base.deletingLastPathComponent().absoluteString
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return .ready(api: api, token: token, serverAddress: serverAddress)
    }

    private func isSameSession(token: String) -> Bool {
        let current = Token.readWithState()
        return !current.locked && current.token == token
    }

    private func resolveAccountContext(api: API, token: String, serverAddress: String) async -> AccountContextCache.Snapshot? {
        if let cached = AccountContextCache.read(matchingServer: serverAddress, token: token) {
            return cached
        }
        if let store = activeStore, store.api.token == token, let u = store.user {
            let snap = AccountContextCache.Snapshot(
                serverAddress: serverAddress,
                tokenFingerprint: ShortcutAuthTag.fingerprint(token) ?? "",
                userID: u.id,
                origoAccount: api.official && u.origo == true,
                personalBookName: store.latest(.personal).name
            )
            AccountContextCache.save(
                serverAddress: snap.serverAddress,
                token: token,
                userID: snap.userID,
                origoAccount: snap.origoAccount,
                personalBookName: snap.personalBookName
            )
            return snap
        }
        guard let user = try? await api.user() else { return nil }
        guard isSameSession(token: token) else { return nil }
        let snap = AccountContextCache.Snapshot(
            serverAddress: serverAddress,
            tokenFingerprint: ShortcutAuthTag.fingerprint(token) ?? "",
            userID: user.id,
            origoAccount: api.official && user.origo == true,
            personalBookName: "个人账本"
        )
        AccountContextCache.save(
            serverAddress: snap.serverAddress,
            token: token,
            userID: snap.userID,
            origoAccount: snap.origoAccount,
            personalBookName: snap.personalBookName
        )
        return snap
    }

    /// 退出账号、切换账号或切站时调用：作废一切在途后台识图并清理本地灵动岛，杜绝跨账号泄漏。
    func invalidateSession() {
        captureSeq += 1
        dismissTask?.cancel()
        dismissTask = nil
        currentActivityID = nil
        Task { await dismissAllLocalIslands() }
    }

    func dismissAllLocalIslands() async {
        dismissTask?.cancel()
        dismissTask = nil
        currentActivityID = nil
        for live in Activity<PaymentActivity>.activities where live.attributes.isLocal {
            await live.end(nil, dismissalPolicy: .immediate)
        }
    }

    /// App 启动或回前台时清理过期/卡死在识图中的本地灵动岛。
    func cleanupStaleLocalIslands() async {
        let now = Date.now
        for live in Activity<PaymentActivity>.activities where live.attributes.isLocal {
            let stale = live.content.staleDate ?? .distantPast
            if live.activityState != .active || stale <= now {
                await live.end(nil, dismissalPolicy: .immediate)
                if currentActivityID == live.id { currentActivityID = nil }
            }
        }
    }

    private func startLocalIsland(initialState: PaymentActivity.ContentState) async -> Activity<PaymentActivity>? {
        // 先结束旧的本地实时活动，避免 iOS 后台连续启动触发 ActivityAuthorizationError.visibility。
        await dismissAllLocalIslands()
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return nil }
        let attributes = PaymentActivity(route: "local", entryID: 0)
        let content = ActivityContent(state: initialState, staleDate: Date.now.addingTimeInterval(45))
        do {
            let live = try Activity.request(attributes: attributes, content: content, pushType: nil)
            currentActivityID = live.id
            return live
        } catch {
            return nil
        }
    }

    private func activeLocalIsland() -> Activity<PaymentActivity>? {
        if let id = currentActivityID,
           let match = Activity<PaymentActivity>.activities.first(where: { $0.id == id && $0.activityState == .active }) {
            return match
        }
        return Activity<PaymentActivity>.activities.first(where: { $0.attributes.isLocal && $0.activityState == .active })
    }

    /// `alertTitle` 与 `alertBody` 仅允许脱敏状态文案，绝不包含具体金额、商户或私密摘要（防止锁屏/手表/车载泄露）。
    private func updateIsland(
        _ activity: Activity<PaymentActivity>?,
        state: PaymentActivity.ContentState,
        alertTitle: String,
        alertBody: String,
        dismissAfter seconds: Double
    ) async {
        let stale = Date.now.addingTimeInterval(seconds)
        let content = ActivityContent(state: state, staleDate: stale)
        let candidate = (activity?.activityState == .active ? activity : nil) ?? activeLocalIsland()
        if let live = candidate, live.activityState == .active {
            let alert = AlertConfiguration(
                title: LocalizedStringResource(stringLiteral: alertTitle),
                body: LocalizedStringResource(stringLiteral: alertBody),
                sound: .default
            )
            await live.update(content, alertConfiguration: alert)
            scheduleDismiss(for: live.id, after: seconds)
        } else {
            await postFallbackNotification(
                title: alertTitle,
                body: alertBody,
                url: PaymentActivity(route: "local", entryID: 0).destinationURL(for: state)
            )
        }
    }

    /// 安全管理后台收起定时器：若系统即将挂起，立即同步释放 backgroundTask（绝不触发 Watchdog 0x8badf00d），
    /// 也不提前强杀尚在展示期内的结果岛，由 staleDate 与下次唤醒清理接管。
    private func scheduleDismiss(for activityID: String, after seconds: Double) {
        dismissTask?.cancel()
        var bgTask: UIBackgroundTaskIdentifier = .invalid
        let endBgTask: @MainActor () -> Void = {
            if bgTask != .invalid {
                let id = bgTask
                bgTask = .invalid
                UIApplication.shared.endBackgroundTask(id)
            }
        }
        var taskRef: Task<Void, Never>?
        bgTask = UIApplication.shared.beginBackgroundTask(withName: "QuickCaptureIsland") {
            Task { @MainActor in
                taskRef?.cancel()
                endBgTask()
            }
        }
        let task = Task { [weak self] in
            defer { endBgTask() }
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled else { return }
            await self?.endActivity(id: activityID)
        }
        taskRef = task
        dismissTask = task
    }

    private func endActivity(id: String) async {
        for live in Activity<PaymentActivity>.activities where live.id == id {
            await live.end(nil, dismissalPolicy: .immediate)
        }
        if currentActivityID == id { currentActivityID = nil }
    }

    private func postFallbackNotification(title: String, body: String, url: URL?) async {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        if settings.authorizationStatus == .notDetermined {
            _ = try? await center.requestAuthorization(options: [.alert, .sound])
        }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        if let url { content.userInfo = ["url": url.absoluteString] }
        let req = UNNotificationRequest(
            identifier: "quick-capture-" + UUID().uuidString,
            content: content,
            trigger: nil
        )
        try? await center.add(req)
    }

    // MARK: - 主流程：后台识图 + 灵动岛弹出

    func captureInBackground(fileURL: URL?, fallbackData: Data?) async {
        captureSeq += 1
        let seq = captureSeq
        Task.detached(priority: .utility) { CaptureCache.prune() }

        let jpeg: Data? = await Task.detached(priority: .userInitiated) {
            if let fileURL, let prepared = VisionImageCoder.prepareJPEG(from: fileURL) {
                return prepared
            }
            if let fallbackData {
                return VisionImageCoder.prepareJPEG(from: fallbackData)
            }
            return nil
        }.value
        guard seq == captureSeq else { return }
        guard let jpeg else {
            await postFallbackNotification(title: "未读到截图", body: "请重新触发快捷指令。", url: nil)
            return
        }

        let api: API
        let token: String
        let serverAddress: String
        switch makePersonalAPI() {
        case .locked:
            await postFallbackNotification(
                title: "请先解锁 iPhone",
                body: "解锁后再次轻点背面即可识图记账。",
                url: nil
            )
            return
        case .signedOut:
            await postFallbackNotification(
                title: "请先登录记元",
                body: "打开记元登录后即可后台识图记账。",
                url: URL(string: "jiyuan-money://open")
            )
            return
        case let .ready(a, t, addr):
            api = a; token = t; serverAddress = addr
        }

        guard let ctx = await resolveAccountContext(api: api, token: token, serverAddress: serverAddress) else {
            guard seq == captureSeq, isSameSession(token: token) else { return }
            await postFallbackNotification(
                title: "请先登录记元",
                body: "登录状态已失效，请打开记元重新登录。",
                url: URL(string: "jiyuan-money://open")
            )
            return
        }
        guard seq == captureSeq, isSameSession(token: token) else { return }
        let accountKey = "\(serverAddress)|\(ctx.userID)"

        let settings = VisionEngine.loadSettings(
            serverAddress: serverAddress,
            userID: ctx.userID,
            origoAccount: ctx.origoAccount
        )
        let firstModelName = settings.runnableProviders(for: .vision, origoAccount: ctx.origoAccount).first?.displayName
            ?? "AI"

        let initial = PaymentActivity.ContentState(
            cents: 0,
            merchant: "",
            category: "",
            phase: "analyzing",
            model: firstModelName,
            detail: "正在用 \(firstModelName) 识图…"
        )
        let live = await startLocalIsland(initialState: initial)
        guard seq == captureSeq, isSameSession(token: token) else {
            if let live { await live.end(nil, dismissalPolicy: .immediate) }
            return
        }

        do {
            // 后台单次模型请求收紧至 22s，避免主模型卡死导致 Shortcuts 30s 看门狗强杀来不及回退。
            let result = try await VisionEngine.recognize(
                jpeg: jpeg,
                api: api,
                settings: settings,
                origoAccount: ctx.origoAccount,
                bookKind: .personal,
                timeout: 22
            ) { [weak self] attemptName in
                await MainActor.run { [weak self] in
                    guard let self, seq == self.captureSeq, self.isSameSession(token: token) else { return }
                }
                guard let live, live.activityState == .active else { return }
                let canUpdate = await MainActor.run { [weak self] in
                    guard let self else { return false }
                    return seq == self.captureSeq && self.isSameSession(token: token)
                }
                guard canUpdate else { return }
                let progress = PaymentActivity.ContentState(
                    cents: 0,
                    merchant: "",
                    category: "",
                    phase: "analyzing",
                    model: attemptName,
                    detail: "正在用 \(attemptName) 识图…"
                )
                await live.update(ActivityContent(state: progress, staleDate: Date.now.addingTimeInterval(45)))
            }
            guard seq == captureSeq, isSameSession(token: token) else {
                if let live { await live.end(nil, dismissalPolicy: .immediate) }
                return
            }

            if settings.autoRecordQuickCapture,
               result.status == .paid,
               result.drafts.count == 1,
               let draft = result.drafts.first,
               (draft.kind == "expense" || draft.kind == "transfer"),
               let fields = VisionEngine.fields(from: draft) {
                let reqID = "ios-vision-" + draft.requestID.lowercased()
                do {
                    let entry = try await api.createReturningEntry(fields, requestID: reqID)
                    guard seq == captureSeq, isSameSession(token: token) else {
                        if let live { await live.end(nil, dismissalPolicy: .immediate) }
                        return
                    }
                    // 已自动入账无需落盘缓存截图，零额外磁盘占用。
                    ShortcutSync.markRecorded()
                    if activeStore?.api.token == token {
                        activeStore?.upsertEntryLocally(entry)
                    }

                    let state = PaymentActivity.ContentState(
                        cents: entry.cents,
                        merchant: entry.merchant,
                        category: entry.category,
                        phase: "recorded",
                        kind: entry.kind.rawValue,
                        model: result.usedModel,
                        detail: entry.note.isEmpty ? nil : entry.note,
                        clock: entry.clock,
                        captureID: nil,
                        entryID: entry.id,
                        entryVersion: entry.version,
                        canConfirm: false
                    )
                    await updateIsland(
                        live,
                        state: state,
                        alertTitle: "记元已记账",
                        alertBody: "轻点查看或修改明细",
                        dismissAfter: 25
                    )
                    return
                } catch let err as APIError {
                    guard seq == captureSeq, isSameSession(token: token) else { return }
                    if let dup = err.duplicate {
                        let cid = UUID().uuidString.lowercased()
                        let record = CaptureCache.Record(
                            id: cid,
                            accountKey: accountKey,
                            createdAt: Date.now.timeIntervalSince1970,
                            status: "duplicate",
                            summary: result.summary,
                            usedModel: result.usedModel,
                            fallbackNote: result.fallbackNote,
                            drafts: [CaptureCache.StoredDraft(from: draft)],
                            submittedFields: fields,
                            duplicateEntryID: dup.duplicate.id,
                            duplicateConfirmation: dup.confirmation,
                            duplicateMerchant: dup.duplicate.merchant,
                            duplicateClock: dup.duplicate.clock,
                            duplicateCents: dup.duplicate.cents,
                            duplicateKind: dup.duplicate.kind.rawValue
                        )
                        let savedID = await Task.detached(priority: .utility) {
                            CaptureCache.save(id: cid, jpeg: jpeg, record: record)
                        }.value
                        guard seq == captureSeq, isSameSession(token: token) else { return }
                        let state = PaymentActivity.ContentState(
                            cents: dup.duplicate.cents,
                            merchant: dup.duplicate.merchant,
                            category: dup.duplicate.category,
                            phase: "duplicate",
                            kind: dup.duplicate.kind.rawValue,
                            model: result.usedModel,
                            detail: "1 分钟内已记过 · \(dup.duplicate.clock)",
                            clock: dup.duplicate.clock,
                            captureID: savedID,
                            entryID: dup.duplicate.id,
                            entryVersion: dup.duplicate.version,
                            canConfirm: savedID != nil
                        )
                        await updateIsland(
                            live,
                            state: state,
                            alertTitle: "发现相近流水",
                            alertBody: "轻点查看或确认是否另记一笔",
                            dismissAfter: 30
                        )
                        return
                    }
                    await presentReviewOnIsland(
                        live: live,
                        accountKey: accountKey,
                        jpeg: jpeg,
                        result: result,
                        overrideDetail: err.message
                    )
                    return
                } catch {
                    guard seq == captureSeq, isSameSession(token: token) else { return }
                    await presentReviewOnIsland(
                        live: live,
                        accountKey: accountKey,
                        jpeg: jpeg,
                        result: result,
                        overrideDetail: "自动入账未完成，请点开确认"
                    )
                    return
                }
            }

            await presentReviewOnIsland(
                live: live,
                accountKey: accountKey,
                jpeg: jpeg,
                result: result,
                overrideDetail: nil
            )
        } catch {
            guard seq == captureSeq, isSameSession(token: token) else { return }
            let message = (error as? APIError)?.message ?? "识图失败，请检查 AI 模型设置"
            let state = PaymentActivity.ContentState(
                cents: 0,
                merchant: "",
                category: "",
                phase: "failed",
                model: firstModelName,
                detail: String(message.prefix(80))
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "识图未完成",
                alertBody: "轻点检查 AI 模型设置",
                dismissAfter: 16
            )
        }
    }

    private func presentReviewOnIsland(
        live: Activity<PaymentActivity>?,
        accountKey: String,
        jpeg: Data,
        result: VisionCaptureResult,
        overrideDetail: String?
    ) async {
        // invalid（私聊、验证码、输密页等）绝不落盘缓存，也不把 AI 摘要展示到岛上或锁屏。
        if result.status == .invalid {
            let state = PaymentActivity.ContentState(
                cents: 0,
                merchant: "",
                category: "",
                phase: "invalid",
                model: result.usedModel,
                detail: nil,
                captureID: nil,
                canConfirm: false
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "未识别到交易",
                alertBody: "当前画面未识别到有效付款信息",
                dismissAfter: 10
            )
            return
        }

        let cid = UUID().uuidString.lowercased()
        let first = result.drafts.first
        let firstFields = first.flatMap { VisionEngine.fields(from: $0) }
        let record = CaptureCache.Record(
            id: cid,
            accountKey: accountKey,
            createdAt: Date.now.timeIntervalSince1970,
            status: result.status.rawValue,
            summary: overrideDetail ?? result.summary,
            usedModel: result.usedModel,
            fallbackNote: result.fallbackNote,
            drafts: result.drafts.map(CaptureCache.StoredDraft.init),
            submittedFields: firstFields,
            duplicateEntryID: nil,
            duplicateConfirmation: nil,
            duplicateMerchant: nil,
            duplicateClock: nil,
            duplicateCents: nil,
            duplicateKind: nil
        )
        let savedID = await Task.detached(priority: .utility) {
            CaptureCache.save(id: cid, jpeg: jpeg, record: record)
        }.value

        let cents = firstFields?.cents ?? 0
        let canConfirm = savedID != nil && result.drafts.count == 1 && cents > 0
        let detail = overrideDetail
            ?? (!result.summary.isEmpty ? result.summary : (first?.note ?? ""))
        let phase = result.status.rawValue
        let alertTitle: String = switch result.status {
        case .pending: "待支付订单，未入账"
        case .refund: "识别到退款记录"
        case .invalid: "未识别到交易"
        case .paid, .review: "识图完成，请核对"
        }
        let state = PaymentActivity.ContentState(
            cents: cents,
            merchant: first?.merchant ?? "",
            category: first?.category ?? "",
            phase: phase,
            kind: first?.kind,
            model: result.usedModel,
            detail: detail.isEmpty ? nil : String(detail.prefix(80)),
            clock: first.map { Self.shortClock($0.date) },
            captureID: savedID,
            entryID: nil,
            entryVersion: nil,
            canConfirm: canConfirm
        )
        await updateIsland(
            live,
            state: state,
            alertTitle: alertTitle,
            alertBody: "轻点查看或修改识别结果",
            dismissAfter: 30
        )
    }

    // MARK: - 灵动岛内按钮动作：撤回 / 仍记一笔 / 确认记账

    func undoEntry(id: Int, version: Int) async {
        guard !actionBusy, id > 0 else { return }
        actionBusy = true
        defer { actionBusy = false }

        let live = activeLocalIsland()
        guard live == nil || live?.content.state.entryID == id else { return }

        let api: API
        let token: String
        switch makePersonalAPI() {
        case .locked:
            await updateIsland(
                live,
                state: PaymentActivity.ContentState(
                    cents: live?.content.state.cents ?? 0,
                    merchant: live?.content.state.merchant ?? "",
                    category: live?.content.state.category ?? "",
                    phase: "failed",
                    detail: "请先解锁 iPhone 后重试",
                    entryID: id
                ),
                alertTitle: "请先解锁 iPhone",
                alertBody: "解锁后即可撤回或修改这笔流水",
                dismissAfter: 10
            )
            return
        case .signedOut:
            await dismissAllLocalIslands()
            return
        case let .ready(a, t, _):
            api = a; token = t
        }

        do {
            try await api.delete(id: id, version: version)
            guard isSameSession(token: token) else { return }
            ShortcutSync.markRecorded()
            if activeStore?.api.token == token {
                activeStore?.removeEntryLocally(id: id)
            }
            let state = PaymentActivity.ContentState(
                cents: 0,
                merchant: "",
                category: "",
                phase: "undone",
                detail: "已撤回这笔流水"
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "已撤回",
                alertBody: "刚记入的流水已删除",
                dismissAfter: 4
            )
        } catch {
            guard isSameSession(token: token) else { return }
            let msg = (error as? APIError)?.message ?? "撤回未完成，请点进 App 删除"
            let state = PaymentActivity.ContentState(
                cents: live?.content.state.cents ?? 0,
                merchant: live?.content.state.merchant ?? "",
                category: live?.content.state.category ?? "",
                phase: "failed",
                detail: msg,
                entryID: id
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "撤回未完成",
                alertBody: "轻点打开该笔流水手动删除",
                dismissAfter: 12
            )
        }
    }

    func confirmPendingCapture(captureID: String) async {
        guard !actionBusy, !captureID.isEmpty else { return }
        actionBusy = true
        defer { actionBusy = false }

        let live = activeLocalIsland()
        guard live == nil || live?.content.state.captureID == captureID else { return }

        let api: API
        let token: String
        let serverAddress: String
        switch makePersonalAPI() {
        case .locked:
            await updateIsland(
                live,
                state: PaymentActivity.ContentState(
                    cents: live?.content.state.cents ?? 0,
                    merchant: live?.content.state.merchant ?? "",
                    category: live?.content.state.category ?? "",
                    phase: "review",
                    detail: "请先解锁 iPhone 后重试",
                    captureID: captureID,
                    canConfirm: true
                ),
                alertTitle: "请先解锁 iPhone",
                alertBody: "解锁后即可确认入账",
                dismissAfter: 12
            )
            return
        case .signedOut:
            await dismissAllLocalIslands()
            return
        case let .ready(a, t, addr):
            api = a; token = t; serverAddress = addr
        }

        guard let ctx = await resolveAccountContext(api: api, token: token, serverAddress: serverAddress),
              isSameSession(token: token) else { return }
        let accountKey = "\(serverAddress)|\(ctx.userID)"
        guard let loaded = CaptureCache.load(id: captureID, accountKey: accountKey),
              let firstStored = loaded.record.drafts.first else {
            let expired = PaymentActivity.ContentState(
                cents: 0,
                merchant: "",
                category: "",
                phase: "failed",
                detail: "临时记录已过期，请点开记元核对"
            )
            await updateIsland(
                live,
                state: expired,
                alertTitle: "临时记录已过期",
                alertBody: "请打开记元重新识图或手动记账",
                dismissAfter: 10
            )
            return
        }
        let draft = firstStored.toChatDraft()
        guard let fields = loaded.record.submittedFields ?? VisionEngine.fields(from: draft) else { return }
        let reqID = "ios-vision-" + draft.requestID.lowercased()
        do {
            let entry = try await api.createReturningEntry(
                fields,
                requestID: reqID,
                confirmed: loaded.record.duplicateConfirmation
            )
            guard isSameSession(token: token) else { return }
            CaptureCache.remove(id: captureID)
            ShortcutSync.markRecorded()
            if activeStore?.api.token == token {
                activeStore?.upsertEntryLocally(entry)
            }
            let state = PaymentActivity.ContentState(
                cents: entry.cents,
                merchant: entry.merchant,
                category: entry.category,
                phase: "recorded",
                kind: entry.kind.rawValue,
                model: loaded.record.usedModel,
                detail: entry.note.isEmpty ? nil : entry.note,
                clock: entry.clock,
                captureID: nil,
                entryID: entry.id,
                entryVersion: entry.version,
                canConfirm: false
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "记元已记账",
                alertBody: "轻点查看或修改明细",
                dismissAfter: 20
            )
        } catch let err as APIError {
            guard isSameSession(token: token) else { return }
            if let dup = err.duplicate {
                let updatedRecord = CaptureCache.Record(
                    id: captureID,
                    accountKey: accountKey,
                    createdAt: Date.now.timeIntervalSince1970,
                    status: "duplicate",
                    summary: loaded.record.summary,
                    usedModel: loaded.record.usedModel,
                    fallbackNote: loaded.record.fallbackNote,
                    drafts: loaded.record.drafts,
                    submittedFields: fields,
                    duplicateEntryID: dup.duplicate.id,
                    duplicateConfirmation: dup.confirmation,
                    duplicateMerchant: dup.duplicate.merchant,
                    duplicateClock: dup.duplicate.clock,
                    duplicateCents: dup.duplicate.cents,
                    duplicateKind: dup.duplicate.kind.rawValue
                )
                if let jpg = loaded.jpeg {
                    CaptureCache.save(id: captureID, jpeg: jpg, record: updatedRecord)
                }
                let state = PaymentActivity.ContentState(
                    cents: dup.duplicate.cents,
                    merchant: dup.duplicate.merchant,
                    category: dup.duplicate.category,
                    phase: "duplicate",
                    kind: dup.duplicate.kind.rawValue,
                    model: loaded.record.usedModel,
                    detail: "1 分钟内已记过 · \(dup.duplicate.clock)",
                    clock: dup.duplicate.clock,
                    captureID: captureID,
                    entryID: dup.duplicate.id,
                    entryVersion: dup.duplicate.version,
                    canConfirm: true
                )
                await updateIsland(
                    live,
                    state: state,
                    alertTitle: "发现相近流水",
                    alertBody: "轻点查看或确认是否另记一笔",
                    dismissAfter: 25
                )
                return
            }
            let state = PaymentActivity.ContentState(
                cents: fields.cents,
                merchant: fields.merchant,
                category: fields.category,
                phase: "review",
                kind: fields.kind.rawValue,
                model: loaded.record.usedModel,
                detail: err.message,
                captureID: captureID,
                canConfirm: false
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "请点开确认",
                alertBody: "写入未完成，轻点在记元中核对",
                dismissAfter: 16
            )
        } catch {
            guard isSameSession(token: token) else { return }
            let state = PaymentActivity.ContentState(
                cents: fields.cents,
                merchant: fields.merchant,
                category: fields.category,
                phase: "review",
                kind: fields.kind.rawValue,
                model: loaded.record.usedModel,
                detail: "保存未完成，请点开核对",
                captureID: captureID,
                canConfirm: false
            )
            await updateIsland(
                live,
                state: state,
                alertTitle: "请点开确认",
                alertBody: "保存未完成，轻点在记元中核对",
                dismissAfter: 16
            )
        }
    }

    private static func shortClock(_ raw: String) -> String {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.count >= 16 { return String(s.dropFirst(11).prefix(5)) }
        return String(s.suffix(5))
    }
}
