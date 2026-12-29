import Foundation
import Security
import UIKit

struct APIError: LocalizedError {
    var status: Int?
    var message: String
    /// 只有新增流水时服务端要求核对重复才有。
    var duplicate: DuplicateNotice?
    var errorDescription: String? { message }
    var rejected: Bool { status.map { (400..<500).contains($0) } ?? false }
}

/// 一分钟内已有同类型、同金额的流水。confirmation 只对这次提交的内容有效。
struct DuplicateNotice: Decodable, Equatable {
    let duplicate: Entry
    let confirmation: String
}

struct ImportResult: Decodable {
    let added: Int, skipped: Int
    let warnings: [String]
    let rows: [Fields]
    let month: String?
    let revision: Int
    let similar: [Pair]
    struct Pair: Decodable, Identifiable {
        struct Candidate: Decodable { let time, merchant: String; let cents: Int; let kind: Kind }
        struct Existing: Decodable { let time, merchant, source: String; let device: String? }
        let index: Int
        let item: Candidate
        let previous: Existing
        var id: Int { index }
    }
}

struct User: Decodable, Equatable {
    let id: Int
    let username, displayName, role: String
    let needsSetup: Bool
    /// 官方服务器的元知账号，此时 username 就是元知邮箱。自建服务器不返回。
    let origo: Bool?
    let handle, avatarPath: String?
    var isOwner: Bool { role == "owner" }
}
struct Book: Decodable, Identifiable, Hashable {
    enum Kind: String, Decodable { case personal, company }
    let id: Int
    let name: String
    let kind: Kind
    /// 每次登录都从个人账本开始。名字可以改，这里只是读到真实名字之前的默认值，类型以 id 和 kind 为准。
    static let personal = Book(id: 0, name: "个人账本", kind: .personal)
}
struct Auth: Decodable { let token: String; let user: User; let recoveryCode: String? }
/// 元知邮箱登录的每一步：完成，或凭 challenge 继续。challenge 只留在内存。
enum EmailStep { case done(Auth), mfa(String), invite(String) }
private struct EmailReply: Decodable {
    let token: String?, user: User?, challenge: String?
    let mfaRequired: Bool?, inviteRequired: Bool?
}
struct Account: Decodable {
    struct Session: Decodable, Identifiable { let id: Int; let device: String; let createdAt, expiresAt: Int; let current: Bool }
    let user: User
    let sessions: [Session]
    struct Event: Decodable { let action, device: String; let createdAt: Int }
    let events: [Event]?
}
struct RecoveryCode: Identifiable { let id: String }
private struct UserReply: Decodable { let user: User }
private struct RecoveryReply: Decodable { let recoveryCode: String }

/// 登录凭证只放钥匙串，不同步、不进备份。
enum Token {
    private static var query: [CFString: Any] {
        let host=API.endpoint
        return [kSecClass:kSecClassGenericPassword,kSecAttrService:"xin.origo.money",kSecAttrAccount:host==API.standard ? "owner" : host.absoluteString]
    }
    #if DEBUG && targetEnvironment(simulator)
    // 仅独立模拟器测试宿主允许无钥匙串签名运行。
    private static var memory: String?
    #endif
    static func read() -> String? { readWithState().token }
    static func readWithState() -> (token: String?, locked: Bool) {
        #if DEBUG && targetEnvironment(simulator)
        if let memory { return (memory, false) }
        #endif
        var out: CFTypeRef?
        let status = SecItemCopyMatching(query.merging([kSecReturnData: true]) { $1 } as CFDictionary, &out)
        if status == errSecInteractionNotAllowed { return (nil, true) }
        let token = status == errSecSuccess ? (out as? Data).flatMap { String(data: $0, encoding: .utf8) } : nil
        return (token, false)
    }
    @discardableResult
    static func write(_ value: String?) -> Bool {
        #if DEBUG && targetEnvironment(simulator)
        memory = value
        #endif
        guard let value else {
            let result=SecItemDelete(query as CFDictionary)
            #if DEBUG && targetEnvironment(simulator)
            return true
            #else
            return result==errSecSuccess || result==errSecItemNotFound
            #endif
        }
        let attrs: [CFString: Any] = [
            kSecValueData: Data(value.utf8),
            kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        ]
        var status = SecItemUpdate(query as CFDictionary, attrs as CFDictionary)
        if status == errSecItemNotFound { status = SecItemAdd(query.merging(attrs) { $1 } as CFDictionary, nil) }
        #if DEBUG && targetEnvironment(simulator)
        return true
        #else
        // 没存进去就不能留下上一个账号的凭证。
        if status != errSecSuccess { SecItemDelete(query as CFDictionary) }
        return status == errSecSuccess
        #endif
    }
}

