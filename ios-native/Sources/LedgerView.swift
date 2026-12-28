import SwiftUI

struct LedgerView: View {
    @Environment(Store.self) private var store
    @State private var removing: Entry?
    @State private var channels = ChannelFilter.shared
    @State private var searching = false
    /// 只在点了搜索时弹键盘，切换标签回来不弹。
    @State private var wantsFocus = false
    @FocusState private var focused: Bool

    private var narrowed: Bool { store.filter.active || channels.pick != nil }
    private var filtering: Bool { narrowed || !store.filter.query.isEmpty }
    private var showsSearch: Bool { searching || !store.filter.query.isEmpty }

    var body: some View {
        let f = store.filter
        let month = store.month
        let pick = channels.pick
        let matched = store.entries.filter { f.covers($0, month: month) && (pick?.covers($0) ?? true) }
        let pending = matched.filter { $0.fields.pending }
        let list = (f.pending ? pending : matched).newestFirst
        let groups = Dictionary(grouping: list, by: \.day)
        NavigationStack {
            List {
                Section {
                    if let stale = store.stale { StaleBanner(text: stale) }
                    if showsSearch { searchField }
                    if narrowed { chips }
                    if list.isEmpty { empty.frame(maxWidth: .infinity).padding(.top, 32) } else { totals(Summary(list), pending: f.pending ? 0 : pending.count) }
                }
                .listRowBackground(Color.clear).listRowSeparator(.hidden).listSectionSeparator(.hidden)
                .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 4, trailing: 20))
                ForEach(groups.keys.sorted(by: >), id: \.self) { day in
                    let items = groups[day]!
                    Section {
                        ForEach(items) { entry in
                            Button { store.edit(entry) } label: {
                                ChannelRow(entry: entry).alignmentGuide(.listRowSeparatorLeading) { _ in 44 }
                            }
                            .swipeActions { Button("删除", systemImage: "trash") { removing = entry }.tint(.red) }
                            .listRowSeparator(entry.id == items.first?.id ? .hidden : .visible, edges: .top)
                            .listRowSeparator(entry.id == items.last?.id ? .hidden : .visible, edges: .bottom)
                        }
                        .listRowBackground(Color.clear).listRowSeparatorTint(.hairline)
                        .listRowInsets(EdgeInsets(top: 11, leading: 20, bottom: 11, trailing: 20))
                    } header: {
                        header(day, Summary(items), year: f.scope == .all).listRowInsets(EdgeInsets(top: 12, leading: 20, bottom: 4, trailing: 20))
                    }
                    .listSectionSeparator(.hidden)
                }
            }
            .listStyle(.grouped)
            .listSectionSpacing(.compact)
            .ledgerList()
            .scrollDismissesKeyboard(.immediately)
            .refreshable { await store.refresh() }
            .navigationTitle(f.title(month)).navigationSubtitle(store.book.name)
            .toolbar {
                if f.scope != .all { MonthToolbar(steps: false) }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button("搜索", systemImage: "magnifyingglass", action: toggleSearch)
                    menu(pending: pending.count)
                }
            }
            .confirmationDialog("删除这笔流水？", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible, presenting: removing) { entry in
                Button("删除", role: .destructive) { Task { await store.delete(entry) } }
            } message: { Text("\($0.merchant) \($0.fields.signed)，删除后无法恢复。") }
        }
        // 从导入页等处回来时看到的是完整明细。
        .onDisappear { if store.page != .ledger { channels.pick = nil } }
    }

    // MARK: 搜索

    private func toggleSearch() {
        if showsSearch { closeSearch() } else { wantsFocus = true; withAnimation(.snappy) { searching = true } }
    }
    private func closeSearch() {
        focused = false
        withAnimation(.snappy) { searching = false; store.filter.query = "" }
    }
    private var searchField: some View {
        @Bindable var store = store
        return HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Color.quiet).accessibilityHidden(true)
            TextField("商家、分类、备注或金额", text: $store.filter.query)
                .focused($focused).submitLabel(.search).autocorrectionDisabled().textInputAutocapitalization(.never)
                .frame(minHeight: 44)
            Button(action: closeSearch) {
                Image(systemName: "xmark").font(.footnote.weight(.semibold)).foregroundStyle(Color.quiet).frame(width: 44, height: 44).contentShape(.rect)
            }.buttonStyle(.plain).accessibilityLabel("关闭搜索")
        }
        .padding(.leading, 14).background(Color.track, in: .capsule)
        .onAppear { if wantsFocus { wantsFocus = false; focused = true } }
    }

    // MARK: 合计

    private func totals(_ sum: Summary, pending: Int) -> some View {
        HStack(spacing: 12) {
            // 一行放不下长金额时改为竖排。
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 14) { figures(sum) }
                VStack(alignment: .leading, spacing: 3) { figures(sum) }
            }.monospacedDigit().lineLimit(1).minimumScaleFactor(0.7)
            Spacer(minLength: 0)
            if pending > 0 {
                Button { withAnimation(.snappy) { store.filter.pending = true } } label: {
                    Text("待核 \(pending)").fontWeight(.medium).foregroundStyle(Color.warnInk).frame(minWidth: 44, minHeight: 44, alignment: .trailing).contentShape(.rect)
                }.buttonStyle(.plain).fixedSize().accessibilityLabel("只看待核对，\(pending) 笔")
            }
        }.font(.footnote).foregroundStyle(Color.quiet)
    }
    @ViewBuilder private func figures(_ sum: Summary) -> some View {
        Text("\(sum.count) 笔")
        Text("净支出 \(Money.full(sum.net))")
        if sum.income != 0 { Text("收入 \(Money.full(sum.income))") }
    }
    private func header(_ day: String, _ sum: Summary, year: Bool) -> some View {
        HStack {
            Text(Day.name(day, year: year)).fontWeight(.medium).foregroundStyle(Color.ink)
            Spacer(minLength: 12)
            Text(sum.expense + sum.refund > 0 ? "净支出 \(Money.full(sum.net))" : sum.income != 0 ? "收入 \(Money.full(sum.income))" : "")
                .foregroundStyle(Color.quiet).monospacedDigit()
        }.font(.footnote).lineLimit(1).minimumScaleFactor(0.7)
    }

    // MARK: 筛选

    private func menu(pending count: Int) -> some View {
        @Bindable var store = store
        let options = ChannelPick.available(store.entries)
        return Menu {
            Picker("范围", selection: Binding(get: { store.filter.scope }, set: { store.filter.scope = $0; store.filter.day = nil })) {
                Text("当月").tag(LedgerScope.month); Text("全年").tag(LedgerScope.year); Text("全部月份").tag(LedgerScope.all)
            }.pickerStyle(.inline)
            Toggle("待核对 \(count) 笔", isOn: $store.filter.pending)
            Picker("类型", selection: $store.filter.kind) {
                Text("所有类型").tag(Kind?.none)
                ForEach(Kind.allCases.filter { store.book.id != 0 || $0 != .salesReturn }) { Text($0.name).tag(Kind?.some($0)) }
            }.pickerStyle(.menu)
            Picker("分类", selection: $store.filter.category) {
                Text("所有分类").tag(String?.none)
                ForEach(Set(store.entries.map(\.category)).sorted(), id: \.self) { Text($0).tag(String?.some($0)) }
            }.pickerStyle(.menu)
            // 账本里认出过渠道才显示。
            if !options.isEmpty || channels.pick != nil {
                Picker("支付渠道", selection: $channels.pick) {
                    Text("所有渠道").tag(ChannelPick?.none)
                    ForEach(options) { Text($0.name).tag(ChannelPick?.some($0)) }
                }.pickerStyle(.menu)
            }
            if narrowed { Button("清除筛选", systemImage: "xmark", action: clearFilters) }
        } label: { Label("筛选", systemImage: narrowed ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease") }
    }
    /// 保留搜索词，只清筛选。
    private func clearFilters() {
        withAnimation(.snappy) { store.filter = LedgerFilter(query: store.filter.query); channels.pick = nil }
    }

    /// 只列出已经生效的条件，点一下取消。
    private var chips: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                if store.filter.pending { chip("待核对") { store.filter.pending = false } }
                if store.filter.scope != .month { chip(store.filter.title(store.month)) { store.filter.scope = .month } }
                if let day = store.filter.day { chip(Day.name(day)) { store.filter.day = nil } }
                if let kind = store.filter.kind { chip(kind.name) { store.filter.kind = nil } }
                if let category = store.filter.category { chip(category) { store.filter.category = nil } }
                if let pick = channels.pick { chip(pick.name) { channels.pick = nil } }
            }
        }.scrollIndicators(.hidden)
    }
    private func chip(_ text: String, clear: @escaping () -> Void) -> some View {
        Button { withAnimation(.snappy, clear) } label: {
            HStack(spacing: 6) { Text(text).lineLimit(1); Image(systemName: "xmark").font(.caption2.weight(.semibold)).foregroundStyle(Color.quiet) }
                .font(.footnote.weight(.medium)).padding(.horizontal, 12).frame(minHeight: 32)
                .background(Color.track, in: .capsule).foregroundStyle(Color.ink)
                .frame(minHeight: 44).contentShape(.rect)
        }.buttonStyle(.plain).accessibilityLabel("取消筛选：\(text)")
    }

    @ViewBuilder private var empty: some View {
        if filtering {
            ContentUnavailableView {
                Label("没有符合条件的流水", systemImage: "magnifyingglass")
            } description: { if store.filter.scope != .all { Text("只查了\(store.filter.title(store.month))。") } } actions: {
                if store.filter.scope != .all { Button("查全部月份") { store.filter.scope = .all; store.filter.day = nil }.buttonStyle(.glassProminent) }
                Button("清除条件") { store.filter = LedgerFilter(); channels.pick = nil; searching = false }.buttonStyle(.borderless)
            }
        } else { EmptyMonth(title: "这个月没有流水", text: "记一笔，或在设置里导入账单。") }
    }
}
