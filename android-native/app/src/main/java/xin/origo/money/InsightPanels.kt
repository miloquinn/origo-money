package xin.origo.money

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import ui.feice.mochi.basic.MochiStat
import ui.feice.mochi.basic.MochiStatRow

/* 收支分析里的图。计算都在 Stats.kt。 */

/** 收入固定用配色里的青色，净支出用主色，两处图一致。 */
private const val INCOME_SERIES = 4
/** 收入各类换一套次序，最大的一类用青色，免得和支出混在一起。 */
private val IncomeOrder = intArrayOf(4, 1, 3, 2, 0)

@Composable
private fun streamColor(index: Int, income: Boolean = false): Color = LocalTones.current.let { t ->
    when (index) {
        Flow.REST -> t.rest
        Flow.SAVED -> if (t.dark) Color(0xFF9DB886) else Color(0xFF6E8B57)
        Flow.OVER -> MaterialTheme.colorScheme.error
        else -> t.series[if (income) IncomeOrder[index] else index]
    }
}

@Composable
internal fun BalanceCard(flow: Flow) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    val note = flow.saved?.let { "收入留下了 $it%" } ?: if (flow.income.sum <= 0) "这段时间没有收入" else "花的比收入多"
    AmountCard("结余", flow.balance, note) {
        MochiStatRow(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            for ((label, cents) in listOf("收入" to flow.income.sum, "净支出" to flow.expense.sum))
                MochiStat(Money.full(cents), label, valueStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = ink))
        }
    }
}

/** 左边是来源，右边是去向，带子的粗细就是金额。点名字看那一类的流水。 */
@Composable
internal fun FlowPanel(flow: Flow, open: (String, Boolean) -> Unit) = Panel(title = "钱从哪来，流向哪") {
    val c = MaterialTheme.colorScheme
    val left = flow.sources.map { it to streamColor(it.color, income = true) }; val right = flow.uses.map { it to streamColor(it.color) }
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    // 每一段至少留得下两行字，放大字号时整张图跟着变高。
    val row = 40.dp * scale
    val height = maxOf(280.dp, row * maxOf(left.size, right.size) + 120.dp)
    val grow = remember(flow) { Animatable(0f) }
    LaunchedEffect(flow) { grow.animateTo(1f, tween(520)) }
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        val side = (maxWidth * .27f).coerceAtMost(150.dp)
        fun place(items: List<Pair<Stream, Color>>) = flowLayout(items.map { it.first.cents }, flow.total, height.value, row.value)
        val a = remember(flow, height, row) { place(left) }; val b = remember(flow, height, row) { place(right) }
        Canvas(Modifier.fillMaxWidth().fillMaxHeight().clearAndSetSemantics {}) {
            val bar = 6.dp.toPx(); val x0 = side.toPx(); val x1 = size.width - side.toPx(); val mid = (size.width - bar) / 2
            // 两侧各自留了间隙，中间合成一根连续的柱子。
            val trunk = a.scale * flow.total; val top = (height.value - trunk) / 2
            fun bands(items: List<Pair<Stream, Color>>, at: FlowLayout, outer: Float, inner: Float) {
                var y = top
                items.forEachIndexed { i, (s, color) ->
                    val h = s.cents * a.scale; val from = at.top[i]
                    val path = Path().apply {
                        val m = (outer + inner) / 2
                        moveTo(outer, from.dp.toPx()); cubicTo(m, from.dp.toPx(), m, y.dp.toPx(), inner, y.dp.toPx())
                        lineTo(inner, (y + h).dp.toPx()); cubicTo(m, (y + h).dp.toPx(), m, (from + h).dp.toPx(), outer, (from + h).dp.toPx()); close()
                    }
                    drawPath(path, color.copy(alpha = .28f * grow.value))
                    drawRoundRect(color, Offset(if (outer < inner) outer - bar else outer, from.dp.toPx()), Size(bar, h.dp.toPx().coerceAtLeast(3.dp.toPx())), CornerRadius(2.dp.toPx()))
                    y += h
                }
            }
            bands(left, a, x0, mid); bands(right, b, x1, mid + bar)
            drawRoundRect(c.onSurface, Offset(mid, top.dp.toPx()), Size(bar, trunk.dp.toPx()), CornerRadius(2.dp.toPx()))
        }
        @Composable fun label(s: Stream, y: Float, income: Boolean) {
            val known = s.color >= 0
            Column(Modifier.align(if (income) Alignment.TopStart else Alignment.TopEnd).offset(y = (y - row.value / 2).dp).width(side - 12.dp).height(row).clip(RoundedCornerShape(10.dp))
                .then(if (known) Modifier.clickable(onClickLabel = "查看流水", role = Role.Button) { open(s.name, income) } else Modifier).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.Center, horizontalAlignment = if (income) Alignment.End else Alignment.Start) {
                Text(s.name, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicText(Money.full(s.cents), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = Tabular, color = c.onSurfaceVariant, textAlign = if (income) TextAlign.End else TextAlign.Start),
                    maxLines = 1, softWrap = false, autoSize = fit(8f, 12f))
            }
        }
        left.forEachIndexed { i, (s, _) -> label(s, a.center[i], true) }
        right.forEachIndexed { i, (s, _) -> label(s, b.center[i], false) }
    }
}

