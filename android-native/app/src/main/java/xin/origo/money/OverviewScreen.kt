package xin.origo.money

import kotlin.math.roundToInt

import androidx.compose.ui.platform.LocalDensity

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import ui.feice.mochi.effect.mask.MochiFadeEdges
import ui.feice.mochi.effect.mask.mochiProgressiveBlur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiDropdownDefaults
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiStat
import ui.feice.mochi.basic.MochiStatRow
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.shape.MochiRoundedRectangle

/** 总览，以及从总览打开的年账单和统计。各页分别记住滚动位置。 */
@Composable
fun Overview(model: MoneyModel, padding: PaddingValues) {
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var insight by rememberSaveable { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder(); val shown = year
    BackHandler((shown != null || insight) && model.page == Page.Overview && model.editor == null) { if (insight) holder.removeState("insight"); year = null; insight = false }
    holder.SaveableStateProvider(if (shown != null) "year" else if (insight) "insight" else "month") {
        when {
            shown != null -> YearScreen(model, padding, shown, { year = it }) { year = null }
            // 每次打开都从总览当前的月份开始，不沿用上次翻到的地方。
            insight -> StatsScreen(model, padding) { insight = false; holder.removeState("insight") }
            else -> MonthOverview(model, padding, { year = it }) { insight = true }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MonthOverview(model: MoneyModel, padding: PaddingValues, openYear: (Int) -> Unit, openInsight: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val list = remember(model.entries, model.month) { model.entries.filter { it.fields.month == model.month } }
    val scroll = rememberScrollState()
    MonthViewport(model, { scroll.value }, { MonthBar(model) }) { inset ->
        BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
            val wide = maxWidth >= 720.dp
            Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().verticalScroll(scroll).padding(top = inset).padding(horizontal = 20.dp).padding(padding), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                model.stale?.let { Notice(it, action = "重试") { model.manualRefresh() } }
                if (model.user?.needsSetup == true) Notice("设置登录账号，方便找回密码", action = "去设置") { model.page = Page.Settings }
                if (model.entries.isEmpty()) {
                    Empty("还没有流水", "记下第一笔，或导入账单。") {
                        PrimaryButton("记一笔") { model.compose() }; SecondaryButton("导入账单") { model.page = Page.Import }
                    }
                    return@Column
                }
                val note = remember(model.entries, model.month) { model.entries.comparison(model.month) } ?: "共 ${list.size} 笔"
                val summary = @Composable {
                    Hero(list, "净支出", note)
                    ReceivableStrip(model)
                    MochiSurface(Modifier.fillMaxWidth(), shape = CardShape, color = c.surfaceContainerLow, contentColor = c.onSurface) {
                        Column {
                            YearCard(model, openYear)
                            MochiHorizontalDivider(Modifier.padding(start = 16.dp), color = c.outlineVariant)
                            EntranceRow("统计", "趋势与结构", onClick = openInsight)
                        }
                    }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp)) { summary() }
                    Box(Modifier.weight(1f)) { Recent(model, list) }
                } else { summary(); Recent(model, list) }
            }
        }
    }
}

@Composable
private fun Recent(model: MoneyModel, list: List<Entry>) {
    if (list.isEmpty()) {
        Empty("这个月没有流水", "补记后会按发生时间归入。") { PrimaryButton("记一笔") { model.compose() } }
        return
    }
    val rows = remember(list) { list.newestFirst().take(5) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("最近流水", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            ActionText({ model.drill(Filter()) }, contentPadding = PaddingValues(start = 16.dp)) { Text("全部", color = LocalTones.current.clayText) }
        }
        EntryLines(model, rows)
    }
}

/** 平铺的几笔流水，点开编辑。 */
@Composable
private fun EntryLines(model: MoneyModel, rows: List<Entry>) {
    rows.forEachIndexed { i, e ->
        if (i > 0) MochiHorizontalDivider(Modifier.padding(start = 46.dp), color = MaterialTheme.colorScheme.outlineVariant)
        EntryRow(e, Day.name(e.fields.day), e.fields.category, PaddingValues(vertical = 12.dp)) { model.edit(e) }
    }
}

