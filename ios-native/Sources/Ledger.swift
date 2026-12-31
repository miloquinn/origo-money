import Foundation

enum Kind: String, Codable, CaseIterable, Identifiable {
    case expense, income, refund, transfer, salesReturn = "sales_return"
    var id: Self { self }
    var name: String {
        switch self { case .salesReturn: "销退"; case .expense: "支出"; case .income: "收入"; case .refund: "退款"; case .transfer: "转账" }
    }
    var presets: [String] {
        switch self {
        case .expense: ["餐饮", "交通", "购物", "居家", "医疗", "娱乐"]
        case .refund: ["购物", "餐饮", "交通"]
        case .salesReturn: ["销售退款"]
        case .income: ["工资", "其他收入"]
        case .transfer: ["转账"]
        }
    }
}

/// 类型的图标、配色和说明，编辑页的类型菜单使用。
extension Kind {
    /// 分类通用的类型。退款冲减原来的支出，两者共用分类。
    var sharing: [Kind] { self == .expense || self == .refund ? [.expense, .refund] : [self] }
    var symbol: String {
        switch self { case .expense: "arrow.up.right"; case .income: "arrow.down.left"; case .refund, .salesReturn: "arrow.uturn.backward"; case .transfer: "arrow.left.arrow.right" }
    }
    var tone: CategoryTone {
        switch self { case .expense: .clay; case .income: .ochre; case .refund: .teal; case .transfer: .blue; case .salesReturn: .plum }
    }
    var hint: String {
        switch self {
        case .expense: "花出去的钱"
        case .income: "收到的钱"
        case .refund: "花出去又退回的钱"
        case .transfer: "自己账户间转，不算收支"
        case .salesReturn: "退给客户的钱"
        }
    }
}

/// 可编辑的内容。金额是整数分，时间是北京时间字符串，都不经过浮点或本机时区。
struct Fields: Codable, Hashable {
    var time: String
    var kind: Kind
    var cents: Int
    var merchant: String
    var category: String
    var note: String

    /// 待核对只是备注开头的固定标记，标为已核对时仅去掉它。
    static let dueMark="【待收款】"
    var receivable:Bool {kind == .transfer && note.hasPrefix(Self.dueMark)}
    static let pendingMark = "【待核对】"
    var pending: Bool { note.hasPrefix(Self.pendingMark) }
    var year: String { String(time.prefix(4)) }
    var month: String { String(time.prefix(7)) }
    var day: String { String(time.prefix(10)) }
    var clock: String { String(time.dropFirst(11).prefix(5)) }
    var signed: String {
        let sign = switch kind { case .expense, .salesReturn: "−"; case .income, .refund: "+"; case .transfer: "" }
        return sign + Money.full(cents)
    }
}

extension Fields {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(time: try c.decode(String.self, forKey: .time), kind: try c.decode(Kind.self, forKey: .kind), cents: try c.decode(Int.self, forKey: .cents),
                  merchant: try c.decode(String.self, forKey: .merchant), category: try c.decode(String.self, forKey: .category),
                  note: try c.decodeIfPresent(String.self, forKey: .note) ?? "")
    }
}

func sourceLabel(_ source: String) -> String { ["manual": "手动", "xiaobu": "账单导入", "shortcut": "快捷指令", "reconcile": "对账补录", "agent": "智能体"][source] ?? "未知" }
/// 记下这笔的设备，服务端没有记录时为未知。
func deviceLabel(_ device: String?) -> String {
    let name = (device ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    return name.isEmpty ? "未知设备" : name
}

@dynamicMemberLookup
struct Entry: Decodable, Identifiable, Hashable {
    let id: Int
    let version: Int
    let source: String
    let device: String?
    let fields: Fields

    private enum Keys: String, CodingKey { case id, version, source, device }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        id = try c.decode(Int.self, forKey: .id)
        version = try c.decode(Int.self, forKey: .version)
        source = try c.decode(String.self, forKey: .source)
        device = try c.decodeIfPresent(String.self, forKey: .device)
        fields = try Fields(from: decoder)
    }
    subscript<T>(dynamicMember path: KeyPath<Fields, T>) -> T { fields[keyPath: path] }

    var sourceName: String { sourceLabel(source) }
    /// 来源设备和记账渠道。
    var origin: String { "\(deviceLabel(device)) · \(sourceName)" }

    func matches(_ query: String) -> Bool {
        let text = [fields.merchant, fields.category, fields.note, fields.kind.name, origin, Money.input(fields.cents), Money.full(fields.cents)]
            .joined(separator: "\n")
        return query.split(whereSeparator: \.isWhitespace).allSatisfy {
            text.range(of: $0, options: [.caseInsensitive, .widthInsensitive]) != nil
        }
    }
}