/** 流向图一侧的位置，单位 dp。scale 是每分钱的高度，两侧相同才能对上中间。 */
private const val TRUNK = 150f
internal class FlowLayout(val scale: Float, val top: List<Float>, val center: List<Float>)

/** 每段的格子不小于 [row]，带子在自己的格子里居中，所以文字不会叠在一起。 */
internal fun flowLayout(cents: List<Long>, total: Long, height: Float, row: Float): FlowLayout {
    // 固定留出一段高度画带子，另一侧段数不同也得到同样的比例。
    val scale = if (total <= 0) 0f else TRUNK / total
    val slots = cents.map { maxOf(row, it * scale + 8f) }
    // 格子放不下时整体等比收紧，放得下时把余量平均分到段间。
    val sum = slots.sum(); val gap = if (cents.size > 1) ((height - sum) / (cents.size + 1)).coerceAtLeast(0f) else 0f
    val fit = if (sum > height) height / sum else 1f
    var y = (height - sum * fit - gap * (cents.size - 1)) / 2
    val center = slots.map { s -> (y + s * fit / 2).also { y += s * fit + gap } }
    return FlowLayout(scale, center.mapIndexed { i, m -> m - cents[i] * scale / 2 }, center)
}

/** 放不下时缩小数字。下限不随系统字号放大，免得数字被裁掉一截看错。 */
@Composable
private fun fit(min: Float, max: Float) = TextAutoSize.StepBased((min / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp, max.sp, .25.sp)

/** 分类与上一期相比的变化，先看变化最大的几类。 */
@Composable
internal fun Changes(stats: Stats, open: (String) -> Unit) = Panel(title = "和${stats.versus}比") {
    val c = MaterialTheme.colorScheme
    val present = remember(stats) { stats.list.map { it.fields.category }.toSet() }
    for (row in stats.changes.take(4)) {
        val count = when { row.count > 0 -> "多了 ${row.count} 笔"; row.count < 0 -> "少了 ${-row.count} 笔"; else -> "笔数一样" }
        InsightRow(row.name, row.name, count, if (row.name in present) ({ open(row.name) }) else null) {
            Text((if (row.cents > 0) "+" else "") + Money.full(row.cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontSize = 16.sp, fontWeight = FontWeight.Medium,
                color = if (row.cents > 0) LocalTones.current.clayText else c.onSurface, maxLines = 1, softWrap = false)
        }
    }
}

/** 名次靠前的商家或付款方。 */
@Composable
internal fun Payees(stats: Stats, title: String, open: (String) -> Unit) {
    if (stats.merchants.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Panel(title = title) {
        for (row in stats.merchants.take(if (expanded) 20 else 5)) InsightRow(row.name, row.category, "${row.count} 笔 · ${row.category}", { open(row.name) }) {
            Text(Money.full(row.cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
            Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
        }
        if (stats.merchants.size > 5) ActionText({ expanded = !expanded }) { Text(if (expanded) "收起" else "再看 ${minOf(15, stats.merchants.size - 5)} 家", color = LocalTones.current.clayText) }
    }
}

@Composable
private fun InsightRow(name: String, category: String, detail: String, open: (() -> Unit)?, end: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).then(if (open != null) Modifier.clickable(onClickLabel = "查看流水", role = Role.Button, onClick = open) else Modifier).semantics(mergeDescendants = true) {}
        .heightIn(min = 56.dp).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CategoryIcon(category, 36.dp)
        // 大字号时金额移到名字下面，名字才有地方。
        val stacked = LocalDensity.current.fontScale >= 1.5f
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name.ifBlank { "未写商户" }, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (stacked) Row(verticalAlignment = Alignment.CenterVertically, content = end)
        }
        if (!stacked) end()
    }
}

/** 按月看支出的日历，颜色越深花得越多，点一天看当天流水。 */
@Composable
internal fun DayCalendar(stats: Stats, today: LocalDate, open: (String) -> Unit) = Panel(title = "每天支出") {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    val heat = remember(stats) { heat(stats.bars) }
    val used = remember(stats) { stats.list.map { it.fields.day }.toSet() }
    MochiStatRow(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        val style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
        stats.average?.let { MochiStat(Money.full(it), "日均", valueStyle = style) }
        stats.peak?.let { MochiStat(Money.full(it.cents), "单日最高", valueStyle = style) }
        MochiStat("${stats.idle} 天", "没花钱", valueStyle = style)
    }
    val lead = stats.period.start.dayOfWeek.value - 1
    val cells = List<Bar?>(lead) { null } + stats.bars
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (d in "一二三四五六日") Text("$d", Modifier.weight(1f), fontSize = 12.sp, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        for (week in cells.chunked(7)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (i in 0..6) {
                val bar = week.getOrNull(i)
                if (bar == null) { Box(Modifier.weight(1f)); continue }
                val on = bar.key in used; val future = bar.key > "$today"
                val level = heat[bar.key] ?: 0
                val back = if (level > 0) t.mark.copy(alpha = floatArrayOf(.1f, .22f, .38f, .6f)[level - 1]) else if (future && !on) Color.Transparent else c.surfaceContainerHighest
                Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(11.dp)).background(back)
                    .then(if (on) Modifier.clickable(onClickLabel = "查看流水", role = Role.Button) { open(bar.key) } else Modifier)
                    .describe("${bar.name}，${if (on) "支出 ${Money.full(bar.cents)}" else if (future) "还没到" else "没花钱"}")
                    .padding(horizontal = 2.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text("${bar.key.takeLast(2).toInt()}", fontSize = 13.sp, lineHeight = 16.sp, fontWeight = if (bar.key == "$today") FontWeight.Bold else FontWeight.Medium,
                        color = if (bar.key == "$today") t.clayText else if (future) c.onSurfaceVariant else c.onSurface, maxLines = 1)
                    BasicText(if (on) Money.short(bar.cents) else if (future) "" else "–", maxLines = 1, softWrap = false,
                        style = MaterialTheme.typography.labelSmall.copy(color = if (on) c.onSurface else c.onSurfaceVariant, fontFeatureSettings = Tabular, textAlign = TextAlign.Center),
                        autoSize = fit(6.5f, 11f))
                }
            }
        }
    }
}

private fun Modifier.describe(text: String) = semantics(mergeDescendants = true) { contentDescription = text }

/** 收入由哪几类组成：一根分段条加逐类明细。 */
@Composable
internal fun Composition(stats: Stats, open: (String) -> Unit) = Panel(title = "收入组成") {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    fun color(name: String) = stats.colors[name]?.let { t.series[IncomeOrder[it]] } ?: t.rest
    val positive = stats.categories.filter { it.cents > 0 }
    if (positive.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).height(20.dp).clip(CircleShape).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        // 太小的一类也留一丝看得见的宽度。
        for (s in positive) Box(Modifier.weight((s.cents.toFloat() / stats.positive).coerceAtLeast(.012f)).fillMaxHeight().background(color(s.name)))
    }
    for (s in stats.categories) {
        val count = stats.list.count { it.fields.category == s.name }
        InsightRow(s.name, s.name, "$count 笔", { open(s.name) }) {
            Column(horizontalAlignment = Alignment.End) {
                Text(Money.full(s.cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(color(s.name)))
                    Text(stats.share(s), fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

/** 近六个月收入和净支出并排，点一个月看两个数。 */
@Composable
internal fun SixMonths(months: List<MonthPair>) = Panel(title = "近六个月") {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    val earn = t.series[INCOME_SERIES]; val spend = t.mark
    var focus by rememberSaveable(months.last().month) { mutableStateOf(months.last().month) }
    // 恢复的选择可能已不在这六个月里，例如跨月后再回来。
    val shown = months.firstOrNull { it.month == focus } ?: months.last()
    val high = maxOf(1L, months.maxOf { maxOf(it.income, it.net) })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (m in months) {
            val on = m === shown
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (on) c.surfaceContainerHighest else Color.Transparent).clickable(role = Role.Button) { focus = m.month }
                .semantics(mergeDescendants = true) { selected = on; contentDescription = "${Day.monthName(m.month)}，收入 ${Money.full(m.income)}，净支出 ${Money.full(m.net)}" }
                .padding(top = 10.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.height(116.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                    for ((cents, color) in listOf(m.income to earn, m.net to spend))
                        Box(Modifier.width(12.dp).height((116f * maxOf(0L, cents) / high).dp.coerceAtLeast(if (cents > 0) 3.dp else 0.dp)).clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp)).background(color))
                }
                Text("${m.month.takeLast(2).toInt()}月", Modifier.padding(top = 6.dp).clearAndSetSemantics {}, fontSize = 12.sp, color = if (on) c.onSurface else c.onSurfaceVariant, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
            }
        }
    }
    val m = shown
    for ((label, cents, color) in listOf(Triple("收入", m.income, earn), Triple("净支出", m.net, spend))) Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text("${m.month.takeLast(2).toInt()}月$label", Modifier.weight(1f), color = c.onSurfaceVariant)
        Text(Money.full(cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 总览里的收支分析入口，带当月每天支出的小图和花得最多的一类。 */
@Composable
internal fun InsightEntrance(model: MoneyModel, open: () -> Unit) {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    val today = LocalDate.parse(Day.today)
    val stats = remember(model.entries, model.month, today) { Stats(model.entries, Period(Span.Month, LocalDate.parse("${model.month}-01")), false, today) }
    val top = stats.categories.firstOrNull { it.cents > 0 }
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).semantics(mergeDescendants = true) {}.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("收支分析", fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(if (top != null) "${top.name}最多，占 ${stats.share(top)}" else "每天支出与流向", Modifier.weight(1f), fontSize = 14.sp, color = c.onSurfaceVariant, textAlign = TextAlign.End, maxLines = 2)
            Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
        }
        if (stats.peak != null) MiniBars(stats.bars, stats.peak.cents, 44.dp, t.mark, t.track)
    }
}

/** 迷你柱图。大额按平方根压缩，免得一笔房租让其他日子都看不见，只看起伏不读数。 */
@Composable
private fun MiniBars(bars: List<Bar>, peak: Long, height: Dp, on: Color, off: Color) = Canvas(Modifier.fillMaxWidth().padding(end = 4.dp).height(height).clearAndSetSemantics {}) {
    val slot = size.width / bars.size; val w = slot * .62f
    bars.forEachIndexed { i, b ->
        val h = if (b.cents > 0) (size.height * kotlin.math.sqrt(b.cents.toFloat() / peak)).coerceAtLeast(w) else w
        drawRoundRect(if (b.cents > 0) on else off, Offset(slot * i + (slot - w) / 2, size.height - h), Size(w, h), CornerRadius(w / 2))
    }
}
