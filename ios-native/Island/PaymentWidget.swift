import ActivityKit
import SwiftUI
import WidgetKit

#if !PAYMENT_DEMO
@main
#endif
struct PaymentWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PaymentActivity.self) { context in
            LockedPayment(test: context.state.isConnectionTest).widgetURL(context.attributes.entryURL)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { ExpandedStatus(test: context.state.isConnectionTest) }
                DynamicIslandExpandedRegion(.trailing) {
                    if !context.state.isConnectionTest { ExpandedCategory(state: context.state) }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    if context.state.isConnectionTest {
                        Text("灵动岛测试，未写入账本").foregroundStyle(Color.soft)
                    } else {
                        ExpandedPayment(state: context.state, url: context.attributes.entryURL)
                    }
                }
            } compactLeading: {
                Coin().frame(width: 22, height: 22).accessibilityLabel("记元")
            } compactTrailing: {
                if context.state.isConnectionTest {
                    Text("已连接").font(.caption.weight(.medium)).foregroundStyle(.white)
                } else {
                    CompactAmount(cents: context.state.cents)
                }
            } minimal: {
                Coin().frame(width: 22, height: 22).accessibilityLabel(context.state.isConnectionTest ? "记元，已连接" : "记元，已记账")
            }
            .widgetURL(context.attributes.entryURL)
            .keylineTint(.coin)
        }
        // 手表与车载默认取紧凑视图，会带出金额。声明 small 后改用锁屏视图。
        .supplementalActivityFamilies([.small])
    }
}

/// 锁屏、横幅、待机、手表与车载共用，只说明已记账，不带金额、商户和分类。
private struct LockedPayment: View {
    let test: Bool
    var body: some View {
        HStack(spacing: 10) {
            Coin().frame(width: 28, height: 28)
            Text(test ? "记元连接测试，未记账" : "已记账").font(.headline).lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(16)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - 紧凑

private struct CompactAmount: View {
    let cents: Int
    var body: some View {
        if #available(iOS 27.0, *) { AdaptiveAmount(cents: cents) } else { AmountLabel(cents: cents, limited: false) }
    }
}

/// iOS 27 起，部分场景会收窄灵动岛。
@available(iOS 27.0, *)
private struct AdaptiveAmount: View {
    @Environment(\.isDynamicIslandLimitedInWidth) private var limited
    let cents: Int
    var body: some View { AmountLabel(cents: cents, limited: limited) }
}

private struct AmountLabel: View {
    let cents: Int
    let limited: Bool
    var body: some View {
        Text(Spent.compact(cents, limited: limited))
            .font(.system(size: 14, weight: .semibold)).monospacedDigit()
            .lineLimit(1).minimumScaleFactor(0.7)
            .foregroundStyle(.white)
            .accessibilityLabel("支出 \(Spent.full(cents))")
            .privacySensitive()
    }
}

// MARK: - 展开

private struct ExpandedStatus: View {
    var test = false
    var body: some View {
        HStack(spacing: 8) {
            Coin().frame(width: 24, height: 24)
            Text(test ? "已连接" : "已记账").font(.system(size: 15, weight: .medium)).foregroundStyle(.white).fixedSize()
        }
        .frame(height: 28)
        .accessibilityElement(children: .combine)
    }
}

private struct ExpandedCategory: View {
    let state: PaymentActivity.ContentState
    var body: some View {
        Text(state.category)
            .font(.system(size: 15)).foregroundStyle(Color.soft)
            .lineLimit(1).truncationMode(.tail)
            .frame(height: 28)
            .privacySensitive()
    }
}

private struct ExpandedPayment: View {
    let state: PaymentActivity.ContentState
    let url: URL?
    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(Spent.full(state.cents))
                    .font(.system(size: 28, weight: .semibold)).monospacedDigit()
                    .minimumScaleFactor(0.45)
                    .foregroundStyle(.white)
                if !state.merchant.isEmpty {
                    Text(state.merchant).font(.system(size: 15)).foregroundStyle(Color.soft).truncationMode(.tail)
                }
            }
            .lineLimit(1)
            .privacySensitive()
            .frame(maxWidth: .infinity, alignment: .leading)
            if let url {
                Link(destination: url) {
                    Text("修改")
                        .font(.system(size: 15, weight: .semibold)).foregroundStyle(Color.coinText)
                        .fixedSize()
                        .padding(.horizontal, 18).frame(height: 44)
                        .background(Color.coin.opacity(0.22), in: .capsule)
                        .contentShape(.capsule)
                }
            }
        }
        .padding(.top, 4)
    }
}

