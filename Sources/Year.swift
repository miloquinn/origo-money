import SwiftUI

// MARK: 支付渠道

/// 从备注认出的支付渠道。钱包排在银行前面：同一笔两种依据都有时，钱包才是付款入口，银行是出钱的卡。
enum Channel: String, CaseIterable, Identifiable {
    case wechat, alipay, jd, douyin, unionpay, icbc, abc, boc, ccb, bocom, cmb, psbc, spdb, citic, ceb, cmbc, cib, pingan, cgb
    var id: Self { self }

    private var info: (name: String, mark: String, aliases: [String], tint: UInt32) {
        switch self {
        case .wechat: ("微信", "", ["微信"], 0)
        case .alipay: ("支付宝", "", ["支付宝"], 0)
        case .jd: ("京东支付", "", ["京东支付", "京东白条"], 0)
        case .douyin: ("抖音支付", "", ["抖音支付", "抖音月付"], 0)
        case .unionpay: ("云闪付", "云", ["云闪付"], 0x0F7C86)
        case .icbc: ("工行", "工", ["工行", "工商银行"], 0xB3261E)
        case .abc: ("农行", "农", ["农行", "农业银行"], 0x1B7F6B)
        case .boc: ("中行", "中", ["中行", "中国银行"], 0xA3243B)
        case .ccb: ("建行", "建", ["建行", "建设银行"], 0x2A5CA8)
        case .bocom: ("交行", "交", ["交行", "交通银行"], 0x2C3E86)
        case .cmb: ("招行", "招", ["招行", "招商银行"], 0xC0392B)
        case .psbc: ("邮储", "邮", ["邮储", "邮政储蓄"], 0x2E7D4F)
        case .spdb: ("浦发", "浦", ["浦发"], 0x1F4E8C)
        case .citic: ("中信", "信", ["中信银行"], 0xB5332C)
        case .ceb: ("光大", "光", ["光大银行"], 0x6B3FA0)
        case .cmbc: ("民生", "民", ["民生银行"], 0x2F7F8C)
        case .cib: ("兴业", "兴", ["兴业银行"], 0x23508F)
        case .pingan: ("平安", "平", ["平安银行"], 0xB84F17)
        case .cgb: ("广发", "广", ["广发银行"], 0xA8322D)
        }
    }
    var name: String { info.name }
    var mark: String { info.mark }
    var aliases: [String] { info.aliases }
    var tint: Color { Color(info.tint, info.tint) }
    /// 有图标资源的渠道。
    var asset: String? { switch self { case .wechat: "wechat_pay"; case .alipay: "alipay"; case .jd: "jd_pay"; case .douyin: "douyin_pay"; default: nil } }

    var wallet: Bool { asset != nil || self == .unionpay }

    @MainActor static func of(_ entry: Entry) -> Channel? { ChannelReader.read(entry.note)?.entry }
    /// 通过钱包付款时实际出钱的银行。只用于展示，不另算一笔。
    @MainActor static func funding(_ entry: Entry) -> Channel? { ChannelReader.read(entry.note)?.bank }
}

@MainActor
private enum ChannelReader {
    /// numbered 是带流水编号的依据，如“微信123”“农行第4页第2笔”；named 是单独成段的渠道名，如“工行月归集”。
    struct Rule { let channel: Channel; let numbered: NSRegularExpression; let named: NSRegularExpression }
    static let rules = Channel.allCases.map { channel in
        let alias = "(?:" + channel.aliases.joined(separator: "|") + ")"
        let numbered = channel.wallet
            ? alias + #"(?:支付|账单)?\s*(?:第\s*)?[#＃]?\d+(?![\d元块年月.])"#
            : alias + #"(?:银行)?[^\d\s·，,、；;]{0,6}第\s*\d+\s*[页笔条]"#
        let named = #"(?:^|[·，,、；;】]\s*)"# + alias + #"(?:银行|支付|付款|收款|账单|流水|月归集|归集|储蓄卡|零钱|余额|卡|尾号\d{4})*(?=\s*(?:$|[·，,、；;（(]))"#
        return Rule(channel: channel, numbered: try! NSRegularExpression(pattern: numbered), named: try! NSRegularExpression(pattern: named))
    }
    /// 只记备注的哈希，不留内容。
    static var cache: [Int: (entry: Channel, bank: Channel?)?] = [:]

