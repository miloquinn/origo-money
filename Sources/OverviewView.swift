import Charts
import SwiftUI

struct OverviewView: View {
    @Environment(Store.self) private var store
    @Environment(\.horizontalSizeClass) private var width

    var body: some View {
        let list = store.monthEntries
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    BookSwitch().padding(.bottom, -8)
                    if let stale = store.stale { StaleBanner(text: stale) }
                    if store.needsSetup { SetupBanner() }
                    if store.entries.isEmpty {
                        EmptyMonth(title: "还没有流水", text: "记下第一笔，或在设置里导入账单。")
                    } else if width == .regular {
                        HStack(alignment: .top, spacing: 40) {
                            VStack(alignment: .leading, spacing: 20) { summary(list) }.frame(maxWidth: .infinity)
                            recent(list).frame(maxWidth: .infinity)
                        }
                    } else {
                        summary(list)
                        recent(list)
                    }
                }
                .padding(.horizontal, 20).padding(.bottom, 24)
                .frame(maxWidth: 1080).frame(maxWidth: .infinity)
            }
            .background(Color.page)
            .refreshable { await store.refresh() }
            .navigationTitle(Day.monthName(store.month))
            .toolbar { MonthToolbar() }
        }
    }

    @ViewBuilder private func summary(_ list: [Entry]) -> some View {
        HeroView(list: list, title: "净支出", note: store.entries.comparison(store.month) ?? "共 \(list.count) 笔")
        ReceivableStrip()
        VStack(spacing: 0) {
            YearCard()
            Divider().overlay(Color.hairline).padding(.leading, 16)
            NavigationLink { StatsView(month: store.month) } label: { EntranceRow(title: "统计", value: "趋势与结构") }.buttonStyle(.plain)
        }
        .background(Color.card, in: .rect(cornerRadius: 20, style: .continuous))
    }

    @ViewBuilder private func recent(_ list: [Entry]) -> some View {
        if list.isEmpty {
            EmptyMonth(title: "这个月没有流水", text: "补记后会按发生时间归入。")
        } else {
            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Text("最近流水").font(.headline)
                    Spacer()
                    Button { store.drill(LedgerFilter()) } label: {
                        Text("全部").font(.subheadline).foregroundStyle(Color.clayText).frame(minWidth: 44, minHeight: 44, alignment: .trailing).contentShape(.rect)
                    }.buttonStyle(.plain).accessibilityLabel("查看全部流水")
                }
                EntryLines(entries: Array(list.newestFirst.prefix(5)))
            }
        }
    }
}

