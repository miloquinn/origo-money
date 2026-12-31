import Charts
import SwiftUI

/// 要看哪几笔流水：某个分类，或图上的一天、一个月。
private struct StatsPick: Hashable { var category: String?, key: String?; let title: String }

/// 从总览打开的统计：每日趋势和收支结构，点图上的一天或一个分类看那几笔流水。
struct StatsView: View {
    @Environment(Store.self) private var store
    @Environment(\.horizontalSizeClass) private var width
    @State private var income = false
    @State private var period: Period
    @State private var pick: StatsPick?
    init(month: String) { _period = State(initialValue: Period(span: .month, anchor: month == Day.thisMonth ? Day.today : month + "-01")) }

    var body: some View {
        let stats = Stats(store.entries, period: period, income: income)
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if let stale = store.stale { StaleBanner(text: stale) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(income ? "收入" : "净支出").font(.subheadline).foregroundStyle(Color.quiet)
                    Text(Money.full(stats.sum)).font(.system(.largeTitle, design: .serif, weight: .medium)).scaleEffect(1.15, anchor: .leading)
                        .lineLimit(1).minimumScaleFactor(0.5).contentTransition(.numericText(value: Double(stats.sum))).padding(.vertical, 3)
                    Text(stats.comparison ?? "共 \(stats.list.count) 笔").font(.subheadline).foregroundStyle(Color.quiet)
                }.padding(.bottom, 4).accessibilityElement(children: .combine)
                if stats.list.isEmpty {
                    ContentUnavailableView(income ? "这段时间没有收入" : "这段时间没有支出", systemImage: "chart.bar", description: Text("可以换一段时间查看。")).padding(.vertical, 40)
                } else {
                    let layout = width == .regular ? AnyLayout(HStackLayout(alignment: .top, spacing: 20)) : AnyLayout(VStackLayout(spacing: 16))
                    // 换一期或换收支时重新开始，不沿用上一期选中的柱子和分类。
                    layout { StatsTrend(stats: stats) { pick = $0 }; StatsStructure(stats: stats) { pick = $0 } }.id("\(period.span)\(period.start)\(income)")
                    if !income {
                        VStack(alignment: .leading, spacing: 28) { LargestView(list: stats.list); BreakdownView(list: stats.all) }.padding(.top, 12)
                    }
                }
            }
            .padding(.horizontal, 20).padding(.top, 4).padding(.bottom, 32)
            .frame(maxWidth: 1080).frame(maxWidth: .infinity)
        }
        .background(Color.page)
        .refreshable { await store.refresh() }
        .safeAreaInset(edge: .top, spacing: 0) {
            StatsStepper(period: $period)
                .padding(.horizontal, 20).padding(.top, 4).frame(maxWidth: 1080).frame(maxWidth: .infinity).background(Color.page)
        }
        // 跳转由整页控制，当期最后一笔被删掉时详情不会跟着图表一起消失。
        .navigationDestination(item: $pick) { StatsDetail(period: period, income: income, pick: $0) }
        .navigationTitle("统计").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                Picker("收支", selection: $income) { Text("支出").tag(false); Text("收入").tag(true) }.pickerStyle(.segmented).frame(width: 156)
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Picker("周期", selection: Binding { period.span } set: { period.span = $0 }) { ForEach(Span.allCases, id: \.self) { Text("按\($0.rawValue)").tag($0) } }
                } label: {
                    HStack(spacing: 4) {
                        Text(period.span.rawValue)
                        Image(systemName: "chevron.down").font(.caption2.weight(.bold)).foregroundStyle(Color.quiet)
                    }.foregroundStyle(Color.ink)
                }
                .accessibilityLabel("按\(period.span.rawValue)查看，更换")
            }
        }
        .sensoryFeedback(.selection, trigger: period)
    }
}