    static func read(_ note: String) -> (entry: Channel, bank: Channel?)? {
        guard !note.isEmpty else { return nil }
        let key = note.hashValue
        if let hit = cache[key] { return hit }
        let range = NSRange(note.startIndex..., in: note)
        let near = rules.filter { rule in rule.channel.aliases.contains { note.contains($0) } }
        func pick(_ rules: [Rule]) -> Channel? {
            (rules.first { $0.numbered.firstMatch(in: note, range: range) != nil } ?? rules.first { $0.named.firstMatch(in: note, range: range) != nil })?.channel
        }
        let bank = pick(near.filter { !$0.channel.wallet })
        let found = pick(near.filter(\.channel.wallet)).map { (entry: $0, bank: bank) } ?? bank.map { (entry: $0, bank: nil) }
        cache.updateValue(found, forKey: key)
        return found
    }
}

/// 渠道筛选项，channel 为空表示没认出渠道的流水。
struct ChannelPick: Hashable, Identifiable {
    let channel: Channel?
    var id: Self { self }
    var name: String { channel?.name ?? "未识别渠道" }
    @MainActor func covers(_ entry: Entry) -> Bool { Channel.of(entry) == channel }

    /// 账本里出现过的渠道。一个都没认出时不提供筛选。
    @MainActor static func available(_ entries: [Entry]) -> [ChannelPick] {
        let seen = Set(entries.map { Channel.of($0) })
        let known = Channel.allCases.filter { seen.contains($0) }.map { ChannelPick(channel: $0) }
        return known.isEmpty ? [] : known + (seen.contains(nil) ? [ChannelPick(channel: nil)] : [])
    }
}

/// 明细页的渠道条件，离开明细页就清空。
@MainActor @Observable
final class ChannelFilter {
    static let shared = ChannelFilter()
    var pick: ChannelPick?
}

extension Store {
    /// 带着条件去明细页，上一次的渠道条件不沿用。
    func drill(_ next: LedgerFilter, month target: String? = nil, channel: ChannelPick? = nil) {
        if let target { month = target }
        ChannelFilter.shared.pick = channel
        filter = next
        page = .ledger
    }
    /// 明细按年查看时，年份取自当前月份，先把月份移到那一年。
    func drill(year: String, category: String? = nil, pending: Bool = false, channel: ChannelPick? = nil) {
        let target = month.hasPrefix(year) ? nil : entries.map(\.month).filter { $0.hasPrefix(year) }.max()
        drill(LedgerFilter(scope: .year, category: category, pending: pending), month: target, channel: channel)
    }
}

struct ChannelIcon: View {
    let channel: Channel?
    @ScaledMetric private var size: CGFloat
    private let mini: Bool
    init(channel: Channel?, size: CGFloat = 32, mini: Bool = false) {
        self.channel = channel; self.mini = mini
        _size = ScaledMetric(wrappedValue: size, relativeTo: .body)
    }
    var body: some View {
        let shape = RoundedRectangle(cornerRadius: size * 0.3, style: .continuous)
        ZStack {
            if let asset = channel?.asset {
                shape.fill(mini ? Color.white : .track)
                Image(asset).resizable().scaledToFit().padding(mini ? 0 : size * 0.17).clipShape(shape)
            } else if let channel {
                shape.fill(channel.tint)
                Text(channel.mark).font(.system(size: size * 0.47, weight: .semibold)).foregroundStyle(.white)
            } else {
                shape.fill(Color.track)
                Image(systemName: "creditcard").font(.system(size: size * 0.42)).foregroundStyle(Color.quiet)
            }
        }
        .frame(width: size, height: size).accessibilityHidden(true)
    }
}