enum Money {
    static func full(_ cents: Int) -> String {
        let value = abs(cents)
        return "\(cents < 0 ? "−" : "")¥\((value / 100).formatted(.number.grouping(.automatic).locale(Locale(identifier: "zh_CN")))).\(String(format: "%02d", value % 100))"
    }
    static func short(_ cents: Int) -> String {
        let yuan = Double(abs(cents)) / 100, sign = cents < 0 ? "−" : ""
        if yuan > 0, yuan < 1 { return sign + "<1" }
        if yuan.rounded() < 10_000 { return sign + String(Int(yuan.rounded())) }
        let text = String(format: yuan < 1_000_000 ? "%.1f" : "%.0f", yuan / 10_000)
        return sign + (text.hasSuffix(".0") ? String(text.dropLast(2)) : text) + "万"
    }
    static func input(_ cents: Int) -> String { "\(cents / 100).\(String(format: "%02d", cents % 100))" }
    static func parse(_ text: String) -> Int? {
        var clean = text.precomposedStringWithCompatibilityMapping.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "。", with: ".")
        if clean.hasPrefix("¥") { clean = String(clean.dropFirst()).trimmingCharacters(in: .whitespaces) }
        if clean.contains(",") {
            guard clean.wholeMatch(of: /[0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]{1,2})?/) != nil else { return nil }
            clean.removeAll { $0 == "," }
        }
        guard let match = clean.wholeMatch(of: /([0-9]{0,10})(?:\.([0-9]{0,2}))?/) else { return nil }
        let whole = Int(match.1) ?? 0
        let part = Int(String(match.2 ?? "").padding(toLength: 2, withPad: "0", startingAt: 0)) ?? 0
        let cents = whole * 100 + part
        return cents > 0 ? cents : nil
    }
}

enum Day {
    static let zone = TimeZone(identifier: "Asia/Shanghai")!
    static let calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone; c.locale = Locale(identifier: "zh_CN"); c.firstWeekday = 2
        return c
    }()
    private static let stamp: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = zone; f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        return f
    }()
    static func text(_ date: Date) -> String { stamp.string(from: date) }
    static func date(_ text: String) -> Date { stamp.date(from: text) ?? .now }
    static var today: String { String(text(.now).prefix(10)) }
    static var thisMonth: String { String(text(.now).prefix(7)) }

    static func shift(_ month: String, _ delta: Int) -> String {
        let p = month.split(separator: "-").compactMap { Int($0) }
        let total = p[0] * 12 + p[1] - 1 + delta
        return String(format: "%04d-%02d", total / 12, total % 12 + 1)
    }
    static func monthName(_ month: String) -> String {
        let p = month.split(separator: "-").compactMap { Int($0) }
        guard p.count >= 2 else { return month }
        return "\(p[0])年\(p[1])月"
    }
    static func name(_ day: String, year: Bool = false) -> String {
        let p = day.split(separator: "-").compactMap { Int($0) }
        let week = calendar.component(.weekday, from: date(day + "T12:00:00"))
        return "\(year ? "\(p[0])年" : "")\(p[1])月\(p[2])日 周\(["日", "一", "二", "三", "四", "五", "六"][week - 1])"
    }
}

struct Summary {
    var expense = 0, income = 0, refund = 0, transfer = 0, count = 0
    var net: Int { expense - refund }
    var balance: Int { income - net }

    init(_ entries: some Sequence<Entry>) {
        for e in entries {
            count += 1
            switch e.kind {
            case .expense: expense += e.cents
            case .salesReturn: income -= e.cents
            case .income: income += e.cents
            case .refund: refund += e.cents
            case .transfer: if !e.fields.receivable {transfer += e.cents}
            }
        }
    }
}

struct CategoryTotal: Identifiable { let name: String; let net: Int; var id: String { name } }

extension Array where Element == Entry {
    func categories() -> [CategoryTotal] {
        Dictionary(grouping: filter { $0.kind == .expense || $0.kind == .refund }, by: \.category)
            .map { CategoryTotal(name: $0.key, net: Summary($0.value).net) }
            .sorted { $0.net != $1.net ? $0.net > $1.net : $0.name < $1.name }
    }
    var newestFirst: [Entry] { sorted { $0.time != $1.time ? $0.time > $1.time : $0.id > $1.id } }

    /// 本月只和上月同期比，不拿半个月去比整月。
    func comparison(_ month: String) -> String? {
        let current = month == Day.thisMonth
        let limit = current ? String(Day.today.suffix(2)) : "99"
        func pick(_ m: String) -> [Entry] { filter { $0.month == m && String($0.day.suffix(2)) <= limit } }
        let base = pick(Day.shift(month, -1))
        guard !base.isEmpty else { return nil }
        let diff = Summary(pick(month)).net - Summary(base).net, label = current ? "上月同期" : "上月"
        return diff == 0 ? "与\(label)持平" : "比\(label)\(diff > 0 ? "多" : "少") \(Money.full(abs(diff)))"
    }
}

/// 一本账里每个分类记过几笔。
struct CategoryUse {
    let total: [String: Int]
    /// 某个类型用过的分类，笔数多的在前。
    let ranked: [Kind: [String]]
    init(_ entries: [Entry]) {
        var kinds: [Kind: [String: Int]] = [:], total: [String: Int] = [:]
        for entry in entries { kinds[entry.kind, default: [:]][entry.category, default: 0] += 1; total[entry.category, default: 0] += 1 }
        self.total = total
        ranked = kinds.mapValues { $0.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.map(\.key) }
    }
}

extension CategorySection {
    /// 按用途分组，组内顺序固定，不随使用次数变动。
    static func group(_ names: [String], icons: [String: String]) -> [(title: String, names: [String])] {
        let groups = Dictionary(grouping: names) { index(of: $0, chosen: icons[$0]) }
        return groups.sorted { $0.key < $1.key }.map { index, names in
            let section = all[index]
            func rank(_ name: String) -> Int { CategoryGroup.of(name).flatMap { section.groups.firstIndex(of: $0.key) } ?? .max }
            return (title: section.title, names: names.map { (rank($0), $0) }.sorted { $0 < $1 }.map(\.1))
        }
    }
}
