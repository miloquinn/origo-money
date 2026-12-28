import SwiftUI

extension Color {
    init(_ light: UInt32, _ dark: UInt32) {
        func ui(_ v: UInt32) -> UIColor {
            UIColor(red: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1)
        }
        self.init(uiColor: UIColor { $0.userInterfaceStyle == .dark ? ui(dark) : ui(light) })
    }
    static let page = Color(0xFAF9F5, 0x262624)
    static let card = Color(0xFFFFFF, 0x30302E)
    static let ink = Color(0x1A1918, 0xF5F4EE)
    static let quiet = Color(0x69665D, 0xB3AFA3)
    static let hairline = Color(0xE6E3D8, 0x403F3B)
    static let track = Color(0xF1EFE7, 0x393835)
    static let clay = Color(0xC6613F, 0xD97757)
    static let clayText = Color(0xA04526, 0xEB9D82)
    static let mark = Color(0xCF6F4B, 0xD97757)
    static let markSoft = Color(0xE6D3C6, 0x655047)
    static let warnSoft = Color(0xF6ECD2, 0x41371F)
    static let warnInk = Color(0x6F500F, 0xE8C77F)
    static let danger = Color(0xA32036, 0xF29AA3)
    /// 分类图的固定顺序，相邻两色经过色觉障碍校验，改动要重新校验。
    static let series = [Color(0xCF6F4B, 0xD97757), Color(0x2F7FC4, 0x4A94D8), Color(0xD39A1C, 0xBF8D1F), Color(0x8A4AA0, 0xA96BC4), Color(0x0F9D88, 0x17A08A)]
    static let rest = Color(0xB9B5A7, 0x7A776E)
}

extension View {
    func card() -> some View {
        padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.card, in: .rect(cornerRadius: 24, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(Color.hairline, lineWidth: 0.5) }
    }
    func ledgerList() -> some View { scrollContentBackground(.hidden).background(Color.page) }
}

struct EntryRow: View {
    let entry: Entry
    var showsDay = false
    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(entry.merchant).font(.body.weight(.medium)).lineLimit(1)
                Text([showsDay ? Day.name(entry.day) : entry.clock, entry.category, showsDay ? "" : entry.note].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.footnote).foregroundStyle(Color.quiet).lineLimit(1)
            }
            Spacer(minLength: 0)
            VStack(alignment: .trailing, spacing: 3) {
                Text(entry.fields.signed).font(.body.weight(.semibold)).monospacedDigit()
                    .foregroundStyle(entry.kind == .transfer ? Color.quiet : entry.kind == .expense ? .ink : .clayText)
                if entry.kind != .expense { Text(entry.kind.name).font(.footnote).foregroundStyle(Color.quiet) }
            }.layoutPriority(1)
        }
        .foregroundStyle(Color.ink).contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}