/// 进入二级页面的一行。
struct EntranceRow: View {
    let title: String, value: String
    var body: some View {
        HStack(spacing: 10) {
            Text(title).font(.body.weight(.medium)).foregroundStyle(Color.ink).layoutPriority(1)
            Spacer(minLength: 0)
            Text(value).font(.subheadline).monospacedDigit().foregroundStyle(Color.quiet).minimumScaleFactor(0.7)
            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(Color.quiet)
        }
        .lineLimit(1).padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 54).contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

/// 平铺的几笔流水，点开编辑。
struct EntryLines: View {
    let entries: [Entry]
    @Environment(Store.self) private var store
    var body: some View {
        VStack(spacing: 0) {
            ForEach(entries) { entry in
                if entry.id != entries.first?.id { Divider().overlay(Color.hairline).padding(.leading, 44) }
                Button { store.edit(entry) } label: { ChannelRow(entry: entry, showsDay: true).padding(.vertical, 11) }.buttonStyle(.plain)
            }
        }
    }
}

/// 净支出怎么来的，以及不计收支的部分。
struct BreakdownView: View {
    let list: [Entry]
    var body: some View {
        let sum = Summary(list)
        VStack(alignment: .leading, spacing: 0) {
            Text("收支构成").font(.headline).padding(.bottom, 6)
            line("支出", sum.expense)
            Divider().overlay(Color.hairline)
            line("退款", sum.refund)
            if sum.transfer > 0 {
                Divider().overlay(Color.hairline)
                line("转账（不计收支）", sum.transfer)
            }
            if list.contains(where: { $0.kind == .salesReturn }) {
                Text("收入已减去销退").font(.footnote).foregroundStyle(Color.quiet).padding(.top, 6)
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
    private func line(_ label: String, _ cents: Int) -> some View {
        HStack {
            Text(label).foregroundStyle(Color.quiet)
            Spacer(minLength: 12)
            Text(Money.full(cents)).fontWeight(.medium).monospacedDigit().minimumScaleFactor(0.7).layoutPriority(1)
        }.lineLimit(1).frame(minHeight: 44).accessibilityElement(children: .combine)
    }
}

/// 总览顶部的当前账本，点开切换。
private struct BookSwitch: View {
    @Environment(Store.self) private var store
    @State private var choosing = false
    var body: some View {
        Button { if let lock = store.bookLock { store.toast = lock } else { choosing = true } } label: {
            HStack(spacing: 6) {
                Text(store.book.name).font(.subheadline.weight(.medium)).foregroundStyle(Color.ink).lineLimit(1)
                Image(systemName: "chevron.down").font(.caption2.weight(.semibold)).foregroundStyle(Color.quiet)
                if store.book.kind == .company { BookTag(kind: .company).padding(.leading, 4) }
            }
            .frame(minHeight: 44).contentShape(.rect)
        }
        .buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityLabel("当前账本：\(store.book.name)").accessibilityAddTraits(.isButton).accessibilityHint("切换账本")
        .sheet(isPresented: $choosing) { BookSheet() }
    }
}

private struct BookTag: View {
    let kind: Book.Kind
    var body: some View {
        Text(kind == .company ? "公司" : "个人").font(.footnote.weight(.medium)).foregroundStyle(Color.quiet)
            .padding(.horizontal, 10).padding(.vertical, 4).background(Color.track, in: .capsule).fixedSize()
    }
}

private extension Book {
    static func nameError(_ name: String) -> String? { name.isEmpty ? "请填写账本名称" : name.unicodeScalars.count > 32 ? "最多 32 个字" : nil }
}

/// 给一个账本改名。改的是账本，不是昵称。
private struct BookRenameForm: View {
    let book: Book
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var tried = false
    @State private var job = Submission()
    @FocusState private var focus: AccountField?

    private var trimmed: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        let now = store.latest(book)
        AccountForm(title: "重命名账本", action: "保存", note: "1 到 32 个字。只改这个账本的名称，流水和你的昵称不变。", job: job, submit: submit) {
            VStack(alignment: .leading, spacing: 3) {
                Text(now.kind == .company ? "公司账本，当前名称" : "个人账本，当前名称").font(.footnote).foregroundStyle(Color.quiet)
                Text(verbatim: now.name).fixedSize(horizontal: false, vertical: true)
            }.padding(.vertical, 2).accessibilityElement(children: .combine)
            AccountInput(title: "新的账本名称", text: $name, field: .name, focus: $focus, error: tried ? Book.nameError(trimmed) : nil, submit: submit)
        }
        .onAppear { if name.isEmpty { name = now.name } }
        .interactiveDismissDisabled(job.busy)
    }
    private func submit() {
        tried = true
        let name = trimmed, target = store.latest(book)
        guard Book.nameError(name) == nil else { return }
        guard name != target.name else { return dismiss() }
        focus = nil
        job.perform(store) {
            do { try await store.renameBook(target, to: name) } catch let e as APIError where e.status == 409 || !e.rejected {
                // 名字已在别处改过，或没收到结果：先核对列表，已经是新名字就算完成。
                try? await store.loadBooks()
                guard store.latest(book).name == name else { throw e }
            }
            AccessibilityNotification.Announcement("账本已改名为\(name)").post()
            dismiss()
        }
    }
}

/// 选择、新建或重命名账本。目标账本的流水取到后才切换，失败仍留在原账本。
private struct BookSheet: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var loading = false
    @State private var opening: Int?
    @State private var making = false
    @State private var creating = false
    @State private var renaming: Book?
    @State private var name = ""
    @State private var tried = false
    @State private var error: String?
    @FocusState private var focused: Bool

    private var busy: Bool { opening != nil || making }
    private var trimmed: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var nameError: String? { Book.nameError(trimmed) }

    var body: some View {
        NavigationStack {
            Form {
                if let error {
                    Section { Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger) }.listRowBackground(Color.card)
                }
                Section {
                    ForEach(store.books) { row($0) }
                    if loading { HStack(spacing: 12) { ProgressView(); Text("正在读取账本列表").foregroundStyle(Color.quiet) } }
                } footer: {
                    if !store.books.isEmpty { Text("长按账本可重命名") }
                }
                .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
                Section {
                    if creating {
                        TextField("公司账本名称", text: $name).focused($focused).submitLabel(.done).onSubmit(create)
                        if tried, let nameError { Text(nameError).font(.footnote).foregroundStyle(Color.danger) }
                        Button(action: create) {
                            HStack { Text("新建并打开").fontWeight(.semibold); if making { Spacer(); ProgressView() } }
                        }
                    } else {
                        Button("新建公司账本", systemImage: "plus") { creating = true; focused = true }
                    }
                } footer: { if creating { Text("1 到 32 个字，例如公司简称。") } }
                    .listRowBackground(Color.card).listRowSeparatorTint(.hairline)
            }
            .ledgerList().disabled(busy).scrollDismissesKeyboard(.interactively)
            .navigationTitle("选择账本").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭", systemImage: "xmark") { dismiss() }.disabled(busy) } }
            .navigationDestination(item: $renaming) { BookRenameForm(book: $0) }
        }
        .tint(.clay).presentationDetents([.medium, .large]).interactiveDismissDisabled(busy)
        .task { await load() }
        .onDisappear { store.cancelSwitch() }
    }