/// 带支付渠道图标的流水行。备注和对账来源留在编辑页，这里只给待核标记。
struct ChannelRow: View {
    let entry: Entry
    var showsDay = false
    /// 在途款底层是转账，单独叫“待收款”。
    private var status: String { entry.fields.receivable ? "待收款" : entry.kind == .expense ? "" : entry.kind.name }
    private var detail: String {
        let category = entry.category == status || (entry.fields.receivable && entry.category == Kind.transfer.name) ? "" : entry.category
        return [showsDay ? Day.name(entry.day) : entry.clock, status, category, Channel.funding(entry)?.name ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
    }
    var body: some View {
        let channel = Channel.of(entry)
        HStack(spacing: 12) {
            // 分类是主图标，认得出支付渠道时在右下角带一个小标。
            CategoryIcon(entry.category, size: 36).overlay(alignment: .bottomTrailing) {
                if let channel { ChannelIcon(channel: channel, size: 15, mini: true).padding(1.5).background(Color.page, in: .rect(cornerRadius: 6)).offset(x: 4, y: 3) }
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(entry.merchant).font(.body).lineLimit(1)
                HStack(spacing: 6) {
                    if entry.fields.pending { Text("待核").fontWeight(.medium).foregroundStyle(Color.warnInk).fixedSize() }
                    Text(detail).foregroundStyle(Color.quiet)
                }.font(.footnote).lineLimit(1)
            }
            Spacer(minLength: 0)
            Text(entry.fields.signed).font(.body.weight(.medium)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.7)
                .foregroundStyle(entry.kind == .transfer ? Color.quiet : entry.kind == .expense ? .ink : .clayText)
                .layoutPriority(1)
        }
        .foregroundStyle(Color.ink).contentShape(.rect)
        .accessibilityElement(children: .combine).accessibilityValue([channel?.name, Channel.funding(entry).map { "\($0.name)付款" }].compactMap { $0 }.joined(separator: "，"))
    }
}

// MARK: 年账单

extension Array where Element == Entry {
    /// 今年只和去年同期比。去年不是从一月记起时没有可比性，不比。
    func comparison(year: Int) -> String? {
        let current = String(year) == String(Day.today.prefix(4)), last = String(year - 1)
        guard let first = map(\.month).min(), first <= last + "-01" else { return nil }
        let limit = current ? String(Day.today.suffix(5)) : "99"
        func pick(_ y: String) -> [Entry] { filter { $0.year == y && String($0.day.suffix(5)) <= limit } }
        let base = pick(last)
        guard !base.isEmpty else { return nil }
        let diff = Summary(pick(String(year))).net - Summary(base).net, label = current ? "去年同期" : "上一年"
        return diff == 0 ? "与\(label)持平" : "比\(label)\(diff > 0 ? "多" : "少") \(Money.full(abs(diff)))"
    }
}

struct MonthStat: Identifiable {
    let month: String
    let sum: Summary
    let pending: Int
    var id: String { month }
    var number: Int { Int(month.suffix(2))! }

    static func year(_ year: Int, _ list: [Entry]) -> [MonthStat] {
        let groups = Dictionary(grouping: list, by: \.month)
        return (1...12).map { n in
            let key = String(format: "%04d-%02d", year, n), items = groups[key] ?? []
            return MonthStat(month: key, sum: Summary(items), pending: items.filter { $0.fields.pending }.count)
        }
    }
}

/// 总览里的年账单入口。
struct YearCard: View {
    @Environment(Store.self) private var store
    var body: some View {
        let year = String(store.month.prefix(4)), sum = Summary(store.entries.filter { $0.year == year })
        NavigationLink { YearView(year: Int(year)!) } label: { EntranceRow(title: "\(year)年账单", value: "净支出 \(Money.full(sum.net))") }
            .buttonStyle(.plain)
    }
}

struct YearView: View {
    @Environment(Store.self) private var store
    @Environment(\.horizontalSizeClass) private var width
    @State private var year: Int
    init(year: Int) { _year = State(initialValue: year) }

    private var years: ClosedRange<Int> {
        let last = Int(store.lastMonth.prefix(4))!
        return min(last, Int((store.entries.map(\.month).min() ?? store.lastMonth).prefix(4))!)...last
    }

