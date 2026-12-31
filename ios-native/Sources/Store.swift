import SwiftUI

enum Page: Hashable { case overview, ledger, chat, settings, add }
enum Route: Hashable { case bills, setup, account, profile, password, recovery }

enum LedgerScope: Hashable { case month, year, all }

struct LedgerFilter: Equatable {
    var query = "", scope = LedgerScope.month
    var kind: Kind?, category: String?, day: String?
    var pending = false
    var active: Bool { scope != .month || kind != nil || category != nil || day != nil || pending }

    /// 待核对以外的条件，待核对笔数按它统计。
    func covers(_ entry: Entry, month: String) -> Bool {
        let inScope = switch scope {
        case .month: entry.month == month
        case .year: entry.year == String(month.prefix(4))
        case .all: true
        }
        return inScope && (day == nil || entry.day == day) && (kind == nil || entry.kind == kind)
            && (category == nil || entry.category == category) && entry.matches(query)
    }
    func title(_ month: String) -> String {
        switch scope { case .month: Day.monthName(month); case .year: "\(month.prefix(4))年"; case .all: "全部月份" }
    }
}

@MainActor @Observable
final class Store {
    enum Phase: Equatable { case boot, failed(String), login(String), ready }

    private(set) var phase: Phase = .boot
    var serverAddress = API.endpoint.deletingLastPathComponent().absoluteString.trimmingCharacters(in:CharacterSet(charactersIn:"/"))
    private(set) var api = API(token: Token.read())
    private(set) var user: User?
    private(set) var entries: [Entry] = []
    /// 当前账本，entries 始终只属于它。只在内存里，不保存。
    private(set) var book = Book.personal
    private(set) var books = [Book.personal]
    /// 当前账本里自选的分类图标：分类名 → 图标键。
    private(set) var icons: [String: String] = [:]
    private(set) var syncedAt = ""
    private(set) var stale: String?
    var month = Day.thisMonth
    var page: Page = .overview
    var filter = LedgerFilter()
    var editor: EditorModel?
    enum PostCaptureAction {
        case editEntry(Int)
        case reviewDraft(ChatDraft)
        case handoffToChat(Data, String)
    }

    var incoming: IncomingFile?
    let quick = QuickRegistration()
    var pendingVisionCapture: QuickCaptureImage?
    var postCaptureAction: PostCaptureAction?
    var pendingVisionChatDraft: (Data, String)?
    var showAISettingsFromLink = false
    private var queuedVisionJPEG: Data?
    private var pendingQuickLink: QuickPaymentLink?
    var toast: String?
    var path: [Route] = []
    /// 只在内存里停留到用户确认已保存。
    var recoveryCode: RecoveryCode?
    /// 正在核对或等待确认导入的页面。换账本或换人后清空，旧页面的结果随之作废。
    var importOwner: UUID?
    /// 编辑页之外正在进行的写入：滑动删除和提交导入。
    var writes = 0

    private var booksJob = 0
    /// 这个序号及更早发出的列表请求不再采用。
    private var booksDone = 0
    private var switchJob = 0
    private var iconsJob = 0
    private var shortcutEditBusy = false
    private var newest: Task<Bool, Never>?
    private var generation = 0
    private(set) var session = 0
    private var lastTry = Date.distantPast
    private var seenMonth = Day.thisMonth

    var monthEntries: [Entry] { entries.filter { $0.month == month } }
    var lastMonth: String { max(Day.thisMonth, entries.map(\.month).max() ?? "") }

    private static let welcome = "登录后查看你的流水。"

    func boot() async {
        QuickCaptureRunner.shared.activeStore = self
        Task.detached(priority: .utility) { CaptureCache.prune() }
        Task { await QuickCaptureRunner.shared.cleanupStaleLocalIslands() }
        if api.token == nil {
            let state = Token.readWithState()
            if state.locked {
                phase = .failed("请解锁 iPhone 后重试打开账本。")
                return
            }
            if let freshToken = state.token {
                api = API(token: freshToken, book: book.id)
            } else {
                phase = .login(Self.welcome)
                return
            }
        }
        phase = .boot
        await refresh()
    }

    /// 登录、注册、开通、找回和改密都从这里换上新会话。
    func enter(_ auth: Auth) async {
        let same = phase == .ready && user?.id == auth.user.id
        QuickCaptureRunner.shared.invalidateSession()
        if same { quick.clear(); session += 1; generation += 1; newest = nil; path = [] } else { reset(); phase = .boot }
        let saved = Token.write(auth.token)
        // 换人时 reset 已回到个人账本，同一个人改密则留在原账本。
        api = API(token: auth.token, book: book.id)
        user = auth.user
        recoveryCode = auth.recoveryCode.map(RecoveryCode.init)
        let ticket = session
        await refresh()
        if !saved, session == ticket { toast = "登录状态没有存下来，下次打开需要重新登录。" }
    }
    func apply(_ fresh: User) {
        if fresh.id == user?.id {
            user = fresh
            syncAccountContextCache()
        }
    }