/// 前后翻一期，点标题直接选月份或年份。
private struct StatsStepper: View {
    @Binding var period: Period
    @Environment(Store.self) private var store
    @State private var picking = false
    var body: some View {
        let today = Day.today, latest = max(today, store.entries.map(\.day).max() ?? "")
        HStack {
            step("上一\(period.span.rawValue)", "chevron.left") { period = period.shift(-1, today: today) }
            Spacer(minLength: 0)
            if period.span == .year {
                let last = Int(latest.prefix(4))!, first = min(last, Int((store.entries.map(\.month).min() ?? latest).prefix(4))!)
                Menu {
                    Picker("年份", selection: Binding { Int(period.start.prefix(4))! } set: { period.anchor = String($0) == today.prefix(4) ? today : "\($0)-01-01" }) {
                        ForEach((first...last).reversed(), id: \.self) { Text(verbatim: "\($0)年").tag($0) }
                    }
                } label: { title(today) }
            } else {
                Button { picking = true } label: { title(today) }
                    .popover(isPresented: $picking) {
                        MonthPicker(current: String(period.anchor.prefix(7))) { period.anchor = $0 == today.prefix(7) ? today : $0 + "-01" }.presentationCompactAdaptation(.popover)
                    }
            }
            Spacer(minLength: 0)
            step("下一\(period.span.rawValue)", "chevron.right") { period = period.shift(1, today: today) }.disabled(period.end >= latest)
        }.buttonStyle(.plain).foregroundStyle(Color.ink)
    }
    private func title(_ today: String) -> some View {
        HStack(spacing: 5) {
            Text(period.title(today: today)).font(.body.weight(.medium)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.7)
            Image(systemName: "chevron.down").font(.caption2.weight(.bold)).foregroundStyle(Color.quiet)
        }.frame(minHeight: 44).padding(.horizontal, 12).contentShape(.rect).foregroundStyle(Color.ink)
    }
    private func step(_ name: String, _ symbol: String, _ action: @escaping () -> Void) -> some View {
        StepButton(name: name, symbol: symbol, action: action)
    }
}

private struct StepButton: View {
    let name: String, symbol: String, action: () -> Void
    @Environment(\.isEnabled) private var enabled
    var body: some View {
        Button(action: action) {
            Image(systemName: symbol).font(.footnote.weight(.semibold)).frame(width: 32, height: 32).background(Color.track, in: .circle)
                .frame(width: 44, height: 44).contentShape(.rect).opacity(enabled ? 1 : 0.35)
        }.accessibilityLabel(name)
    }
}

private struct StatsTrend: View {
    let stats: Stats, open: (StatsPick) -> Void
    init(stats: Stats, open: @escaping (StatsPick) -> Void) { self.stats = stats; self.open = open }
    @State private var picked: String?
    @State private var focus: String?
    @State private var grown = false
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        let yearly = stats.period.span == .year, name = stats.income ? "收入" : "支出"
        let bars = stats.bars, current = bars.first { $0.key == focus } ?? stats.peak
        VStack(alignment: .leading, spacing: 14) {
            Text("\(yearly ? "每月" : "每日")\(name)趋势").font(.headline)
            HStack(alignment: .top, spacing: 16) {
                if let average = stats.average { figure(yearly ? "月均" : "日均", average) }
                if let peak = stats.peak { figure(yearly ? "单月最高" : "单日最高", peak.cents) }
            }
            VStack(spacing: 0) {
                bubble(current, name, bars)
                Chart(bars) { bar in
                    if bar == current {
                        RuleMark(x: .value("时间", bar.key)).foregroundStyle(Color.quiet.opacity(0.5)).lineStyle(StrokeStyle(lineWidth: 1)).accessibilityHidden(true)
                    }
                    BarMark(x: .value("时间", bar.key), y: .value(name, grown ? Double(bar.cents) / 100 : 0), width: .ratio(bars.count > 12 ? 0.7 : 0.56))
                        .foregroundStyle(bar == current || current == nil ? Color.mark : .markSoft).cornerRadius(bars.count > 12 ? 3.5 : 6)
                        .accessibilityLabel(bar.name).accessibilityValue("\(name) \(Money.full(bar.cents))")
                }
                .chartXSelection(value: $picked)
                .chartYScale(domain: scale(bars))
                .chartXAxis {
                    AxisMarks(values: bars.filter { !$0.label.isEmpty }.map(\.key)) { mark in
                        AxisValueLabel(anchor: .top, collisionResolution: .disabled) {
                            if let key = mark.as(String.self), let bar = bars.first(where: { $0.key == key }) {
                                Text(bar.label).fontWeight(bar == current ? .bold : .regular).foregroundStyle(bar == current ? Color.ink : .quiet).fixedSize()
                            }
                        }
                    }
                }
                .chartYAxis {
                    AxisMarks(position: .leading, values: .automatic(desiredCount: 3)) { mark in
                        AxisGridLine().foregroundStyle(Color.hairline)
                        AxisValueLabel { if let y = mark.as(Double.self) { Text(Money.short(Int((y * 100).rounded()))).foregroundStyle(Color.quiet) } }
                    }
                }
                .frame(height: 176)
            }
        }
        .card()
        .onChange(of: picked) { if let picked { focus = picked } }
        .sensoryFeedback(.selection, trigger: focus)
        .onAppear { withAnimation(still ? nil : .snappy(duration: 0.45)) { grown = true } }
    }
    /// 固定纵轴范围，柱子长出来时刻度不跟着跳。
    private func scale(_ bars: [Bar]) -> ClosedRange<Double> {
        let low = min(0, Double(bars.map(\.cents).min() ?? 0) / 100), high = max(0, Double(bars.map(\.cents).max() ?? 0) / 100)
        return low == high ? 0...1 : low...high
    }
    private func figure(_ label: String, _ cents: Int) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(Money.full(cents)).font(.title3.weight(.semibold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.footnote).foregroundStyle(Color.quiet)
        }.frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
    }
    /// 选中柱子的气泡，点它看流水。横向跟着柱子走，到边就停住。
    @ViewBuilder private func bubble(_ bar: Bar?, _ name: String, _ bars: [Bar]) -> some View {
        if let bar, let index = bars.firstIndex(of: bar) {
            BubbleLayout(at: (CGFloat(index) + 0.5) / CGFloat(bars.count)) {
                Button { open(StatsPick(key: bar.key, title: bar.name)) } label: {
                    HStack(spacing: 6) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(bar.name).font(.caption).foregroundStyle(Color.quiet)
                            Text("\(name) \(Money.full(bar.cents))").font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(Color.ink)
                        }
                        if bar.cents != 0 { Image(systemName: "chevron.right").font(.caption2.weight(.semibold)).foregroundStyle(Color.quiet) }
                    }
                    .lineLimit(1).padding(.horizontal, 12).padding(.vertical, 6).background(Color.track, in: .rect(cornerRadius: 12, style: .continuous)).contentShape(.rect)
                }.buttonStyle(.plain).disabled(bar.cents == 0).accessibilityElement(children: .combine).accessibilityHint("查看流水")
            }.padding(.bottom, 6)
        }
    }
}

