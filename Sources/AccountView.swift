import SwiftUI

// MARK: 输入与提交

enum AccountRule {
    static func username(_ s: String) -> String? {
        s.wholeMatch(of: #/[A-Za-z0-9][A-Za-z0-9_.\-]{2,31}/#) == nil ? "3–32 位字母、数字、点、下划线或短横线，以字母或数字开头" : nil
    }
    static func name(_ s: String, required: Bool = false) -> String? {
        if required, s.isEmpty { return "请填写昵称" }
        return s.unicodeScalars.count > 32 ? "最多 32 个字" : nil
    }
    static func password(_ s: String) -> String? { (12...128).contains(s.unicodeScalars.count) ? nil : "密码需要 12–128 位" }
    static func email(_ s: String) -> String? { s.isEmpty ? "请填写元知邮箱" : s.contains("@") ? nil : "邮箱格式不正确" }
    static func filled(_ s: String, _ message: String) -> String? { s.isEmpty ? message : nil }
}

private extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

enum AccountField: Hashable {
    case invite, username, name, code, current, password, email, otp, server
    var keyboard: UIKeyboardType {
        switch self { case .name: .default; case .email: .emailAddress; case .otp: .numbersAndPunctuation; case .server: .URL; default: .asciiCapable }
    }
}

/// 账号相关的单行输入，登录页和设置页共用。
struct AccountInput: View {
    let title: String
    @Binding var text: String
    let field: AccountField
    var focus: FocusState<AccountField?>.Binding
    var secret = false
    var content: UITextContentType?
    var error: String?
    var capsule = false
    /// 键盘上的下一项，留空表示提交。
    var next: AccountField?
    let submit: () -> Void
    @State private var shown = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 4) {
                Group { if secret, !shown { SecureField(title, text: $text) } else { TextField(title, text: $text) } }
                    .textContentType(content)
                    .keyboardType(field.keyboard)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .focused(focus, equals: field)
                    .submitLabel(next == nil ? .go : .next)
                    .onSubmit { if let next { focus.wrappedValue = next } else { submit() } }
                    .privacySensitive(secret)
                if secret {
                    Button(shown ? "隐藏\(title)" : "显示\(title)", systemImage: shown ? "eye.slash" : "eye") {
                        let active = focus.wrappedValue == field
                        shown.toggle()
                        if active { focus.wrappedValue = field }
                    }
                    .labelStyle(.iconOnly).buttonStyle(.plain).foregroundStyle(Color.quiet)
                    .frame(width: 44, height: 44).contentShape(.rect)
                }
            }
            .padding(.leading, capsule ? 18 : 0).padding(.trailing, capsule ? (secret ? 6 : 18) : 0)
            .frame(minHeight: capsule ? 54 : 44)
            .background { if capsule { Capsule().fill(Color.card) } }
            .overlay {
                if capsule {
                    let active = focus.wrappedValue == field
                    Capsule().strokeBorder(error != nil ? Color.danger : active ? .clay : .hairline, lineWidth: active ? 1.5 : 1).allowsHitTesting(false)
                }
            }
            if let error {
                Text(error).font(.footnote).foregroundStyle(Color.danger).padding(.horizontal, capsule ? 18 : 0)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

/// 一次账号操作：防重复提交，会话变了就丢弃结果。
@MainActor @Observable
final class Submission {
    private(set) var busy = false
    var error: String?
    @ObservationIgnored private var attempt = 0
    @ObservationIgnored private var task: Task<Void, Never>?

    /// 放弃等待，迟到的结果一律丢弃。
    func cancel() { attempt += 1; task?.cancel(); task = nil; busy = false; error = nil }
    private func begin() -> Int { attempt += 1; busy = true; error = nil; return attempt }

    func run<T>(_ store: Store, unsure: String? = nil, _ call: @escaping (API) async throws -> T, done: @escaping (T) async -> Void) {
        guard !busy else { return }
        let mine = begin(), ticket = store.session, api = store.api
        task = Task {
            defer { if mine == attempt { busy = false; task = nil } }
            do {
                let value = try await call(api)
                guard mine == attempt, ticket == store.session else { return }
                await done(value)
            } catch {
                guard mine == attempt, ticket == store.session else { return }
                let e = error as? APIError
                if e?.status == 401, store.phase == .ready { return store.unauthorized() }
                let message = e?.message ?? "操作没有完成，请重试。"
                // 没有收到结果时，服务端可能已经完成。
                self.error = e?.status == nil ? [message, unsure].compactMap { $0 }.joined() : message
                AccessibilityNotification.Announcement(self.error ?? "").post()
            }
        }
    }

    /// 直接调用 Store 的操作，会话由 Store 负责，这里只显示失败原因。
    func perform(_ store: Store, _ work: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        let mine = begin(), ticket = store.session
        task = Task {
            defer { if mine == attempt { busy = false; task = nil } }
            do { try await work() } catch is CancellationError {} catch {
                guard mine == attempt, ticket == store.session else { return }
                let message = (error as? LocalizedError)?.errorDescription ?? "操作没有完成，请重试。"
                self.error = message
                AccessibilityNotification.Announcement(message).post()
            }
        }
    }
}

private struct SubmitLabel: View {
    let title: String, busy: Bool
    var body: some View {
        ZStack { if busy { ProgressView() } else { Text(title).fontWeight(.semibold) } }.frame(maxWidth: .infinity, minHeight: 38)
    }
}

// MARK: 登录前

struct LoginView: View {
    let hint: String
    @Environment(Store.self) private var store
    @State private var choosingServer = false

    var body: some View {
        ScrollView {
            VStack {
                if store.unified { OrigoLogin(hint: hint) { choosingServer = true } } else { LocalLogin(hint: hint) { choosingServer = true } }
            }
            // 换了服务器就重建表单，填给上一个服务器的内容一律清掉。
            .id(store.serverAddress)
            .frame(maxWidth: 400).padding(28).frame(maxWidth: .infinity)
        }
        .sheet(isPresented: $choosingServer) { ServerSheet() }
        .defaultScrollAnchor(.center, for: .alignment)
        .scrollBounceBehavior(.basedOnSize).scrollDismissesKeyboard(.interactively)
    }
}

private struct LoginHeader: View {
    let title: String, intro: String
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.system(size: 40, weight: .medium, design: .serif)).lineLimit(1).minimumScaleFactor(0.7)
                .accessibilityAddTraits(.isHeader)
            Text(intro).foregroundStyle(Color.quiet).fixedSize(horizontal: false, vertical: true)
        }.padding(.bottom, 10)
    }
}

