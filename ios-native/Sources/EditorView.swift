import SwiftUI

struct EditorView: View {
    @Bindable var model: EditorModel
    @Environment(\.dismiss) private var dismiss
    @State private var leaving = false
    @State private var removing = false
    @State private var received = false
    @State private var picking = false
    @State private var picked: String?
    @FocusState private var focus: Field?
    @Environment(Store.self) private var store
    @Environment(\.dynamicTypeSize) private var textSize
    @ScaledMetric(relativeTo: .body) private var column = 58.0
    @ScaledMetric(relativeTo: .body) private var more = 52.0
    private enum Field { case amount, merchant, note }
    private var group: CategoryGroup? { CategoryGroup.of(model.category, chosen: store.icons[model.category]) }
    /// 金额卡片跟着分类走，还没选分类时跟着类型。
    private var tone: (ink: Color, soft: Color) { (model.category.isEmpty ? model.kind.tone : group?.tone ?? .plain).colors }

    var body: some View {
        NavigationStack {
            Form {
                if let conflict = model.conflict { ConflictSection(model: model, conflict: conflict) }
                if let error = model.error { Section { Label(error, systemImage: "exclamationmark.circle").foregroundStyle(Color.danger) }.listRowBackground(Color.card) }
                // 个人账本是默认去处，只在别的账本里提醒。
                if model.book.id != 0 {
                    Label(model.book.name, systemImage: "book.closed").font(.subheadline.weight(.medium)).foregroundStyle(Color.quiet)
                        .lineLimit(1).accessibilityLabel("所属账本：\(model.book.name)")
                        .listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 0, trailing: 4))
                }
                Section { amount }.listRowBackground(tone.soft)
                if model.receivable { Section { awaiting }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()) }
                Section {
                    categories
                    hint(model.categoryError)
                } header: { Text("常用").font(.footnote).foregroundStyle(Color.quiet) }
                    .listRowBackground(Color.clear).listRowSeparator(.hidden)

                Section {
                    row("storefront", "商家或对象", .merchant) {
                        // 编辑时单行输入，拼音组字和回车都交给系统；不在编辑时换行显示全名。
                        let shown = focus != .merchant && !model.merchant.isEmpty
                        ZStack(alignment: .leading) {
                            TextField("请填写", text: $model.merchant).foregroundStyle(shown ? Color.clear : .ink)
                                .focused($focus, equals: .merchant).submitLabel(.done).accessibilityLabel("商家或对象")
                            if shown { Text(model.merchant).lineLimit(3).allowsHitTesting(false).accessibilityHidden(true) }
                        }
                    }
                    hint(model.merchantError)
                    HStack(spacing: 14) {
                        mark("clock")
                        DatePicker("时间", selection: $model.date).environment(\.timeZone, Day.zone).environment(\.calendar, Day.calendar)
                    }
                    row("text.alignleft", "备注", .note) {
                        TextField("可不填", text: $model.note, axis: .vertical).lineLimit(1...6).focused($focus, equals: .note).accessibilityLabel("备注")
                    }
                    hint(model.noteError)
                    if model.pending {
                        Button("标为已核对", systemImage: "checkmark.circle") { focus = nil; model.markReviewed() }
                    } else if model.reviewed {
                        Text("保存后标为已核对。").font(.footnote).foregroundStyle(Color.quiet)
                    }
                } footer: { if let base = model.base { Text(verbatim: "来源：\(base.origin)") } }
                    .listRowBackground(Color.card).listRowSeparatorTint(.hairline)