    private func syncAccountContextCache() {
        guard let user else { return }
        AccountContextCache.save(
            serverAddress: serverAddress,
            token: api.token,
            userID: user.id,
            origoAccount: origoAccount,
            personalBookName: latest(.personal).name
        )
    }

    /// 零阻塞写入本地内存（保持与服务端一致的时间倒序），仅前台活跃时静默同步，避免后台挂起误置 stale。
    func upsertEntryLocally(_ entry: Entry) {
        if book.id == Book.personal.id {
            var next = entries.filter { $0.id != entry.id }
            next.append(entry)
            next.sort { $0.time != $1.time ? $0.time > $1.time : $0.id > $1.id }
            withAnimation(.snappy) { entries = next }
        }
        guard UIApplication.shared.applicationState == .active else { return }
        let ticket = session
        Task {
            guard ticket == session, phase == .ready else { return }
            await refresh()
        }
    }

    func removeEntryLocally(id: Int) {
        if book.id == Book.personal.id {
            withAnimation(.snappy) { entries.removeAll { $0.id == id } }
        }
        guard UIApplication.shared.applicationState == .active else { return }
        let ticket = session
        Task {
            guard ticket == session, phase == .ready else { return }
            await refresh()
        }
    }

    func openSetup() { page = .settings; path = [.setup] }
    func receive(_ file: IncomingFile) {
        // 登录前打开的文件不留给接下来登录的人。
        if case .login = phase { phase = .login("请先登录，再重新打开账单文件。"); return }
        incoming = file; page = .settings
        if path != [.bills] { path = [.bills] }
    }

    @discardableResult
    func refresh(profile: Bool = false) async -> Bool {
        generation += 1
        lastTry = .now
        let mine = generation, api = api, known = user
        // 账本名字随刷新更新，读不到就保留现有名字，不影响流水。
        let ticket = session
        Task { if ticket == session { try? await loadBooks() } }
        syncIcons()
        let task = Task { () -> Bool in
            do {
                let person = if let known, !profile { known } else { try await api.user() }
                let list = try await api.load()
                guard mine == generation else { return await newest?.value ?? false }
                if user == known { user = person }
                syncAccountContextCache()
                accept(list)
                return true
            } catch {
                guard mine == generation else { return await newest?.value ?? false }
                fail(error)
                return false
            }
        }
        newest = task
        return await task.value
    }

    /// 回到前台时静默刷新，几个事件叠在一起时只取一次。
    func wake() async {
        QuickCaptureRunner.shared.activeStore = self
        Task.detached(priority: .utility) { CaptureCache.prune() }
        Task { await QuickCaptureRunner.shared.cleanupStaleLocalIslands() }
        guard phase == .ready else { return }
        deliverQueuedVisionCapture()
        if ShortcutSync.hasNewRecord(since: lastTry) || Date.now.timeIntervalSince(lastTry) > 3 {
            await refresh()
        }
    }

    func presentVisionCapture(jpeg: Data) {
        if phase == .ready {
            if editor != nil || pendingVisionCapture != nil {
                queuedVisionJPEG = jpeg
            } else {
                pendingVisionCapture = QuickCaptureImage(jpeg: jpeg, thumb: VisionImageCoder.thumbnail(from: jpeg))
            }
        } else if case .login = phase {
            phase = .login("请先登录，再使用 AI 识图记账。")
        } else {
            queuedVisionJPEG = jpeg
        }
    }

    func receiveVisionImage(url: URL) {
        let inboxRoot = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first?
            .appending(path: "Inbox", directoryHint: .isDirectory)
            .standardizedFileURL.path
        let shouldClean = inboxRoot.map { url.standardizedFileURL.path.hasPrefix($0 + "/") } ?? false
        if case .login = phase {
            if shouldClean { try? FileManager.default.removeItem(at: url) }
            phase = .login("请先登录，再使用 AI 识图记账。")
            return
        }
        if shouldClean { CaptureCache.protectInboxFile(url) }
        let ticket = session
        Task {
            let jpeg = await Task.detached(priority: .userInitiated) {
                defer {
                    if shouldClean {
                        try? FileManager.default.removeItem(at: url)
                        CaptureCache.unprotectInboxFile(url)
                    }
                }
                return VisionImageCoder.prepareJPEG(from: url)
            }.value
            guard ticket == session else { return }
            guard let jpeg else {
                toast = "没有读出这张截图，请重试。"
                return
            }
            presentVisionCapture(jpeg: jpeg)
        }
    }

