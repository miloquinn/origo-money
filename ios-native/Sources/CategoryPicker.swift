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

/// 选分类，点一下就选好并收起。面板高度固定，键盘只盖住列表末尾。管理和新建在面板里往下一层走。
struct CategoryPicker: View {
    private enum Route: Hashable {
        case manage, shape(name: String?, text: String)
        var shaping: Bool { if case .shape = self { true } else { false } }
    }

    let model: EditorModel
    /// 收起后才写回编辑页，两边的动画不重叠。
    @Binding var picked: String?
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var path: [Route] = []
    /// 搜索词，没在搜索时为空。
    @State private var query: String?
    @FocusState private var searching: Bool
    @ScaledMetric(relativeTo: .body) private var column = 60.0

    var body: some View {
        NavigationStack(path: $path) {
            browse.background(Color.page).navigationTitle("选分类").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("关闭", systemImage: "xmark") { dismiss() } }
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Button("搜索分类", systemImage: "magnifyingglass") { if query == nil { query = ""; searching = true } else { query = nil } }
                        Button("管理") { push(.manage) }
                    }
                }
                .navigationDestination(for: Route.self) { route in
                    switch route {
                    case .manage: CategoryManager(model: model, create: { push(.shape(name: nil, text: "")) }) { push(.shape(name: $0, text: $0)) }
                    case let .shape(name, text): CategoryShaper(model: model, name: name, text: text, icon: name.flatMap { store.icons[$0] }, choose: choose) { if path.last == route { path.removeLast() } }
                    }
                }
        }
        .tint(.clay).presentationDetents([.large]).presentationDragIndicator(.visible)
    }

    private var browse: some View {
        let current = picked ?? model.category.trimmingCharacters(in: .whitespacesAndNewlines), names = model.categories
        return ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if let query, !query.trimmingCharacters(in: .whitespaces).isEmpty {
                    let choice = CategoryChoice(names, query: query)
                    if !choice.matches.isEmpty { grid(choice.matches, current) }
                    if choice.exact == nil { Button("新建“\(query)”") { create(query) }.buttonStyle(.bordered).buttonBorderShape(.capsule).tint(.clayText).frame(maxWidth: .infinity) }
                } else {
                    let sections = CategorySection.group(names, icons: store.icons)
                    ForEach(sections, id: \.title) { section in
                        VStack(alignment: .leading, spacing: 10) {
                            // 只有一组时标题没有意义。
                            if sections.count > 1 { Text(section.title).font(.footnote).foregroundStyle(Color.quiet).padding(.leading, 8).accessibilityAddTraits(.isHeader) }
                            grid(section.names, current)
                        }
                    }
                }
            }.padding(.horizontal, 12).padding(.vertical, 12)
        }
        .scrollDismissesKeyboard(.immediately)
        .safeAreaInset(edge: .top, spacing: 0) { if query != nil { field } }
    }

    private var field: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Color.quiet).accessibilityHidden(true)
            TextField("搜索分类", text: Binding { query ?? "" } set: { if query != nil { query = $0 } }).focused($searching).submitLabel(.done).autocorrectionDisabled()
                .onSubmit {
                    let text = query ?? ""
                    if let name = CategoryChoice(model.categories, query: text).exact { choose(name) } else if !text.trimmingCharacters(in: .whitespaces).isEmpty { create(text) }
                }
            Button("关闭搜索", systemImage: "xmark.circle.fill") { query = nil }.labelStyle(.iconOnly).foregroundStyle(Color.quiet).buttonStyle(.plain)
        }
        .padding(.horizontal, 14).frame(minHeight: 46).background(Color.track, in: .capsule)
        .padding(.horizontal, 16).padding(.vertical, 8).background(Color.page)
    }

    private func grid(_ names: [String], _ current: String) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: column), spacing: 4, alignment: .top)], spacing: 14) {
            ForEach(names, id: \.self) { name in
                let on = name == current
                Button { choose(name) } label: { CategoryCell(title: name, on: on) { CategoryIcon(name, size: 48, selected: on) } }
                    .accessibilityAddTraits(on ? .isSelected : [])
            }
        }.buttonStyle(.plain)
    }

    /// 连点时只进一层。
    private func push(_ route: Route) { if path.last != route, !(path.last.map(\.shaping) ?? false) { path.append(route) } }
    private func create(_ text: String) { push(.shape(name: nil, text: text.trimmingCharacters(in: .whitespacesAndNewlines))) }
    private func choose(_ name: String) { guard picked == nil else { return }; picked = name; dismiss() }
}

/// 管理分类：新建、换图标、删除。
private struct CategoryManager: View {
    let model: EditorModel, create: () -> Void, open: (String) -> Void
    var body: some View {
        List {
            Section {
                Button(action: create) { Label("新建分类", systemImage: "plus").fontWeight(.semibold).foregroundStyle(Color.clayText).frame(maxWidth: .infinity) }
            }.listRowBackground(CategoryTone.clay.colors.soft)
            Section {
                ForEach(model.allCategories, id: \.name) { row in
                    Button { open(row.name) } label: {
                        HStack(spacing: 14) {
                            CategoryIcon(row.name, size: 40)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(row.name).foregroundStyle(Color.ink)
                                Text(row.count > 0 ? "用过 \(row.count) 次" : "还没用过").font(.footnote).foregroundStyle(Color.quiet)
                            }
                            Spacer()
                            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(Color.quiet).accessibilityHidden(true)
                        }.contentShape(.rect)
                    }.accessibilityHint("换图标")
                }
            } footer: { Text("点一行可换图标。自己新建、还没用过的可以删除。") }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
        }
        .ledgerList().listSectionSpacing(16).contentMargins(.top, 8, for: .scrollContent).navigationTitle("管理分类").navigationBarTitleDisplayMode(.inline)
    }
}