                if model.base != nil, model.conflict == nil {
                    Section { Button("删除这笔", role: .destructive) { removing = true }.frame(maxWidth: .infinity) }.listRowBackground(Color.card)
                        .confirmationDialog("删除后无法恢复。", isPresented: $removing, titleVisibility: .visible) {
                            Button("删除这笔", role: .destructive) { Task { await model.delete() } }
                        }
                }
            }
            .ledgerList().listSectionSpacing(16).contentMargins(.top, 8, for: .scrollContent)
            .disabled(model.busy).scrollDismissesKeyboard(.interactively)
            .navigationTitle(model.receivable ? "待收款" : model.base == nil ? "记一笔" : "编辑流水").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消", systemImage: "xmark") { if model.dirty { leaving = true } else { dismiss() } }.disabled(model.busy)
                        .confirmationDialog("还有没保存的修改。", isPresented: $leaving, titleVisibility: .visible) {
                            Button("放弃修改", role: .destructive) { dismiss() }
                            Button("继续编辑", role: .cancel) {}
                        }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button { focus = nil; Task { await model.save() } } label: {
                        if model.busy { ProgressView() } else { Label("保存", systemImage: "checkmark") }
                    }.buttonStyle(.glassProminent).disabled(model.busy || model.conflict != nil || picked != nil)
                }
            }
        }
        .tint(.clay)
        .sheet(isPresented: $picking, onDismiss: { if let picked { withAnimation(.snappy) { model.category = picked } }; picked = nil }) { CategoryPicker(model: model, picked: $picked) }
        .sheet(isPresented: Binding(get: { model.duplicate != nil }, set: { if !$0 { model.cancelDuplicate() } })) { DuplicateView(model: model) }
        .interactiveDismissDisabled(model.dirty || model.busy)
        .onChange(of: focus) { old, _ in if old == .merchant { model.suggestCategory() } }
        .onAppear { if model.base == nil, model.amount.isEmpty { focus = .amount } }
    }

    private var amount: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                chip
                Spacer()
                if !model.receivable { kinds }
            }
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("¥").font(.system(size: 30, weight: .medium, design: .serif))
                TextField("金额", text: $model.amount, prompt: Text("0.00").foregroundStyle(tone.ink.opacity(0.4)))
                    .font(.system(size: 54, weight: .medium, design: .serif)).keyboardType(.decimalPad)
                    .focused($focus, equals: .amount).minimumScaleFactor(0.5).accessibilityLabel("金额")
            }.foregroundStyle(tone.ink)
            hint(model.amountError)
            if received, model.kind == .income {
                Text("已改为收入，时间为现在，保存后生效。").font(.footnote).foregroundStyle(tone.ink)
            }
        }.padding(.vertical, 6)
    }

    /// 当前分类，点开可换。
    private var chip: some View {
        Button { focus = nil; picking = true } label: {
            HStack(spacing: 9) {
                if model.category.isEmpty {
                    Image(systemName: model.kind.symbol).font(.system(size: 15, weight: .medium)).frame(width: 36, height: 36).background(tone.soft, in: .circle)
                } else { CategoryIcon(model.category, size: 36, selected: true) }
                Text(model.category.isEmpty ? "选分类" : model.category).fontWeight(.semibold).lineLimit(1)
                Image(systemName: "chevron.down").font(.caption.weight(.semibold))
            }
            .foregroundStyle(tone.ink).padding(.leading, 5).padding(.trailing, 14).frame(minHeight: 46).background(Color.card, in: .capsule).contentShape(.capsule)
        }
        .buttonStyle(.plain).accessibilityLabel("分类").accessibilityValue(model.category.isEmpty ? "未选择" : model.category)
    }

    /// 类型点开再选，误触不会直接改掉。
    private var kinds: some View {
        Menu {
            ForEach(model.kinds) { kind in
                Toggle(isOn: Binding(get: { model.kind == kind }, set: { _ in focus = nil; withAnimation(.snappy) { model.change(to: kind) } })) {
                    Text(kind.name)
                    Text(kind.hint)
                    // 系统菜单会把符号统一染色，这里保留各类型自己的颜色。
                    if let icon = UIImage(systemName: kind.symbol)?.withTintColor(UIColor(kind.tone.colors.ink), renderingMode: .alwaysOriginal) { Image(uiImage: icon) }
                }
            }
        } label: {
            HStack(spacing: 8) {
                Image(systemName: model.kind.symbol).font(.footnote.weight(.semibold)).foregroundStyle(model.kind.tone.colors.ink)
                Text(model.kind.name).fontWeight(.medium).foregroundStyle(Color.ink)
                Image(systemName: "chevron.down").font(.caption.weight(.semibold)).foregroundStyle(Color.quiet)
            }
            .padding(.horizontal, 16).frame(minHeight: 44).background(Color.card, in: .capsule).contentShape(.capsule)
        }
        .buttonStyle(.plain).menuOrder(.fixed)
        .accessibilityLabel("类型").accessibilityValue(model.kind.name)
    }

    /// 最常用的四个直接点，其余进“更多”。选中别的分类时这里不换位置，结果看金额上方。
    private var categories: some View {
        // 平时一行五格占满，字号放大后按宽度换行，图标不会重叠。
        LazyVGrid(columns: textSize > .large ? [GridItem(.adaptive(minimum: column), spacing: 4, alignment: .top)] : Array(repeating: GridItem(.flexible(), spacing: 4, alignment: .top), count: 5), spacing: 14) {
            ForEach(model.quickCategories, id: \.self) { name in
                let on = name == model.category
                Button { focus = nil; withAnimation(.snappy) { model.category = name } } label: {
                    CategoryCell(title: name, on: on) { CategoryIcon(name, size: 52, selected: on) }
                }.accessibilityAddTraits(on ? .isSelected : [])
            }
            Button { focus = nil; picking = true } label: {
                CategoryCell(title: "更多") {
                    Image(systemName: "chevron.right").font(.system(size: 19, weight: .medium)).foregroundStyle(Color.quiet)
                        .frame(width: more, height: more).background(Color.card, in: .circle).overlay { Circle().strokeBorder(Color.hairline) }
                }
            }.accessibilityLabel("更多分类")
        }
        .buttonStyle(.plain).listRowInsets(EdgeInsets(top: 2, leading: 0, bottom: 4, trailing: 0))
        .accessibilityElement(children: .contain).accessibilityLabel("常用分类")
    }

    private func mark(_ symbol: String) -> some View {
        Image(systemName: symbol).foregroundStyle(Color.quiet).frame(width: 22).accessibilityHidden(true)
    }
    /// 小标签在上、内容在下，整行都能点进输入。
    private func row(_ symbol: String, _ label: String, _ field: Field, @ViewBuilder content: () -> some View) -> some View {
        HStack(spacing: 14) {
            mark(symbol)
            VStack(alignment: .leading, spacing: 2) {
                Text(label).font(.footnote).foregroundStyle(Color.quiet).accessibilityHidden(true)
                content().foregroundStyle(Color.ink)
            }
        }.contentShape(.rect).onTapGesture { focus = field }
    }

    /// 还没收到的钱。确认到账只改草稿，保存才写入账本。
    private var awaiting: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(model.base == nil ? "保存后不计入收入。钱已收到就点“确认到账”。" : "还没到账，不计入收入。收到后点“确认到账”，再保存。")
                .font(.subheadline).foregroundStyle(Color.warnInk).fixedSize(horizontal: false, vertical: true)
            Button { focus = nil; withAnimation(.snappy) { model.receiveNow(); received = true } } label: {
                Text("确认到账").fontWeight(.semibold).frame(maxWidth: .infinity, minHeight: 32)
            }.buttonStyle(.bordered).buttonBorderShape(.capsule).tint(.clayText).disabled(model.conflict != nil)
        }
        .padding(16).frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.warnSoft, in: .rect(cornerRadius: 20, style: .continuous))
    }

    @ViewBuilder private func hint(_ text: String?) -> some View {
        if model.tried, let text { Text(text).font(.footnote).foregroundStyle(Color.danger).frame(maxWidth: .infinity, alignment: .leading) }
    }
}