/// 本机的随机安装标识，每个后端各用一个，只随该后端的请求发出。与硬件无关，不同步、不进备份。
enum Install {
    private static let lock = NSLock()
    private static var known: [String: String] = [:]
    #if DEBUG && targetEnvironment(simulator)
    // 未签名的模拟器没有钥匙串，只在本次运行内保持不变。
    private static let volatile = true
    #else
    private static let volatile = false
    #endif

    static func id(for base: URL) -> String? {
        lock.lock(); defer { lock.unlock() }
        let account = base.absoluteString
        if let id = known[account] { return id }
        let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "xin.origo.money.install", kSecAttrAccount: account]
        var out: CFTypeRef?
        let status = SecItemCopyMatching(query.merging([kSecReturnData: true]) { $1 } as CFDictionary, &out)
        if status == errSecSuccess, let id = (out as? Data).flatMap({ String(data: $0, encoding: .utf8) }), UUID(uuidString: id) != nil {
            known[account] = id
            return id
        }
        // 钥匙串暂时读不到时不另造标识，免得同一台手机被认成两台。
        guard volatile || status == errSecSuccess || status == errSecItemNotFound else { return nil }
        let id = UUID().uuidString.lowercased()
        if status == errSecSuccess { SecItemDelete(query as CFDictionary) }
        let saved = SecItemAdd(query.merging([kSecValueData: Data(id.utf8), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 } as CFDictionary, nil)
        guard volatile || saved == errSecSuccess else { return nil }
        known[account] = id
        return id
    }
}

/// 不跟随重定向，避免凭证被带到别处。
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest) async -> URLRequest? { nil }
}

