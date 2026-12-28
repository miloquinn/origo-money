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
import kotlin.math.atan2
import kotlin.math.hypot
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiStat
import ui.feice.mochi.basic.MochiStatRow
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.Text as MochiText

/** 从总览打开的统计：每日趋势和收支结构，点图上的一天或一个分类看那几笔流水。 */
@Composable
fun StatsScreen(model: MoneyModel, padding: PaddingValues, back: () -> Unit) {
    val today = LocalDate.parse(Day.today)
    var income by rememberSaveable { mutableStateOf(false) }
    var span by rememberSaveable { mutableStateOf(Span.Month) }
    var anchor by rememberSaveable { mutableStateOf(if (model.month == Day.thisMonth) Day.today else "${model.month}-01") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var bar by rememberSaveable { mutableStateOf<String?>(null) }
    val period = Period(span, LocalDate.parse(anchor))
    val stats = remember(model.entries, period, income, today) { Stats(model.entries, period, income, today) }
    val detail = category != null || bar != null
    BackHandler(detail && model.page == Page.Overview && model.editor == null) { category = null; bar = null }
    val holder = rememberSaveableStateHolder()
    holder.SaveableStateProvider(if (detail) "$category|$bar" else "charts") {
        if (detail) StatsDetail(model, padding, stats, category, bar) { category = null; bar = null }
        else Charts(model, padding, stats, today, back, { income = it }, { span = it }, { anchor = "$it" }, { category = it }, { bar = it })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Charts(model: MoneyModel, padding: PaddingValues, stats: Stats, today: LocalDate, back: () -> Unit, setIncome: (Boolean) -> Unit, setSpan: (Span) -> Unit,
                   setAnchor: (LocalDate) -> Unit, openCategory: (String) -> Unit, openBar: (String) -> Unit) {
    val period = stats.period
    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp)) {
            ActionIcon(back, Modifier.align(Alignment.CenterStart)) { Icon(Icons.Left, "返回总览") }
            Segments(listOf("支出", "收入"), if (stats.income) 1 else 0, Modifier.align(Alignment.Center).padding(horizontal = 52.dp).widthIn(min = 168.dp)) { setIncome(it == 1) }
        }
        Column(Modifier.widthIn(max = 1080.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Segments(Span.entries.map { it.label }, period.span.ordinal) { setSpan(Span.entries[it]) }
            Stepper(model, period, today, setAnchor)
        }
        PullToRefreshBox(model.syncing, { model.manualRefresh() }, Modifier.weight(1f)) {
            BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
                val wide = maxWidth >= 720.dp
                Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 4.dp).padding(padding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    model.stale?.let { Notice(it, action = "重试") { model.manualRefresh() } }
                    AmountCard(if (stats.income) "收入" else "净支出", stats.sum, stats.comparison ?: "共 ${stats.list.size} 笔")
                    if (stats.list.isEmpty()) {
                        Empty(if (stats.income) "这段时间没有收入" else "这段时间没有支出", "可以换一段时间查看。") {}
                        return@Column
                    }
                    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { Box(Modifier.weight(1f)) { Trend(stats, openBar) }; Box(Modifier.weight(1f)) { Structure(stats, openCategory) } }
                    else { Trend(stats, openBar); Structure(stats, openCategory) }
                    if (!stats.income) Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) { Largest(model, stats.list); Breakdown(stats.all) }
                }
            }
        }
    }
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
private fun StatsDetail(model: MoneyModel, padding: PaddingValues, stats: Stats, category: String?, bar: String?, back: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val rows = remember(stats, category, bar) { stats.list.filter { (category == null || it.fields.category == category) && (bar == null || it.fields.time.startsWith(bar)) }.newestFirst() }
    val sum = remember(rows) { Summary(rows).let { if (stats.income) it.income else it.net } }
    val title = category ?: stats.bars.firstOrNull { it.key == bar }?.name.orEmpty()
    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(back) { Icon(Icons.Left, "返回统计") }
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = Serif.copy(fontSize = 22.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(if (category != null) stats.period.title(LocalDate.parse(Day.today)) else null, "${rows.size} 笔").joinToString(" · "), fontSize = 13.sp, color = c.onSurfaceVariant)
            }
            Text(Money.full(sum), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        LazyColumn(Modifier.widthIn(max = 720.dp).weight(1f).padding(horizontal = 20.dp), contentPadding = padding) {
            itemsIndexed(rows, key = { _, e -> e.id }) { i, e ->
                if (i > 0) MochiHorizontalDivider(Modifier.padding(start = 46.dp), color = c.outlineVariant)
                EntryRow(e, if (bar?.length == 10) e.fields.clock else Day.name(e.fields.day), if (category == null) e.fields.category else "", PaddingValues(vertical = 12.dp)) { model.edit(e) }
            }
            if (rows.isEmpty()) item { Text("没有流水了。", Modifier.padding(vertical = 24.dp), color = c.onSurfaceVariant) }
        }
    }
}
