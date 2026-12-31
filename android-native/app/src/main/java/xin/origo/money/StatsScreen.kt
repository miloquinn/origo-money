package xin.origo.money

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.hypot
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiStat
import ui.feice.mochi.basic.MochiStatRow
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.Text as MochiText

private enum class View(val label: String) { Flow("收支"), Expense("支出"), Income("收入") }
/** 图上点开的一段：某个分类、某家商户或某一天（某个月）。 */
private data class Pick(val category: String? = null, val merchant: String? = null, val bar: String? = null)

/** 从总览打开的收支分析。点图上的一天、一个分类或一家商户看那几笔流水。 */
@Composable
fun StatsScreen(model: MoneyModel, padding: PaddingValues, back: () -> Unit) {
    val today = LocalDate.parse(Day.today)
    var view by rememberSaveable { mutableStateOf(View.Flow) }
    var span by rememberSaveable { mutableStateOf(Span.Month) }
    var anchor by rememberSaveable { mutableStateOf(if (model.month == Day.thisMonth) Day.today else "${model.month}-01") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var merchant by rememberSaveable { mutableStateOf<String?>(null) }
    var bar by rememberSaveable { mutableStateOf<String?>(null) }
    var side by rememberSaveable { mutableStateOf(false) }
    val period = Period(span, LocalDate.parse(anchor))
    val expense = remember(model.entries, period, today) { Stats(model.entries, period, false, today) }
    val income = remember(model.entries, period, today) { Stats(model.entries, period, true, today) }
    val detail = category != null || merchant != null || bar != null
    fun close() { category = null; merchant = null; bar = null }
    fun open(pick: Pick, fromIncome: Boolean) { side = fromIncome; category = pick.category; merchant = pick.merchant; bar = pick.bar }
    BackHandler(detail && model.page == Page.Overview && model.editor == null) { close() }
    val holder = rememberSaveableStateHolder()
    holder.SaveableStateProvider(if (detail) "$side|$category|$merchant|$bar" else "charts") {
        if (detail) StatsDetail(model, padding, if (side) income else expense, Pick(category, merchant, bar)) { close() }
        else Charts(model, padding, expense, income, view, today, back, { view = it }, { span = it }, { anchor = "$it" }, ::open)
    }
}

@Composable
private fun Charts(model: MoneyModel, padding: PaddingValues, expense: Stats, income: Stats, view: View, today: LocalDate, back: () -> Unit, setView: (View) -> Unit, setSpan: (Span) -> Unit,
                   setAnchor: (LocalDate) -> Unit, open: (Pick, Boolean) -> Unit) {
    val period = expense.period
    val scroll = rememberScrollState()
    // 换一页从头看，返回时仍停在原处。
    val scope = rememberCoroutineScope()
    val switch = { next: View -> if (next != view) { scope.launch { scroll.scrollTo(0) }; setView(next) } }
    MonthViewport(model, { scroll.value }, {
        Row(Modifier.widthIn(max = 1080.dp).fillMaxWidth().heightIn(min = 52.dp).padding(start = 6.dp, end = 20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            ActionIcon(back) { Icon(Icons.Left, "返回总览", Modifier.size(20.dp)) }
            Box(Modifier.weight(1f), Alignment.Center) { Segments(View.entries.map { it.label }, view.ordinal, Modifier.widthIn(max = 320.dp).fillMaxWidth()) { switch(View.entries[it]) } }
            PillMenu(period.span.label, "按${period.span.label}查看，更换", Span.entries.map { "按${it.label}" }, period.span.ordinal, MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp)) { setSpan(Span.entries[it]) }
        }
        Box(Modifier.widthIn(max = 1080.dp).padding(horizontal = 20.dp)) { Stepper(model, period, today, setAnchor) }
    }) { inset ->
        BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
            val wide = maxWidth >= 720.dp
            Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().verticalScroll(scroll).padding(top = inset + 4.dp).padding(horizontal = 20.dp).padding(padding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                model.stale?.let { Notice(it, action = "重试") { model.manualRefresh() } }
                when (view) {
                    View.Flow -> {
                        val flow = remember(expense, income) { Flow(income, expense) }
                        BalanceCard(flow)
                        if (flow.total == 0L) { Empty("这段时间没有收支", "可以换一段时间查看。") {}; return@Column }
                        Halves(wide, { FlowPanel(flow) { name, fromIncome -> open(Pick(category = name), fromIncome) } },
                            if (expense.changes.isEmpty()) null else ({ Changes(expense) { open(Pick(category = it), false) } }))
                    }
                    View.Expense -> {
                        AmountCard("净支出", expense.sum, expense.comparison ?: "共 ${expense.list.size} 笔")
                        if (expense.list.isEmpty()) { Empty("这段时间没有支出", "可以换一段时间查看。") {}; return@Column }
                        Halves(wide, { if (period.span == Span.Month) DayCalendar(expense, today) { open(Pick(bar = it), false) } else Trend(expense) { open(Pick(bar = it), false) } },
                            { Structure(expense) { open(Pick(category = it), false) } })
                        Payees(expense, "花在哪些商家") { open(Pick(merchant = it), false) }
                        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) { Largest(model, expense.list); Breakdown(expense.all) }
                    }
                    View.Income -> {
                        AmountCard("收入", income.sum, income.comparison ?: "共 ${income.list.size} 笔")
                        val months = remember(model.entries, period) { model.entries.recentMonths(minOf("${period.end}", maxOf("$today", "${period.start}")).take(7)) }
                        if (income.list.isEmpty()) Empty("这段时间没有收入", "可以换一段时间查看。") {}
                        else Composition(income) { open(Pick(category = it), true) }
                        Halves(wide, { SixMonths(months) }, if (income.list.isEmpty()) null else ({ Payees(income, "收入来自哪里") { open(Pick(merchant = it), true) } }))
                    }
                }
            }
        }
    }
}