/** 进入二级页面的一行。 */
@Composable
fun EntranceRow(title: String, value: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(value, Modifier.weight(1f), fontSize = 14.sp, color = c.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 2) // 窄屏大金额换行，不截断
        Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
    }
}

/** 不带底板的一段内容，靠留白分隔。 */
@Composable
fun PlainSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Text(title, Modifier.padding(bottom = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        content()
    }
}

/** 净支出怎么来的，以及不计收支的部分。 */
@Composable
fun Breakdown(list: List<Entry>) {
    val sum = remember(list) { Summary(list) }; val c = MaterialTheme.colorScheme
    PlainSection("收支构成") {
        val rows = listOfNotNull("支出" to sum.expense, "退款" to sum.refund, if (sum.transfer > 0) "转账（不计收支）" to sum.transfer else null)
        rows.forEachIndexed { i, (label, cents) ->
            if (i > 0) MochiHorizontalDivider(color = c.outlineVariant)
            Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = c.onSurfaceVariant)
                Text(Money.full(cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
        if (list.any { it.fields.kind == Kind.SalesReturn }) Text("收入已减去销退", Modifier.padding(top = 6.dp), fontSize = 13.sp, color = c.onSurfaceVariant)
    }
}

private val CompanyBook = line("companyBook", "M4 21V5a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v16M16 9h3a1 1 0 0 1 1 1v11M2 21h20M8 8h4M8 12h4M9 21v-5h2v5")

@Composable
private fun BookSwitch(model: MoneyModel, modifier: Modifier) {
    val shape = MochiRoundedRectangle(12.dp)
    Row(modifier.mochiPressDeform(.98f).clip(shape)
        .clickable(null, mochiPressIndication(shape), onClickLabel = "切换账本", role = Role.Button) { model.chooseBook() }
        .heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (model.book.company) Icon(CompanyBook, "公司", Modifier.size(18.dp), tint = LocalTones.current.clayText)
        Text(model.book.name, Modifier.weight(1f, fill = false).semantics { heading() }, fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Down, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 选择、新建或重命名账本。操作途中不能关闭。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookDialog(model: MoneyModel, p: BookPicker) {
    val c = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var menuFor by remember { mutableStateOf<Long?>(null) }
    Dialog({ model.closePicker() }) {
        Surface(shape = RoundedCornerShape(28.dp), color = c.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (p.creating) "新建公司账本" else if (p.renaming != null) "重命名账本" else "选择账本", Modifier.semantics { heading() }, style = Serif.copy(fontSize = 24.sp))
                p.error?.let { Notice(it, error = true) }
                val target = p.renaming
                if (p.creating) {
                    Input("账本名称", p.name, { p.name = it; p.error = null }, p.nameError.takeIf { p.tried }, !p.busy, ImeAction.Done, { model.createBook(p) }, help = "1 到 32 个字，例如公司简称")
                    PrimaryButton("新建并打开", Modifier.fillMaxWidth(), busy = p.busy) { model.createBook(p) }
                    ActionText({ p.back() }, Modifier.align(Alignment.End), enabled = !p.busy) { Text("返回") }
                } else if (target != null) {
                    Text("${target.type}账本，当前名称：${target.name}", fontSize = 14.sp, lineHeight = 21.sp, color = c.onSurfaceVariant)
                    Input("新账本名称", p.name, { p.name = it; p.error = null }, p.nameError.takeIf { p.tried }, !p.busy, ImeAction.Done, { model.renameBook(p) }, help = "1 到 32 个字，不影响账号昵称")
                    PrimaryButton("保存", Modifier.fillMaxWidth(), busy = p.busy || p.loading) { model.renameBook(p) }
                    ActionText({ p.back() }, Modifier.align(Alignment.End), enabled = !p.busy) { Text("返回") }
                } else {
                    for (book in model.books) {
                        val on = book.id == model.book.id
                        val ink = if (on) c.onPrimaryContainer else c.onSurface
                        Box(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (on) c.primaryContainer else Color.Transparent)
                                .combinedClickable(enabled = !p.busy, role = Role.RadioButton, onLongClickLabel = "重命名",
                                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); menuFor = book.id },
                                    onClick = { model.openBook(p, book) })
                                .semantics { selected = on }
                                .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                // 名称可以随意改，类型单独标明。
                                Column(Modifier.weight(1f)) {
                                    Text(book.name, color = ink, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                    Text("${book.type}账本", fontSize = 13.sp, color = if (on) ink.copy(alpha = 0.78f) else c.onSurfaceVariant)
                                }
                                if (on) Icon(Icons.Check, null, Modifier.size(20.dp), tint = ink)
                            }
                            DropdownMenu(menuFor == book.id, { menuFor = null }, shape = RoundedCornerShape(18.dp), containerColor = c.surfaceContainerLow) {
                                DropdownMenuItem(text = { Text("重命名") }, onClick = { menuFor = null; p.rename(book) })
                            }
                        }
                    }
                    if (model.books.isNotEmpty()) Text("长按账本可重命名", Modifier.padding(start = 6.dp), fontSize = 12.sp, color = c.onSurfaceVariant)
                    if (p.busy || p.loading) Text(if (p.busy) "正在打开账本" else "正在读取账本列表", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 14.sp, color = c.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ActionText({ p.create() }, enabled = !p.busy) { Text("新建公司账本") }
                        Box(Modifier.weight(1f))
                        ActionText({ model.closePicker() }, enabled = !p.busy) { Text("关闭") }
                    }
                }
            }
        }
    }
}