    private func row(_ book: Book) -> some View {
        let on = book.id == store.book.id
        return Button { pick(book) } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(book.name)
                        .font(.body.weight(on ? .semibold : .regular))
                        .foregroundStyle(Color.ink)
                        .multilineTextAlignment(.leading)
                    Text(book.kind == .company ? "公司账本" : "个人账本")
                        .font(.footnote)
                        .foregroundStyle(Color.quiet)
                }
                Spacer(minLength: 8)
                if opening == book.id {
                    ProgressView()
                } else if on {
                    Image(systemName: "checkmark")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(Color.clayText)
                }
            }
            .padding(.vertical, 2)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(.rect)
        }
        .contextMenu {
            Button("重命名", systemImage: "pencil") {
                focused = false
                error = nil
                renaming = book
            }
        }
        .accessibilityAddTraits(on ? .isSelected : [])
        .accessibilityAction(named: "重命名") {
            focused = false
            error = nil
            renaming = book
        }
    }

    private func load(notice: String? = nil) async {
        loading = true; error = notice
        defer { loading = false }
        do { try await store.loadBooks() } catch let e as APIError {
            error = (notice ?? "") + "账本列表没有读出来，请关闭后重试。" + e.message
        } catch {}
    }
    private func pick(_ book: Book) {
        guard !busy else { return }
        guard book.id != store.book.id else { return dismiss() }
        Task { await enter(book) }
    }
    private func enter(_ book: Book) async {
        opening = book.id; error = nil
        defer { opening = nil }
        do {
            try await store.open(book)
            store.toast = "已切换到\(book.name)"
            dismiss()
        } catch let e as APIError {
            error = "没有打开“\(book.name)”，仍在“\(store.book.name)”。" + e.message
        } catch {}
    }
    private func create() {
        tried = true
        guard !busy, nameError == nil else { return }
        focused = false; making = true; error = nil
        let name = trimmed
        Task {
            defer { making = false }
            do {
                let book = try await store.createBook(name: name)
                creating = false; self.name = ""; tried = false
                await enter(book)
            } catch let e as APIError {
                if e.rejected { error = e.message; return }
                // 没收到结果时服务端可能已经建好，先核对列表，避免重复新建。
                creating = false
                await load(notice: "没有收到新建结果，账本可能已经建好，请先核对列表。")
            } catch {}
        }
    }
}