/// 一分钟内已有同额流水时，先并排核对，再由用户决定。
private struct DuplicateView: View {
    let model: EditorModel
    /// 关闭动画期间提示已经清空，继续显示最后一次的内容。
    @State private var shown: EditorModel.Duplicate?

    var body: some View {
        NavigationStack {
            Form {
                if let item = model.duplicate ?? shown {
                    let old = item.notice.duplicate
                    Section {
                        row(old.fields, from: old.origin)
                    } header: {
                        VStack(alignment: .leading, spacing: 16) {
                            Text("一分钟内已有一笔相同金额的\(old.kind.name)，请核对是不是同一笔。").font(.body).fixedSize(horizontal: false, vertical: true)
                            Text("已有流水").font(.subheadline.weight(.medium))
                        }.foregroundStyle(Color.quiet).textCase(nil).padding(.bottom, 4)
                    }.listRowBackground(Color.card)
                    Section {
                        row(item.fields, from: "本机")
                    } header: { Text("正在记的这笔").font(.subheadline.weight(.medium)).foregroundStyle(Color.quiet).textCase(nil).padding(.bottom, 4) }
                        .listRowBackground(Color.card)
                }
            }
            .ledgerList().listSectionSpacing(20)
            .navigationTitle("可能重复记账").navigationBarTitleDisplayMode(.inline)
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 4) {
                    Button { Task { await model.keepBoth() } } label: {
                        ZStack { if model.busy { ProgressView() } else { Text("两笔都记").fontWeight(.semibold) } }.frame(maxWidth: .infinity, minHeight: 38)
                    }.buttonStyle(.glassProminent)
                    Button { model.cancelDuplicate() } label: {
                        Text("返回编辑").fontWeight(.medium).foregroundStyle(Color.clayText).frame(maxWidth: .infinity, minHeight: 44).contentShape(.rect)
                    }.buttonStyle(.plain)
                }
                .disabled(model.busy).padding(.horizontal, 20).padding(.top, 8).background(Color.page)
            }
        }
        .tint(.clay).presentationDetents([.medium, .large])
        .interactiveDismissDisabled(model.busy)
        .onAppear { shown = model.duplicate }
        .onChange(of: model.duplicate?.notice) { if let next = model.duplicate { shown = next } }
    }

    private func row(_ item: Fields, from origin: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 12) {
                Text(verbatim: item.merchant).font(.body.weight(.medium))
                Spacer(minLength: 0)
                Text(verbatim: item.signed).font(.body.weight(.semibold)).monospacedDigit().layoutPriority(1)
            }.foregroundStyle(Color.ink)
            Group {
                Text(verbatim: "\(Day.name(item.day)) \(item.clock) · \(item.category)")
                Text(verbatim: origin)
            }.font(.footnote).foregroundStyle(Color.quiet)
        }
        .fixedSize(horizontal: false, vertical: true).padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