    func deliverQueuedVisionCapture() {
        guard phase == .ready, editor == nil, pendingVisionCapture == nil, let jpeg = queuedVisionJPEG else { return }
        queuedVisionJPEG = nil
        pendingVisionCapture = QuickCaptureImage(jpeg: jpeg, thumb: VisionImageCoder.thumbnail(from: jpeg))
    }

    /// 串行执行 QuickCaptureSheet 关闭后的后续跳转，绝不并发弹双 sheet，且严格保证已切回个人账本。
    func runPostCaptureAction() async {
        guard let action = postCaptureAction else {
            deliverQueuedVisionCapture()
            return
        }
        postCaptureAction = nil
        let ticket = session
        switch action {
        case .editEntry(let id):
            await openEntryForEdit(id: id)
        case .reviewDraft(let draft):
            guard await ensurePersonalBook(ticket: ticket) else { return }
            reviewChat(draft, asNew: true)
        case .handoffToChat(let jpeg, let hint):
            guard await ensurePersonalBook(ticket: ticket) else { return }
            pendingVisionChatDraft = (jpeg, hint)
            page = .chat
        }
    }

    private func ensurePersonalBook(ticket: Int) async -> Bool {
        guard ticket == session, phase == .ready, editor == nil, incoming == nil, writes == 0 else { return false }
        if book.id == Book.personal.id { return true }
        if path.contains(.bills), importOwner != nil {
            toast = "当前正在导入账单，请完成后再操作。"
            return false
        }
        let previousPage = page
        page = .overview
        do {
            try await open(.personal)
        } catch {
            if ticket == session {
                page = previousPage
                toast = "暂时无法切回个人账本，请稍后重试。"
            }
            return false
        }
        return ticket == session && phase == .ready && book.id == Book.personal.id
    }

    func handleQuickLink(_ url: URL) async {
        guard let link = QuickPaymentLink(url) else { return }
        if case .boot = phase {
            pendingQuickLink = link
            return
        }
        await dispatchQuickLink(link)
    }

    private func dispatchQuickLink(_ link: QuickPaymentLink) async {
        switch link {
        case .open:
            return
        case .aiSettings:
            guard phase == .ready, editor == nil else { return }
            pendingVisionCapture = nil
            await QuickCaptureRunner.shared.dismissAllLocalIslands()
            showAISettingsFromLink = true
        case .capture:
            guard phase == .ready else {
                if case .login = phase { phase = .login("请先登录，再使用 AI 识图记账。") }
                return
            }
            if let image = UIPasteboard.general.image,
               let data = image.jpegData(compressionQuality: 0.9),
               let jpeg = VisionImageCoder.prepareJPEG(from: data) {
                UIPasteboard.general.items = []
                presentVisionCapture(jpeg: jpeg)
            } else {
                toast = "没有读到剪贴板里的截图，请重试。"
            }
        case .paired:
            if api.official, api.token != nil { await quick.refresh(api, force: true) }
        case .editLocal(let id):
            pendingVisionCapture = nil
            await QuickCaptureRunner.shared.dismissAllLocalIslands()
            await openEntryForEdit(id: id)
        case .captureResult(let cid):
            pendingVisionCapture = nil
            await QuickCaptureRunner.shared.dismissAllLocalIslands()
            guard phase == .ready, editor == nil else { return }
            let accountKey = "\(serverAddress)|\(user?.id ?? -1)"
            guard let loaded = CaptureCache.load(id: cid, accountKey: accountKey) else {
                toast = "这条临时识图记录已自动清理。"
                return
            }
            if loaded.record.status != "duplicate",
               loaded.record.drafts.count == 1,
               let draft = loaded.record.drafts.first?.toChatDraft() {
                let ticket = session
                guard await ensurePersonalBook(ticket: ticket) else { return }
                reviewChat(draft, asNew: true)
            } else {
                pendingVisionCapture = QuickCaptureImage(record: loaded.record, jpeg: loaded.jpeg)
            }
        case .edit(let route, let id):
            pendingVisionCapture = nil
            if api.official, api.token != nil { await openEntryForEdit(id: id, quickRoute: route) }
        }
    }