    var body: some View {
        let key = String(year), years = years
        let list = store.entries.filter { $0.year == key }
        let sum = Summary(list), months = MonthStat.year(year, list), pending = months.reduce(0) { $0 + $1.pending }
        ScrollView {
            VStack(alignment: .leading, spacing: 32) {
                if let stale = store.stale { StaleBanner(text: stale) }
                if list.isEmpty {
                    ContentUnavailableView("\(key)年没有流水", systemImage: "book.closed", description: Text("可以切换到其他年份查看。")).padding(.vertical, 40)
                } else {
                    HeroView(list: list, title: "全年净支出", note: store.entries.comparison(year: year) ?? "共 \(sum.count) 笔")
                    if pending > 0 { pendingBanner(pending, key) }
                    YearMonths(months: months, current: key == Day.thisMonth.prefix(4)).id(year)
                    let categories = CategoryView(list: list, empty: "这一年没有支出或退款。") { store.drill(year: key, category: $0) }
                    if width == .regular {
                        HStack(alignment: .top, spacing: 40) { categories; YearChannels(list: list, year: key) }
                        HStack(alignment: .top, spacing: 40) { LargestView(list: list); BreakdownView(list: list) }
                    } else {
                        categories
                        YearChannels(list: list, year: key)
                        LargestView(list: list)
                        BreakdownView(list: list)
                    }
                }
            }
            .padding(.horizontal, 20).padding(.top, 12).padding(.bottom, 32)
            .frame(maxWidth: 1080).frame(maxWidth: .infinity)
        }
        .background(Color.page)
        .refreshable { await store.refresh() }
        .navigationTitle("\(key)年账单").navigationSubtitle(store.book.name).navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button("上一年", systemImage: "chevron.left") { withAnimation(.snappy) { year -= 1 } }.disabled(year <= years.lowerBound)
                Menu("选择年份", systemImage: "calendar") {
                    Picker("年份", selection: $year.animation(.snappy)) { ForEach(years.reversed(), id: \.self) { Text(verbatim: "\($0)年").tag($0) } }
                }
                Button("下一年", systemImage: "chevron.right") { withAnimation(.snappy) { year += 1 } }.disabled(year >= years.upperBound)
            }
        }
        .sensoryFeedback(.selection, trigger: year)
    }

    private func pendingBanner(_ count: Int, _ key: String) -> some View {
        Button { store.drill(year: key, pending: true) } label: {
            HStack(spacing: 12) {
                Text("\(count) 笔待核对").font(.subheadline.weight(.medium))
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold))
            }
            .foregroundStyle(Color.warnInk).padding(.horizontal, 16).frame(minHeight: 48)
            .background(Color.warnSoft, in: .rect(cornerRadius: 16, style: .continuous)).contentShape(.rect)
        }.buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityAddTraits(.isButton)
    }
}

/// 十二个月的走势。逐月金额默认收起，跟随所选指标，点月份看当月明细。
private struct YearMonths: View {
    enum Metric: String, CaseIterable { case net = "净支出", income = "收入", balance = "结余" }
    let months: [MonthStat]
    let current: Bool
    @Environment(Store.self) private var store
    @State private var metric = Metric.net
    @State private var picked: String?
    @State private var focus: String?
    @State private var expanded = false

    private func value(_ s: Summary) -> Int { switch metric { case .net: s.net; case .income: s.income; case .balance: s.balance } }
    private var caption: String {
        if let focus, let row = months.first(where: { $0.month == focus }) { return "\(row.number)月 \(Money.full(value(row.sum)))" }
        let full = months.filter { $0.sum.count > 0 && $0.month < Day.thisMonth }
        guard !full.isEmpty else { return "满一个月后显示月均" }
        return "月均 \(Money.full(full.reduce(0) { $0 + value($1.sum) } / full.count))\(current ? "，不含本月" : "")"
    }

