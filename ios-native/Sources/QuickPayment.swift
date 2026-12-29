import ActivityKit
import CryptoKit
import Foundation
import Observation
import UIKit

enum ShortcutAuthTag {
    static func fingerprint(_ token: String?) -> String? {
        guard let token, !token.isEmpty else { return nil }
        let digest = SHA256.hash(data: Data(token.utf8))
        return digest.prefix(8).map { String(format: "%02x", $0) }.joined()
    }
}

enum ShortcutSync {
    private static let key = "money.shortcut.lastRecordedAt"
    static func markRecorded() { UserDefaults.standard.set(Date.now.timeIntervalSince1970, forKey: key) }
    static func hasNewRecord(since date: Date) -> Bool {
        let recorded = UserDefaults.standard.double(forKey: key)
        return recorded > 0 && recorded > date.timeIntervalSince1970
    }
    static func clear() { UserDefaults.standard.removeObject(forKey: key) }
}

/// Deep links into Money for quick vision capture, Dynamic Island edits, and legacy live-activity taps.
enum QuickPaymentLink: Equatable {
    case capture
    case paired
    case open
    case aiSettings
    case editLocal(id: Int)
    case captureResult(id: String)
    case edit(route: String, id: Int)

    init?(_ url: URL) {
        let raw = url.absoluteString
        if raw == "jiyuan-money://capture" { self = .capture; return }
        if raw == "jiyuan-money://paired" { self = .paired; return }
        if raw == "jiyuan-money://open" { self = .open; return }
        if raw == "jiyuan-money://ai-settings" { self = .aiSettings; return }
        if let m = raw.wholeMatch(of: #/jiyuan-money:\/\/edit\/([1-9][0-9]{0,18})/#),
           let id = Int(m.1) {
            self = .editLocal(id: id)
            return
        }
        if let m = raw.wholeMatch(of: #/jiyuan-money:\/\/capture-result\/([A-Za-z0-9-]{1,64})/#) {
            self = .captureResult(id: String(m.1))
            return
        }
        guard let match = raw.wholeMatch(of: #/jiyuan-money:\/\/entry\/([a-f0-9]{32})\/([1-9][0-9]{0,18})/#),
              let id = Int(match.2) else { return nil }
        self = .edit(route: String(match.1), id: id)
    }

    static func setup(ticket: String) -> URL? {
        guard ticket.wholeMatch(of: #/JY1\.[A-Za-z0-9_-]{43}/#) != nil else { return nil }
        var parts = URLComponents(string: "shortcuts://run-shortcut")
        parts?.queryItems = [URLQueryItem(name: "name", value: "记元快记"),
                             URLQueryItem(name: "input", value: "text"),
                             URLQueryItem(name: "text", value: ticket)]
        return parts?.url
    }
}

/// The app may be woken by a start push before the first screen is visible.
/// Keep only this phone's current session's result; tapping never saves anything.
@MainActor
enum PaymentIsland {
    typealias Live = Activity<PaymentActivity>
    private static var watcher: Task<Void, Never>?
    private static var timers: [String: Task<Void, Never>] = [:]
    private static let routeKey = "payment.activeRoute"

    static func remember(_ route: String?, api: API) {
        let value = route.flatMap { $0.isEmpty ? nil : $0 }
        let tag = ShortcutAuthTag.fingerprint(api.token)
        if let value, let tag {
            UserDefaults.standard.set([tag, value], forKey: routeKey)
        } else {
            UserDefaults.standard.removeObject(forKey: routeKey)
        }
        for old in Live.activities where !old.attributes.isLocal && old.attributes.route != value { finish(old) }
    }

    static func start() {
        guard watcher == nil else { return }
        watcher = Task {
            for live in Live.activities { receive(live) }
            for await live in Live.activityUpdates { receive(live) }
        }
    }

    private static func receive(_ live: Live) {
        // 本地 LiveActivityIntent 灵动岛由 QuickCaptureRunner 独立管理，不能误杀。
        guard !live.attributes.isLocal else { return }
        guard timers[live.id] == nil else { return }
        let data = UserDefaults.standard.stringArray(forKey: routeKey)
        guard let tag = ShortcutAuthTag.fingerprint(Token.read()),
              API.endpoint == API.standard, data == [tag, live.attributes.route],
              live.activityState == .active,
              let until = live.content.staleDate, until > .now else { finish(live); return }
        if !live.content.state.isConnectionTest { ShortcutSync.markRecorded() }
        // Order by the immutable server ID, not by network delivery order.
        for old in Live.activities where old.id != live.id && old.attributes.route == live.attributes.route {
            if old.attributes.entryID > live.attributes.entryID && old.activityState == .active {
                finish(live)
                return
            }
            finish(old)
        }
        let seconds = max(0, min(18, until.timeIntervalSinceNow))
        timers[live.id] = Task {
            let job = UIApplication.shared.beginBackgroundTask(withName: "QuickPayment") {
                Task { @MainActor in finish(live) }
            }
            defer {
                if job != .invalid { UIApplication.shared.endBackgroundTask(job) }
                timers[live.id] = nil
            }
            try? await Task.sleep(for: .seconds(seconds))
            if !Task.isCancelled { await live.end(nil, dismissalPolicy: .immediate) }
        }
    }

    static func dismiss(entry id: Int) {
        for live in Live.activities where live.attributes.entryID == id || live.content.state.entryID == id {
            finish(live)
        }
    }

    private static func finish(_ live: Live) {
        timers[live.id]?.cancel()
        Task { await live.end(nil, dismissalPolicy: .immediate) }
    }
}

@MainActor @Observable
final class QuickRegistration {
    private(set) var status: API.QuickStatus?
    private(set) var error: String?
    private var revision = 0
    private var lastPush: (String, String)?
    private var lastCheck = Date.distantPast
    private var token: Data?
    var connected: Bool { status?.route.isEmpty == false }

    // A key in Files is independent of the app's keychain. Keep a marker from
    // ticket issue through logout, even if the callback never opens the app.
    private static let pairedSession = "quickPayment.pairedSession"

    func mayHaveKey(_ api: API) -> Bool {
        guard api.official, let tag = ShortcutAuthTag.fingerprint(api.token) else { return false }
        return connected || UserDefaults.standard.string(forKey: Self.pairedSession) == tag
    }

    func notePairing(_ api: API) {
        if let tag = ShortcutAuthTag.fingerprint(api.token) {
            UserDefaults.standard.set(tag, forKey: Self.pairedSession)
        }
    }

    func clear() {
        revision += 1
        status = nil
        token = nil
        lastPush = nil
        lastCheck = .distantPast
        error = nil
        UserDefaults.standard.removeObject(forKey: Self.pairedSession)
        PaymentIsland.remember(nil, api: API(token: nil))
    }

    private func valid(_ api: API, _ request: Int) -> Bool {
        !Task.isCancelled && request == revision && api.base == API.endpoint &&
            api.token != nil && api.token == Token.read()
    }

    func refresh(_ api: API, force: Bool = false) async {
        guard api.official, api.token != nil, force || Date.now.timeIntervalSince(lastCheck) > 30 else { return }
        revision += 1
        let request = revision
        lastCheck = .now
        do {
            var current = try await api.quickStatus()
            guard valid(api, request) else { return }
            error = nil
            status = current
            PaymentIsland.remember(current.route, api: api)
            guard !current.route.isEmpty else { lastPush = nil; return }
            notePairing(api)
            let enabled = ActivityAuthorizationInfo().areActivitiesEnabled
            let raw = token ?? PaymentIsland.Live.pushToStartToken
            // A nil token on cold launch is not a request to unregister.
            if enabled && raw == nil { return }
            let value = enabled ? (raw ?? Data()).map { String(format:"%02x", $0) }.joined() : ""
            if lastPush?.0 != current.route || lastPush?.1 != value || (!current.live && force) {
                current = try await api.quickPush(route: current.route, pushToken: value)
                guard valid(api, request) else { return }
                lastPush = (current.route, value)
                status = current
            }
        } catch {
            guard valid(api, request) else { return }
            self.error = (error as? APIError)?.message ?? "暂时无法连接记元，请稍后重试。"
        }
    }

    func watch(_ api: API) async {
        guard api.official else { return }
        await refresh(api, force: true)
        guard !Task.isCancelled else { return }
        let changes = Task {
            for await _ in ActivityAuthorizationInfo().activityEnablementUpdates {
                guard !Task.isCancelled, api.token == Token.read(), api.base == API.endpoint else { return }
                if connected { await refresh(api, force: true) }
            }
        }
        defer { changes.cancel() }
        for await value in PaymentIsland.Live.pushToStartTokenUpdates {
            guard !Task.isCancelled, api.token == Token.read(), api.base == API.endpoint else { return }
            token = value
            if connected { await refresh(api, force: true) }
        }
    }

    func disconnect(_ api: API) async throws {
        let result = try await api.quickRevoke()
        guard api.token == Token.read(), api.base == API.endpoint else { return }
        clear()
        status = result
    }
}