    func openEntryForEdit(id: Int, quickRoute: String? = nil) async {
        guard phase == .ready, id > 0, editor == nil, incoming == nil, writes == 0, !shortcutEditBusy else { return }
        shortcutEditBusy = true
        defer { shortcutEditBusy = false }
        let ticket = session
        if let route = quickRoute {
            do { try await api.checkQuickEntry(route: route, id: id) }
            catch {
                if ticket == session { toast = (error as? APIError)?.message ?? "请稍后再打开这笔快记。" }
                return
            }
            guard ticket == session, phase == .ready, editor == nil, incoming == nil, writes == 0 else { return }
        }
        let needsSwitch = book.id != Book.personal.id
        if needsSwitch {
            if path.contains(.bills), importOwner != nil { return }
            let previousPage = page
            page = .overview
            do { try await open(.personal) } catch {
                if ticket == session { page = previousPage; toast = "暂时无法切回个人账本，请稍后重试。" }
                return
            }
        }
        guard ticket == session, phase == .ready, book.id == Book.personal.id else { return }

        // 本地刚记入的流水已在内存中，秒开编辑页；仅未刚切账本时后台静默同步。
        if quickRoute == nil, let cached = entries.first(where: { $0.id == id }) {
            PaymentIsland.dismiss(entry: id)
            filter = LedgerFilter()
            page = .ledger
            month = cached.month
            editor = EditorModel(store: self, entry: cached)
            if !needsSwitch {
                Task {
                    guard ticket == session, phase == .ready else { return }
                    await refresh()
                }
            }
            return
        }

        if !needsSwitch, !(await refresh()) {
            if ticket == session { toast = "暂时无法同步，请联网后重试。" }
            return
        }
        guard ticket == session, phase == .ready, book.id == Book.personal.id,
              editor == nil, incoming == nil, writes == 0 else { return }
        filter = LedgerFilter()
        page = .ledger
        if let target = entries.first(where: { $0.id == id }) {
            PaymentIsland.dismiss(entry: id)
            month = target.month
            editor = EditorModel(store: self, entry: target)
        } else {
            toast = "未找到这笔流水，可能已在其他设备删除。"
        }
    }

    private func accept(_ list: [Entry]) {
        let current = Day.thisMonth
        if month == seenMonth { month = current }
        seenMonth = current
        syncedAt = String(Day.text(.now).dropFirst(11).prefix(5))
        stale = nil
        if list != entries { withAnimation(phase == .ready ? .snappy : nil) { entries = list } }
        if phase != .ready {
            withAnimation { phase = .ready }
            deliverQueuedVisionCapture()
            if let pending = pendingQuickLink {
                pendingQuickLink = nil
                Task { await dispatchQuickLink(pending) }
            }
        } else { editor?.sync() }
    }

    private func fail(_ error: Error) {
        let e = error as? APIError
        if e?.status == 401 { return unauthorized() }
        let message = e?.message ?? "请检查网络后重试。"
        switch phase {
        case .ready: stale = "没有刷新成功，正在显示 \(syncedAt) 的内容。"
        case .boot, .failed: phase = .failed(message)
        case .login: phase = .login(message)
        }
    }

    func unauthorized() {
        reset()
        withAnimation { phase = .login("登录已过期，请重新登录。") }
    }
    private var endingSession = false
    func logout() {
        guard !endingSession else { return }
        guard quick.mayHaveKey(api) else { finishLogout(); return }
        // Never leave a functioning shortcut for a previous user after switching.
        // Account logout and its cascading revocation happen in one transaction.
        endingSession = true
        let old = api, ticket = session
        Task {
            defer { endingSession = false }
            do { try await old.logout() }
            catch let failure as APIError where failure.status == 401 { /* Already expired. */ }
            catch {
                guard session == ticket else { return }
                let message = "请联网后再退出，以便同时断开这台手机的快记。"
                if case .failed = phase { phase = .failed(message) } else { toast = message }
                return
            }
            guard session == ticket else { return }
            finishLogout(revoked: true)
        }
    }