/// 官方服务器：元知邮箱和密码就是记元账号。密码、验证码和 challenge 只留在内存。
private struct OrigoLogin: View {
    private enum Step: Equatable { case account, mfa(String), invite(String) }
    let hint: String
    let chooseServer: () -> Void
    @Environment(Store.self) private var store
    @State private var step: Step = .account
    @State private var email = ""
    @State private var password = ""
    @State private var code = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            LoginHeader(title: title, intro: intro)
            fields.disabled(job.busy)
            if let error = job.error { Text(error).font(.subheadline).foregroundStyle(Color.danger).fixedSize(horizontal: false, vertical: true) }
            Button(action: submit) { SubmitLabel(title: action, busy: job.busy) }
                .buttonStyle(.glassProminent).disabled(job.busy).padding(.top, 4)
            if step != .account || job.busy {
                Button(action: restart) {
                    Text(step == .account ? "取消" : "返回重新登录").font(.subheadline.weight(.medium)).foregroundStyle(Color.clayText)
                        .frame(maxWidth: .infinity, minHeight: 44).contentShape(.rect)
                }.buttonStyle(.plain)
            }
            if step == .account { ServerButton { focus = nil; chooseServer() }.disabled(job.busy) }
        }
        // 提交期间输入框不可用，等结束后再聚焦到当前这一步。
        .onChange(of: job.busy) {
            guard !job.busy else { return }
            // 服务端已消费一次性验证请求，不能继续使用旧 challenge。
            if step != .account, let error = job.error {
                password = ""; code = ""; tried = false; step = .account
                job.error = error + " 请重新登录。"
                return
            }
            switch step { case .account: break; case .mfa: focus = .otp; case .invite: focus = .invite }
        }
    }

    private var title: String { switch step { case .account: "记元"; case .mfa: "二步验证"; case .invite: "填写邀请码" } }
    private var intro: String {
        switch step {
        case .account: hint.isEmpty ? "用元知账号登录。" : hint
        case .mfa: "这个元知账号开启了二步验证，请输入当前的验证码。"
        case .invite: "第一次使用记元需要邀请码，以后直接登录。"
        }
    }
    private var action: String { switch step { case .account: "登录"; case .mfa: "验证并登录"; case .invite: "进入记元" } }

    @ViewBuilder private var fields: some View {
        switch step {
        case .account:
            AccountInput(title: "元知邮箱", text: $email, field: .email, focus: $focus, content: .username,
                         error: tried ? AccountRule.email(email.trimmed) : nil, capsule: true, next: .password, submit: submit)
            AccountInput(title: "元知密码", text: $password, field: .password, focus: $focus, secret: true, content: .password,
                         error: tried ? AccountRule.filled(password, "请填写元知密码") : nil, capsule: true, submit: submit)
        case .mfa:
            AccountInput(title: "验证码", text: $code, field: .otp, focus: $focus, content: .oneTimeCode,
                         error: tried ? AccountRule.filled(code.trimmed, "请填写验证码") : nil, capsule: true, submit: submit)
        case .invite:
            AccountInput(title: "邀请码", text: $code, field: .invite, focus: $focus, secret: true,
                         error: tried ? AccountRule.filled(code.trimmed, "请填写邀请码") : nil, capsule: true, submit: submit)
        }
    }

    private func restart() {
        job.cancel()
        password = ""; code = ""; tried = false; step = .account
    }
    private func submit() {
        guard !job.busy else { return }
        tried = true
        let step = step, mail = email.trimmed, password = password, code = code.trimmed
        guard step == .account ? AccountRule.email(mail) == nil && !password.isEmpty : !code.isEmpty else { return }
        focus = nil
        job.run(store) { api in
            switch step {
            case .account: try await api.email(mail, password: password)
            case .mfa(let challenge): try await api.emailCode(code, challenge: challenge)
            case .invite(let challenge): try await api.emailInvite(code, challenge: challenge)
            }
        } done: { await advance($0) }
    }
    private func advance(_ next: EmailStep) async {
        // 这一步已经通过，填过的内容不再需要。
        password = ""; code = ""; tried = false
        switch next {
        case .done(let auth): await store.enter(auth)
        case .mfa(let challenge):
            if case .mfa = step { job.error = "验证没有通过，请重新输入验证码。" }
            step = .mfa(challenge)
        case .invite(let challenge):
            if case .invite = step { job.error = "邀请码没有通过，请重新填写。" }
            step = .invite(challenge)
        }
    }
}

