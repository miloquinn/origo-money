package xin.origo.money

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneOffset
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.shape.MochiRoundedRectangle

private enum class Ask { Leave, Delete, Date, Time }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(model: MoneyModel, e: Editor) {
    var ask by rememberSaveable { mutableStateOf<Ask?>(null) }
    val focus = LocalFocusManager.current
    val c = MaterialTheme.colorScheme
    fun leave() { if (e.busy) return; if (e.dirty) ask = Ask.Leave else model.editor = null }
    BackHandler(model.editor != null) { leave() }

    var received by remember(e) { mutableStateOf(false) }
    var picking by remember(e) { mutableStateOf(false) }

    // 选分类时，读屏不再读到后面的页面。
    Box(if (picking) Modifier.clearAndSetSemantics {} else Modifier) { EditSheet(if (e.receivable) "待收款" else if (e.base == null) "记一笔" else "编辑流水", "保存", e.busy, { leave() }, { e.save() }, enabled = e.conflict == null) {
        // 个人账本是默认去处，只在别的账本里提醒。
        if (e.book.id != 0L) Text("所属账本：${model.book.name}", fontSize = 14.sp, color = c.onSurfaceVariant)
        e.conflict?.let { ConflictCard(model, e, it) }
        e.error?.let { Notice(it, error = true) }
        if (e.receivable) Awaiting(e) { focus.clearFocus(); e.receiveNow(); received = true }
        AmountHero(e, received && e.kind == Kind.Income) { focus.clearFocus(); picking = true }
        QuickCategories(e) { focus.clearFocus(); picking = true }
        Panel(padding = PaddingValues(0.dp)) {
            StackField(Icons.Shop, "商家或对象", e.merchant, { e.merchant = it }, e.merchantError.takeIf { e.tried }, !e.busy, "请填写", lines = 3, single = true) { e.suggestCategory() }
            SettingRule()
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val text = Day.text(e.time)
                Icon(Icons.Clock, null, Modifier.padding(end = 14.dp).size(22.dp), tint = c.onSurfaceVariant)
                Text("时间", fontSize = 16.sp, color = c.onSurface, maxLines = 1, softWrap = false)
                // 字号放大后放不下时，时刻换到下一行，日期本身不折断。
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    Pick(Day.name(text.take(10), e.time.year != Day.now().year), "修改日期", !e.busy) { focus.clearFocus(); ask = Ask.Date }
                    Pick(text.drop(11).take(5), "修改时间", !e.busy) { focus.clearFocus(); ask = Ask.Time }
                }
            }
            SettingRule()
            StackField(Icons.Note, "备注", e.note, { e.note = it }, e.noteError, !e.busy, "可不填", lines = 6)
        }
        if (e.pending) SecondaryButton("标为已核对", enabled = !e.busy) { focus.clearFocus(); e.markReviewed() }
        else if (e.reviewed) Text("保存后标为已核对。", fontSize = 14.sp, color = c.onSurfaceVariant)
        e.base?.let { base ->
            SettingNote("来源：${base.sourceDetail}")
            if (e.conflict == null) ActionText({ focus.clearFocus(); ask = Ask.Delete }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !e.busy) { Text("删除这笔", color = c.error, fontWeight = FontWeight.SemiBold) }
        }
    } }

    if (picking) CategorySheet(e) { picking = false }

    e.duplicate?.let { DuplicateDialog(e, it) }

    when (ask) {
        Ask.Leave -> Confirm("放弃修改？", "还有没保存的内容。", "放弃修改", "继续编辑", { ask = null }) { model.editor = null }
        Ask.Delete -> Confirm("删除这笔流水？", "删除后无法恢复。", "删除", "保留", { ask = null }) { e.delete() }
        Ask.Date -> {
            val state = rememberDatePickerState(e.time.toLocalDate().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
            DatePickerDialog({ ask = null }, { ActionText({
                state.selectedDateMillis?.let { e.time = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().atTime(e.time.toLocalTime()) }; ask = null
            }) { Text("确定") } }, dismissButton = { ActionText({ ask = null }) { Text("取消") } }) { DatePicker(state) }
        }
        Ask.Time -> {
            val state = rememberTimePickerState(e.time.hour, e.time.minute, true)
            AlertDialog({ ask = null }, { ActionText({
                if (state.hour != e.time.hour || state.minute != e.time.minute) e.time = e.time.withHour(state.hour).withMinute(state.minute).withSecond(0)
                ask = null
            }) { Text("确定") } }, dismissButton = { ActionText({ ask = null }) { Text("取消") } }, text = { TimePicker(state) })
        }
        null -> {}
    }
}

