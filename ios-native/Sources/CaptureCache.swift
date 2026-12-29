import Foundation

/// 受限本地临时识图缓存：最多保留 10 条、总计 ≤ 1.5 MB、超 24 小时自动淘汰；绝不存进系统相册。
/// 仅在需要二次确认/查看（待支付、退款、核对、重复）时写入；`invalid` 页面绝不落盘。
enum CaptureCache {
    static let maxItems = 10
    static let maxTotalBytes = 1_500_000
    static let maxAge: TimeInterval = 24 * 3600
    private static let lock = NSLock()
    private static var activeInboxPaths = Set<String>()

    struct Record: Codable, Sendable {
        let id: String
        let accountKey: String
        let createdAt: TimeInterval
        let status: String
        let summary: String
        let usedModel: String
        let fallbackNote: String?
        let drafts: [StoredDraft]
        /// 首次提交遇到 409 重复时保留精确 Fields（含秒级 time），防止二次确认 HMAC 失配死循环。
        let submittedFields: Fields?
        let duplicateEntryID: Int?
        let duplicateConfirmation: String?
        let duplicateMerchant: String?
        let duplicateClock: String?
        let duplicateCents: Int?
        let duplicateKind: String?
    }

    struct StoredDraft: Codable, Sendable {
        let kind: String
        let amount: String
        let date: String
        let merchant: String
        let category: String
        let note: String
        let requestID: String

        init(from draft: ChatDraft) {
            kind = draft.kind
            amount = draft.amount
            date = draft.date
            merchant = draft.merchant
            category = draft.category
            note = draft.note
            requestID = draft.requestID
        }

        func toChatDraft() -> ChatDraft {
            ChatDraft(
                kind: kind,
                amount: amount,
                merchant: merchant,
                category: category,
                note: note,
                date: date,
                requestID: requestID
            )
        }
    }