@Composable
private fun Halves(wide: Boolean, first: @Composable () -> Unit, second: (@Composable () -> Unit)?) {
    if (wide && second != null) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { Box(Modifier.weight(1f)) { first() }; Box(Modifier.weight(1f)) { second() } }
    else { first(); second?.invoke() }
}

/** 前后翻一期，点标题直接选月份或年份。 */
@Composable
private fun Stepper(model: MoneyModel, period: Period, today: LocalDate, go: (LocalDate) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val latest = remember(model.entries, today) { maxOf("$today", model.entries.maxOfOrNull { it.fields.day } ?: "") }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon({ go(period.shift(-1, today).anchor) }) { Icon(Icons.Left, "上一${period.span.label}") }
        Box(Modifier.weight(1f), Alignment.Center) {
            val title = period.title(today); val style = MaterialTheme.typography.titleMedium.copy(fontSize = if (title.length > 12) 15.sp else 17.sp)
            if (period.span == Span.Year) {
                val last = latest.take(4).toInt(); val first = minOf(last, model.entries.minOfOrNull { it.fields.month }?.take(4)?.toInt() ?: last)
                YearMenu(title, period.start.year, first, last, style) { go(if (it == today.year) today else LocalDate.of(it, 1, 1)) }
            } else MochiSurface(Modifier.semantics(mergeDescendants = true) { contentDescription = "$title，选择时间"; heading() }, shape = CircleShape, color = c.surfaceContainerHighest, contentColor = c.onSurface, onClick = { picking = true }) {
                Row(Modifier.align(Alignment.Center).heightIn(min = 48.dp).padding(start = 16.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    MochiText(title, Modifier.weight(1f, fill = false), c.onSurface, style, maxLines = 1, overflow = TextOverflow.Ellipsis, minFontScale = .6f)
                    Icon(Icons.Down, null, Modifier.padding(start = 2.dp).size(18.dp), tint = c.onSurfaceVariant)
                }
            }
        }
        ActionIcon({ go(period.shift(1, today).anchor) }, enabled = "${period.end}" < latest) { Icon(Icons.Right, "下一${period.span.label}") }
    }
    if (picking && period.span != Span.Year) MonthPicker(model, "${period.anchor}".take(7), { go(if (it == "$today".take(7)) today else LocalDate.parse("$it-01")) }) { picking = false }
}

@Composable
private fun Trend(stats: Stats, open: (String) -> Unit) {
    val yearly = stats.period.span == Span.Year; val name = if (stats.income) "收入" else "支出"
    var focus by rememberSaveable(stats.period.start, stats.period.span, stats.income) { mutableStateOf<String?>(null) }
    val c = MaterialTheme.colorScheme
    Panel(title = "${if (yearly) "每月" else "每日"}${name}趋势") {
        MochiStatRow(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
            for ((label, cents) in listOf((if (yearly) "月均" else "日均") to stats.average, (if (yearly) "单月最高" else "单日最高") to stats.peak?.cents)) if (cents != null)
                MochiStat(Money.full(cents), label, valueStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface))
        }
        BarChart(stats.bars, name, focus ?: stats.peak?.key, 236.dp, open) { focus = it }
    }
}

/** 环形图和分类明细。前五类各有颜色，其余合成一段灰色，明细里照样逐类列出。 */
@Composable
private fun Structure(stats: Stats, open: (String) -> Unit) {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current; val name = if (stats.income) "收入" else "支出"
    val top = stats.categories.filter { it.name in stats.colors }
    val rest = stats.positive - top.sumOf { it.cents }
    val slices = if (rest > 0) top + Slice("其余分类", rest) else top
    fun color(slice: Slice) = stats.colors[slice.name]?.let { t.series[it] } ?: t.rest
    var focus by rememberSaveable(stats.period.start, stats.period.span, stats.income) { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.animateContentSize(), "${name}结构") {
        if (slices.isNotEmpty()) Donut(slices, slices.map(::color), slices.indexOfFirst { it.name == focus }.takeIf { it >= 0 }, stats) { i -> slices[i].name.let { focus = if (focus == it) null else it } }
        val shown = if (expanded) stats.categories else stats.categories.take(maxOf(top.size, 1))
        for (row in shown) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "查看流水", role = Role.Button) { open(row.name) }.heightIn(min = 60.dp).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CategoryIcon(row.name, 36.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.name, Modifier.weight(1f), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Money.full(row.cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                    }
                    // 占比放在进度条右侧，大字号下也不挤分类名。
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).height(5.dp).clip(CircleShape).background(t.track)) {
                            if (row.cents > 0) Box(Modifier.fillMaxWidth((row.cents.toFloat() / stats.categories.first().cents).coerceAtLeast(.015f)).fillMaxHeight().clip(CircleShape).background(color(row)))
                        }
                        Text(stats.share(row), Modifier.widthIn(min = 46.dp), style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular), fontSize = 13.sp, color = c.onSurfaceVariant, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
                    }
                }
                Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
            }
        }
        val more = stats.categories.size - maxOf(top.size, 1)
        if (more > 0) ActionText({ expanded = !expanded }, contentPadding = PaddingValues(end = 16.dp)) { Text(if (expanded) "收起" else "其余 $more 类", color = t.clayText) }
    }
}