// MARK: - 金额

private enum Spent {
    static func full(_ cents: Int) -> String {
        let value = cents.magnitude
        let yuan = (value / 100).formatted(.number.grouping(.automatic).locale(Locale(identifier: "zh_CN")))
        return "-¥\(yuan).\(pad(value % 100))"
    }

    /// 一万元以内显示到分，再大按万、亿、万亿缩写。缩写只截断不进位，完整金额在展开视图。
    static func compact(_ cents: Int, limited: Bool) -> String {
        let value = cents.magnitude, yuan = value / 100
        let units: [(size: UInt, name: String)] = [(1_000_000_000_000, "万亿"), (100_000_000, "亿"), (10_000, "万")]
        guard let unit = units.first(where: { yuan >= $0.size }) else {
            return limited && yuan >= 100 ? "-¥\(yuan)" : "-¥\(yuan).\(pad(value % 100))"
        }
        let whole = yuan / unit.size, part = yuan % unit.size * 100 / unit.size
        return "-¥\(whole)\(whole < 100 && part > 0 ? ".\(pad(part))" : "")\(unit.name)"
    }

    private static func pad(_ value: UInt) -> String { value < 10 ? "0\(value)" : "\(value)" }
}

// MARK: - 方孔钱

/// 按 AppIcon.icon/Assets/mark.svg 的比例绘制：圆边、圆角方孔，方孔逆时针偏 4 度。
private struct Coin: View {
    var body: some View { CoinShape().fill(Color.coin, style: FillStyle(eoFill: true)).aspectRatio(1, contentMode: .fit) }
}

private struct CoinShape: Shape {
    func path(in rect: CGRect) -> Path {
        let side = min(rect.width, rect.height), hole = side * 0.37
        var path = Path(ellipseIn: CGRect(x: rect.midX - side / 2, y: rect.midY - side / 2, width: side, height: side))
        path.addPath(
            Path(roundedRect: CGRect(x: -hole / 2, y: -hole / 2, width: hole, height: hole), cornerRadius: hole * 0.31, style: .continuous),
            transform: CGAffineTransform(translationX: rect.midX, y: rect.midY).rotated(by: -4 * .pi / 180)
        )
        return path
    }
}

/// 取自 Theme 的深色值，灵动岛始终为黑底。
private extension Color {
    static let coin = Color(red: 217 / 255, green: 119 / 255, blue: 87 / 255)
    static let coinText = Color(red: 235 / 255, green: 157 / 255, blue: 130 / 255)
    static let soft = Color(red: 179 / 255, green: 175 / 255, blue: 163 / 255)
}

#if PAYMENT_DEMO
/// 测试 App 专用，复用正式展开视图。外框与镜头位置仅为近似，真实边距以系统为准。
struct PaymentExpandedDemo: View {
    var state = PaymentActivity.ContentState(cents: 1800, merchant: "示例咖啡", category: "餐饮", phase: "recorded")
    var body: some View {
        VStack(spacing: 0) {
            HStack {
                ExpandedStatus()
                Spacer(minLength: 120)
                ExpandedCategory(state: state)
            }
            ExpandedPayment(state: state, url: PaymentActivity(route: String(repeating: "0", count: 32), entryID: 1).entryURL)
        }
        .padding(.horizontal, 20).padding(.vertical, 16)
        .frame(maxWidth: 371)
        .background(.black, in: .rect(cornerRadius: 44, style: .continuous))
    }
}
#endif