/// 每个会话各持一份凭证，切换账号后旧请求不会带上新账号的凭证。账本同理，发起时就定下。
struct API {
    let token: String?
    var book = Book.personal.id
    var base = API.endpoint
    func with(book: Int) -> API { API(token: token, book: book, base: base) }
    static var endpoint: URL {
        if let value=UserDefaults.standard.string(forKey:"moneyServer"),let base=try? ServiceURL.root(value) { return base.appending(path:"api") }
        return standard
    }
    static let standard: URL = {
        #if DEBUG
        if let local = UserDefaults.standard.string(forKey: "moneyAPI"),
           local.wholeMatch(of: #/http://(127\.0\.0\.1|localhost):[0-9]{1,5}/api/#) != nil,
           let url = URL(string: local) { return url }
        return URL(string: "http://127.0.0.1:4297/api")!
        #else
        return URL(string: "https://money.origo.xin/api")!
        #endif
    }()
    /// 低频管理在网页完成，地址里不带任何凭证。
    static var web: URL { URL(string: "#settings", relativeTo: endpoint.deletingLastPathComponent())!.absoluteURL }
    private static let session = makeSession(timeout: 25)
    /// 后台 LiveActivityIntent 单次超时收紧到 22s，避免主模型卡死导致 Shortcuts 30s 看门狗强杀来不及回退。
    private static let backgroundAI = makeSession(timeout: 22)
    /// 模型回复较慢，单独放宽等待时间。
    private static let patient = makeSession(timeout: 125)
    private static func makeSession(timeout: TimeInterval) -> URLSession {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = timeout
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil
        c.httpCookieStorage = nil
        c.httpShouldSetCookies = false
        return URLSession(configuration: c, delegate: NoRedirect(), delegateQueue: nil)
    }

    static func avatar(_ path: String) async -> UIImage? {
        #if DEBUG
        return nil
        #else
        guard path.wholeMatch(of: #/[/]api[/]v1[/]auth[/]users[/][a-f0-9-]{36}[/]avatar[?]v=[1-9][0-9]{0,18}/#) != nil,
              let url = URL(string: "https://account.origo.xin" + path) else { return nil }
        var request = URLRequest(url: url)
        request.timeoutInterval = 8
        guard let (data, response) = try? await session.data(for: request),
              let http = response as? HTTPURLResponse, http.statusCode == 200, http.mimeType == "image/webp",
              data.count <= 2_097_152 else { return nil }
        return UIImage(data: data)
        #endif
    }

    private struct Body: Encodable {
        let fields: Fields
        var version: Int?
        var requestID: String?
        var confirmed: String?
        enum Keys: String, CodingKey { case version, requestID = "request_id", confirmed = "confirmed_duplicate" }
        func encode(to encoder: Encoder) throws {
            try fields.encode(to: encoder)
            var c = encoder.container(keyedBy: Keys.self)
            try c.encodeIfPresent(version, forKey: .version)
            try c.encodeIfPresent(requestID, forKey: .requestID)
            try c.encodeIfPresent(confirmed, forKey: .confirmed)
        }
    }
    private struct Failure: Decodable { let detail: String }

    private func send(_ path: String, _ method: String = "GET", query: [URLQueryItem] = [], body: Data? = nil, type: String = "application/json", open: Bool = false, ledger: Bool = false, patient: Bool = false, customTimeout: TimeInterval? = nil) async throws -> Data {
        guard open || token != nil else { throw APIError(status: 401, message: "请先登录") }
        var request = URLRequest(url: base.appending(path: path).appending(queryItems: query))
        request.httpMethod = method
        if let customTimeout {
            request.timeoutInterval = customTimeout
        } else if patient {
            request.timeoutInterval = 125
        }
        request.httpBody = body
        if !open, let token { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        // 请求只发往当前记元后端，第三方服务不经过这里。
        if let install = Install.id(for: base) { request.setValue(install, forHTTPHeaderField: "X-Money-Install") }
        // 只有账务请求区分账本，账号和登录接口不带。
        if ledger { request.setValue(String(book), forHTTPHeaderField: "X-Money-Book") }
        if body != nil { request.setValue(type, forHTTPHeaderField: "Content-Type") }
        let chosenSession: URLSession = if let customTimeout, customTimeout <= 25 {
            Self.backgroundAI
        } else if patient {
            Self.patient
        } else {
            Self.session
        }
        let data: Data, response: URLResponse
        do { (data, response) = try await chosenSession.data(for: request) }
        catch is CancellationError { throw CancellationError() }
        catch let urlError as URLError {
            switch urlError.code {
            case .cancelled: throw CancellationError()
            case .timedOut: throw APIError(status: nil, message: "请求超时，请稍后重试或切换更快模型。")
            case .notConnectedToInternet, .dataNotAllowed, .internationalRoamingOff:
                throw APIError(status: nil, message: "当前无网络连接，请检查网络后重试。")
            case .networkConnectionLost:
                throw APIError(status: nil, message: "网络连接已中断，请重试。")
            default:
                throw APIError(status: nil, message: "无法连接账本，请检查网络后重试。")
            }
        }
        catch { throw APIError(status: nil, message: "无法连接账本，请检查网络后重试。") }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            var error = APIError(status: status, message: (try? JSONDecoder().decode(Failure.self, from: data))?.detail ?? "账本暂时没有响应，请稍后重试。")
            if status == 409, method == "POST", path == "entries",
               let notice = try? JSONDecoder().decode(DuplicateNotice.self, from: data), !notice.confirmation.isEmpty { error.duplicate = notice }
            throw error
        }
        return data
    }
    private func decode<T: Decodable>(_ data: Data) throws -> T {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        do { return try decoder.decode(T.self, from: data) }
        catch { throw APIError(status: nil, message: "账本返回的内容无法识别，请稍后重试。") }
    }

    private func post<T: Decodable>(_ path: String, _ fields: [String: String], open: Bool = false) async throws -> T {
        try decode(await send(path, "POST", body: JSONEncoder().encode(fields), open: open))
    }
    private func enter(_ path: String, _ fields: [String: String], open: Bool = true) async throws -> Auth {
        try await post("auth/" + path, fields.merging(["device": UIDevice.current.model]) { $1 }, open: open)
    }

    struct OrigoAIReply: Decodable {
        let content: String
        let model: String?
        let modelLabel: String?
    }

    /// 官方服务器凭当前记元会话使用本人的元知 AI，不另带元知凭证。
    func origoAssistant(_ body: Data) async throws -> OrigoAIReply {
        try requireOfficial()
        return try decode(await send("assistant/origo", "POST", body: body, ledger: true, patient: true))
    }
    func origoAIStatus() async throws -> OrigoAIStatus {
        try requireOfficial()
        return try decode(await send("ai/origo/status"))
    }
    func origoVision(jpeg: Data, model: String, bookKind: Book.Kind, timeout: TimeInterval? = nil) async throws -> OrigoAIReply {
        struct Request: Encodable {
            let image: String
            let model: String
            let bookKind: String
            enum CodingKeys: String, CodingKey { case image, model, bookKind = "book_kind" }
        }
        try requireOfficial()
        let payload = try JSONEncoder().encode(
            Request(image: jpeg.base64EncodedString(), model: model, bookKind: bookKind.rawValue)
        )
        return try decode(await send("ai/origo/vision", "POST", body: payload, ledger: true, patient: timeout == nil, customTimeout: timeout))
    }

    // 元知邮箱、密码、验证码和 challenge 只发往官方服务器。
    var official: Bool { base.absoluteString == API.standard.absoluteString }
    private func requireOfficial() throws {
        guard official else { throw APIError(status: nil, message: "元知账号只能用于记元官方服务器。") }
    }
    private func emailStep(_ path: String, _ fields: [String: String]) async throws -> EmailStep {
        try requireOfficial()
        let reply: EmailReply = try await post("auth/" + path, fields.merging(["device": UIDevice.current.model]) { $1 }, open: true)
        if reply.mfaRequired == true || reply.inviteRequired == true {
            if let challenge = reply.challenge, !challenge.isEmpty { return reply.mfaRequired == true ? .mfa(challenge) : .invite(challenge) }
        } else if let token = reply.token, !token.isEmpty, let user = reply.user {
            return .done(Auth(token: token, user: user, recoveryCode: nil))
        }
        throw APIError(status: nil, message: "账本返回的内容无法识别，请稍后重试。")
    }
    func email(_ email: String, password: String) async throws -> EmailStep { try await emailStep("email", ["email": email, "password": password]) }
    func emailCode(_ code: String, challenge: String) async throws -> EmailStep { try await emailStep("email/mfa", ["challenge": challenge, "code": code]) }
    func emailInvite(_ invite: String, challenge: String) async throws -> EmailStep { try await emailStep("email/invite", ["challenge": challenge, "invite": invite]) }

    func login(username: String, password: String) async throws -> Auth { try await enter("login", ["username": username, "password": password]) }
    func legacy(code: String) async throws -> Auth { try await enter("legacy", ["code": code]) }
    func register(username: String, password: String, invite: String, name: String) async throws -> Auth {
        try await enter("register", ["username": username, "password": password, "invite": invite].merging(name.isEmpty ? [:] : ["display_name": name]) { $1 })
    }
    func recover(username: String, code: String, password: String) async throws -> Auth {
        try await enter("recover", ["username": username, "recovery_code": code, "password": password])
    }
    func setup(username: String, password: String, name: String) async throws -> Auth {
        try await enter("setup", ["username": username, "password": password].merging(name.isEmpty ? [:] : ["display_name": name]) { $1 }, open: false)
    }
    func change(password: String, to new: String) async throws -> Auth {
        try await enter("password", ["password": password, "new_password": new], open: false)
    }
    func logout() async throws { _ = try await send("auth/logout", "POST", body: Data("{}".utf8)) }

    func user() async throws -> User { (try decode(await send("session")) as UserReply).user }
    func account() async throws -> Account { try decode(await send("account")) }
    func rename(_ name: String) async throws -> User { (try await post("account/profile", ["display_name": name]) as UserReply).user }
    func revoke(_ id: Int) async throws { _ = try await send("account/sessions/\(id)", "DELETE") }
    func renameSession(_ id: Int, to name: String) async throws -> String {
        struct Reply: Decodable { let device: String }
        return (try await post("account/sessions/\(id)/rename", ["device": name]) as Reply).device
    }
    func revokeOthers() async throws { _ = try await send("account/revoke-others", "POST", body: Data("{}".utf8)) }
    func renewRecovery(password: String) async throws -> String { (try await post("account/recovery", ["password": password]) as RecoveryReply).recoveryCode }

    func books() async throws -> [Book] {
        let list: [Book] = try decode(await send("books"))
        guard list.contains(where: { $0.id == Book.personal.id }) else { throw APIError(status: nil, message: "账本返回的内容无法识别，请稍后重试。") }
        return list
    }
    func createBook(name: String) async throws -> Book { try await post("books", ["name": name]) }
    /// previous 是列表里看到的原名，别处已经改过时服务端返回 409。
    func renameBook(_ book: Book, to name: String) async throws -> Book {
        try await post("books/\(book.id)/rename", ["name": name, "previous": book.name])
    }

    /// 自选的分类图标，按账本区分。icon 传空表示取消自选。
    private struct Icon: Codable { let name: String, icon: String }
    private func icons(_ data: Data) throws -> [String: String] {
        let list: [Icon] = try decode(data)
        return Dictionary(list.map { ($0.name, $0.icon) }) { $1 }
    }
    func categories() async throws -> [String: String] { try icons(await send("categories", ledger: true)) }
    func saveCategory(_ name: String, icon: String) async throws -> [String: String] {
        try icons(await send("categories", "PUT", body: JSONEncoder().encode(Icon(name: name, icon: icon)), ledger: true))
    }

    func load() async throws -> [Entry] { try decode(await send("entries", ledger: true)) }
    /// confirmed 是用户看过重复提示后，服务端随提示给出的确认。
    func create(_ fields: Fields, requestID: String, confirmed: String? = nil) async throws {
        _ = try await createReturningEntry(fields, requestID: requestID, confirmed: confirmed)
    }
    func createReturningEntry(_ fields: Fields, requestID: String, confirmed: String? = nil) async throws -> Entry {
        try decode(await send("entries", "POST", body: JSONEncoder().encode(Body(fields: fields, requestID: requestID, confirmed: confirmed)), ledger: true))
    }
    func update(_ entry: Entry, _ fields: Fields) async throws {
        _ = try await send("entries/\(entry.id)", "PUT", body: JSONEncoder().encode(Body(fields: fields, version: entry.version)), ledger: true)
    }
    func delete(_ entry: Entry) async throws {
        try await delete(id: entry.id, version: entry.version)
    }
    func delete(id: Int, version: Int) async throws {
        _ = try await send("entries/\(id)", "DELETE", query: [.init(name: "version", value: String(version))], ledger: true)
    }
    func importFile(_ data: Data, name: String, commit: Bool, revision: Int? = nil, include: Set<Int> = []) async throws -> ImportResult {
        let mark = "money-" + UUID().uuidString
        let safe = name.replacingOccurrences(of: #"["\r\n]"#, with: "_", options: .regularExpression)
        var body = Data("--\(mark)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"\(safe)\"\r\nContent-Type: application/octet-stream\r\n\r\n".utf8)
        body.append(data)
        func field(_ name: String, _ value: Int) {
            body.append(Data("\r\n--\(mark)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)".utf8))
        }
        if let revision { field("revision", revision) }
        for index in include.sorted() { field("include", index) }
        body.append(Data("\r\n--\(mark)--\r\n".utf8))
        return try decode(await send("import", "POST", query: [.init(name: "commit", value: String(commit))], body: body, type: "multipart/form-data; boundary=\(mark)", ledger: true))
    }
}

struct AgentPermissions: Hashable {
    var canCreate = false
    var canCategorize = false
    var canEdit = false
    var canDelete = false
    var canReadNotes = false

    var effectiveCategorize: Bool { canCategorize || canEdit }
    var hasWrite: Bool { canCreate || effectiveCategorize || canEdit || canDelete }
    var summary: String {
        var tags: [String] = []
        if canCreate { tags.append("记账") }
        if canEdit { tags.append("改账") }
        else if canCategorize { tags.append("改分类") }
        if canDelete { tags.append("删除") }
        if canReadNotes { tags.append("备注") }
        return tags.isEmpty ? "只读" : tags.joined(separator: " / ")
    }
}

struct AgentGrant: Decodable, Identifiable {
    let id, bookId: Int
    let allBooks: Bool
    let name, month: String
    let canCreate, canEdit, canCategorize, canDelete, canReadNotes: Bool
    let expiresAt: Int

    var permissions: AgentPermissions {
        AgentPermissions(canCreate: canCreate, canCategorize: canCategorize, canEdit: canEdit, canDelete: canDelete, canReadNotes: canReadNotes)
    }

    private enum CodingKeys: String, CodingKey {
        case id, bookId, allBooks, name, month, canCreate, canEdit, canCategorize, canDelete, canReadNotes, expiresAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int.self, forKey: .id)
        bookId = try c.decode(Int.self, forKey: .bookId)
        allBooks = try c.decodeIfPresent(Bool.self, forKey: .allBooks) ?? false
        name = try c.decode(String.self, forKey: .name)
        month = try c.decode(String.self, forKey: .month)
        canCreate = try c.decodeIfPresent(Bool.self, forKey: .canCreate) ?? false
        canEdit = try c.decodeIfPresent(Bool.self, forKey: .canEdit) ?? false
        canCategorize = try c.decodeIfPresent(Bool.self, forKey: .canCategorize) ?? false
        canDelete = try c.decodeIfPresent(Bool.self, forKey: .canDelete) ?? false
        canReadNotes = try c.decodeIfPresent(Bool.self, forKey: .canReadNotes) ?? false
        expiresAt = try c.decode(Int.self, forKey: .expiresAt)
    }
}

extension API {
    var mcpURL: URL { base.appending(path: "agent/v1/mcp") }
    struct QuickStatus: Decodable, Equatable {
        let route: String
        let live: Bool
        let ai: Bool?
        let latest: Int?
    }
    func quickStatus() async throws -> QuickStatus {
        try decode(await send("account/quick"))
    }
    func quickTicket() async throws -> String {
        try requireOfficial()
        struct Reply: Decodable { let ticket: String }
        let reply: Reply = try await post("account/quick/pair", [:])
        return reply.ticket
    }
    func quickRevoke() async throws -> QuickStatus {
        try decode(await send("account/quick", "DELETE"))
    }
    func quickPush(route: String, pushToken: String) async throws -> QuickStatus {
        try requireOfficial()
        guard let environment = Bundle.main.object(forInfoDictionaryKey: "MoneyPushEnvironment") as? String,
              ["sandbox", "production"].contains(environment) else {
            throw APIError(status: nil, message: "请检查推送配置。")
        }
        return try await post("account/quick/push", ["route": route, "push_token": pushToken, "environment": environment])
    }
    func checkQuickEntry(route: String, id: Int) async throws {
        struct Reply: Decodable { let id: Int }
        let reply: Reply = try await post("account/quick/open", ["route": route, "entry_id": String(id)])
        guard reply.id == id else { throw APIError(status: nil, message: "无法核对这笔快记。") }
    }

    var shortcutTemplate: URL? {
        guard let file = Bundle.main.url(forResource: "付款记账", withExtension: "shortcut") else { return nil }
        let target = FileManager.default.temporaryDirectory.appending(path: "记元快记.shortcut")
        do {
            if !FileManager.default.contentsEqual(atPath: target.path, andPath: file.path) {
                try Data(contentsOf: file).write(to: target, options: .atomic)
            }
            return target
        } catch { return nil }
    }

    // 单次凭证和后续管理请求共用同一个不可变 API 快照。
    private func confirmation(_ password: String, code: String) async throws -> String {
        guard official else { return password }
        #if DEBUG
        guard ProcessInfo.processInfo.arguments.contains("-qa_origo") else { return password }
        #endif
        struct Reply: Decodable { let proof: String }
        let reply: Reply = try await post("account/reauth", ["password": password, "code": code.trimmingCharacters(in: .whitespacesAndNewlines)])
        try Task.checkCancellation()
        return reply.proof
    }

    func grants() async throws -> [AgentGrant] {
        try decode(await send("account/agents"))
    }

    func grant(name: String, month: String, bookId: Int, allBooks: Bool, hours: Int, perms: AgentPermissions,
               password: String, code: String) async throws -> String {
        struct Issued: Decodable {
            let token, month: String
            let bookId: Int
            let allBooks, canCreate, canEdit, canCategorize, canDelete, canReadNotes: Bool?
        }
        let proof = try await confirmation(password, code: code)
        let targetBook = allBooks ? 0 : bookId
        let body: [String: Any] = [
            "name": name, "month": month, "book_id": targetBook, "all_books": allBooks, "hours": hours,
            "can_create": perms.canCreate, "can_categorize": perms.effectiveCategorize, "can_edit": perms.canEdit,
            "can_delete": perms.canDelete, "can_read_notes": perms.canReadNotes, "password": proof
        ]
        let issued: Issued = try decode(await send("account/agents", "POST", body: JSONSerialization.data(withJSONObject: body)))
        guard issued.bookId == targetBook,
              (issued.allBooks ?? false) == allBooks,
              issued.month == month,
              (issued.canCreate ?? false) == perms.canCreate,
              (issued.canEdit ?? false) == perms.canEdit,
              (issued.canCategorize ?? false) == perms.effectiveCategorize,
              (issued.canDelete ?? false) == perms.canDelete,
              (issued.canReadNotes ?? false) == perms.canReadNotes,
              !issued.token.isEmpty else {
            throw APIError(status: nil, message: "授权范围与请求不符，请核对并撤销异常授权。")
        }
        return issued.token
    }

    func revokeGrant(_ id: Int) async throws {
        _ = try await send("account/agents/\(id)", "DELETE")
    }

    var shortcutURL: URL { base.appending(path: "shortcut") }

    func shortcutStatus() async throws -> (Bool, Int?) {
        struct Status: Decodable {
            struct Device: Decodable { let current: Bool; let deviceId: Int? }
            let shortcutEnabled: Bool
            let sessions: [Device]
        }
        let state: Status = try decode(await send("account"))
        return (state.shortcutEnabled, state.sessions.first(where: { $0.current })?.deviceId)
    }

    func changeShortcut(revoke: Bool, password: String, code: String) async throws -> String? {
        let proof = try await confirmation(password, code: code)
        if revoke {
            struct Revoked: Decodable { let ok: Bool }
            let reply: Revoked = try await post("account/shortcut/revoke", ["password": proof])
            guard reply.ok else { throw APIError(status: nil, message: "未能停用快捷指令") }
            return nil
        }
        struct Issued: Decodable { let code: String }
        let reply: Issued = try await post("account/shortcut", ["password": proof])
        return reply.code
    }
}