/** 盖在正文上的编辑页，手机全屏，宽屏居中。 */
@Composable
fun EditSheet(title: String, action: String, busy: Boolean, leave: () -> Unit, save: () -> Unit, enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val focus = LocalFocusManager.current
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .4f)).clickable(remember { MutableInteractionSource() }, null) { leave() }, Alignment.Center) {
        val wide = maxWidth >= 720.dp
        Surface(Modifier.clickable(remember { MutableInteractionSource() }, null) { focus.clearFocus() }.then(if (wide) Modifier.imePadding().widthIn(max = 560.dp).fillMaxHeight(.9f) else Modifier.fillMaxSize()),
            shape = if (wide) RoundedCornerShape(32.dp) else RectangleShape, color = c.background) {
            Column(if (wide) Modifier else Modifier.statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon({ leave() }, enabled = !busy) { Icon(Icons.Close, "取消") }
                    Text(title, Modifier.weight(1f).padding(start = 4.dp), style = Serif.copy(fontSize = 22.sp))
                    PrimaryButton(action, enabled = enabled, busy = busy, compact = true) { focus.clearFocus(); save() }
                }
                val scroll = rememberScrollState()
                // 内容滚到顶栏下面时才画分隔线。
                MochiHorizontalDivider(color = if (scroll.canScrollBackward) c.outlineVariant else Color.Transparent)
                // 只让滚动区避开键盘，页面本身不被挤压。
                Column(Modifier.weight(1f).then(if (wide) Modifier else Modifier.imePadding()).verticalScroll(scroll).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
fun Confirm(title: String, text: String, yes: String, no: String, close: () -> Unit, act: () -> Unit) {
    // 各按钮各自响应点击，不允许从取消滑到删除时触发。
    AlertDialog(close, { ActionText({ close(); act() }) { Text(yes, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { ActionText(close) { Text(no) } }, shape = CardShape, containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text(title) }, text = { Text(text) })
}

/** 新增时发现相近的一笔，两边对照后由用户决定。关闭就回到编辑页，内容不变。 */
@Composable
private fun DuplicateDialog(e: Editor, ask: Editor.DuplicateAsk) {
    val c = MaterialTheme.colorScheme
    val old = ask.found.existing
    AlertDialog({ e.dismissDuplicate() }, { ActionText({ e.keepBoth() }) { Text("两笔都记", fontWeight = FontWeight.SemiBold) } },
        dismissButton = { ActionText({ e.dismissDuplicate() }) { Text("取消") } }, shape = CardShape, containerColor = c.surfaceContainerLow,
        title = { Text("可能重复记账") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("账本里已有一笔金额相同、时间相近的流水。")
                DuplicateSide("已有", old.fields, old.sourceDetail)
                MochiHorizontalDivider(color = c.outlineVariant)
                DuplicateSide("本笔", ask.data, listOf("本机", e.deviceName).filter { it.isNotBlank() }.joinToString(" · "))
            }
        })
}

@Composable
private fun DuplicateSide(label: String, f: Fields, device: String) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 13.sp, color = c.onSurfaceVariant)
        Text(f.merchant, fontSize = 16.sp, color = c.onSurface, fontWeight = FontWeight.SemiBold)
        Text(f.signed, fontSize = 16.sp, color = c.onSurface)
        Text("${Day.name(f.day, f.day.take(4) != Day.today.take(4))} ${f.clock}", fontSize = 14.sp, color = c.onSurfaceVariant)
        Text(device, fontSize = 14.sp, color = c.onSurfaceVariant)
    }
}

private val Kind.icon get() = when (this) {
    Kind.Expense -> Icons.Out
    Kind.Income -> Icons.In
    Kind.Refund, Kind.SalesReturn -> shapes.getValue(CategoryGroup.Refund)
    Kind.Transfer -> shapes.getValue(CategoryGroup.Transfer)
}
private val Kind.tone get() = when (this) {
    Kind.Expense -> CategoryTone.Clay
    Kind.Income -> CategoryTone.Ochre
    Kind.Refund -> CategoryTone.Teal
    Kind.Transfer -> CategoryTone.Blue
    Kind.SalesReturn -> CategoryTone.Plum
}
private val Kind.hint get() = when (this) {
    Kind.Expense -> "花出去的钱"
    Kind.Income -> "收到的钱"
    Kind.Refund -> "花出去又退回的钱"
    Kind.Transfer -> "自己账户间转，不算收支"
    Kind.SalesReturn -> "退给客户的钱"
}
@Composable internal fun CategoryTone.inkColor() = Color(if (LocalTones.current.dark) darkInk else ink)
@Composable internal fun CategoryTone.softColor() = Color(if (LocalTones.current.dark) darkSoft else soft)

/** 金额卡片跟着分类走，还没选分类时跟着类型。 */
@Composable
private fun AmountHero(e: Editor, received: Boolean, pick: () -> Unit) {
    val c = MaterialTheme.colorScheme; val name = e.category.trim()
    val group = CategoryGroup.of(name, LocalCategoryIcons.current[name])
    val tone = if (name.isEmpty()) e.kind.tone else group?.tone ?: CategoryTone.Plain
    val ink = tone.inkColor(); val soft by animateColorAsState(tone.softColor(), label = "tone")
    Column(Modifier.fillMaxWidth().clip(CardShape).background(soft).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Row(Modifier.clip(CircleShape).background(c.surfaceContainerLow).clickable(!e.busy, onClickLabel = "选分类", role = Role.Button) { pick() }
                    .semantics(mergeDescendants = true) { contentDescription = "分类"; stateDescription = name.ifEmpty { "未选择" } }.heightIn(min = 48.dp).padding(start = 6.dp, end = 12.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                    if (name.isEmpty()) Mark(36.dp, soft, ink, e.kind.icon) else CategoryIcon(name, 36.dp, true)
                    Text(name.ifEmpty { "选分类" }, Modifier.weight(1f, false), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Down, null, Modifier.size(18.dp), tint = ink)
                }
            }
            if (!e.receivable) KindMenu(e)
        }
        Amount(e, ink)
        if (received) Text("已改为收入，时间为现在，保存后生效。", fontSize = 13.sp, color = ink)
    }
}