/** 列表从浮动标题下穿过。搜索和筛选变高时，首项和刷新指示器同步让位。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MonthViewport(
    model: MoneyModel,
    offset: () -> Int,
    header: @Composable ColumnScope.() -> Unit,
    body: @Composable (Dp) -> Unit
) {
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.background
    val refresh = rememberPullToRefreshState()
    // 背景与模糊一直画到屏幕顶边。仅标题、首项和刷新指示器避开系统栏与开孔。
    val safe = WindowInsets.safeDrawing
    val top = safe.asPaddingValues().calculateTopPadding()
    var headerHeight by remember(density) { mutableStateOf(52.dp) }
    val inset = top + headerHeight
    val blur = android.os.Build.VERSION.SDK_INT >= 31
    Box(Modifier.fillMaxSize().windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal)), contentAlignment = Alignment.TopCenter) {
        PullToRefreshBox(model.syncing, { model.manualRefresh() }, Modifier.fillMaxSize(), state = refresh, indicator = {
            PullToRefreshDefaults.Indicator(modifier = Modifier.align(Alignment.TopCenter).padding(top = inset),
                isRefreshing = model.syncing, state = refresh)
        }) {
            val material = if (blur) Modifier.mochiProgressiveBlur(MochiFadeEdges(top = inset + 20.dp), 20.dp) else Modifier
            Box(Modifier.fillMaxSize().drawWithCache {
                val height = inset.toPx()
                val feather = 18.dp.toPx()
                val reach = height + feather
                val fade = Brush.verticalGradient(
                    0f to color.copy(alpha = if (blur) .89f else 1f),
                    (height - 16.dp.toPx()) / reach to color.copy(alpha = if (blur) .69f else .99f),
                    height / reach to color.copy(alpha = .44f),
                    1f to color.copy(alpha = 0f), endY = reach)
                onDrawWithContent {
                    drawContent()
                    val pixels = offset()
                    if (pixels > 0) drawRect(fade, size = size.copy(height = reach),
                        alpha = (pixels / feather).coerceAtMost(1f))
                }
            }.then(material), contentAlignment = Alignment.TopCenter) { body(inset) }
        }
        // 顶栏空隙也参与命中，防止点到背后的流水。
        Column(Modifier.fillMaxWidth().padding(top = top)
            .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
            horizontalAlignment = Alignment.CenterHorizontally, content = header)
    }
}

/** 总览与明细固定一行。账期和两侧按钮先量，长账本名使用剩余空间。 */
@Composable
fun MonthBar(model: MoneyModel, title: String = Day.monthName(model.month), switchable: Boolean = true,
             steps: Boolean = true, actions: @Composable () -> Unit = {}) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = if (steps) 1080.dp else 900.dp)
            .fillMaxWidth().padding(start = 20.dp, end = 6.dp)) {
            val scale = LocalDensity.current.fontScale
            val compact = maxWidth < 210.dp + 90.dp * scale
            val period = if (compact && title == Day.monthName(model.month)) model.month.replace('-', '.') else title
            val maxPeriod = (maxWidth - 96.dp - 98.dp).coerceAtLeast(64.dp)
            PageBar(Modifier, minHeight = 52.dp, leading = {
                BookSwitch(model, Modifier.weight(1f, fill = false).padding(end = 6.dp))
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (steps) ActionIcon({ model.show(Day.shift(model.month, -1)) }) {
                        Icon(Icons.Left, "上个月", Modifier.size(18.dp))
                    }
                    val shape = MochiRoundedRectangle(10.dp)
                    Row(Modifier.widthIn(min = 48.dp, max = maxPeriod).heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = title }
                        .then(if (switchable) Modifier.clip(shape).mochiPressDeform(.97f)
                            .clickable(null, mochiPressIndication(shape), role = Role.Button,
                                onClickLabel = "选择月份") { picking = true } else Modifier),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        BasicText(period, Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleMedium.copy(color = colors.onSurfaceVariant,
                                fontFeatureSettings = Tabular, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
                            autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 15.sp, stepSize = .5.sp),
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        if (!steps && switchable) Icon(Icons.Down, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                    }
                    if (steps) ActionIcon({ model.show(Day.shift(model.month, 1)) }, enabled = model.month < model.lastMonth) {
                        Icon(Icons.Right, "下个月", Modifier.size(18.dp))
                    }
                    actions()
                }
            }
        }
    }
    if (picking) MonthPicker(model) { picking = false }
    model.picker?.let { BookDialog(model, it) }
}

