import SwiftUI

/// 分类面板的搜索结果。没有同名分类时，键盘上点完成就去新建。
struct CategoryChoice {
    let matches: [String], exact: String?
    init(_ names: [String], query: String) {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        exact = names.first { $0.compare(text, options: .caseInsensitive) == .orderedSame }
        matches = text.isEmpty ? names : names.filter { $0.range(of: text, options: .caseInsensitive) != nil }
    }
}

/// 分类图标。没有对应图标的自定义分类显示首字，selected 时换成实色。
struct CategoryIcon: View {
    let name: String
    var selected = false
    /// 指定图标键，不指定时用账本里自选的。
    var chosen: String?
    @Environment(Store.self) private var store
    @ScaledMetric private var size: CGFloat
    init(_ name: String, size: CGFloat, selected: Bool = false, chosen: String? = nil) {
        self.name = name; self.selected = selected; self.chosen = chosen
        _size = ScaledMetric(wrappedValue: size, relativeTo: .body)
    }
    var body: some View {
        let group = CategoryGroup.of(name, chosen: chosen ?? store.icons[name]), colors = (group?.tone ?? .plain).colors
        Group {
            if let group { Image(systemName: group.symbol).font(.system(size: size * 0.42, weight: .medium)) }
            else { Text(name.prefix(1)).font(.system(size: size * 0.42, weight: .medium)) }
        }
        .foregroundStyle(selected ? colors.soft : colors.ink)
        .frame(width: size, height: size).background(selected ? colors.ink : colors.soft, in: .circle)
        .accessibilityHidden(true)
    }
}

/// 图标在上、名称在下的一格，编辑页和分类面板共用。
struct CategoryCell<Icon: View>: View {
    let title: String
    var on = false
    @ViewBuilder let icon: Icon
    var body: some View {
        VStack(spacing: 6) {
            icon
            Text(title).font(.footnote.weight(on ? .semibold : .regular)).foregroundStyle(Color.ink).lineLimit(1)
        }.frame(maxWidth: .infinity).contentShape(.rect)
    }
}

/// 选择分类，点一下就生效并收起。最后一格新建，长按换图标。常用的在前，一行五到六个。
struct CategoryPicker: View {
    /// 正在新建或换图标的分类。name 为空表示新建，icon 为空表示按名称自动配。
    private struct Shaping: Hashable { var name: String?; var text = ""; var icon: String? }

    let model: EditorModel
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var shaping: Shaping?
    @State private var busy = false
    @State private var error: String?
    @FocusState private var naming: Bool
    @ScaledMetric(relativeTo: .body) private var column = 60.0
    @ScaledMetric(relativeTo: .body) private var badge = 46.0

    var body: some View {
        VStack(spacing: 0) { if let shaping { form(shaping) } else { browse } }
            .background(Color.page).tint(.clay)
            .presentationDetents([.medium, .large]).presentationDragIndicator(.visible).interactiveDismissDisabled(busy)
    }

