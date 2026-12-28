import SwiftUI

struct ReceivableStrip: View {
    @Environment(Store.self) private var store
    var body:some View {
        let items=store.entries.filter{$0.fields.receivable}
        if !items.isEmpty {
            let title=items.count==1 ? items[0].merchant : "\(items.count) 笔"
            let strip =
                HStack(spacing:8){
                    Label("待收款",systemImage:"clock").foregroundStyle(Color.warnInk)
                    Text(title).lineLimit(1).foregroundStyle(Color.quiet).layoutPriority(-1)
                    Spacer(minLength:0)
                    Text(Money.full(items.reduce(0){$0+$1.cents})).monospacedDigit().fontWeight(.semibold).foregroundStyle(Color.ink)
                    Image(systemName:items.count == 1 ? "chevron.right" : "chevron.down").font(.caption2).foregroundStyle(Color.quiet)
                }.font(.subheadline).padding(.horizontal,12).frame(minHeight:46)
                    .background(Color.warnSoft.opacity(0.6),in:RoundedRectangle(cornerRadius:14))
            if items.count==1 {
                Button { store.edit(items[0]) } label: { strip }.buttonStyle(.plain)
            } else {
                Menu {
                    ForEach(items) { item in
                        Button(item.merchant+"  "+Money.full(item.cents)) {store.edit(item)}
                    }
                } label: { strip }.buttonStyle(.plain)
            }
        }
    }
}
