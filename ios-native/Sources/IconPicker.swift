import SwiftUI

/// 可选的 App 图标。素材由 design/icons.py 生成，方孔钱是默认图标。
enum AppIcon: String, CaseIterable, Identifiable {
    case coin, hanzi
    var id: Self { self }
    var name: String { self == .coin ? "方孔钱" : "元字" }
    /// 系统里的备用图标名，默认图标没有名字。
    var alternate: String? { self == .coin ? nil : "AppIconHanzi" }
    @MainActor static var current: AppIcon { allCases.first { $0.alternate == UIApplication.shared.alternateIconName } ?? .coin }
}

struct IconSection: View {
    @Environment(Store.self) private var store
    @State private var current = AppIcon.current
    @State private var busy = false

    var body: some View {
        if UIApplication.shared.supportsAlternateIcons {
            Section("App 图标") {
                ForEach(AppIcon.allCases) { icon in
                    Button { choose(icon) } label: {
                        HStack(spacing: 14) {
                            Image("icon_\(icon.rawValue)").resizable().frame(width: 48, height: 48).accessibilityHidden(true)
                            Text(icon.name)
                            Spacer()
                            if icon == current { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(Color.clay).accessibilityHidden(true) }
                        }.contentShape(.rect)
                    }
                    .foregroundStyle(Color.ink).disabled(busy)
                    .accessibilityAddTraits(icon == current ? .isSelected : [])
                }
            }.listRowBackground(Color.card).listRowSeparatorTint(.hairline)
        }
    }

    private func choose(_ icon: AppIcon) {
        guard icon != current, !busy else { return }
        busy = true
        Task {
            do { try await UIApplication.shared.setAlternateIconName(icon.alternate) } catch { store.toast = "图标没有换成，请重试。" }
            current = .current; busy = false
        }
    }
}