/// 把唯一的子视图横向居中到指定比例处，不越过两边。左侧让出纵轴刻度的宽度。
private struct BubbleLayout: Layout {
    let at: CGFloat
    private let axis: CGFloat = 36
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let size = subviews.first?.sizeThatFits(proposal) ?? .zero
        return CGSize(width: proposal.width ?? size.width, height: size.height)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let view = subviews.first else { return }
        let size = view.sizeThatFits(proposal), x = axis + (bounds.width - axis) * at - size.width / 2
        view.place(at: CGPoint(x: bounds.minX + min(max(0, x), max(0, bounds.width - size.width)), y: bounds.minY), proposal: ProposedViewSize(size))
    }
}

/// 环形图和分类明细。前五类各有颜色，其余合成一段灰色，明细里照样逐类列出。
private struct StatsStructure: View {
    let stats: Stats, open: (StatsPick) -> Void
    init(stats: Stats, open: @escaping (StatsPick) -> Void) { self.stats = stats; self.open = open }
    @State private var angle: Double?
    @State private var focus: String?
    @State private var expanded = false

    private func color(_ row: CategoryTotal) -> Color { stats.colors[row.name].map { Color.series[$0] } ?? .rest }

    var body: some View {
        let name = stats.income ? "收入" : "支出"
        let top = stats.categories.filter { stats.colors[$0.name] != nil }, rest = stats.positive - top.reduce(0) { $0 + $1.net }
        let slices = rest > 0 ? top + [CategoryTotal(name: "其余分类", net: rest)] : top
        let count = max(1, top.count), peak = max(1, stats.categories.first?.net ?? 1)
        VStack(alignment: .leading, spacing: 4) {
            Text("\(name)结构").font(.headline)
            if !slices.isEmpty { donut(slices).padding(.vertical, 14) }
            ForEach(expanded ? stats.categories : Array(stats.categories.prefix(count))) { row in
                Button { open(StatsPick(category: row.name, title: row.name)) } label: { line(row, peak) }
                    .buttonStyle(.plain).accessibilityElement(children: .combine).accessibilityAddTraits(.isButton).accessibilityHint("查看流水")
            }
            if stats.categories.count > count {
                Button { withAnimation(.snappy) { expanded.toggle() } } label: {
                    Text(expanded ? "收起" : "其余 \(stats.categories.count - count) 类").font(.subheadline).foregroundStyle(Color.clayText).frame(minHeight: 44).contentShape(.rect)
                }.buttonStyle(.plain)
            }
        }.card()
    }