/// 新建分类或换图标。name 为空表示新建，icon 为空表示按名称自动配。
private struct CategoryShaper: View {
    let model: EditorModel, name: String?, initial: String?
    @State private var text: String
    @State private var icon: String?
    let choose: (String) -> Void, back: () -> Void
    @Environment(Store.self) private var store
    @State private var busy = false
    @State private var error: String?
    @FocusState private var naming: Bool
    @ScaledMetric(relativeTo: .body) private var badge = 48.0

    init(model: EditorModel, name: String?, text: String, icon: String?, choose: @escaping (String) -> Void, back: @escaping () -> Void) {
        self.model = model; self.name = name; self.choose = choose; self.back = back
        initial = CategoryGroup.all.contains { $0.key == icon } ? icon : nil
        _text = State(initialValue: text); _icon = State(initialValue: initial)
    }

    var body: some View {
        let group = CategoryGroup.of(title, chosen: icon)
        ScrollView {
            HStack(spacing: 12) {
                if title.isEmpty, icon == nil {
                    Image(systemName: "plus").font(.system(size: badge * 0.42, weight: .medium)).foregroundStyle(Color.clayText)
                        .frame(width: badge, height: badge).background(Color.track, in: .circle).accessibilityHidden(true)
                } else { CategoryIcon(title, size: 48, chosen: icon ?? "auto") }
                if let name { Text(name).font(.body.weight(.medium)).frame(maxWidth: .infinity, alignment: .leading) }
                else {
                    TextField("分类名称", text: $text).focused($naming).submitLabel(.done).onSubmit { save() }.disabled(busy)
                        .onChange(of: text) { error = nil }
                        .padding(.horizontal, 14).frame(minHeight: 46).background(Color.card, in: .rect(cornerRadius: 14))
                }
            }.padding(.horizontal, 20).padding(.top, 12)
            if let error { Text(error).font(.footnote).foregroundStyle(Color.danger).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20) }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: badge + 8), spacing: 4)], spacing: 14) {
                ForEach(CategoryGroup.all) { item in
                    let on = item.key == group?.key
                    // 选中的再点一次就回到自动配。
                    Button { icon = icon == item.key ? nil : item.key } label: { CategoryIcon("", size: 48, selected: on, chosen: item.key).frame(maxWidth: .infinity).contentShape(.rect) }
                        .accessibilityLabel(item.words[0]).accessibilityAddTraits(on ? .isSelected : [])
                }
            }.buttonStyle(.plain).disabled(busy).padding(.horizontal, 14).padding(.vertical, 14)
            if let name, store.icons[name] != nil {
                let unused = model.unusedCategories.contains(name)
                Button(unused ? "删除这个分类" : "恢复默认图标") { save(reset: true) }.foregroundStyle(unused ? Color.danger : .quiet).disabled(busy).padding(.bottom, 16)
            }
        }
        .scrollDismissesKeyboard(.immediately).background(Color.page)
        .navigationTitle(name == nil ? "新建分类" : "换图标").navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(busy).interactiveDismissDisabled(busy)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button { save() } label: { if busy { ProgressView() } else { Label("完成", systemImage: "checkmark") } }.buttonStyle(.glassProminent).disabled(busy)
            }
        }
        .onAppear { if name == nil, title.isEmpty { naming = true } }
    }

    private var title: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    private func save(reset: Bool = false) {
        let target = name ?? title
        error = target.isEmpty ? "请填写分类名称" : target.unicodeScalars.count > 32 ? "分类最多 32 个字"
            : name == nil && CategoryChoice(model.categories, query: target).exact != nil ? "已有同名分类" : nil
        guard !busy, error == nil else { return }
        // 别的类型里已经有这个分类，直接拿来用，不动它的图标。
        if name == nil, let same = CategoryChoice(model.allCategories.map(\.name), query: target).exact { return choose(same) }
        if name != nil, !reset, icon == initial { return back() }
        let remove = reset && model.unusedCategories.contains(target)
        busy = true
        Task {
            defer { busy = false }
            do {
                // auto 表示保留这个分类，图标仍按名称自动配。
                try await model.saveCategory(target, icon: reset ? "" : icon ?? "auto")
                if name == nil { choose(target) } else {
                    if remove { model.forget(target) }
                    back()
                }
            } catch let failure as APIError {
                // 旧版服务端不能存图标，分类名仍可照常使用。
                let old = failure.status == 404 || failure.status == 405
                if old, name == nil { model.notify("当前服务器版本较旧，图标没有保存"); choose(target) }
                else { error = old ? "当前服务器版本较旧，还不能换图标" : failure.message }
            } catch {}
        }
    }
}