    private func finishLogout(revoked: Bool = false) {
        let old = api
        let cleared = reset()
        withAnimation {
            phase = .login(cleared ? ("已退出。" + Self.welcome) : "已退出，但本机钥匙串未能清除旧凭证，请解锁后重试。")
        }
        guard !revoked, old.token != nil else { return }
        // 本机先清空，服务端退出不影响界面。
        let job = UIApplication.shared.beginBackgroundTask()
        Task { try? await old.logout(); UIApplication.shared.endBackgroundTask(job) }
    }
    /// 清掉属于上一个会话的全部内容，在途请求凭 session 和 generation 作废。
    @discardableResult
    private func reset() -> Bool {
        session += 1
        generation += 1
        newest = nil
        let cleared = Token.write(nil)
        ShortcutSync.clear()
        AccountContextCache.clear()
        CaptureCache.clearAll()
        QuickCaptureRunner.shared.invalidateSession()
        quick.clear()
        pendingVisionCapture = nil
        postCaptureAction = nil
        pendingVisionChatDraft = nil
        queuedVisionJPEG = nil
        pendingQuickLink = nil
        showAISettingsFromLink = false
        api = API(token: nil); user = nil; recoveryCode = nil
        icons = [:]; iconsJob += 1
        book = .personal; books = [.personal]; importOwner = nil; booksDone = booksJob; switchJob += 1
        editor = nil; incoming = nil; toast = nil; entries = []; stale = nil; syncedAt = ""
        filter = LedgerFilter(); path = []; page = .overview
        month = Day.thisMonth; seenMonth = month; lastTry = .distantPast
        return cleared
    }

    // MARK: 账本

    /// 编辑、核对账单和提交期间不换账本，返回原因。
    var bookLock: String? {
        if editor != nil || writes > 0 { return "正在编辑或提交，完成后再换账本。" }
        if incoming != nil || (path.contains(.bills) && importOwner != nil) { return "导入还没有完成，请先完成或返回，再换账本。" }
        return page == .overview ? nil : "请回到总览再换账本。"
    }
    /// 会话已变就丢弃结果，会话失效则回到登录页，两种情况都以取消结束。
    private func current<T>(_ call: @MainActor () async throws -> T) async throws -> T {
        let ticket = session
        do {
            let value = try await call()
            guard ticket == session else { throw CancellationError() }
            return value
        } catch {
            guard ticket == session else { throw CancellationError() }
            if (error as? APIError)?.status == 401 { unauthorized(); throw CancellationError() }
            throw error
        }
    }
    func loadBooks() async throws {
        booksJob += 1
        let mine = booksJob, api = api
        let list = try await current { try await api.books() }
        guard mine > booksDone else { return }
        booksDone = mine
        books = list
        if let now = list.first(where: { $0.id == book.id }) { book = now }
    }
    /// 随流水静默刷新图标，失败时沿用已有的。
    private func syncIcons() {
        iconsJob += 1
        let mine = iconsJob, api = api
        Task { if let fresh = try? await api.categories(), mine == iconsJob { icons = fresh } }
    }
    /// 新建分类或换图标，icon 为空表示取消自选。
    func saveCategory(_ name: String, icon: String, in target: Book) async throws {
        let api = api.with(book: target.id)
        let fresh = try await current { try await api.saveCategory(name, icon: icon) }
        // 更早发出的读取结果作废。
        if target.id == book.id { iconsJob += 1; icons = fresh }
    }
    func createBook(name: String) async throws -> Book {
        let api = api
        let made = try await current { try await api.createBook(name: name) }
        // 比新建更早发出的列表里没有它，作废。
        booksDone = booksJob
        books = books.filter { $0.id != made.id } + [made]
        return made
    }
    /// 只换名字，当前账本、月份、筛选和草稿都不动。
    func renameBook(_ target: Book, to name: String) async throws {
        let api = api
        let fresh = try await current { try await api.renameBook(target, to: name) }
        guard fresh.id == target.id else { throw serviceError("账本返回的内容无法识别，请稍后重试。") }
        // 改名完成前发出的列表可能还是旧名字，作废。
        booksDone = booksJob
        books = books.map { $0.id == fresh.id ? fresh : $0 }
        if book.id == fresh.id { book = fresh }
    }
    /// 列表里这个账本现在的样子。
    func latest(_ target: Book) -> Book { books.first { $0.id == target.id } ?? target }
    /// 先取到目标账本的流水，再一起换上账本和内容。失败时原账本原样保留。
    func open(_ target: Book) async throws {
        if let bookLock { throw APIError(status: nil, message: bookLock) }
        guard target.id != book.id else { return }
        switchJob += 1
        let mine = switchJob, next = api.with(book: target.id)
        let list = try await current { try await next.load() }
        guard mine == switchJob else { throw CancellationError() }
        if let bookLock { throw APIError(status: nil, message: bookLock) }
        // 旧账本还没回来的刷新全部作废，等它的调用者直接得到已完成。
        generation += 1
        newest = Task { true }
        lastTry = .now
        book = latest(target); api = api.with(book: target.id)
        icons = [:]; syncIcons()
        filter = LedgerFilter(); importOwner = nil; path.removeAll { $0 == .bills }
        month = Day.thisMonth; seenMonth = month
        accept(list)
    }
    /// 选择面板关闭后，还在途中的切换不再生效。
    func cancelSwitch() { switchJob += 1 }

