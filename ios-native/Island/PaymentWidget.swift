import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

#if !PAYMENT_DEMO
@main
#endif
struct PaymentWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PaymentActivity.self) { context in
            LockedPayment(state: context.state)
                .widgetURL(context.attributes.destinationURL(for: context.state))
        } dynamicIsland: { context in
            let targetURL = context.attributes.destinationURL(for: context.state)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    ExpandedStatus(state: context.state)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if !context.state.isConnectionTest {
                        ExpandedMeta(state: context.state)
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Group {
                        if context.state.isConnectionTest {
                            Text("灵动岛测试，未写入账本")
                                .font(.subheadline)
                                .foregroundStyle(Color.soft)
                        } else {
                            ExpandedBody(
                                state: context.state,
                                url: targetURL,
                                editURL: context.attributes.editEntryURL(for: context.state)
                            )
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.top, 2)
                    .padding(.bottom, 8)
                }
            } compactLeading: {
                Coin()
                    .frame(width: 22, height: 22)
                    .opacity(context.state.isAnalyzing ? 0.85 : 1)
                    .accessibilityLabel("记元")
            } compactTrailing: {
                CompactTrailing(state: context.state)
            } minimal: {
                Coin()
                    .frame(width: 22, height: 22)
                    .accessibilityLabel("记元")
            }
            .widgetURL(targetURL)
            .keylineTint(context.state.isDuplicate || context.state.phase == "pending" ? .amber : .coin)
        }
        // 手表与车载默认取紧凑视图，会带出金额。声明 small 后改用锁屏隐私视图。
        .supplementalActivityFamilies([.small])
    }
}

/// 锁屏、横幅、待机、手表与车载共用，不暴露具体金额与商户，保护隐私。
private struct LockedPayment: View {
    let state: PaymentActivity.ContentState
    var label: String {
        switch state.phase {
        case "connectionTest": return "记元连接测试，未记账"
        case "analyzing": return "正在识图…"
        case "duplicate": return "发现相近流水，轻点查看"
        case "pending": return "待支付订单，未入账"
        case "refund": return "退款记录，轻点核对"
        case "review": return "识图完成，轻点核对"
        case "undone": return "已撤回刚记的流水"
        case "failed": return "识图未完成，轻点重试"
        case "invalid": return "未识别到交易"
        default: return "已记账 · 轻点修改"
        }
    }

    var body: some View {
        HStack(spacing: 10) {
            Coin().frame(width: 26, height: 26)
            Text(label).font(.subheadline.weight(.semibold)).lineLimit(1)
            Spacer(minLength: 0)
            if let model = state.model, !model.isEmpty, !state.isConnectionTest {
                Text(model)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - 紧凑态

private struct CompactTrailing: View {
    let state: PaymentActivity.ContentState
    var body: some View {
        switch state.phase {
        case "connectionTest":
            Text("已连接").font(.caption.weight(.medium)).foregroundStyle(.white)
        case "analyzing":
            HStack(spacing: 4) {
                Image(systemName: "sparkles")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(Color.coinText)
                Text("识图")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(.white)
            }
        case "recorded":
            CompactAmount(cents: state.cents, kind: state.kind)
        case "duplicate":
            Text("重复")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Color.amber)
        case "pending":
            Text("待付")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Color.amber)
        case "refund":
            Text("退款")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Color.amber)
        case "review":
            Text("核对")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Color.coinText)
        case "undone":
            Text("已撤回")
                .font(.caption.weight(.medium))
                .foregroundStyle(Color.soft)
        case "failed", "invalid":
            Text("未记")
                .font(.caption.weight(.medium))
                .foregroundStyle(Color.dangerSoft)
        default:
            CompactAmount(cents: state.cents, kind: state.kind)
        }
    }
}

private struct CompactAmount: View {
    let cents: Int
    let kind: String?
    var body: some View {
        if #available(iOS 27.0, *) {
            AdaptiveAmount(cents: cents, kind: kind)
        } else {
            AmountLabel(cents: cents, kind: kind, limited: false)
        }
    }
}

@available(iOS 27.0, *)
private struct AdaptiveAmount: View {
    @Environment(\.isDynamicIslandLimitedInWidth) private var limited
    let cents: Int
    let kind: String?
    var body: some View { AmountLabel(cents: cents, kind: kind, limited: limited) }
}

private struct AmountLabel: View {
    let cents: Int
    let kind: String?
    let limited: Bool
    var body: some View {
        Text(Spent.compact(cents, kind: kind, limited: limited))
            .font(.system(size: 14, weight: .semibold)).monospacedDigit()
            .lineLimit(1).minimumScaleFactor(0.7)
            .foregroundStyle(Spent.isPositive(kind) ? Color.coinText : .white)
            .privacySensitive()
    }
}

// MARK: - 展开态顶栏

private struct ExpandedStatus: View {
    let state: PaymentActivity.ContentState