@Composable
fun MonthPicker(model: MoneyModel, current: String = model.month, pick: (String) -> Unit = model::show, close: () -> Unit) {
    var year by rememberSaveable { mutableIntStateOf(current.take(4).toInt()) }
    val groups = remember(model.entries) { model.entries.groupBy { it.fields.month }.mapValues { Summary(it.value).net } }
    val c = MaterialTheme.colorScheme
    Dialog(close) {
        Surface(shape = RoundedCornerShape(28.dp), color = c.surfaceContainerLow) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon({ year-- }) { Icon(Icons.Left, "上一年") }
                    Text("${year}年", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    ActionIcon({ year++ }, enabled = year < model.lastMonth.take(4).toInt()) { Icon(Icons.Right, "下一年") }
                }
                for (row in 0..3) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in row * 3 + 1..row * 3 + 3) {
                        val key = "$year-${n.toString().padStart(2, '0')}"; val on = key == current; val enabled = key <= model.lastMonth
                        val ink = if (on) c.inverseOnSurface else c.onSurface
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(if (on) c.inverseSurface else Color.Transparent)
                            .clickable(enabled) { pick(key); close() }.semantics { selected = on }.alpha(if (enabled) 1f else .35f).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${n}月", fontWeight = FontWeight.SemiBold, color = ink)
                            Text(groups[key]?.let(Money::short) ?: "无流水", fontSize = 12.sp, color = ink.copy(alpha = .72f))
                        }
                    }
                }
                Row {
                    ActionText({ pick(Day.thisMonth); close() }) { Text("回到本月") }
                    Box(Modifier.weight(1f)); ActionText(close) { Text("关闭") }
                }
            }
        }
    }
}