    func selectServer(_ address:String) throws {
        guard case .login = phase,api.token == nil else {throw serviceError("请先退出账号")}
        let root=address.isEmpty ? API.standard.deletingLastPathComponent() : try ServiceURL.root(address)
        let normalized=root.absoluteString.trimmingCharacters(in:CharacterSet(charactersIn:"/"))
        if normalized==serverAddress { return }
        guard Token.write(nil) else {throw serviceError("无法移除旧凭证，请解锁后重试")}
        UserDefaults.standard.set(address.isEmpty ? nil : normalized,forKey:"moneyServer")
        ShortcutSync.clear()
        AccountContextCache.clear()
        CaptureCache.clearAll()
        QuickCaptureRunner.shared.invalidateSession()
        quick.clear()
        pendingVisionCapture = nil
        postCaptureAction = nil
        pendingVisionChatDraft = nil
        queuedVisionJPEG = nil
        pendingQuickLink = nil
        showAISettingsFromLink = false
        session += 1; incoming=nil
        api=API(token:nil); serverAddress=normalized;phase = .login("")
    }
    func compose() { editor = EditorModel(store: self) }
    func edit(_ entry: Entry) { editor = EditorModel(store: self, entry: entry) }
    func open(category: String) { filter = LedgerFilter(category: category); page = .ledger }
    func open(day: String) { filter = LedgerFilter(day: day); page = .ledger }
    func show(month: String) { withAnimation(.snappy) { self.month = month; filter.day = nil } }

    func delete(_ entry: Entry) async {
        let ticket = session
        writes += 1
        defer { writes -= 1 }
        do {
            try await api.delete(entry)
            guard session == ticket else { return }
            let ok = await refresh()
            if session == ticket { toast = ok ? "已删除" : "已删除，列表暂未刷新" }
        } catch let error as APIError {
            guard session == ticket else { return }
            if error.status == 401 { return unauthorized() }
            let fresh = await refresh()
            guard session == ticket else { return }
            toast = fresh && !entries.contains { $0.id == entry.id } ? "已删除" : error.message
        } catch { if session == ticket { toast = "没有删除，请重试。" } }
    }
}

struct IncomingFile: Equatable { let name: String; let data: Data }

/// 一次编辑。草稿跟着当前会话走，换人或过期就丢弃。
@MainActor @Observable
final class EditorModel: Identifiable {
    enum Conflict: Equatable { case changed(Entry), deleted }
    /// 等待用户核对的重复提示，连同当时提交的内容。
    struct Duplicate { let notice: DuplicateNotice, fields: Fields }

    var receivable=false
    func receiveNow() {
        guard receivable else {return}
        receivable=false;kind = .income;date = .now
        note=note.replacingOccurrences(of:"等待买家收货后打款",with:"已收款").replacingOccurrences(of:"待确认收款",with:"已收款")
    }
    var kind: Kind = .expense
    var amount = ""
    var merchant = ""
    var category = ""
    var note = ""
    var date = Date.now
    private(set) var base: Entry?
    private(set) var conflict: Conflict?
    private(set) var duplicate: Duplicate?
    private(set) var busy = false
    var error: String?
    var tried = false

    @ObservationIgnored private unowned let store: Store
    @ObservationIgnored private var original: [String] = []
    var requestID = UUID().uuidString
    /// 打开时所在的账本，保存和删除只发往这里。
    let book: Book
    private var api: API { store.api.with(book: book.id) }

    init(store: Store, entry: Entry? = nil) { self.store = store; book = store.book; fill(entry) }

    private func fill(_ entry: Entry?) {
        base = entry; conflict = nil; error = nil; tried = false; replaced = [:]
        kind = entry?.kind ?? .expense
        amount = entry.map { Money.input($0.cents) } ?? ""
        merchant = entry?.merchant ?? ""; category = entry?.category ?? ""; note = entry?.note ?? ""
        receivable=entry?.fields.receivable ?? false
        if receivable {note=String(note.dropFirst(Fields.dueMark.count))}
        date = entry.map { Day.date($0.time) } ?? .now
        original = raw
    }
    private var raw: [String] { [String(receivable), kind.rawValue, amount, merchant, category, note, String(Day.text(date).prefix(16))] }
    var dirty: Bool { raw != original }