    private static var root: URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appending(path: "QuickCapture", directoryHint: .isDirectory)
    }

    private static func safeID(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 64,
              trimmed.unicodeScalars.allSatisfy({
                  ($0.value >= 48 && $0.value <= 57)
                      || ($0.value >= 65 && $0.value <= 90)
                      || ($0.value >= 97 && $0.value <= 122)
                      || $0 == "-"
              }) else { return nil }
        return trimmed
    }

    private static func ensureDirectory() {
        let dir = root
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var mutable = dir
        try? mutable.setResourceValues(values)
    }

    /// 保护正在读取的 Inbox 文件不被并发 sweepInbox 误删。
    static func protectInboxFile(_ url: URL) {
        lock.lock(); defer { lock.unlock() }
        activeInboxPaths.insert(url.standardizedFileURL.path)
    }

    static func unprotectInboxFile(_ url: URL) {
        lock.lock(); defer { lock.unlock() }
        activeInboxPaths.remove(url.standardizedFileURL.path)
    }

    /// 写入单条待确认/核对抓图与草稿，并立即执行 ≤ 10 条 / ≤ 1.5 MB 严格 FIFO 裁剪。
    @discardableResult
    static func save(id: String = UUID().uuidString.lowercased(), jpeg: Data, record: Record) -> String? {
        lock.lock(); defer { lock.unlock() }
        guard record.status != "invalid", let clean = safeID(id) else { return nil }
        ensureDirectory()
        let imgURL = root.appending(path: "\(clean).jpg")
        let metaURL = root.appending(path: "\(clean).json")
        guard let encoded = try? JSONEncoder().encode(record) else { return nil }
        do {
            try jpeg.write(to: imgURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            try encoded.write(to: metaURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        } catch {
            try? FileManager.default.removeItem(at: imgURL)
            try? FileManager.default.removeItem(at: metaURL)
            return nil
        }
        pruneLocked()
        return clean
    }

    static func load(id: String, accountKey: String) -> (record: Record, jpeg: Data?)? {
        lock.lock(); defer { lock.unlock() }
        guard let clean = safeID(id) else { return nil }
        let metaURL = root.appending(path: "\(clean).json")
        guard let metaData = try? Data(contentsOf: metaURL),
              let record = try? JSONDecoder().decode(Record.self, from: metaData) else { return nil }
        guard record.accountKey == accountKey else { return nil }
        if Date.now.timeIntervalSince1970 - record.createdAt > maxAge {
            removeLocked(id: clean)
            return nil
        }
        let imgURL = root.appending(path: "\(clean).jpg")
        let jpeg = try? Data(contentsOf: imgURL)
        return (record, jpeg)
    }

    static func remove(id: String) {
        lock.lock(); defer { lock.unlock() }
        removeLocked(id: id)
    }

    private static func removeLocked(id: String) {
        guard let clean = safeID(id) else { return }
        try? FileManager.default.removeItem(at: root.appending(path: "\(clean).jpg"))
        try? FileManager.default.removeItem(at: root.appending(path: "\(clean).json"))
    }

    /// 清空全部临时抓图（退出账号、切换服务器时调用）。
    static func clearAll() {
        lock.lock(); defer { lock.unlock() }
        try? FileManager.default.removeItem(at: root)
        sweepInboxLocked(maxAge: 0)
    }

    /// 严格维护上限：最多 10 组、总计 ≤ 1.5 MB、过期或缺少 JSON 元数据即删；同时清理 Inbox 残留。
    static func prune() {
        lock.lock(); defer { lock.unlock() }
        pruneLocked()
    }

    private static func pruneLocked() {
        sweepInboxLocked(maxAge: 300)
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(
            at: root,
            includingPropertiesForKeys: [.contentModificationDateKey, .fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else { return }

        struct Group {
            let id: String
            var urls: [URL]
            var hasMeta: Bool
            var newest: Date
            var bytes: Int
        }

        let cutoff = Date.now.addingTimeInterval(-maxAge)
        var groups: [String: Group] = [:]
        for file in files {
            let ext = file.pathExtension.lowercased()
            let stem = file.deletingPathExtension().lastPathComponent
            guard ext == "jpg" || ext == "json", !stem.isEmpty else {
                try? fm.removeItem(at: file)
                continue
            }
            let vals = try? file.resourceValues(forKeys: [.contentModificationDateKey, .fileSizeKey])
            let mtime = vals?.contentModificationDate ?? .distantPast
            let size = vals?.fileSize ?? 0
            if var existing = groups[stem] {
                existing.urls.append(file)
                if ext == "json" { existing.hasMeta = true }
                existing.newest = max(existing.newest, mtime)
                existing.bytes += size
                groups[stem] = existing
            } else {
                groups[stem] = Group(id: stem, urls: [file], hasMeta: ext == "json", newest: mtime, bytes: size)
            }
        }

        let sorted = groups.values.sorted { $0.newest > $1.newest }
        var keptCount = 0
        var keptBytes = 0
        var budgetExhausted = false
        for group in sorted {
            let expired = group.newest < cutoff
            let missingMeta = !group.hasMeta
            let overCount = keptCount >= maxItems
            let overSize = keptCount > 0 && (keptBytes + group.bytes > maxTotalBytes)
            if expired || missingMeta || budgetExhausted || overCount || overSize {
                if overCount || overSize { budgetExhausted = true }
                for url in group.urls { try? fm.removeItem(at: url) }
            } else {
                keptCount += 1
                keptBytes += group.bytes
            }
        }
    }

    /// 清扫 Documents/Inbox 孤儿截图：优先按进入目录时间判断，绝不误删刚分享进来的老相册照片。
    static func sweepInbox(maxAge: TimeInterval = 300) {
        lock.lock(); defer { lock.unlock() }
        sweepInboxLocked(maxAge: maxAge)
    }

    private static func sweepInboxLocked(maxAge: TimeInterval = 300) {
        let fm = FileManager.default
        guard let inbox = fm.urls(for: .documentDirectory, in: .userDomainMask).first?
            .appending(path: "Inbox", directoryHint: .isDirectory),
              let files = try? fm.contentsOfDirectory(
                  at: inbox,
                  includingPropertiesForKeys: [.addedToDirectoryDateKey, .creationDateKey],
                  options: [.skipsHiddenFiles]
              ) else { return }
        let cutoff = Date.now.addingTimeInterval(-maxAge)
        for file in files {
            let path = file.standardizedFileURL.path
            if activeInboxPaths.contains(path) { continue }
            let ext = file.pathExtension.lowercased()
            guard ["jpg", "jpeg", "png", "webp", "heic"].contains(ext) else { continue }
            let vals = try? file.resourceValues(forKeys: [.addedToDirectoryDateKey, .creationDateKey])
            let arrived = vals?.addedToDirectoryDate ?? vals?.creationDate ?? .distantPast
            if maxAge <= 0 || arrived < cutoff {
                try? fm.removeItem(at: file)
            }
        }
    }
}