/** 金额卡。金额放不下时缩小字号，不截断；下方可以再放一组读数。 */
@Composable
internal fun AmountCard(title: String, cents: Long, note: String, content: (@Composable ColumnScope.() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme; val ink = c.onPrimaryContainer; val quiet = ink.copy(alpha = .84f)
    MochiSurface(Modifier.fillMaxWidth(), shape = CardShape, color = c.primaryContainer, contentColor = ink) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = quiet)
                AnimatedContent(Money.full(cents), label = "amount") { text ->
                    BasicText(buildAnnotatedString { append(text.dropLast(3)); withStyle(SpanStyle(fontSize = .5.em, color = quiet)) { append(text.takeLast(3)) } },
                        style = Serif.copy(color = ink, lineHeight = 1.25.em, letterSpacing = (-1).sp), maxLines = 1, softWrap = false,
                        autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 50.sp, stepSize = 1.sp))
                }
                Text(note, fontSize = 14.sp, lineHeight = 20.sp, color = quiet)
            }
            content?.invoke(this)
        }
    }
}

@Composable
fun Hero(list: List<Entry>, title: String, note: String) {
    val sum = remember(list) { Summary(list) }
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    AmountCard(title, sum.net, note) {
        MochiHorizontalDivider(Modifier.padding(vertical = 16.dp), color = ink.copy(alpha = .16f))
        MochiStatRow(Modifier.fillMaxWidth()) {
            for ((label, cents) in listOf("收入" to sum.income, "结余" to sum.balance))
                MochiStat(Money.full(cents), label, valueStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = ink))
        }
    }
}

/** 标题就是当前年份的年份菜单，从近到远排列。 */
@Composable
internal fun YearMenu(title: String, year: Int, first: Int, last: Int, style: TextStyle, modifier: Modifier = Modifier, choose: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val years = remember(first, last) { (last downTo first).toList() }
    val items = remember(years) { years.map { MochiItem("${it}年") }.toImmutableList() }
    MochiDropdown(open, { open = it }, items, { choose(years[it]) },
        modifier.semantics(mergeDescendants = true) { contentDescription = "$title，选择年份"; heading() },
        selectedIndex = years.indexOf(year),
        colors = MochiDropdownDefaults.dropdownColors(buttonColor = c.surfaceContainerHighest, buttonContentColor = c.onSurface, panelColor = c.surfaceContainerLow, panelContentColor = c.onSurface,
            selectedColor = c.primaryContainer, selectedContentColor = c.onPrimaryContainer),
        menuWidth = 180.dp, buttonPadding = PaddingValues(start = 16.dp, end = 10.dp)) {
        MochiText(title, color = c.onSurface, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, minFontScale = .6f)
        Icon(Icons.Down, null, Modifier.padding(start = 2.dp).size(18.dp), tint = c.onSurfaceVariant)
    }
}

/** 逐月柱状图。没有选中月份时所有柱子同色。 */
@Composable
fun MonthBars(rows: List<Pair<String, Long>>, name: String, current: String?, pick: (String) -> Unit) =
    BarChart(rows.map { (key, cents) -> Bar(key, "${key.takeLast(2).toInt()}", cents, Day.monthName(key)) }, name, current, 184.dp, null, pick)