/// 自建服务器的本地账号，调试版默认也用它。
private struct LocalLogin: View {
    private enum Mode { case login, register, recover, legacy }
    let hint: String
    let chooseServer: () -> Void
    @Environment(Store.self) private var store
    @State private var mode: Mode = .login
    @State private var username = ""
    @State private var name = ""
    @State private var password = ""
    @State private var code = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            LoginHeader(title: title, intro: intro)
            fields.disabled(job.busy)
            if let error = job.error { Text(error).font(.subheadline).foregroundStyle(Color.danger).fixedSize(horizontal: false, vertical: true) }
            Button(action: submit) { SubmitLabel(title: action, busy: job.busy) }
                .buttonStyle(.glassProminent).disabled(job.busy).padding(.top, 4)
            links.disabled(job.busy)
            ServerButton { focus = nil; chooseServer() }.disabled(job.busy)
        }
    }

    private var title: String {
        switch mode { case .login: "记元"; case .register: "注册账号"; case .recover: "重设密码"; case .legacy: "原访问码" }
    }
    private var intro: String {
        switch mode {
        case .login: hint
        case .register: "凭邀请码注册，你会有一本独立的账本。"
        case .recover: "用注册时保存的恢复码重设密码。其他设备会退出，快捷指令需要重新设置。"
        case .legacy: "还没有设置登录账号时，可以用原来的访问码进入。"
        }
    }
    private var action: String {
        switch mode { case .login: "登录"; case .register: "注册并进入"; case .recover: "重设并登录"; case .legacy: "进入账本" }
    }

    @ViewBuilder private var fields: some View {
        switch mode {
        case .login:
            userInput(next: .password)
            passwordInput("密码", content: .password, error: AccountRule.filled(password, "请填写密码"))
        case .register:
            codeInput("邀请码", field: .invite, error: "请填写邀请码", next: .username)
            userInput(next: .name)
            AccountInput(title: "昵称（可不填）", text: $name, field: .name, focus: $focus, content: .nickname, error: show(AccountRule.name(name.trimmed)), capsule: true, next: .password, submit: submit)
            passwordInput("密码，至少 12 位", content: .newPassword, error: AccountRule.password(password))
        case .recover:
            userInput(next: .code)
            codeInput("恢复码", field: .code, error: "请填写恢复码", next: .password)
            passwordInput("新密码，至少 12 位", content: .newPassword, error: AccountRule.password(password))
        case .legacy:
            codeInput("原访问码", field: .code, error: "请填写原访问码", next: nil)
        }
    }
    private func show(_ error: String?) -> String? { tried ? error : nil }
    private func userInput(next: AccountField) -> some View {
        AccountInput(title: "用户名", text: $username, field: .username, focus: $focus, content: .username,
                     error: show(mode == .login ? AccountRule.filled(username.trimmed, "请填写用户名") : AccountRule.username(username.trimmed)), capsule: true, next: next, submit: submit)
    }
    private func passwordInput(_ title: String, content: UITextContentType, error: String?) -> some View {
        AccountInput(title: title, text: $password, field: .password, focus: $focus, secret: true, content: content, error: show(error), capsule: true, submit: submit)
    }
    private func codeInput(_ title: String, field: AccountField, error: String, next: AccountField?) -> some View {
        AccountInput(title: title, text: $code, field: field, focus: $focus, secret: true, error: show(AccountRule.filled(code.trimmed, error)), capsule: true, next: next, submit: submit)
    }

    private var links: some View {
        VStack(spacing: 0) {
            if mode == .login {
                HStack { link("用邀请码注册", .register); Spacer(); link("忘记密码", .recover) }
                link("使用原访问码", .legacy)
            } else { link("返回登录", .login) }
        }
        .font(.subheadline.weight(.medium)).foregroundStyle(Color.clayText).frame(maxWidth: .infinity)
    }
    private func link(_ text: String, _ target: Mode) -> some View {
        Button(text) {
            focus = nil
            withAnimation(.snappy) { mode = target; password = ""; code = ""; tried = false; job.error = nil }
        }.buttonStyle(.plain).frame(minHeight: 44).contentShape(.rect)
    }

    private var valid: Bool {
        let user = username.trimmed, secret = code.trimmed
        return switch mode {
        case .login: !user.isEmpty && !password.isEmpty
        case .register: !secret.isEmpty && AccountRule.username(user) == nil && AccountRule.name(name.trimmed) == nil && AccountRule.password(password) == nil
        case .recover: !secret.isEmpty && AccountRule.username(user) == nil && AccountRule.password(password) == nil
        case .legacy: !secret.isEmpty
        }
    }
    private func submit() {
        tried = true
        guard valid else { return }
        focus = nil
        let mode = mode, user = username.trimmed, name = name.trimmed, secret = code.trimmed, password = password
        let unsure = mode == .register || mode == .recover ? "如果其实已经成功，可以直接用新密码登录，再到账号里重新生成恢复码。" : nil
        job.run(store, unsure: unsure) { api in
            switch mode {
            case .login: try await api.login(username: user, password: password)
            case .register: try await api.register(username: user, password: password, invite: secret, name: name)
            case .recover: try await api.recover(username: user, code: secret, password: password)
            case .legacy: try await api.legacy(code: secret)
            }
        } done: { await store.enter($0) }
    }
}