private struct ConflictSection: View {
    let model: EditorModel
    let conflict: EditorModel.Conflict
    var body: some View {
        Section {
            switch conflict {
            case .deleted:
                Label("这笔流水已在别处删除", systemImage: "exclamationmark.circle").font(.headline).foregroundStyle(Color.warnInk)
                Text("你填写的内容还在，可以另存为一笔新流水。")
                Button("另存为新流水") { Task { await model.saveAsNew() } }.fontWeight(.semibold)
            case .changed(let now):
                Label("这笔流水已在别处修改", systemImage: "exclamationmark.circle").font(.headline).foregroundStyle(Color.warnInk)
                ForEach(rows(now), id: \.0) { row in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(row.0).font(.footnote.weight(.semibold)).foregroundStyle(Color.warnInk)
                        Text("最新：\(row.1)"); Text("你填的：\(row.2)")
                    }.font(.subheadline)
                }
                Button("使用最新内容") { model.useLatest() }.fontWeight(.semibold)
                Button("用我填的覆盖") { Task { await model.overwrite() } }
            }
        }.listRowBackground(Color.warnSoft)
    }
    private func rows(_ now: Entry) -> [(String, String, String)] {
        let mine = model.fields
        return [("类型", now.kind.name, mine.kind.name), ("金额", Money.full(now.cents), mine.cents > 0 ? Money.full(mine.cents) : "未填写"),
                ("商家或对象", now.merchant, mine.merchant), ("分类", now.category, mine.category),
                ("时间", String(now.time.prefix(16)).replacingOccurrences(of: "T", with: " "), String(mine.time.prefix(16)).replacingOccurrences(of: "T", with: " ")),
                ("备注", now.note.isEmpty ? "无" : now.note, mine.note.isEmpty ? "无" : mine.note)].filter { $0.1 != $0.2 }
    }
}