    private var title: String {
        switch state.phase {
        case "connectionTest": return "已连接"
        case "analyzing": return "正在识图"
        case "duplicate": return "已有相近流水"
        case "pending": return "待支付 · 未入账"
        case "refund": return "退款记录"
        case "review": return "请核对"
        case "invalid": return "未识别到交易"
        case "undone": return "已撤回"
        case "failed": return "识图未完成"
        default: return "已记账"
        }
    }

    private var tint: Color {
        switch state.phase {
        case "duplicate", "pending", "refund": return .amber
        case "failed": return .dangerSoft
        case "undone", "invalid": return .soft
        default: return .white
        }
    }

    var body: some View {
        HStack(spacing: 6) {
            Coin().frame(width: 20, height: 20)
            Text(title)
                .font(.system(size: 13.5, weight: .semibold))
                .foregroundStyle(tint)
                .fixedSize()
        }
        .padding(.leading, 4)
        .frame(height: 24)
        .accessibilityElement(children: .combine)
    }
}

private struct ExpandedMeta: View {
    let state: PaymentActivity.ContentState

    private var text: String {
        [state.category, state.model]
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: " · ")
    }

    var body: some View {
        if !text.isEmpty {
            Text(text)
                .font(.system(size: 11.5, weight: .medium))
                .foregroundStyle(Color.soft)
                .lineLimit(1)
                .minimumScaleFactor(0.75)
                .allowsTightening(true)
                .truncationMode(.tail)
                .padding(.trailing, 4)
                .frame(height: 24)
                .privacySensitive()
        }
    }
}

// MARK: - 展开态主内容（小布记账式：一眼看清结果 + 点灵动岛直达修改 + 岛内快捷撤回/确认）

private struct ExpandedBody: View {
    let state: PaymentActivity.ContentState
    let url: URL?
    let editURL: URL?

    var body: some View {
        switch state.phase {
        case "analyzing":
            HStack(spacing: 10) {
                ProgressView()
                    .tint(Color.coinText)
                    .controlSize(.small)
                Text(state.detail ?? "正在用 AI 识别屏幕中的交易…")
                    .font(.system(size: 14))
                    .foregroundStyle(Color.soft)
                    .lineLimit(1)
                Spacer(minLength: 0)
            }
            .padding(.top, 6)

        case "undone":
            HStack(spacing: 10) {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(Color.coinText)
                Text(state.detail ?? "已撤回这笔流水")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                Spacer(minLength: 0)
                Button(intent: DismissCaptureIslandIntent()) {
                    Text("收起")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(Color.soft)
                        .padding(.horizontal, 12)
                        .frame(height: 32)
                        .background(.white.opacity(0.12), in: .capsule)
                }
                .buttonStyle(.plain)
            }
            .padding(.top, 6)

        case "failed", "invalid":
            HStack(spacing: 10) {
                Text(state.phase == "invalid" ? "当前画面未识别到有效交易" : (state.detail ?? "请检查模型设置后重试"))
                    .font(.system(size: 13))
                    .foregroundStyle(Color.soft)
                    .lineLimit(2)
                    .privacySensitive()
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let url, state.isFailed {
                    let hasEntry = (state.entryID ?? 0) > 0
                    Link(destination: url) {
                        Text(hasEntry ? "查看" : "设置")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(Color.coinText)
                            .fixedSize()
                            .padding(.horizontal, 14)
                            .frame(height: 36)
                            .background(Color.coin.opacity(0.22), in: .capsule)
                    }
                }
            }
            .padding(.top, 6)

        case "duplicate":
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(Spent.full(state.cents, kind: state.kind))
                        .font(.system(size: 24, weight: .semibold, design: .serif)).monospacedDigit()
                        .minimumScaleFactor(0.55)
                        .foregroundStyle(.white)
                    Text(state.merchant.isEmpty ? (state.detail ?? "1 分钟内已记过") : "\(state.merchant) · \(state.clock ?? "已记")")
                        .font(.system(size: 12.5))
                        .foregroundStyle(Color.soft)
                }
                .lineLimit(1)
                .privacySensitive()
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 6) {
                    if let editTarget = editURL ?? url {
                        Link(destination: editTarget) {
                            Text("改原笔")
                                .font(.system(size: 12.5, weight: .medium))
                                .foregroundStyle(.white)
                                .fixedSize()
                                .padding(.horizontal, 11)
                                .frame(height: 34)
                                .background(.white.opacity(0.14), in: .capsule)
                        }
                    }
                    if state.canConfirm == true, let cid = state.captureID, !cid.isEmpty {
                        Button(intent: ConfirmPendingCaptureIntent(captureID: cid)) {
                            Text("仍记一笔")
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundStyle(.white)
                                .fixedSize()
                                .padding(.horizontal, 12)
                                .frame(height: 34)
                                .background(Color.coin, in: .capsule)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(.top, 2)

        case "pending", "refund", "review":
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    if state.cents > 0 {
                        Text(Spent.full(state.cents, kind: state.kind))
                            .font(.system(size: 24, weight: .semibold, design: .serif)).monospacedDigit()
                            .minimumScaleFactor(0.55)
                            .foregroundStyle(.white)
                    }
                    let subtitle = !state.merchant.isEmpty
                        ? state.merchant
                        : (state.detail ?? "点开核对明细")
                    Text(subtitle)
                        .font(.system(size: 12.5))
                        .foregroundStyle(Color.soft)
                }
                .lineLimit(1)
                .privacySensitive()
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 6) {
                    if let url {
                        Link(destination: url) {
                            Text("修改")
                                .font(.system(size: 12.5, weight: .medium))
                                .foregroundStyle(.white)
                                .fixedSize()
                                .padding(.horizontal, 12)
                                .frame(height: 34)
                                .background(.white.opacity(0.14), in: .capsule)
                        }
                    }
                    if state.canConfirm == true, let cid = state.captureID, !cid.isEmpty {
                        Button(intent: ConfirmPendingCaptureIntent(captureID: cid)) {
                            Text(state.phase == "pending" ? "已付记账" : "记一笔")
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundStyle(.white)
                                .fixedSize()
                                .padding(.horizontal, 12)
                                .frame(height: 34)
                                .background(Color.coin, in: .capsule)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(.top, 2)

        default:
            // recorded（默认已记账态）
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(Spent.full(state.cents, kind: state.kind))
                        .font(.system(size: 25, weight: .semibold, design: .serif)).monospacedDigit()
                        .minimumScaleFactor(0.5)
                        .foregroundStyle(Spent.isPositive(state.kind) ? Color.coinText : .white)
                    let line = [state.merchant, state.clock]
                        .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
                        .filter { !$0.isEmpty }
                        .joined(separator: " · ")
                    if !line.isEmpty {
                        Text(line)
                            .font(.system(size: 12.5))
                            .foregroundStyle(Color.soft)
                            .truncationMode(.tail)
                    }
                }
                .lineLimit(1)
                .privacySensitive()
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 6) {
                    if let eid = state.entryID, eid > 0, let ver = state.entryVersion {
                        Button(intent: UndoCaptureEntryIntent(entryID: eid, entryVersion: ver)) {
                            Text("撤回")
                                .font(.system(size: 12.5, weight: .medium))
                                .foregroundStyle(Color.soft)
                                .fixedSize()
                                .padding(.horizontal, 12)
                                .frame(height: 34)
                                .background(.white.opacity(0.12), in: .capsule)
                        }
                        .buttonStyle(.plain)
                    }
                    if let url {
                        Link(destination: url) {
                            Text("修改")
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundStyle(Color.coinText)
                                .fixedSize()
                                .padding(.horizontal, 14)
                                .frame(height: 34)
                                .background(Color.coin.opacity(0.24), in: .capsule)
                                .contentShape(.capsule)
                        }
                    }
                }
            }
            .padding(.top, 2)
        }
    }
}