/// 恢复码只展示这一次，确认保存后才能关闭。
struct RecoveryCodeView: View {
    let code: String
    @Environment(\.dismiss) private var dismiss
    @State private var saved = false
    @State private var copied = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(code).font(.title3.monospaced().weight(.medium)).textSelection(.enabled).privacySensitive()
                        .fixedSize(horizontal: false, vertical: true).padding(.vertical, 8)
                    Button(copied ? "已复制，2 分钟后失效" : "复制恢复码", systemImage: copied ? "checkmark" : "doc.on.doc") {
                        // 只留在本机剪贴板，不经通用剪贴板同步。
                        UIPasteboard.general.setItems([["public.utf8-plain-text": code]], options: [.localOnly: true, .expirationDate: Date.now.addingTimeInterval(120)])
                        copied = true
                    }
                } header: {
                    Text("忘记密码时，用它重设密码。恢复码只显示这一次，请抄写或离线保存，不要和密码放在一起。")
                        .font(.body).foregroundStyle(Color.quiet).textCase(nil).padding(.bottom, 8)
                } footer: { Text("如有以前的恢复码，已不再有效。") }
                    .listRowBackground(Color.card)
                Section {
                    Toggle("我已离线保存恢复码", isOn: $saved)
                    Button { dismiss() } label: { Text("完成").fontWeight(.semibold).frame(maxWidth: .infinity) }.disabled(!saved)
                }.listRowBackground(Color.card)
            }
            .ledgerList().navigationTitle("保存恢复码").navigationBarTitleDisplayMode(.inline)
        }
        .tint(.clay).interactiveDismissDisabled()
    }
}

// MARK: 设置入口

struct SetupBanner: View {
    @Environment(Store.self) private var store
    var body: some View {
        Button { store.openSetup() } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("设置登录账号").font(.headline)
                    Text("用用户名和密码登录，原来的流水都会保留。").font(.subheadline)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold))
            }
            .multilineTextAlignment(.leading).foregroundStyle(Color.warnInk).padding(16)
            .background(Color.warnSoft, in: .rect(cornerRadius: 16, style: .continuous)).contentShape(.rect)
        }.buttonStyle(.plain)
    }
}

private extension User {
    /// 独立的用户名，不带 @。元知账号的 username 是邮箱，只作登录用。
    var shownHandle: String? {
        let name = String((handle ?? "").trimmed.drop { $0 == "@" })
        return name.isEmpty ? nil : name
    }
    /// 资料卡主名：昵称，没有就依次用用户名、邮箱。
    var cardName: String {
        let name = displayName.trimmed
        return name.isEmpty || (name == username && name.contains("@")) ? shownHandle ?? username : name
    }
    /// 资料卡副行，与主名相同就不显示。只有没有独立用户名时才会用到邮箱。
    var cardDetail: String? {
        let name = shownHandle ?? username
        guard !name.isEmpty, name != cardName else { return nil }
        return name.contains("@") ? name : "@" + name
    }
}