/** 类型点开再选，误触不会直接改掉。 */
@Composable
private fun KindMenu(e: Editor) {
    val c = MaterialTheme.colorScheme; val focus = LocalFocusManager.current
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(CircleShape).background(c.surfaceContainerLow).clickable(!e.busy, onClickLabel = "更换类型", role = Role.DropdownList) { focus.clearFocus(); open = true }
            .semantics(mergeDescendants = true) { contentDescription = "类型"; stateDescription = e.kind.label }.heightIn(min = 48.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Icon(e.kind.icon, null, Modifier.size(18.dp), tint = e.kind.tone.inkColor())
            Text(e.kind.label, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.onSurface)
            Icon(Icons.Down, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }, shape = CardShape, containerColor = c.surfaceContainerLow, offset = DpOffset(0.dp, 6.dp)) {
            for (kind in e.kinds) DropdownMenuItem({
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(kind.label, fontSize = 16.sp, color = c.onSurface)
                    Text(kind.hint, fontSize = 13.sp, color = c.onSurfaceVariant)
                }
            }, { open = false; e.change(kind) }, Modifier.semantics { selected = kind == e.kind },
                leadingIcon = { Mark(36.dp, kind.tone.softColor(), kind.tone.inkColor(), kind.icon) },
                trailingIcon = { if (kind == e.kind) Icon(Icons.Check, null, Modifier.size(20.dp), tint = c.primary) })
        }
    }
}

/** 最常用的四个直接点，其余进“更多”。选中别的分类时这里不换位置，结果看金额上方。字号放大时减少列数。 */
@Composable
private fun QuickCategories(e: Editor, more: () -> Unit) {
    val c = MaterialTheme.colorScheme; val focus = LocalFocusManager.current; val names = e.quickCategories
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("常用", Modifier.padding(start = 6.dp), fontSize = 13.sp, color = c.onSurfaceVariant)
        BoxWithConstraints(Modifier.fillMaxWidth().semantics { contentDescription = "常用分类" }) {
            val columns = (maxWidth / (60.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.6f))).toInt().coerceIn(3, 5)
            Column {
                (names + null).chunked(columns).forEach { line ->
                    Row(Modifier.fillMaxWidth()) {
                        line.forEach { name ->
                            Box(Modifier.weight(1f), Alignment.TopCenter) {
                                if (name == null) CategoryCell("更多", false, { if (!e.busy) more() }) {
                                    Box(Modifier.size(52.dp).background(c.surfaceContainerLow, CircleShape).border(1.dp, c.outlineVariant, CircleShape), Alignment.Center) { Icon(Icons.Right, null, Modifier.size(22.dp), tint = c.onSurfaceVariant) }
                                } else { val on = name == e.category.trim(); CategoryCell(name, on, { if (!e.busy) { focus.clearFocus(); e.category = name } }) { CategoryIcon(name, 52.dp, on) } }
                            }
                        }
                        repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (e.tried) e.categoryError?.let { Text(it, Modifier.padding(horizontal = 6.dp), color = c.error, fontSize = 13.sp) }
    }
}

@Composable
private fun Amount(e: Editor, ink: Color) {
    val c = MaterialTheme.colorScheme; val request = remember { FocusRequester() }
    LaunchedEffect(e) { if (e.base == null && e.amount.isEmpty()) request.requestFocus() }
    val error = e.amountError.takeIf { e.tried }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("¥", Modifier.padding(end = 8.dp), style = Serif.copy(fontSize = 30.sp), color = ink)
            BasicTextField(e.amount, { e.amount = it }, Modifier.weight(1f).focusRequester(request).semantics { contentDescription = "金额" }, enabled = !e.busy, singleLine = true,
                textStyle = Serif.copy(fontSize = if (e.amount.length > 10) 36.sp else 50.sp, color = ink), cursorBrush = SolidColor(ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                decorationBox = { field -> Box { if (e.amount.isEmpty()) Text("0.00", style = Serif.copy(fontSize = 50.sp), color = ink.copy(alpha = .4f)); field() } })
        }
        if (error != null) Text(error, Modifier.padding(top = 6.dp), color = c.error, fontSize = 13.sp)
    }
}

@Composable
fun Input(label: String, value: String, change: (String) -> Unit, error: String?, enabled: Boolean, action: ImeAction, done: (() -> Unit)? = null,
    secret: Boolean = false, content: ContentType? = null, help: String? = null, requester: FocusRequester? = null) {
    val keyboard = when {
        secret -> KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = action)
        content == ContentType.Username -> KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = action)
        else -> KeyboardOptions(imeAction = action)
    }
    EntryField(label, value, change, error, enabled, content, secret, help, keyboard,
        KeyboardActions(onNext = { done?.invoke() }, onDone = { done?.invoke() }), requester)
}