    var pending: Bool { base != nil && note.hasPrefix(Fields.pendingMark) }
    var reviewed: Bool { base?.fields.pending == true && !note.hasPrefix(Fields.pendingMark) }
    /// 只改草稿，保存才写入账本。
    func markReviewed() { if pending { note = String(note.dropFirst(Fields.pendingMark.count)) } }

    var amountError: String? { Money.parse(amount) == nil ? (amount.isEmpty ? "请填写金额" : "金额需大于 0，最多两位小数") : nil }
    var merchantError: String? { trim(merchant).isEmpty ? "请填写商家或对象" : trim(merchant).unicodeScalars.count > 120 ? "最多 120 个字" : nil }
    var categoryError: String? { trim(category).isEmpty ? "请选择或填写分类" : trim(category).unicodeScalars.count > 32 ? "最多 32 个字" : nil }
    var noteError: String? { trim(note).unicodeScalars.count > (receivable ? 495 : 500) ? "备注最多 500 个字" : nil }
    private func trim(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }

    var fields: Fields {
        // 控件只到分钟，时间没改就保留原来的秒。
        var time = String(Day.text(date).prefix(16))
        if let old = base?.time, old.hasPrefix(time) { time = old } else { time += ":00" }
        return Fields(time: time, kind: receivable ? .transfer : kind, cents: Money.parse(amount) ?? 0, merchant: trim(merchant), category: trim(category), note: (receivable ? Fields.dueMark : "") + trim(note))
    }

    /// 流水没变就沿用上次的统计。同一份数组比较只看地址，不逐条核对。
    @ObservationIgnored private var counted: (entries: [Entry], use: CategoryUse)?
    private var use: CategoryUse {
        let now = store.entries
        let use = counted.flatMap { $0.entries == now ? $0.use : nil } ?? CategoryUse(now)
        counted = (now, use)
        return use
    }
    /// 自己新建、还没记过账的分类，各类型里都能选到。
    var unusedCategories: [String] {
        let total = use.total
        let presets = Set(Kind.allCases.flatMap { self.presets($0) })
        return store.icons.keys.filter { total[$0] == nil && !presets.contains($0) }.sorted()
    }
    func saveCategory(_ name: String, icon: String) async throws { try await store.saveCategory(name, icon: icon, in: book) }
    func notify(_ text: String) { store.toast = text }
    private var choices: [String] {
        let known = known(kind)
        return known + unusedCategories.filter { !known.contains($0) }
    }
    /// 可选分类：常用的在前，正在用的一定列出。
    var categories: [String] {
        let all = choices, current = trim(category)
        return current.isEmpty || all.contains(current) ? all : all + [current]
    }
    /// 编辑页上直接点选的常用分类。只看使用次数，选了别的也不换位置。
    var quickCategories: [String] { Array(choices.prefix(4)) }
    /// 这本账的全部分类和笔数，不分类型。能删除的排在最前。
    var allCategories: [(name: String, count: Int)] {
        let total = use.total
        var seen = Set<String>()
        let names = (Kind.allCases.flatMap { use.ranked[$0] ?? [] } + kinds.flatMap { presets($0) } + unusedCategories).filter { !trim($0).isEmpty && seen.insert($0).inserted }
        let first = Set(unusedCategories)
        let rows = names.enumerated().map { (order: $0.offset, name: $0.element, weight: first.contains($0.element) ? .max : total[$0.element] ?? 0) }
        // 笔数相同时保持原来的先后。
        return rows.sorted { $0.weight != $1.weight ? $0.weight > $1.weight : $0.order < $1.order }.map { (name: $0.name, count: total[$0.name] ?? 0) }
    }
    private func known(_ kind: Kind) -> [String] {
        let used = use.ranked[kind] ?? []
        return used + presets(kind).filter { !used.contains($0) }
    }
    /// 这本账能选的类型。
    var kinds: [Kind] { Kind.allCases.filter { book.id != 0 || $0 != .salesReturn } }
    private func presets(_ kind: Kind) -> [String] {
        book.id == 0 ? kind.presets : kind == .income ? ["主营业务收入","其他收入"] : kind == .expense ? ["服务器与算力","管理费用","财务费用"] : kind.presets
    }
    /// 换类型时被清掉的分类，换回来就还原。
    @ObservationIgnored private var replaced: [Kind: String] = [:]
    /// 分类删除后，这笔和换类型时记下的都不再用它。
    func forget(_ name: String) {
        func same(_ text: String) -> Bool { text.trimmingCharacters(in: .whitespacesAndNewlines) == name }
        if same(category) { category = "" }
        replaced = replaced.filter { !same($0.value) }
    }
    /// 换类型。原分类不属于新类型就清空，再按商家带出或由用户重选。
    func change(to next: Kind) {
        guard next != kind else { return }
        let current = trim(category)
        let shared = kind.sharing.contains(next)
        for same in kind.sharing { replaced[same] = category }
        kind = next
        // 已经清空时也要走到还原，否则换回原类型找不回分类。
        if !current.isEmpty, shared || suits(current, next) { return }
        category = replaced[next] ?? ""
        suggestCategory()
    }
    /// 新建后没用过的分类各类型都能用。
    private func suits(_ name: String, _ kind: Kind) -> Bool {
        kind.sharing.contains { known($0).contains(name) } || unusedCategories.contains(name)
    }
    /// 同一商家沿用最近一次的分类，已经填过就不动。
    func suggestCategory() {
        guard category.isEmpty else { return }
        let name = trim(merchant)
        if let hit = store.entries.newestFirst.first(where: { $0.merchant == name && $0.kind == kind }) { category = hit.category }
    }