private struct ProfileAvatar: View {
    let user: User
    @Environment(Store.self) private var store
    @State private var image: UIImage?
    @MainActor private static var cached: (path: String, image: UIImage)?
    @State private var loadedPath: String?
    private var photo: UIImage? {
        guard let path else { return nil }
        if path == loadedPath { return image }
        return Self.cached?.path == path ? Self.cached?.image : nil
    }
    private var path: String? { store.origoAccount ? user.avatarPath : nil }
    var body: some View {
        ZStack {
            Circle().fill(Color.clay)
            if let image = photo {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Text(String(user.cardName.prefix(1)).uppercased())
                    .font(.system(size: 26, weight: .semibold, design: .rounded)).foregroundStyle(.white)
            }
        }
        .clipShape(Circle())
        .task(id: path) {
            guard let path, photo == nil, let picture = await API.avatar(path), !Task.isCancelled else { return }
            Self.cached = (path, picture)
            image = picture
            loadedPath = path
        }
    }
}

/// 设置首页的个人资料卡，点开账号管理。账号还没设置好时，先去设置登录账号。
struct AccountEntry: View {
    let user: User
    @Environment(Store.self) private var store
    var body: some View {
        if store.needsSetup {
            NavigationLink(value: SettingsPage.route(.setup)) { SettingRow("设置登录账号", icon: "person.crop.circle.badge.plus") }
                .listRowBackground(Color.card)
        } else {
            NavigationLink(value: SettingsPage.route(.account)) {
                HStack(spacing: 16) {
                    ProfileAvatar(user: user).frame(width: 64, height: 64)
                        .padding(3).overlay { Circle().strokeBorder(Color.clay.opacity(0.28), lineWidth: 1) }
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(verbatim: user.cardName).font(.title2.weight(.semibold)).foregroundStyle(Color.ink)
                        if let detail = user.cardDetail {
                            Text(verbatim: detail).font(.subheadline).foregroundStyle(Color.quiet).truncationMode(.middle)
                        }
                    }
                    .lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.vertical, 10).accessibilityElement(children: .combine)
            }
            .listRowBackground(LinearGradient(colors: [Color(0xF8EBE2, 0x40352F), .card], startPoint: .topLeading, endPoint: .bottomTrailing))
        }
    }
}

/// 登录设备。账号管理只显示数量，清单和退出在下一级。
@MainActor @Observable
final class DeviceList {
    private(set) var sessions: [Account.Session]?
    private(set) var events: [Account.Event] = []
    let loader = Submission()

    /// 本机排在最前，其余保持服务端的顺序。
    func load(_ store: Store) {
        loader.run(store) { try await $0.account() } done: { [self] account in
            let list = account.sessions
            events = Array((account.events ?? []).prefix(5))
            withAnimation(UIAccessibility.isReduceMotionEnabled ? nil : .snappy) { sessions = list.filter(\.current) + list.filter { !$0.current } }
            store.apply(account.user)
        }
    }
    /// 退出设备后，之前发出的读取可能还带着它，作废重来。
    func reload(_ store: Store) { loader.cancel(); load(store) }
}

struct AccountView: View {
    let devices: DeviceList
    @Environment(Store.self) private var store
    @Environment(\.openURL) private var openURL
    /// 只打开当前服务器的网页，地址里不带任何凭证。
    private var web: URL? { URL(string: "#settings", relativeTo: URL(string: store.serverAddress + (store.serverAddress.hasSuffix("/") ? "" : "/")))?.absoluteURL }
    private var count: String? {
        if let sessions = devices.sessions { return "\(sessions.count) 台" }
        return devices.loader.error == nil ? nil : "未读取"
    }