@Composable
internal fun EntryField(label: String, value: String, change: (String) -> Unit, error: String?,
    enabled: Boolean, content: ContentType?, secret: Boolean, help: String?,
    keyboard: KeyboardOptions, actions: KeyboardActions, requester: FocusRequester? = null) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, Modifier.padding(start = 6.dp, bottom = 7.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge)
        MochiTextField(value, change, Modifier.fillMaxWidth().then(if (requester != null) Modifier.focusRequester(requester) else Modifier).semantics {
            contentDescription = label
            if (content != null) contentType = content
        }, enabled = enabled, secure = secret, clearButton = !secret, supportingText = help,
            error = error, shape = MochiRoundedRectangle(18.dp), keyboardOptions = keyboard, keyboardActions = actions)
    }
}

@Composable
private fun Pick(value: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled, onClickLabel = label, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 10.dp), Alignment.Center) {
        Text(value, fontSize = 16.sp, maxLines = 1, softWrap = false)
    }
}

/** 还没收到的钱。确认到账只改草稿，保存才写入账本。 */
@Composable
private fun Awaiting(e: Editor, receive: () -> Unit) {
    val t = LocalTones.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.warnSoft).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (e.base == null) "保存后不计入收入。钱已收到就点“确认到账”。" else "还没到账，不计入收入。收到后点“确认到账”，再保存。", fontSize = 14.sp, lineHeight = 21.sp, color = t.warnInk)
        SecondaryButton("确认到账", Modifier.fillMaxWidth(), enabled = !e.busy && e.conflict == null, onClick = receive)
    }
}

@Composable
private fun ConflictCard(model: MoneyModel, e: Editor, conflict: Editor.Conflict) {
    val t = LocalTones.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.warnSoft).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (conflict) {
            Editor.Conflict.Deleted -> {
                Text("这笔流水已在别处删除", color = t.warnInk, fontWeight = FontWeight.SemiBold)
                Text("你填写的内容还在，可以另存为一笔新流水。")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { PrimaryButton("另存为新流水") { e.saveAsNew() }; SecondaryButton("不保留") { model.editor = null } }
            }
            is Editor.Conflict.Changed -> {
                val now = conflict.now.fields; val mine = e.fields
                fun stamp(f: Fields) = f.time.take(16).replace('T', ' ')
                Text("这笔流水已在别处修改", color = t.warnInk, fontWeight = FontWeight.SemiBold)
                for ((label, a, b) in listOf(Triple("类型", now.kind.label, mine.kind.label), Triple("金额", Money.full(now.cents), if (mine.cents > 0) Money.full(mine.cents) else "未填写"),
                    Triple("商家或对象", now.merchant, mine.merchant), Triple("分类", now.category, mine.category), Triple("时间", stamp(now), stamp(mine)),
                    Triple("备注", now.note.ifEmpty { "无" }, mine.note.ifEmpty { "无" }))) if (a != b) Column {
                    Text(label, color = t.warnInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold); Text("最新：$a", fontSize = 14.sp); Text("你填的：$b", fontSize = 14.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { PrimaryButton("使用最新内容") { e.useLatest() }; SecondaryButton("用我填的覆盖") { e.overwrite() } }
            }
        }
    }
}