struct StaleBanner: View {
    let text: String
    @Environment(Store.self) private var store
    var body: some View {
        HStack {
            Label(text, systemImage: "exclamationmark.circle").font(.subheadline)
            Spacer(minLength: 8)
            Button("重试") { Task { await store.refresh() } }.fontWeight(.semibold)
        }
        .foregroundStyle(Color.warnInk).padding(14)
        .background(Color.warnSoft, in: .rect(cornerRadius: 16, style: .continuous))
    }
}

struct EmptyMonth: View {
    let title: String, text: String
    @Environment(Store.self) private var store
    var body: some View {
        ContentUnavailableView {
            Label(title, systemImage: "book.closed")
        } description: { Text(text) } actions: {
            Button("记一笔") { store.compose() }.buttonStyle(.glassProminent)
        }.padding(.vertical, 24)
    }
}

struct MonthToolbar: ToolbarContent {
    /// 按年查看时逐月翻动看不出变化，只留月份选择。
    var steps = true
    @Environment(Store.self) private var store
    @State private var picking = false
    var body: some ToolbarContent {
        ToolbarItemGroup(placement: .topBarTrailing) {
            if steps { Button("上个月", systemImage: "chevron.left") { store.show(month: Day.shift(store.month, -1)) } }
            Button("选择月份", systemImage: "calendar") { picking = true }
                .popover(isPresented: $picking) { MonthPicker(current: store.month) { store.show(month: $0) }.presentationCompactAdaptation(.popover) }
            if steps {
                Button("下个月", systemImage: "chevron.right") { store.show(month: Day.shift(store.month, 1)) }
                    .disabled(store.month >= store.lastMonth)
            }
        }
    }
}

struct MonthPicker: View {
    /// 当前选中的月份，和选定后的去向。
    let current: String
    let pick: (String) -> Void
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var year = 0
    var body: some View {
        let groups = Dictionary(grouping: store.entries, by: \.month)
        VStack(spacing: 14) {
            HStack {
                Button("上一年", systemImage: "chevron.left") { year -= 1 }
                Spacer()
                Text(verbatim: "\(year)年").font(.headline)
                Spacer()
                Button("下一年", systemImage: "chevron.right") { year += 1 }.disabled(year >= Int(store.lastMonth.prefix(4))!)
            }.labelStyle(.iconOnly).frame(minHeight: 44)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 3), spacing: 6) {
                ForEach(1...12, id: \.self) { n in
                    let key = String(format: "%04d-%02d", year, n), on = key == current
                    Button { pick(key); dismiss() } label: {
                        VStack(spacing: 2) {
                            Text("\(n)月").fontWeight(.semibold)
                            Text(groups[key].map { Money.short(Summary($0).net) } ?? "无流水").font(.caption).opacity(0.75)
                        }
                        .frame(maxWidth: .infinity, minHeight: 56)
                        .foregroundStyle(on ? Color.page : .ink)
                        .background(on ? Color.ink : .clear, in: .rect(cornerRadius: 14, style: .continuous))
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain).disabled(key > store.lastMonth).opacity(key > store.lastMonth ? 0.35 : 1)
                }
            }
            Button("回到本月") { pick(Day.thisMonth); dismiss() }.frame(minHeight: 44)
        }
        .padding(16).frame(width: 310)
        .onAppear { year = Int(current.prefix(4))! }
    }
}

struct HeroView: View {
    let list: [Entry]
    let title: String, note: String
    @ScaledMetric(relativeTo: .largeTitle) private var size = 58
    init(list: [Entry], title: String, note: String) { self.list = list; self.title = title; self.note = note }
    var body: some View {
        let sum = Summary(list), text = Money.full(sum.net)
        VStack(alignment: .leading, spacing: 22) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline).foregroundStyle(Color.quiet)
                Text("\(Text(text.dropLast(3)))\(Text(text.suffix(3)).font(.system(size: size * 0.5, weight: .medium, design: .serif)).foregroundStyle(Color.quiet))")
                    .font(.system(size: size, weight: .medium, design: .serif)).lineLimit(1).minimumScaleFactor(0.45).contentTransition(.numericText(value: Double(sum.net)))
                Text(note).font(.subheadline).foregroundStyle(Color.quiet)
            }.accessibilityElement(children: .combine)
            HStack(alignment: .top, spacing: 20) { figure("收入", sum.income); figure("结余", sum.balance) }
        }
        .frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 4)
    }
    private func figure(_ label: String, _ cents: Int) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label).font(.footnote).foregroundStyle(Color.quiet)
            Text(Money.full(cents)).font(.headline).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
        }
        .frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
    }
}