    /// 点一段在圆心看它的占比。没点时显示最大的一类。
    private func donut(_ slices: [CategoryTotal]) -> some View {
        let chosen = slices.first { $0.name == focus }, center = chosen ?? slices[0]
        return Chart(slices) { row in
            SectorMark(angle: .value("金额", row.net), innerRadius: .ratio(0.69), angularInset: slices.count > 1 ? 1 : 0)
                .foregroundStyle(color(row).opacity(chosen == nil || chosen?.name == row.name ? 1 : 0.32))
                .accessibilityLabel(row.name).accessibilityValue(stats.share(row))
        }
        .chartLegend(.hidden).chartAngleSelection(value: $angle).frame(height: 208)
        .overlay {
            VStack(spacing: 0) {
                Text(center.name).font(.subheadline).foregroundStyle(Color.quiet)
                Text(stats.share(center)).font(.system(.title, design: .serif, weight: .medium)).monospacedDigit()
            }.lineLimit(1).minimumScaleFactor(0.6).frame(maxWidth: 124).allowsHitTesting(false).accessibilityHidden(true)
        }
        .onChange(of: angle) { old, angle in
            guard let angle else { return }
            var sum = 0
            let hit = slices.first { sum += $0.net; return angle <= Double(sum) }?.name
            // 重新按下已选中的一段是取消，按住滑动时只切换。
            focus = old == nil && hit == focus ? nil : hit
        }
        .animation(.snappy, value: focus).sensoryFeedback(.selection, trigger: focus)
    }

    private func line(_ row: CategoryTotal, _ peak: Int) -> some View {
        HStack(spacing: 12) {
            CategoryIcon(row.name, size: 36)
            VStack(spacing: 7) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(row.name)
                    Text(stats.share(row)).font(.footnote).foregroundStyle(Color.quiet).fixedSize()
                    Spacer(minLength: 6)
                    Text(Money.full(row.net)).fontWeight(.medium).monospacedDigit().minimumScaleFactor(0.7).layoutPriority(1)
                }.lineLimit(1)
                GeometryReader { box in
                    Capsule().fill(Color.track)
                    if row.net > 0 { Capsule().fill(color(row)).frame(width: max(5, box.size.width * CGFloat(row.net) / CGFloat(peak))) }
                }.frame(height: 5)
            }
            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(Color.quiet)
        }.foregroundStyle(Color.ink).frame(minHeight: 58).contentShape(.rect)
    }
}

/// 图上某一天、某个月或某个分类的流水。
private struct StatsDetail: View {
    let period: Period, income: Bool, pick: StatsPick
    @Environment(Store.self) private var store
    var body: some View {
        let start = period.start, end = period.end
        let rows = store.entries.filter { e in
            start <= e.day && e.day <= end && (income ? e.kind == .income || e.kind == .salesReturn : e.kind == .expense || e.kind == .refund)
                && (pick.category == nil || e.category == pick.category) && (pick.key == nil || e.time.hasPrefix(pick.key!))
        }.newestFirst
        let sum = Summary(rows)
        ScrollView {
            LazyVStack(spacing: 0) {
                HStack(alignment: .firstTextBaseline) {
                    Text("\(rows.count) 笔").font(.subheadline).foregroundStyle(Color.quiet)
                    Spacer(minLength: 12)
                    Text(Money.full(income ? sum.income : sum.net)).font(.title3.weight(.semibold)).monospacedDigit().lineLimit(1)
                }.padding(.bottom, 8)
                ForEach(rows) { entry in
                    if entry.id != rows.first?.id { Divider().overlay(Color.hairline).padding(.leading, 48) }
                    Button { store.edit(entry) } label: { ChannelRow(entry: entry, showsDay: pick.key?.count != 10).padding(.vertical, 11) }.buttonStyle(.plain)
                }
                if rows.isEmpty { Text("没有流水了。").foregroundStyle(Color.quiet).padding(.vertical, 24) }
            }.padding(.horizontal, 20).padding(.vertical, 12).frame(maxWidth: 720).frame(maxWidth: .infinity)
        }
        .background(Color.page).refreshable { await store.refresh() }
        .navigationTitle(pick.title).navigationSubtitle(pick.category == nil ? "" : period.title(today: Day.today)).navigationBarTitleDisplayMode(.inline)
    }
}