/** 环形图，点一段在圆心看它的占比。没点时显示最大的一类。 */
@Composable
private fun Donut(slices: List<Slice>, colors: List<Color>, focus: Int?, stats: Stats, pick: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val key = slices.map { it.name to it.cents }; val choose by rememberUpdatedState(pick)
    val grow = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { grow.animateTo(1f, tween(520)) }
    val total = slices.sumOf { it.cents }.toFloat(); val center = slices[focus ?: 0]
    Box(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 16.dp), Alignment.Center) {
        Canvas(Modifier.size(212.dp).clearAndSetSemantics { contentDescription = slices.joinToString("，") { "${it.name} ${stats.share(it)}" } }.pointerInput(key) {
            detectTapGestures { p ->
                val x = p.x - size.width / 2f; val y = p.y - size.height / 2f; val r = hypot(x, y)
                if (r > size.width / 2f || r < size.width * .26f) return@detectTapGestures
                // 从十二点方向顺时针换算成份额。
                val at = ((Math.toDegrees(atan2(y, x).toDouble()) + 450) % 360 / 360 * total).toFloat()
                var sum = 0f
                choose(slices.indexOfFirst { sum += it.cents; at <= sum }.coerceAtLeast(0))
            }
        }) {
            val wide = 32.dp.toPx(); val box = Size(size.width - wide, size.height - wide); val corner = Offset(wide / 2, wide / 2)
            val gap = if (slices.size > 1) Math.toDegrees(2.0 * density / (box.width / 2)).toFloat() else 0f
            var from = -90f
            slices.forEachIndexed { i, s ->
                val sweep = 360f * s.cents / total * grow.value
                // 份额再小也留出能看见的一丝，不让间隙把它吃掉。
                drawArc(colors[i].copy(alpha = if (focus == null || focus == i) 1f else .32f), from + gap / 2, (sweep - gap).coerceAtLeast(minOf(sweep, .6f)), false, corner, box, style = Stroke(wide))
                from += sweep
            }
        }
        Column(Modifier.widthIn(max = 128.dp).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(center.name, fontSize = 14.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stats.share(center), style = Serif.copy(fontSize = 28.sp), maxLines = 1)
        }
    }
}

/** 图上某一天、某个月或某个分类的流水。 */
@Composable
private fun StatsDetail(model: MoneyModel, padding: PaddingValues, stats: Stats, pick: Pick, back: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val (category, merchant, bar) = pick
    val rows = remember(stats, pick) { stats.list.filter { (category == null || it.fields.category == category) && (merchant == null || it.fields.merchant == merchant) && (bar == null || it.fields.time.startsWith(bar)) }.newestFirst() }
    val sum = remember(rows) { Summary(rows).let { if (stats.income) it.income else it.net } }
    val title = category ?: merchant ?: stats.bars.firstOrNull { it.key == bar }?.name.orEmpty()
    val subtitle = listOfNotNull(if (bar == null) stats.period.title(LocalDate.parse(Day.today)) else null, "${rows.size} 笔").joinToString(" · ")
    val listState = rememberLazyListState()
    FloatingBarViewport(
        offset = { if (listState.firstVisibleItemIndex > 0) Int.MAX_VALUE else listState.firstVisibleItemScrollOffset },
        header = {
            SubPageBar(title, back, Modifier.widthIn(max = 720.dp), backLabel = "返回收支分析", subtitle = subtitle) {
                Text(Money.full(sum), Modifier.padding(end = 4.dp), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    ) { inset ->
        LazyColumn(
            Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 20.dp),
            state = listState,
            contentPadding = PaddingValues(top = inset, bottom = padding.calculateBottomPadding())
        ) {
            itemsIndexed(rows, key = { _, e -> e.id }) { i, e ->
                if (i > 0) MochiHorizontalDivider(Modifier.padding(start = 46.dp), color = c.outlineVariant)
                EntryRow(e, if (bar?.length == 10) e.fields.clock else Day.name(e.fields.day), if (category == null) e.fields.category else "", PaddingValues(vertical = 12.dp)) { model.edit(e) }
            }
            if (rows.isEmpty()) item { Text("没有流水了。", Modifier.padding(vertical = 24.dp), color = c.onSurfaceVariant) }
        }
    }
}
