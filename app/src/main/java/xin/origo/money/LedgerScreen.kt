package xin.origo.money

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.toPersistentList
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiRemovableChip
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.rememberMochiSheetState

/** 与 Icons 同一套线条的筛选图标。 */
private val FilterIcon = ImageVector.Builder("filter", 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes("M4.5 7h15M7.5 12h9M10.5 17h3"), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round).build()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LedgerScreen(model: MoneyModel, padding: PaddingValues) {
    val f = model.filter; val c = MaterialTheme.colorScheme; val t = LocalTones.current
    val pick = ChannelFilter.pick
    val channels = remember(model.entries) { model.entries.associate { it.id to Channel.of(it) } }
    // 账本里认出过渠道才提供筛选。
    val picks = remember(channels) {
        val seen = channels.values.toSet()
        Channel.entries.filter { it in seen }.map { ChannelPick(it) }.let { if (it.isNotEmpty() && null in seen) it + ChannelPick(null) else it }
    }
    // 从导入页等处回来时看到的是完整明细。
    DisposableEffect(model) { onDispose { if (model.page != Page.Ledger) ChannelFilter.pick = null } }
    val matched = remember(model.entries, channels, model.month, f, pick) { model.entries.filter { f.covers(it, model.month) && (pick == null || channels[it.id] == pick.channel) } }
    val pending = remember(matched) { matched.filter { it.fields.pending } }
    val days = remember(matched, f.pending) {
        (if (f.pending) pending else matched).newestFirst().groupBy { it.fields.day }.map { Triple(it.key, it.value, Summary(it.value)) }
    }
    val sum = remember(days) { Summary(days.flatMap { it.second }) }

    var searching by rememberSaveable { mutableStateOf(false) }
    // 只在点了搜索时弹键盘，切换页面回来不弹。
    var wantsFocus by remember { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val showsSearch = searching || f.query.isNotEmpty()
    val narrowed = f.copy(query = "").active || pick != null
    val closeSearch = { searching = false; model.filter = model.filter.copy(query = "") }

    val scroll = rememberLazyListState()
    MonthViewport(model, {
        if (scroll.firstVisibleItemIndex > 0) Int.MAX_VALUE else scroll.firstVisibleItemScrollOffset
    }, {
        MonthBar(model, f.title(model.month), switchable = f.scope != LedgerScope.All, steps = false) {
            ActionIcon({ if (showsSearch) closeSearch() else { wantsFocus = true; searching = true } }) { Icon(Icons.Search, if (showsSearch) "关闭搜索" else "搜索", Modifier.size(21.dp), tint = if (showsSearch) c.primary else c.onSurface) }
            ActionIcon({ choosing = true }) { Icon(FilterIcon, if (narrowed) "筛选，已启用" else "筛选", Modifier.size(21.dp), tint = if (narrowed) c.primary else c.onSurface) }
        }
        if (showsSearch) Search(f.query, wantsFocus, { wantsFocus = false }, closeSearch) { model.filter = model.filter.copy(query = it) }
        // 只列出已经生效的条件，点一下取消。
        if (narrowed) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (f.pending) Chip("待核对", false, close = true) { model.filter = model.filter.copy(pending = false) }
            if (f.scope != LedgerScope.Month) Chip(f.title(model.month), false, close = true) { model.filter = model.filter.copy(scope = LedgerScope.Month) }
            f.day?.let { Chip(Day.name(it), false, close = true) { model.filter = model.filter.copy(day = null) } }
            f.kind?.let { Chip(it.label, false, close = true) { model.filter = model.filter.copy(kind = null) } }
            f.category?.let { Chip(it, false, close = true) { model.filter = model.filter.copy(category = null) } }
            pick?.let { Chip(it.label, false, close = true) { ChannelFilter.pick = null } }
        }
    }) { inset ->
        LazyColumn(Modifier.widthIn(max = 900.dp).fillMaxSize(), state = scroll,
            contentPadding = PaddingValues(top = inset, bottom = padding.calculateBottomPadding())) {
            model.stale?.let { item(key = "stale") { Box(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { Notice(it, action = "重试") { model.manualRefresh() } } } }
            item(key = "sum") {
                if (sum.count > 0) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (part in listOfNotNull("${sum.count} 笔", "净支出 ${Money.full(sum.net)}", if (sum.income != 0L) "收入 ${Money.full(sum.income)}" else null)) Text(part, fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                    if (!f.pending && pending.isNotEmpty()) Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { model.filter = model.filter.copy(pending = true) }
                        .semantics { contentDescription = "只看待核对，${pending.size} 笔" }.heightIn(min = 48.dp).widthIn(min = 48.dp).padding(start = 12.dp), Alignment.CenterEnd) {
                        Text("待核 ${pending.size}", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = t.warnInk, maxLines = 1)
                    }
                } else if (f.active || pick != null) Empty("没有符合条件的流水", if (f.scope == LedgerScope.All) "换个条件再看。" else "只查了${f.title(model.month)}。") {
                    if (f.scope != LedgerScope.All) PrimaryButton("查全部月份") { model.filter = f.copy(scope = LedgerScope.All, day = null) }
                    SecondaryButton("清除条件") { model.filter = Filter(); ChannelFilter.pick = null; searching = false }
                } else Empty("这个月没有流水", "记一笔，或导入账单。") {
                    PrimaryButton("记一笔") { model.compose() }; SecondaryButton("导入账单") { model.page = Page.Import }
                }
            }
            for ((day, items, daily) in days) {
                item(key = day) {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(Day.name(day, f.scope == LedgerScope.All), Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(if (daily.expense + daily.refund > 0) "净支出 ${Money.full(daily.net)}" else if (daily.income != 0L) "收入 ${Money.full(daily.income)}" else "", fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                }
                itemsIndexed(items, key = { _, e -> e.id }) { i, e ->
                    Column(Modifier.animateItem()) {
                        // 分隔线与标题左缘对齐。
                        if (i > 0) MochiHorizontalDivider(Modifier.padding(start = 68.dp, end = 20.dp), color = c.outlineVariant)
                        EntryRow(e, e.fields.clock, e.fields.category, PaddingValues(horizontal = 20.dp, vertical = 12.dp)) { model.edit(e) }
                    }
                }
            }
        }
    }
    if (choosing) FilterSheet(model, picks, pending.size, narrowed) { choosing = false }
}

/** 全部筛选条件都收在这里，改动立即生效。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(model: MoneyModel, picks: List<ChannelPick>, pending: Int, narrowed: Boolean, close: () -> Unit) {
    val f = model.filter; val pick = ChannelFilter.pick
    val names = remember(model.entries) { model.entries.map { it.fields.category }.distinct().sorted() }
    val kinds = remember(model.book.id) { Kind.entries.filter { model.book.id != 0L || it != Kind.SalesReturn } }
    val sheet = rememberMochiSheetState()
    LaunchedEffect(sheet) { sheet.show() }
    MochiSheet(sheet, onDismiss = close, color = MaterialTheme.colorScheme.surfaceContainerLow, hideNavigationBar = false) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("筛选", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                // 保留搜索词，只清筛选。
                if (narrowed) ActionText({ model.filter = Filter(query = model.filter.query); ChannelFilter.pick = null }) { Text("清除") }
                ActionText(sheet::hide) { Text("完成", fontWeight = FontWeight.SemiBold) }
            }
            Segments(LedgerScope.entries.map { if (it == LedgerScope.Year) "全年" else it.label }, f.scope.ordinal) { model.filter = model.filter.copy(scope = LedgerScope.entries[it], day = null) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                kinds.forEach { kind ->
                    Chip(kind.label, f.kind == kind) { model.filter = model.filter.copy(kind = kind.takeUnless { it == f.kind }) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("分类", f.category, names) { i -> model.filter = model.filter.copy(category = i?.let { names[it] }) }
                if (picks.isNotEmpty() || pick != null) Choice("渠道", pick?.label, picks.map { it.label }, icon = { ChannelIcon(picks[it].channel, 26.dp) }) { i -> ChannelFilter.pick = i?.let { picks[it] } }
            }
            if (pending > 0 || f.pending) {
                Chip("待核对 $pending 笔", f.pending) { model.filter = model.filter.copy(pending = !model.filter.pending) }
            }
        }
    }
}

@Composable
private fun Search(query: String, wantsFocus: Boolean, focused: () -> Unit, close: () -> Unit, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (wantsFocus) { requester.requestFocus(); focused() } }
    SearchField(query, change, "商家、分类、备注或金额", Modifier.padding(horizontal = 20.dp, vertical = 4.dp).focusRequester(requester), clearLabel = "关闭搜索", clear = close) { focus.clearFocus() }
}

@Composable
private fun Chip(text: String, on: Boolean, close: Boolean = false, onClick: () -> Unit) {
    if (close) MochiRemovableChip(text, onClick, removeDescription = "取消筛选：$text")
    else MochiChip(text, on, onClick, showCheck = true)
}

@Composable
private fun Choice(label: String, value: String?, options: List<String>, icon: (@Composable (Int) -> Unit)? = null, pick: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val items = (listOf(MochiItem("所有$label")) + options.mapIndexed { i, name ->
        MochiItem(name, icon = if (icon == null) null else { { _ -> icon(i) } })
    }).toPersistentList()
    MochiDropdown(open, { open = it }, items, { i -> pick(if (i == 0) null else i - 1) },
        selectedIndex = if (value == null) 0 else options.indexOf(value) + 1) {
        Text(value ?: label, color = if (value == null) MaterialTheme.colorScheme.onSurface else LocalTones.current.clayText,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
        Icon(Icons.Down, null, Modifier.size(16.dp))
    }
}