// MARK: - 金额

private enum Spent {
    static func isPositive(_ kind: String?) -> Bool {
        kind == "income" || kind == "refund"
    }

    static func prefix(_ kind: String?) -> String {
        switch kind {
        case "income", "refund": return "+¥"
        case "transfer", "receivable": return "¥"
        default: return "-¥"
        }
    }

    static func full(_ cents: Int, kind: String?) -> String {
        let value = cents.magnitude
        let yuan = (value / 100).formatted(.number.grouping(.automatic).locale(Locale(identifier: "zh_CN")))
        return "\(prefix(kind))\(yuan).\(pad(value % 100))"
    }

    static func compact(_ cents: Int, kind: String?, limited: Bool) -> String {
        let value = cents.magnitude, yuan = value / 100
        let sign = prefix(kind)
        let units: [(size: UInt, name: String)] = [(1_000_000_000_000, "万亿"), (100_000_000, "亿"), (10_000, "万")]
        guard let unit = units.first(where: { yuan >= $0.size }) else {
            return limited && yuan >= 100 ? "\(sign)\(yuan)" : "\(sign)\(yuan).\(pad(value % 100))"
        }
        let whole = yuan / unit.size, part = yuan % unit.size * 100 / unit.size
        return "\(sign)\(whole)\(whole < 100 && part > 0 ? ".\(pad(part))" : "")\(unit.name)"
    }

    private static func pad(_ value: UInt) -> String { value < 10 ? "0\(value)" : "\(value)" }
}

// MARK: - 方孔钱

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

/// 灵动岛始终为纯黑底。
private extension Color {
    static let coin = Color(red: 217 / 255, green: 119 / 255, blue: 87 / 255)
    static let coinText = Color(red: 235 / 255, green: 157 / 255, blue: 130 / 255)
    static let amber = Color(red: 232 / 255, green: 199 / 255, blue: 127 / 255)
    static let dangerSoft = Color(red: 242 / 255, green: 154 / 255, blue: 163 / 255)
    static let soft = Color(red: 179 / 255, green: 175 / 255, blue: 163 / 255)
}