    private var latest: Entry? { base.flatMap { b in store.entries.first { $0.id == b.id } } }

    /// 后台刷新后核对：没动过就跟上最新，动过就提示冲突。
    func sync() {
        guard !busy, let base else { return }
        guard let now = latest else { conflict = .deleted; return }
        if now.version == base.version { conflict = nil } else if dirty { conflict = .changed(now) } else { fill(now) }
    }
    func useLatest() { if case .changed(let now) = conflict { fill(now) } }
    func overwrite() async { if case .changed(let now) = conflict { base = now; conflict = nil; await save(force: true) } }
    func saveAsNew() async { base = nil; conflict = nil; await save() }

    /// 回到编辑器，草稿不变。这次的确认随之作废。
    func cancelDuplicate() { if !busy { duplicate = nil } }
    /// 确认只用于用户看到的那份内容，改过就要重新核对。
    func keepBoth() async {
        guard !busy, let duplicate else { return }
        guard base == nil, fields == duplicate.fields else {
            self.duplicate = nil; error = "内容已修改，请重新保存。"
            return
        }
        await save(confirmed: duplicate.notice.confirmation)
    }

    func save(force: Bool = false, confirmed: String? = nil) async {
        tried = true
        guard !busy, conflict == nil, amountError == nil, merchantError == nil, categoryError == nil, noteError == nil else { return }
        if base != nil, !dirty, !force { store.editor = nil; return }
        let data = fields, isNew = base == nil
        busy = true; error = nil
        let ticket = store.session
        defer { busy = false }
        do {
            if let base { try await api.update(base, data) } else {
                // 响应丢失后即使修改草稿仍用原号，由服务端确认是否已入账。
                try await api.create(data, requestID: requestID, confirmed: confirmed)
            }
        } catch {
            guard ticket == store.session else { return }
            guard let e = error as? APIError else { duplicate = nil; self.error = "没有保存，请重试。"; return }
            if e.status == 401 { busy = false; return store.unauthorized() }
            if isNew, let notice = e.duplicate { duplicate = Duplicate(notice: notice, fields: data); return }
            duplicate = nil
            let fresh = await store.refresh()
            guard ticket == store.session, store.phase == .ready else { return }
            if let base, fresh {
                guard let now = latest else { conflict = .deleted; return }
                if now.version != base.version, now.fields != data { conflict = .changed(now); return }
                if now.version == base.version { self.error = e.message; return }
            } else { self.error = e.message; return }
        }
        guard ticket == store.session else { return }
        duplicate = nil
        if isNew { store.month = data.month }
        store.editor = nil
        let ok = await store.refresh()
        guard ticket == store.session else { return }
        store.toast = !ok ? "已保存，列表暂未刷新" : isNew ? "已记入\(Day.monthName(data.month))" : "已保存"
    }

    func delete() async {
        guard let base, !busy else { return }
        busy = true
        let ticket = store.session
        defer { busy = false }
        do { try await api.delete(base) } catch {
            guard ticket == store.session else { return }
            let e = error as? APIError
            if e?.status == 401 { busy = false; return store.unauthorized() }
            let fresh = await store.refresh()
            guard ticket == store.session, store.phase == .ready else { return }
            if !fresh || latest != nil {
                if let now = latest, now.version != base.version { conflict = .changed(now) } else { self.error = e?.message ?? "没有删除，请重试。" }
                return
            }
        }
        guard ticket == store.session else { return }
        store.editor = nil
        let ok = await store.refresh()
        guard ticket == store.session else { return }
        store.toast = ok ? "已删除" : "已删除，列表暂未刷新"
    }
}
