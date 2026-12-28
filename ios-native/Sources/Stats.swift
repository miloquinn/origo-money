import Foundation

// 统计页的计算，不含界面，规则与安卓 Stats.kt 一致。支出按净支出算（减去退款），转账不计。

enum Span: String, CaseIterable, Hashable {
    case week = "周", month = "月", year = "年"
    var unit: Calendar.Component { switch self { case .week: .weekOfYear; case .month: .month; case .year: .year } }
}

/// 一周、一月或一年。anchor 是其中任意一天（yyyy-MM-dd），切换周期长短时据此定位。
struct Period: Hashable {
    var span: Span
    var anchor: String

    private static func add(_ unit: Calendar.Component, _ n: Int, to day: String) -> String {
        String(Day.text(Day.calendar.date(byAdding: unit, value: n, to: Day.date(day + "T12:00:00"))!).prefix(10))
    }
    var start: String {
        switch span {
        case .week: Self.add(.day, -((Day.calendar.component(.weekday, from: Day.date(anchor + "T12:00:00")) + 5) % 7), to: anchor)
        case .month: anchor.prefix(7) + "-01"
        case .year: anchor.prefix(4) + "-01-01"
        }
    }
    var end: String { Self.add(.day, -1, to: Self.add(span.unit, 1, to: start)) }
    func contains(_ day: String) -> Bool { start <= day && day <= end }
    var days: [String] {
        let first = start, last = end
        return Array(sequence(first: first) { let next = Self.add(.day, 1, to: $0); return next <= last ? next : nil })
    }
    /// 翻到包含今天的一期时停在今天，再切换长短仍是当前这一期。
    func shift(_ n: Int, today: String) -> Period {
        let next = Period(span: span, anchor: Self.add(span.unit, n, to: start))
        return next.contains(today) ? Period(span: span, anchor: today) : next
    }
    /// 上一期里与今天同样进度的那一天。
    func matching(_ today: String) -> String { Self.add(span.unit, -1, to: today) }
    func title(today: String) -> String {
        let a = start.split(separator: "-").compactMap { Int($0) }, b = end.split(separator: "-").compactMap { Int($0) }
        switch span {
        case .week:
            let now = Int(today.prefix(4))!
            return "\(a[0] == now ? "" : "\(a[0])年")\(a[1])月\(a[2])日–\(a[1] == b[1] ? "" : "\(b[1])月")\(b[2])日"
        case .month: return "\(a[0])年\(a[1])月"
        case .year: return "\(a[0])年"
        }
    }
}

/// 图上的一根柱子。key 是日期或月份，label 为空时横轴不标。
struct Bar: Equatable, Identifiable { let key: String, label: String, cents: Int, name: String; var id: String { key } }

/// 某一期的支出或收入。entries 是整个账本。
struct Stats {
    static let colorCount = 5
    let period: Period, income: Bool
    /// 当期全部流水，含转账。list 只留计入本页的。
    let all: [Entry], list: [Entry]
    let sum: Int, bars: [Bar], peak: Bar?
    /// 日均算到今天为止。按年看是月均，只算记过账的整月。
    let average: Int?
    let categories: [CategoryTotal]
    /// 占比的分母只算正数，退款多于支出的分类不占份额。
    let positive: Int
    /// 颜色跟着分类走：按整个账本里的金额排位固定，翻到别的月份不换色。占不到位的补用空着的颜色。
    let colors: [String: Int]
    /// 进行中的一期只和上一期同样进度比。上一期没有流水，或去年不是从年初记起时不比。
    let comparison: String?

    init(_ entries: [Entry], period: Period, income: Bool, today: String = Day.today) {
        let kinds: Set<Kind> = income ? [.income, .salesReturn] : [.expense, .refund]
        func value(_ list: some Sequence<Entry>) -> Int { let s = Summary(list); return income ? s.income : s.net }
        func total(_ list: [Entry]) -> [CategoryTotal] {
            Dictionary(grouping: list, by: \.category).map { CategoryTotal(name: $0.key, net: value($0.value)) }.sorted { $0.net != $1.net ? $0.net > $1.net : $0.name < $1.name }
        }
        let start = period.start, end = period.end, current = period.contains(today)
        self.period = period; self.income = income
        let all = entries.filter { start <= $0.day && $0.day <= end }, list = all.filter { kinds.contains($0.kind) }
        self.all = all; self.list = list
        let sum = value(list); self.sum = sum
        let bars: [Bar]
        if period.span == .year {
            let months = Dictionary(grouping: list, by: \.month)
            bars = (1...12).map { n in let key = String(start.prefix(5)) + String(format: "%02d", n); return Bar(key: key, label: "\(n)", cents: value(months[key] ?? []), name: Day.monthName(key)) }
            let full = Set(all.map(\.month).filter { $0 < today.prefix(7) })
            average = full.isEmpty ? nil : bars.filter { full.contains($0.key) }.reduce(0) { $0 + $1.cents } / full.count
        } else {
            let groups = Dictionary(grouping: list, by: \.day), days = period.days
            bars = days.enumerated().map { i, day in
                let n = Int(day.suffix(2))!
                let label = period.span == .week ? ["一", "二", "三", "四", "五", "六", "日"][i] : n == 1 || n % 5 == 0 ? "\(n)" : ""
                return Bar(key: day, label: label, cents: value(groups[day] ?? []), name: Day.name(day))
            }
            let until = current ? today : end
            average = value(list.filter { $0.day <= until }) / max(1, days.filter { $0 <= until }.count)
        }
        self.bars = bars
        peak = bars.reduce(nil as Bar?) { best, bar in bar.cents > (best?.cents ?? 0) ? bar : best }
        let categories = total(list); self.categories = categories
        positive = categories.reduce(0) { $0 + max(0, $1.net) }

        let top = categories.filter { $0.net > 0 }.prefix(Self.colorCount).map(\.name)
        let fixed = Dictionary(uniqueKeysWithValues: total(entries.filter { kinds.contains($0.kind) }).prefix(Self.colorCount).enumerated().map { ($1.name, $0) })
        var colors = fixed.filter { top.contains($0.key) }
        var free = (0..<Self.colorCount).filter { !colors.values.contains($0) }
        for name in top where colors[name] == nil { colors[name] = free.removeFirst() }
        self.colors = colors

        let last = period.shift(-1, today: today), until = current ? min(last.end, period.matching(today)) : last.end, from = last.start
        let base = entries.filter { from <= $0.day && $0.day <= until }
        if base.isEmpty || (period.span == .year && entries.map(\.month).min()! > from.prefix(7)) { comparison = nil } else {
            let diff = (current ? value(list.filter { $0.day <= today }) : sum) - value(base)
            let label = switch period.span { case .week: current ? "上周同期" : "前一周"; case .month: current ? "上月同期" : "上月"; case .year: current ? "去年同期" : "上一年" }
            comparison = diff == 0 ? "与\(label)持平" : "比\(label)\(diff > 0 ? "多" : "少") \(Money.full(abs(diff)))"
        }
    }

    func share(_ row: CategoryTotal) -> String {
        if row.net <= 0 { return income ? "销退" : "退款" }
        if row.net * 1000 < positive { return "<0.1%" }
        let text = String(format: "%.1f", Double(row.net) * 100 / Double(positive))
        return (text.hasSuffix(".0") ? String(text.dropLast(2)) : text) + "%"
    }
}