    var body: some View {
        Form {
            if let user = store.user {
                Section { AccountHeader(user: user) }
                    .listRowBackground(Color.clear).listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
            }
            Section {
                if store.origoAccount {
                    NavigationLink(value: SettingsPage.email) { SettingRow("邮箱", icon: "envelope", value: store.user?.username, order: 0) }
                }
                NavigationLink(value: SettingsPage.route(.profile)) { SettingRow("修改昵称", icon: "square.and.pencil", order: 1) }
                if store.localAccount {
                    NavigationLink(value: SettingsPage.route(.password)) { SettingRow("修改密码", icon: "lock", order: 2) }
                    NavigationLink(value: SettingsPage.route(.recovery)) { SettingRow("重新生成恢复码", icon: "key", order: 3) }
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            Section {
                NavigationLink(value: SettingsPage.devices) { SettingRow("登录设备", icon: "iphone", value: count, order: 4) }
                if !devices.events.isEmpty {
                    NavigationLink(value: SettingsPage.activity) { SettingRow("最近活动", icon: "clock", order: 5) }
                }
                if let web {
                    Button { openURL(web) } label: {
                        HStack(spacing: 12) {
                            SettingRow("在网页中管理", icon: "globe", order: 5)
                            Image(systemName: "arrow.up.right").font(.footnote).foregroundStyle(Color.quiet).accessibilityHidden(true)
                        }.contentShape(.rect)
                    }
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
        }
        .ledgerList().listSectionSpacing(20).navigationTitle("账号管理").navigationBarTitleDisplayMode(.inline)
        .onAppear { devices.load(store) }
    }
}

/// 账号管理顶部的头像和名字。进入时头像轻轻落定一次，返回时不重播。
private struct AccountHeader: View {
    let user: User
    @Environment(Store.self) private var store
    @Environment(\.accessibilityReduceMotion) private var still
    @State private var settled = false

    /// 元知邮箱在下面单独一行，这里不重复。
    private var detail: String? {
        guard let name = user.shownHandle ?? (store.origoAccount ? nil : user.username), !name.isEmpty, name != user.cardName else { return nil }
        return "@" + name
    }
    var body: some View {
        VStack(spacing: 14) {
            ProfileAvatar(user: user).frame(width: 84, height: 84)
                .padding(3).overlay { Circle().strokeBorder(Color.clay.opacity(0.28), lineWidth: 1) }
                .scaleEffect(settled || still ? 1 : 0.82)
                .accessibilityHidden(true)
            VStack(spacing: 4) {
                Text(verbatim: user.cardName).font(.title2.weight(.semibold)).foregroundStyle(Color.ink).lineLimit(2)
                if let detail { Text(verbatim: detail).font(.subheadline).foregroundStyle(Color.quiet).lineLimit(1).truncationMode(.middle) }
            }
        }
        .multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(.vertical, 8)
        .accessibilityElement(children: .combine)
        .onAppear { withAnimation(still ? nil : .spring(duration: 0.45, bounce: 0.22)) { settled = true } }
    }
}

/// 完整的元知邮箱，可以复制。
struct EmailView: View {
    @Environment(Store.self) private var store
    @State private var copied = false
    var body: some View {
        Form {
            if let email = store.user?.username {
                Section {
                    Text(verbatim: email).foregroundStyle(Color.ink).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                    Button {
                        UIPasteboard.general.string = email
                        withAnimation(.snappy) { copied = true }
                        AccessibilityNotification.Announcement("邮箱已复制").post()
                    } label: {
                        Label(copied ? "已复制" : "复制邮箱", systemImage: copied ? "checkmark" : "doc.on.doc")
                            .contentTransition(.symbolEffect(.replace)).foregroundStyle(Color.clayText)
                    }
                } footer: { Text("密码和二步验证由元知管理，请到元知修改。") }
                    .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            }
        }
        .ledgerList().navigationTitle("邮箱").navigationBarTitleDisplayMode(.inline)
        .sensoryFeedback(.success, trigger: copied)
    }
}

struct ActivityView: View {
    let list: DeviceList
    private func icon(_ action: String) -> String {
        if action.contains("密码") { return "lock" }
        if action.contains("恢复码") { return "key" }
        if action.contains("撤销") || action.contains("退出") { return "rectangle.portrait.and.arrow.right" }
        return action.contains("登录") ? "person.crop.circle" : "clock"
    }
    var body: some View {
        Form {
            Section {
                ForEach(Array(list.events.enumerated()), id: \.offset) { index, event in
                    Label {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(verbatim: event.action)
                            let time = Day.text(Date(timeIntervalSince1970: Double(event.createdAt))).prefix(16).replacingOccurrences(of: "T", with: " ")
                            Text([time, event.device].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.footnote).foregroundStyle(Color.quiet)
                        }
                    } icon: { SettingIcon(name: icon(event.action), order: index) }
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
        }.ledgerList().navigationTitle("最近活动").navigationBarTitleDisplayMode(.inline)
    }
}

struct DevicesView: View {
    let list: DeviceList
    @Environment(Store.self) private var store
    @State private var job = Submission()
    @State private var removing: Account.Session?
    @State private var renaming: Account.Session?
    @State private var removingOthers = false

    var body: some View {
        Form {
            if let error = job.error {
                Section { Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger) }.listRowBackground(Color.card)
            }
            Section {
                if let sessions = list.sessions { ForEach(sessions) { row($0) } }
                if let error = list.loader.error {
                    Text(error).foregroundStyle(Color.danger)
                    Button("重试") { list.load(store) }
                } else if list.sessions == nil {
                    HStack(spacing: 12) { ProgressView(); Text("正在读取登录设备").foregroundStyle(Color.quiet) }
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            if list.sessions?.contains(where: { !$0.current }) == true {
                Section {
                    Button("退出其他所有设备", role: .destructive) { removingOthers = true }.foregroundStyle(Color.danger)
                        .confirmationDialog("退出其他所有设备？", isPresented: $removingOthers, titleVisibility: .visible) {
                            Button("全部退出", role: .destructive) { job.run(store) { try await $0.revokeOthers() } done: { finish("其他设备已退出") } }
                        } message: { Text("只保留这台设备的登录。") }
                }.listRowBackground(Color.card)
            }
        }
        .disabled(job.busy)
        .ledgerList().listSectionSpacing(20).navigationTitle("登录设备").navigationBarTitleDisplayMode(.inline)
        .onAppear { list.load(store) }
        .sheet(item: $renaming) { item in
            RenameDeviceView(item: item) { finish("设备名称已保存"); Task { _ = await store.refresh() } }
        }
        .confirmationDialog("让“\(removing.map(name) ?? "")”退出登录？", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible, presenting: removing) { item in
            Button("退出这台设备", role: .destructive) { job.run(store) { try await $0.revoke(item.id) } done: { finish("已退出这台设备") } }
        } message: { _ in Text("那台设备需要重新登录才能查看账本。") }
    }

    private func row(_ item: Account.Session) -> some View {
        HStack(spacing: 12) {
            Button { renaming = item } label: {
                HStack(spacing: 0) {
                    Label {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(alignment: .firstTextBaseline, spacing: 6) {
                                Text(verbatim: name(item)).foregroundStyle(Color.ink).multilineTextAlignment(.leading)
                                Image(systemName: "pencil").font(.footnote).foregroundStyle(Color.quiet).accessibilityHidden(true)
                            }
                            Text("\(stamp(item.createdAt)) 登录").font(.footnote).foregroundStyle(Color.quiet)
                        }.alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
                    } icon: { SettingIcon(name: icon(item.device)) }
                    Spacer(minLength: 0)
                }.frame(minHeight: 44).contentShape(.rect)
            }.buttonStyle(.borderless).accessibilityHint("重命名这台设备")
            if item.current { Text("本机").font(.subheadline).foregroundStyle(Color.quiet).fixedSize() } else {
                Button { removing = item } label: {
                    Text("退出").foregroundStyle(Color.danger).fixedSize().frame(minWidth: 44, minHeight: 44).contentShape(.rect)
                }.buttonStyle(.borderless).accessibilityLabel("退出\(name(item))")
            }
        }
    }
    private func name(_ item: Account.Session) -> String { item.device.isEmpty ? "未知设备" : item.device }
    /// 只按名称区分手机、平板和电脑，认不出就用通用图标。
    private func icon(_ device: String) -> String {
        let text = device.lowercased()
        if text.contains("ipad") { return "ipad" }
        if text.contains("iphone") || text.contains("android") { return "iphone" }
        return text.contains("mac") || text.contains("windows") ? "laptopcomputer" : "desktopcomputer"
    }
    private func stamp(_ seconds: Int) -> String {
        Day.text(Date(timeIntervalSince1970: Double(seconds))).prefix(16).replacingOccurrences(of: "T", with: " ")
    }
    private func finish(_ text: String) { store.toast = text; list.reload(store) }
}

private struct RenameDeviceView: View {
    let item: Account.Session
    let saved: () -> Void
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    private var problem: String? { name.trimmed.isEmpty ? "请填写设备名称" : AccountRule.name(name.trimmed) }

    var body: some View {
        NavigationStack {
            AccountForm(title: "重命名设备", action: "保存", note: "已关联的历史流水也会显示新名称。", job: job, submit: submit) {
                AccountInput(title: "设备名称", text: $name, field: .name, focus: $focus, error: tried ? problem : nil, submit: submit)
            }
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(job.busy) } }
        }
        .tint(.clay).presentationDetents([.medium, .large]).interactiveDismissDisabled(job.busy)
        .onAppear { name = item.device; focus = .name }
    }
    private func submit() {
        guard !job.busy else { return }
        tried = true
        let name = name.trimmed
        guard problem == nil else { focus = .name; return }
        if name == item.device { dismiss(); return }
        focus = nil
        job.run(store, unsure: "名称可能已保存，请关闭后核对。") { try await $0.renameSession(item.id, to: name) } done: { _ in saved(); dismiss() }
    }
}

// MARK: 表单页

/// 账号表单的共同外壳：输入、错误、提交按钮。
struct AccountForm<Fields: View>: View {
    let title: String, action: String, note: String
    let job: Submission
    let submit: () -> Void
    @ViewBuilder let fields: Fields
    var body: some View {
        Form {
            Section { fields } footer: { Text(note) }.listRowBackground(Color.card).listRowSeparatorTint(.hairline).disabled(job.busy)
            Section {
                if let error = job.error { Text(error).font(.subheadline).foregroundStyle(Color.danger) }
                Button(action: submit) { SubmitLabel(title: action, busy: job.busy) }.buttonStyle(.glassProminent).disabled(job.busy)
            }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
        }
        .ledgerList().scrollDismissesKeyboard(.interactively)
        .navigationTitle(title).navigationBarTitleDisplayMode(.inline).navigationBarBackButtonHidden(job.busy)
    }
}

struct SetupView: View {
    @Environment(Store.self) private var store
    @State private var username = ""
    @State private var name = ""
    @State private var password = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?
    var body: some View {
        AccountForm(title: "设置登录账号", action: "完成设置", note: "原来的流水都会保留。完成后原访问码永久失效，其他设备请改用新账号登录。", job: job, submit: submit) {
            AccountInput(title: "用户名", text: $username, field: .username, focus: $focus, content: .username, error: tried ? AccountRule.username(username.trimmed) : nil, next: .name, submit: submit)
            AccountInput(title: "昵称（可不填）", text: $name, field: .name, focus: $focus, content: .nickname, error: tried ? AccountRule.name(name.trimmed) : nil, next: .password, submit: submit)
            AccountInput(title: "密码，至少 12 位", text: $password, field: .password, focus: $focus, secret: true, content: .newPassword, error: tried ? AccountRule.password(password) : nil, submit: submit)
        }
    }
    private func submit() {
        tried = true
        let user = username.trimmed, name = name.trimmed, password = password
        guard AccountRule.username(user) == nil, AccountRule.name(name) == nil, AccountRule.password(password) == nil else { return }
        focus = nil
        job.run(store, unsure: "如果随后要求重新登录，请用刚设置的用户名和密码，再重新生成恢复码。") { try await $0.setup(username: user, password: password, name: name) } done: { await store.enter($0) }
    }
}

struct ProfileView: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?
    var body: some View {
        AccountForm(title: "昵称", action: "保存", note: store.origoAccount ? "昵称只用于记元里的显示，登录仍用元知邮箱。" : "昵称只用于显示，登录仍用用户名。", job: job, submit: submit) {
            AccountInput(title: "昵称", text: $name, field: .name, focus: $focus, content: .nickname, error: tried ? AccountRule.name(name.trimmed, required: true) : nil, submit: submit)
        }.onAppear { if name.isEmpty { name = store.user?.displayName ?? "" } }
    }
    private func submit() {
        tried = true
        let name = name.trimmed
        guard AccountRule.name(name, required: true) == nil else { return }
        focus = nil
        job.run(store) { try await $0.rename(name) } done: { store.apply($0); store.toast = "昵称已保存"; dismiss() }
    }
}

struct PasswordView: View {
    @Environment(Store.self) private var store
    @State private var current = ""
    @State private var password = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?
    var body: some View {
        AccountForm(title: "修改密码", action: "修改密码", note: "修改后其他设备会退出登录，这台设备保持登录。", job: job, submit: submit) {
            AccountInput(title: "当前密码", text: $current, field: .current, focus: $focus, secret: true, content: .password, error: tried ? AccountRule.filled(current, "请填写当前密码") : nil, next: .password, submit: submit)
            AccountInput(title: "新密码，至少 12 位", text: $password, field: .password, focus: $focus, secret: true, content: .newPassword, error: tried ? AccountRule.password(password) : nil, submit: submit)
        }
    }
    private func submit() {
        tried = true
        let current = current, password = password
        guard !current.isEmpty, AccountRule.password(password) == nil else { return }
        focus = nil
        job.run(store, unsure: "如果随后要求重新登录，请用新密码。") { try await $0.change(password: current, to: password) } done: {
            await store.enter($0)
            if store.phase == .ready, store.toast == nil { store.toast = "密码已修改" }
        }
    }
}

struct RenewRecoveryView: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?
    var body: some View {
        AccountForm(title: "重新生成恢复码", action: "生成恢复码", note: "生成后旧恢复码立即失效，新的只显示一次。", job: job, submit: submit) {
            AccountInput(title: "当前密码", text: $password, field: .current, focus: $focus, secret: true, content: .password, error: tried ? AccountRule.filled(password, "请填写当前密码") : nil, submit: submit)
        }
    }
    private func submit() {
        tried = true
        let password = password
        guard !password.isEmpty else { return }
        focus = nil
        job.run(store, unsure: "旧恢复码可能已失效，请重新生成一次。") { try await $0.renewRecovery(password: password) } done: { store.recoveryCode = RecoveryCode(id: $0); dismiss() }
    }
}