/// 逐月柱状图。没有选中月份时所有柱子同色。
struct MonthBars: View {
    let rows: [(month: String, value: Int)]
    let name: String
    let selected: String?
    @Binding var picked: String?
    var body: some View {
        Chart(rows, id: \.month) { row in
            BarMark(x: .value("月份", row.month), y: .value(name, Double(row.value) / 100), width: .ratio(0.56))
                .foregroundStyle(selected == nil || row.month == selected ? Color.mark : .markSoft)
                .cornerRadius(6)
                .accessibilityLabel(Day.monthName(row.month)).accessibilityValue("\(name) \(Money.full(row.value))")
        }
        .chartXSelection(value: $picked)
        .chartXAxis {
            AxisMarks { mark in
                AxisValueLabel {
                    if let key = mark.as(String.self) {
                        Text("\(Int(key.suffix(2))!)").fontWeight(key == selected ? .bold : .regular)
                            .foregroundStyle(key == selected ? Color.ink : .quiet)
                    }
                }
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading, values: .automatic(desiredCount: 2)) { mark in
                AxisGridLine().foregroundStyle(Color.hairline)
                AxisValueLabel { if let y = mark.as(Double.self) { Text(Money.short(Int(y * 100))).foregroundStyle(Color.quiet) } }
            }
        }
        .frame(height: 170)
    }
}

struct CategoryView: View {
    let list: [Entry]
    let empty: String
    let open: (String) -> Void
    @State private var expanded = false
    var body: some View {
        let all = list.categories(), total = max(1, all.reduce(0) { $0 + max(0, $1.net) }), peak = max(1, all.first?.net ?? 1)
        VStack(alignment: .leading, spacing: 14) {
            Text("花在哪里").font(.headline)
            if all.isEmpty { Text(empty).foregroundStyle(Color.quiet) }
            ForEach(expanded ? all : Array(all.prefix(5))) { row in
                Button { open(row.name) } label: {
                    VStack(spacing: 7) {
                        HStack(alignment: .firstTextBaseline) {
                            Text(row.name).lineLimit(1)
                            Spacer(minLength: 10)
                            Text(Money.full(row.net)).fontWeight(.semibold).monospacedDigit().layoutPriority(1)
                            Text(row.net > 0 ? (row.net * 100 < total ? "<1%" : "\(Int((Double(row.net) * 100 / Double(total)).rounded()))%") : "退款")
                                .font(.footnote).foregroundStyle(Color.quiet).frame(width: 40, alignment: .trailing)
                        }
                        GeometryReader { box in
                            Capsule().fill(Color.track)
                            Capsule().fill(Color.mark).frame(width: box.size.width * CGFloat(max(0, row.net)) / CGFloat(peak))
                        }.frame(height: 4)
                    }.padding(.vertical, 3).contentShape(.rect)
                }.buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityAddTraits(.isButton)
            }
            if all.count > 5 {
                Button { withAnimation(.snappy) { expanded.toggle() } } label: {
                    Text(expanded ? "收起" : "其余 \(all.count - 5) 类").font(.subheadline).foregroundStyle(Color.clayText).frame(minHeight: 44).contentShape(.rect)
                }.buttonStyle(.plain)
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct LargestView: View {
    let list: [Entry]
    var body: some View {
        let top = Array(list.filter { $0.kind == .expense }.sorted { $0.cents > $1.cents }.prefix(5))
        if !top.isEmpty {
            VStack(alignment: .leading, spacing: 4) {
                Text("大额支出").font(.headline)
                EntryLines(entries: top)
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