    var body: some View {
        let used = months.filter { $0.sum.count > 0 }
        VStack(alignment: .leading, spacing: 14) {
            Text("逐月走势").font(.headline)
            Picker("指标", selection: $metric.animation(.snappy)) { ForEach(Metric.allCases, id: \.self) { Text($0.rawValue).tag($0) } }.pickerStyle(.segmented)
            HStack {
                Text(caption).foregroundStyle(Color.quiet).monospacedDigit().lineLimit(1).minimumScaleFactor(0.7)
                Spacer(minLength: 8)
                if let row = used.first(where: { $0.month == focus }) {
                    Button { store.drill(LedgerFilter(), month: row.month) } label: {
                        Text("看明细").foregroundStyle(Color.clayText).frame(minWidth: 44, minHeight: 32, alignment: .trailing).contentShape(.rect)
                    }.buttonStyle(.plain).accessibilityLabel("看\(row.number)月明细")
                }
            }.font(.subheadline).frame(minHeight: 32)
            MonthBars(rows: months.map { (month: $0.month, value: value($0.sum)) }, name: metric.rawValue, selected: focus, picked: $picked)
                .onChange(of: picked) { if let picked { focus = picked } }
            VStack(spacing: 0) {
                Button { withAnimation(.snappy) { expanded.toggle() } } label: {
                    HStack {
                        Text("每月\(metric.rawValue)").foregroundStyle(Color.ink)
                        Spacer()
                        Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(Color.quiet).rotationEffect(.degrees(expanded ? 180 : 0))
                    }.frame(minHeight: 48).contentShape(.rect)
                }.buttonStyle(.plain).accessibilityValue(expanded ? "已展开" : "已收起")
                if expanded {
                    ForEach(used) { row in
                        Divider().overlay(Color.hairline)
                        Button { store.drill(LedgerFilter(), month: row.month) } label: { line(row) }.buttonStyle(.plain)
                            .accessibilityElement(children: .combine).accessibilityAddTraits(.isButton).accessibilityHint("查看当月明细")
                    }
                }
            }
        }
    }
    private func line(_ row: MonthStat) -> some View {
        HStack(spacing: 8) {
            Text("\(row.number)月")
            if row.pending > 0 { Text("待核 \(row.pending)").font(.footnote).foregroundStyle(Color.warnInk) }
            Spacer(minLength: 8)
            Text(Money.full(value(row.sum))).fontWeight(.medium).monospacedDigit().minimumScaleFactor(0.7).layoutPriority(1)
                .foregroundStyle(value(row.sum) < 0 ? Color.clayText : .ink)
            Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(Color.quiet)
        }
        .lineLimit(1).foregroundStyle(Color.ink).frame(minHeight: 46).contentShape(.rect)
    }
}

/// 各渠道的净支出，只在认出过渠道时显示。
private struct YearChannels: View {
    let list: [Entry]
    let year: String
    @Environment(Store.self) private var store
    var body: some View {
        let groups = Dictionary(grouping: list.filter { $0.kind == .expense || $0.kind == .refund }) { ChannelPick(channel: Channel.of($0)) }
        // 没认出的排在最后。
        let rows = groups.map { (pick: $0.key, net: Summary($0.value).net) }.sorted { a, b in
            if (a.pick.channel == nil) != (b.pick.channel == nil) { return b.pick.channel == nil }
            return a.net != b.net ? a.net > b.net : a.pick.name < b.pick.name
        }
        if rows.contains(where: { $0.pick.channel != nil }) {
            VStack(alignment: .leading, spacing: 4) {
                Text("付款渠道").font(.headline)
                ForEach(rows, id: \.pick) { row in
                    Button { store.drill(year: year, channel: row.pick) } label: {
                        HStack(spacing: 12) {
                            ChannelIcon(channel: row.pick.channel)
                            Text(row.pick.name).lineLimit(1)
                            Spacer(minLength: 8)
                            Text(Money.full(row.net)).fontWeight(.medium).monospacedDigit().lineLimit(1).minimumScaleFactor(0.7).layoutPriority(1)
                        }.foregroundStyle(Color.ink).frame(minHeight: 48).contentShape(.rect)
                    }.buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityAddTraits(.isButton)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
