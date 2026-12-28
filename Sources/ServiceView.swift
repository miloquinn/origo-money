import SwiftUI

private extension String {
    var clean: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

extension Store {
    /// 界面上显示的服务器地址，HTTPS 是默认前提，不重复写出。
    var serverLabel: String { serverAddress.hasPrefix("https://") ? String(serverAddress.dropFirst(8)) : serverAddress }
}

struct ServerSheet: View {
    var body: some View {
        NavigationStack { ServerForm() }.tint(.clay)
    }
}

private struct CancelButton: ToolbarContent {
    let busy: Bool
    let close: () -> Void
    var body: some ToolbarContent {
        ToolbarItem(placement: .cancellationAction) { Button("取消", action: close).disabled(busy) }
    }
}

// MARK: 服务器

/// 登录页底部的当前服务器，点开切换。
struct ServerButton: View {
    @Environment(Store.self) private var store
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(store.official ? "官方服务器" : "自建服务器").font(.footnote).foregroundStyle(Color.quiet)
                    Text(store.serverLabel).font(.subheadline.weight(.medium)).foregroundStyle(Color.ink)
                        .lineLimit(2).truncationMode(.middle).multilineTextAlignment(.leading)
                }
                Spacer(minLength: 0)
                Text("更换").font(.subheadline.weight(.medium)).foregroundStyle(Color.clayText)
            }
            .padding(.vertical, 10).frame(maxWidth: .infinity, minHeight: 56)
            .overlay(alignment: .top) { Rectangle().fill(Color.hairline).frame(height: 1) }
            .contentShape(.rect)
        }
        .buttonStyle(.plain).accessibilityElement(children: .combine)
    }
}

private struct ServerForm: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var custom = false
    @State private var address = "https://"
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    private var missing: String? { ["", "https://"].contains(address.clean) ? "请填写服务器地址" : nil }

    var body: some View {
        AccountForm(title: "选择服务器", action: "使用这个服务器",
                    note: custom ? "填写 HTTPS 站点根地址，不要带 /api。更换后，已填写的账号和密码会清空。" : "使用记元官方服务器。更换后，已填写的账号和密码会清空。",
                    job: job, submit: submit) {
            Picker("服务器", selection: $custom) { Text("官方").tag(false); Text("自建").tag(true) }.pickerStyle(.segmented)
            if custom {
                AccountInput(title: "服务器地址", text: $address, field: .server, focus: $focus, content: .URL, error: tried ? missing : nil, submit: submit)
                Label("你的密码和流水会发送到这个服务器，请只填写自己信任的地址。", systemImage: "exclamationmark.shield")
                    .font(.subheadline).foregroundStyle(Color.warnInk).listRowBackground(Color.warnSoft)
            }
        }
        .toolbar { CancelButton(busy: false) { dismiss() } }
        .onAppear { if !store.official { custom = true; address = store.serverAddress } }
        .onChange(of: custom) { job.error = nil; tried = false }
    }
    private func submit() {
        tried = true
        if custom, missing != nil { return }
        do { try store.selectServer(custom ? address.clean : ""); dismiss() } catch {
            job.error = (error as? LocalizedError)?.errorDescription ?? "没有换成这个服务器，请检查地址。"
        }
    }
}

// MARK: 元知 AI

struct AIView: View {
    @Environment(Store.self) private var store
    var body: some View {
        Form {
            Section {
                SettingRow("状态", icon: "waveform.path.ecg", value: "可直接使用")
                Button { store.page = .chat } label: {
                    SettingRow("打开对话", icon: "bubble.left.and.text.bubble.right")
                }
            } footer: { Text("元知 AI 会计入用量并保存对话。") }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
        }
        .ledgerList().navigationTitle("元知 AI").navigationBarTitleDisplayMode(.inline)
    }
}

struct ServerView: View {
    @Environment(Store.self) private var store
    var body: some View {
        Form {
            Section {
                SettingRow("类型", icon: "server.rack", value: store.official ? "官方" : "自建")
                Label {
                    Text(verbatim: store.serverLabel).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                } icon: { SettingIcon(name: "link") }
            } footer: {
                Text("退出登录后可切换服务器，账本不会自动迁移。")
                if !store.official { Text("如需使用 AI，请在对话页顶部选择自定义模型，填写自己的 API 地址、模型名和 Key。") }
            }
                .listRowBackground(Color.card)
        }
        .ledgerList().navigationTitle("服务器").navigationBarTitleDisplayMode(.inline)
    }
}