/** 共享柱状图，点或横向滑动选中一根。给了 open 时在选中的柱子上方显示气泡，点气泡看流水。 */
@Composable
fun BarChart(bars: List<Bar>, name: String, current: String?, height: Dp, open: ((String) -> Unit)?, pick: (String) -> Unit) {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current; val haptic = LocalHapticFeedback.current
    val values = bars.map { it.cents / 100.0 }
    val high = maxOf(0.0, values.max()); val low = minOf(0.0, values.min())
    val step = if (high == low) 1.0 else { val raw = (high - low) / if (open == null) 2 else 3; val unit = 10.0.pow(floor(log10(raw))); listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * unit >= raw } * unit }
    val top = ceil(high / step).coerceAtLeast(if (high == low) 1.0 else 0.0) * step; val base = floor(low / step) * step
    val chosen = bars.indexOfFirst { it.key == current }
    // 气泡与坐标轴按实际字高留白，大字模式也不挤压柱图区。
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelSmall.copy(color = c.onSurfaceVariant)
    val ticks = remember(base, top, step) {
        List(((top - base) / step).roundToInt() + 1) { base + it * step }
    }
    val axis = ticks.map { measurer.measure(Money.short((it * 100).toLong()), label) }
    val left = with(density) { maxOf(42.dp, axis.maxOf { it.size.width }.toDp() + 9.dp) }
    val band = with(density) {
        if (open == null) 8.dp else maxOf(48.dp, 16.sp.toDp() + 19.sp.toDp() + 10.dp) +
            axis.maxOf { it.size.height }.toDp() / 2 + 8.dp
    }
    val extra = if (open == null) 0.dp else band - 60.dp
    val grow = remember(bars) { Animatable(0f) }
    LaunchedEffect(bars) { grow.animateTo(1f, tween(420)) }
    val select by rememberUpdatedState { x: Float, width: Float, tap: Boolean ->
        val i = floor(x / width * bars.size).toInt().coerceIn(bars.indices)
        if (tap || bars[i].key != current) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); pick(bars[i].key) }
    }
    Box(Modifier.fillMaxWidth().height(height + extra).padding(top = if (open == null) 14.dp else 0.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val bottom = 24.dp.toPx(); val head = band.toPx(); val from = left.toPx()
            val h = size.height - bottom - head
            fun y(v: Double) = head + (h * (top - v) / (top - base)).toFloat()
            ticks.forEachIndexed { index, tick ->
                drawLine(c.outlineVariant, Offset(from, y(tick)), Offset(size.width, y(tick)), 1.dp.toPx())
                val text = axis[index]
                drawText(text, topLeft = Offset(from - 8.dp.toPx() - text.size.width, y(tick) - text.size.height / 2))
            }
            val slot = (size.width - from) / bars.size; val w = minOf(slot * if (bars.size > 12) .7f else .58f, 26.dp.toPx())
            val r = CornerRadius(minOf(6.dp.toPx(), w / 2))
            if (open != null && chosen >= 0) (from + slot * (chosen + .5f)).let { x -> drawLine(c.outline, Offset(x, head - 8.dp.toPx()), Offset(x, y(maxOf(values[chosen], 0.0) * grow.value)), 1.dp.toPx()) }
            bars.forEachIndexed { i, bar ->
                val x = from + slot * i + (slot - w) / 2; val v = values[i] * grow.value; val on = i == chosen
                if (v != 0.0) {
                    val rect = Rect(x, y(maxOf(v, 0.0)), x + w, y(minOf(v, 0.0)))
                    val shape = if (v > 0) RoundRect(rect, topLeft = r, topRight = r) else RoundRect(rect, bottomLeft = r, bottomRight = r)
                    drawPath(Path().apply { addRoundRect(shape) }, if (on || chosen < 0) t.mark else t.markSoft)
                }
                if (bar.label.isEmpty()) return@forEachIndexed
                val text = measurer.measure(bar.label, if (on) label.copy(color = c.onSurface, fontWeight = FontWeight.Bold) else label)
                drawText(text, topLeft = Offset((from + slot * (i + .5f) - text.size.width / 2).coerceAtMost(size.width - text.size.width), size.height - text.size.height))
            }
        }
        Row(Modifier.fillMaxSize().padding(start = left)
            .pointerInput(bars.size) { detectTapGestures { select(it.x, size.width.toFloat(), true) } }
            .pointerInput(bars.size) { detectHorizontalDragGestures { change, _ -> change.consume(); select(change.position.x, size.width.toFloat(), false) } }) {
            for (bar in bars) Box(Modifier.weight(1f).fillMaxHeight().semantics {
                contentDescription = "${bar.name}，$name ${Money.full(bar.cents)}"; selected = bar.key == current; role = Role.Button; onClick { pick(bar.key); true }
            })
        }
        if (open != null && chosen >= 0) {
            val bar = bars[chosen]
            Row(Modifier.layout { m, limits ->
                val p = m.measure(limits.copy(minWidth = 0, minHeight = 0)); val from = left.roundToPx()
                val x = from + (limits.maxWidth - from) * (chosen + .5f) / bars.size - p.width / 2f
                layout(limits.maxWidth, p.height) { p.place(x.toInt().coerceIn(0, maxOf(0, limits.maxWidth - p.width)), 0) }
            }.clip(RoundedCornerShape(14.dp)).background(c.surfaceContainerHighest).clickable(bar.cents != 0L, "查看流水", Role.Button) { open(bar.key) }
                .heightIn(min = 48.dp).padding(start = 14.dp, end = if (bar.cents != 0L) 8.dp else 14.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text(bar.name, fontSize = 12.sp, lineHeight = 16.sp, color = c.onSurfaceVariant, maxLines = 1)
                    Text("$name ${Money.full(bar.cents)}", fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                if (bar.cents != 0L) Icon(Icons.Right, null, Modifier.padding(start = 4.dp).size(16.dp), tint = c.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun Categories(list: List<Entry>, empty: String, open: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val all = remember(list) { list.categories() }
    val total = maxOf(1L, all.sumOf { maxOf(0L, it.second) }); val peak = maxOf(1L, all.firstOrNull()?.second ?: 1)
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    PlainSection("花在哪里", Modifier.animateContentSize()) {
        if (all.isEmpty()) Text(empty, color = c.onSurfaceVariant)
        for ((name, net) in if (expanded) all else all.take(5)) {
            Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable { open(name) }.padding(vertical = 9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Money.full(net), Modifier.padding(start = 10.dp), fontWeight = FontWeight.SemiBold)
                    Text(if (net <= 0) "退款" else if (net * 100 < total) "<1%" else "${Math.round(net * 100.0 / total)}%", Modifier.width(46.dp), fontSize = 13.sp, color = c.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
                Box(Modifier.padding(top = 7.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(t.track)) {
                    if (net > 0) Box(Modifier.fillMaxWidth(net.toFloat() / peak).fillMaxHeight().clip(CircleShape).background(t.mark))
                }
            }
        }
        if (all.size > 5) ActionText({ expanded = !expanded }, contentPadding = PaddingValues(end = 16.dp)) { Text(if (expanded) "收起" else "其余 ${all.size - 5} 类", color = t.clayText) }
    }
}

@Composable
fun Largest(model: MoneyModel, list: List<Entry>) {
    val top = remember(list) { list.filter { it.fields.kind == Kind.Expense }.sortedByDescending { it.fields.cents }.take(5) }
    if (top.isEmpty()) return
    PlainSection("大额支出") { EntryLines(model, top) }
}

/** 流水行，渠道用图标表示。备注和对账来源留在编辑页，这里只给待核标记。 */
@Composable
fun EntryRow(entry: Entry, time: String, detail: String, padding: PaddingValues, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme; val f = entry.fields
    val channel = remember(entry) { Channel.of(entry) }
    val bank = remember(entry) { Channel.funding(entry) }
    val warn = LocalTones.current.warnInk
    // 在途款底层是转账，单独叫“待收款”。
    val status = if (f.receivable) "待收款" else if (f.kind != Kind.Expense) f.kind.label else ""
    val meta = buildAnnotatedString {
        if (f.pending) { withStyle(SpanStyle(color = warn, fontWeight = FontWeight.Medium)) { append("待核") }; append("  ") }
        append(listOf(time, status, detail.takeUnless { f.receivable && it == Kind.Transfer.label }.orEmpty(), bank?.label.orEmpty()).filter { it.isNotEmpty() }.distinct().joinToString(" · "))
    }
    Row(Modifier.fillMaxWidth().clickable(null, mochiPressIndication(MochiRoundedRectangle(16.dp)), onClick = onClick).semantics { if (channel != null) stateDescription = listOfNotNull(channel.label, bank?.let { "${it.label}付款" }).joinToString("，") }.padding(padding), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // 分类是主图标，认得出支付渠道时在右下角带一个小标。
        Box {
            CategoryIcon(f.category, 36.dp)
            if (channel != null) Box(Modifier.align(Alignment.BottomEnd).offset(4.dp, 3.dp).clip(RoundedCornerShape(6.dp)).background(c.background).padding(1.5.dp)) { ChannelIcon(channel, 15.dp, mini = true) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(f.merchant, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(f.signed, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular),
            color = when (f.kind) { Kind.Expense -> c.onSurface; Kind.Transfer -> c.onSurfaceVariant; else -> LocalTones.current.clayText })
    }
}