    private var browse: some View {
        let choice = CategoryChoice(model.categories, query: query)
        return VStack(spacing: 0) {
            HStack(spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass").foregroundStyle(Color.quiet).accessibilityHidden(true)
                    TextField("搜索分类", text: $query).submitLabel(.done).autocorrectionDisabled()
                        .onSubmit { if let name = choice.exact { choose(name) } else if !trim(query).isEmpty { shape(nil) } }
                    if !query.isEmpty { Button("清空", systemImage: "xmark.circle.fill") { query = "" }.labelStyle(.iconOnly).foregroundStyle(Color.quiet) }
                }
                .padding(.horizontal, 14).frame(minHeight: 44).background(Color.track, in: .capsule)
                Button("关闭", systemImage: "xmark") { dismiss() }.labelStyle(.iconOnly).font(.body.weight(.medium)).foregroundStyle(Color.ink)
                    .frame(width: 44, height: 44).background(Color.track, in: .circle).contentShape(.circle)
            }
            .buttonStyle(.plain).padding(.horizontal, 16).padding(.top, 20).padding(.bottom, 4)
            ScrollView {
                LazyVGrid(columns: columns(column), spacing: 12) {
                    ForEach(choice.matches, id: \.self) { name in
                        let on = name == trim(model.category)
                        Button { choose(name) } label: { CategoryCell(title: name, on: on) { CategoryIcon(name, size: 46, selected: on) } }
                            .contextMenu { Button("换图标", systemImage: "paintbrush") { shape(name) } }
                            .accessibilityAddTraits(on ? .isSelected : [])
                    }
                    Button { shape(nil) } label: { CategoryCell(title: "新建") { plus } }
                }.buttonStyle(.plain).padding(.horizontal, 14).padding(.vertical, 10)
                Text("长按分类可换图标").font(.caption).foregroundStyle(Color.quiet).padding(.bottom, 16)
            }.scrollDismissesKeyboard(.immediately)
        }
    }

    @ViewBuilder private func form(_ now: Shaping) -> some View {
        let group = CategoryGroup.of(trim(now.text), chosen: now.icon)
        HStack {
            Button("返回", systemImage: "chevron.left") { back() }.labelStyle(.iconOnly).font(.body.weight(.medium)).foregroundStyle(Color.ink)
                .frame(width: 44, height: 44).background(Color.track, in: .circle).contentShape(.circle).buttonStyle(.plain).disabled(busy)
            Spacer()
            Button { save(now) } label: { if busy { ProgressView() } else { Text("完成").fontWeight(.semibold) } }.buttonStyle(.glassProminent).disabled(busy)
        }
        .overlay { Text(now.name == nil ? "新建分类" : "换图标").font(.headline).accessibilityAddTraits(.isHeader) }
        .padding(.horizontal, 16).padding(.top, 20).padding(.bottom, 10)
        HStack(spacing: 12) {
            if trim(now.text).isEmpty, now.icon == nil { plus } else { CategoryIcon(trim(now.text), size: 46, chosen: now.icon ?? "auto") }
            if let name = now.name { Text(name).frame(maxWidth: .infinity, alignment: .leading) }
            else {
                TextField("分类名称", text: Binding { shaping?.text ?? "" } set: { shaping?.text = $0; error = nil })
                    .focused($naming).submitLabel(.done).onSubmit { if let shaping { save(shaping) } }.disabled(busy)
                    .padding(.horizontal, 14).frame(minHeight: 46).background(Color.card, in: .rect(cornerRadius: 12))
            }
        }.padding(.horizontal, 20)
        if let error { Text(error).font(.footnote).foregroundStyle(Color.danger).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20).padding(.top, 6) }
        ScrollView {
            LazyVGrid(columns: columns(badge + 6), spacing: 12) {
                ForEach(CategoryGroup.all) { item in
                    let on = item.key == group?.key
                    // 选中的再点一次就回到自动配。
                    Button { shaping?.icon = now.icon == item.key ? nil : item.key } label: { CategoryIcon("", size: 46, selected: on, chosen: item.key).frame(maxWidth: .infinity).contentShape(.rect) }
                        .accessibilityLabel(item.words[0]).accessibilityAddTraits(on ? .isSelected : [])
                }
            }.buttonStyle(.plain).disabled(busy).padding(.horizontal, 14).padding(.vertical, 14)
            if let name = now.name, store.icons[name] != nil {
                let unused = model.unusedCategories.contains(name)
                Button(unused ? "删除这个分类" : "恢复默认图标") { save(now, reset: true) }.foregroundStyle(unused ? Color.danger : .quiet).disabled(busy).padding(.bottom, 16)
            }
        }.scrollDismissesKeyboard(.immediately)
    }

    private var plus: some View {
        Image(systemName: "plus").font(.system(size: badge * 0.42, weight: .medium)).foregroundStyle(Color.clayText)
            .frame(width: badge, height: badge).background(Color.track, in: .circle).accessibilityHidden(true)
    }
    private func columns(_ width: CGFloat) -> [GridItem] { [GridItem(.adaptive(minimum: width), spacing: 4, alignment: .top)] }
    private func trim(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    private func choose(_ name: String) { model.category = name; dismiss() }
    private func shape(_ name: String?) {
        let chosen = name.flatMap { store.icons[$0] }.flatMap { key in CategoryGroup.all.first { $0.key == key }?.key }
        error = nil
        shaping = Shaping(name: name, text: name ?? trim(query), icon: chosen)
        if name == nil, trim(query).isEmpty { naming = true }
    }
    private func back() { shaping = nil; error = nil }
    private func save(_ now: Shaping, reset: Bool = false) {
        let name = now.name ?? trim(now.text)
        error = name.isEmpty ? "请填写分类名称" : name.unicodeScalars.count > 32 ? "分类最多 32 个字"
            : now.name == nil && CategoryChoice(model.categories, query: name).exact != nil ? "已有同名分类" : nil
        guard !busy, error == nil else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                // auto 表示保留这个分类，图标仍按名称自动配。
                try await model.saveCategory(name, icon: reset ? "" : now.icon ?? "auto")
                if now.name == nil { choose(name) } else { back() }
            } catch let failure as APIError {
                // 旧版服务端不能存图标，分类名仍可照常使用。
                let old = failure.status == 404 || failure.status == 405
                if old, now.name == nil { model.notify("当前服务器版本较旧，图标没有保存"); choose(name) }
                else { error = old ? "当前服务器版本较旧，还不能换图标" : failure.message }
            } catch {}
        }
    }
}
