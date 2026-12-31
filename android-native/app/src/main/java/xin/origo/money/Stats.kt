package xin.origo.money

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/* 统计页的计算，不含界面。支出按净支出算（减去退款），转账不计。 */

enum class Span(val label: String, val unit: ChronoUnit) { Week("周", ChronoUnit.WEEKS), Month("月", ChronoUnit.MONTHS), Year("年", ChronoUnit.YEARS) }

/** 一周、一月或一年。anchor 是其中任意一天，切换周期长短时据此定位。 */
data class Period(val span: Span, val anchor: LocalDate) {
    val start: LocalDate get() = when (span) {
        Span.Week -> anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Span.Month -> anchor.withDayOfMonth(1)
        Span.Year -> anchor.withDayOfYear(1)
    }
    val end: LocalDate get() = start.plus(1, span.unit).minusDays(1)
    operator fun contains(day: LocalDate) = day in start..end
    fun covers(entry: Entry) = entry.fields.day.let { it >= start.toString() && it <= end.toString() }
    /** 翻到包含今天的一期时停在今天，再切换长短仍是当前这一期。 */
    fun shift(by: Long, today: LocalDate) = Period(span, start.plus(by, span.unit)).let { if (today in it) it.copy(anchor = today) else it }
    fun title(today: LocalDate): String {
        val year = if (start.year == today.year) "" else "${start.year}年"
        return when (span) {
            Span.Week -> "$year${start.monthValue}月${start.dayOfMonth}日–${if (end.month == start.month) "" else "${end.monthValue}月"}${end.dayOfMonth}日"
            Span.Month -> "${start.year}年${start.monthValue}月"
            Span.Year -> "${start.year}年"
        }
    }
}

/** 图上的一根柱子。key 是日期或月份，label 为空时横轴不标。 */
data class Bar(val key: String, val label: String, val cents: Long, val name: String)

class Slice(val name: String, val cents: Long)

/** 某一期的支出或收入。entries 是整个账本。 */
class Stats(entries: List<Entry>, val period: Period, val income: Boolean, today: LocalDate = LocalDate.parse(Day.today)) {
    private val kinds = if (income) listOf(Kind.Income, Kind.SalesReturn) else listOf(Kind.Expense, Kind.Refund)
    private fun value(list: List<Entry>) = Summary(list).let { if (income) it.income else it.net }
    private fun total(list: List<Entry>) = list.groupBy { it.fields.category }.map { Slice(it.key, value(it.value)) }.sortedWith(compareByDescending<Slice> { it.cents }.thenBy { it.name })

    /** 当期全部流水，含转账。list 只留计入本页的。 */
    val all = entries.filter(period::covers)
    val list = all.filter { it.fields.kind in kinds }
    val sum = value(list)
    val bars: List<Bar> = if (period.span == Span.Year) {
        val months = list.groupBy { it.fields.month }
        List(12) { i -> "${period.start.year}-${(i + 1).toString().padStart(2, '0')}".let { Bar(it, "${i + 1}", value(months[it].orEmpty()), Day.monthName(it)) } }
    } else {
        val days = list.groupBy { it.fields.day }
        generateSequence(period.start) { it.plusDays(1) }.takeWhile { it <= period.end }.map { d ->
            val label = if (period.span == Span.Week) "一二三四五六日"[d.dayOfWeek.value - 1].toString() else if (d.dayOfMonth == 1 || d.dayOfMonth % 5 == 0) "${d.dayOfMonth}" else ""
            Bar("$d", label, value(days["$d"].orEmpty()), Day.name("$d"))
        }.toList()
    }
    val peak = bars.maxByOrNull { it.cents }?.takeIf { it.cents > 0 }

    /** 日均算到今天为止。按年看是月均，只算记过账的整月。 */
    val average: Long? = if (period.span == Span.Year) {
        val full = all.map { it.fields.month }.filter { it < today.toString().take(7) }.toSet()
        if (full.isEmpty()) null else bars.filter { it.key in full }.sumOf { it.cents } / full.size
    } else {
        val until = if (today in period) today else period.end
        value(list.filter { it.fields.day <= until.toString() }) / (ChronoUnit.DAYS.between(period.start, until) + 1)
    }

    val categories = total(list)
    /** 占比的分母只算正数，退款多于支出的分类不占份额。 */
    val positive = categories.sumOf { maxOf(0, it.cents) }
    fun share(slice: Slice) = when {
        slice.cents <= 0 -> if (income) "销退" else "退款"
        slice.cents * 1000 < positive -> "<0.1%"
        else -> "${"%.1f".format(java.util.Locale.US, slice.cents * 100.0 / positive).removeSuffix(".0")}%"
    }

    /** 颜色跟着分类走：按整个账本里的金额排位固定，翻到别的月份不换色。占不到位的补用空着的颜色。 */
    val colors: Map<String, Int> = run {
        val top = categories.filter { it.cents > 0 }.take(COLORS).map { it.name }
        val fixed = total(entries.filter { it.fields.kind in kinds }).take(COLORS).mapIndexed { i, s -> s.name to i }.toMap()
        val kept = top.mapNotNull { n -> fixed[n]?.let { n to it } }.toMap()
        val free = ((0 until COLORS) - kept.values.toSet()).iterator()
        top.associateWith { kept[it] ?: free.next() }
    }

    private val current = today in period
    private val previous = period.shift(-1, today)
    /** 进行中的一期只和上一期同样进度比。上一期没有流水，或去年不是从年初记起时为空，不比。 */
    private val base: List<Entry>? = run {
        val until = if (current) minOf(previous.end, today.minus(1, period.span.unit)) else previous.end
        val found = entries.filter { previous.covers(it) && it.fields.day <= "$until" }
        if (found.isEmpty() || period.span == Span.Year && entries.minOf { it.fields.month } > "${previous.start}".take(7)) null else found.filter { it.fields.kind in kinds }
    }
    private val sofar = if (current) list.filter { it.fields.day <= "$today" } else list
    val versus = when (period.span) { Span.Week -> if (current) "上周同期" else "前一周"; Span.Month -> if (current) "上月同期" else "上月"; Span.Year -> if (current) "去年同期" else "上一年" }
    val comparison: String? = base?.let {
        val diff = value(sofar) - value(it)
        if (diff == 0L) "与${versus}持平" else "比$versus${if (diff > 0) "多" else "少"} ${Money.full(abs(diff))}"
    }

    /** 各分类与上一期相差多少，变化大的在前。 */
    val changes: List<Change> = base?.let { old ->
        val now = sofar.groupBy { it.fields.category }; val then = old.groupBy { it.fields.category }
        (now.keys + then.keys).map { Change(it, value(now[it].orEmpty()) - value(then[it].orEmpty()), now[it].orEmpty().size - then[it].orEmpty().size) }
            .filter { it.cents != 0L }.sortedWith(compareByDescending<Change> { abs(it.cents) }.thenBy { it.name })
    }.orEmpty()

    /** 按商家或来源合计，金额大的在前。全是退款的不列。 */
    val merchants: List<Payee> = list.groupBy { it.fields.merchant }.map { (name, rows) ->
        Payee(name, value(rows), rows.size, rows.groupingBy { it.fields.category }.eachCount().maxBy { it.value }.key)
    }.filter { it.cents > 0 }.sortedWith(compareByDescending<Payee> { it.cents }.thenBy { it.name })

    /** 到今天为止没有计入本页流水的天数。 */
    val idle: Int = if (period.span == Span.Year) 0 else {
        val used = list.map { it.fields.day }.toSet()
        bars.count { it.key <= "$today" && it.key !in used }
    }

    companion object { const val COLORS = 5 }
}

class Change(val name: String, val cents: Long, val count: Int)
class Payee(val name: String, val cents: Long, val count: Int, val category: String)

/** 流向图的一段。color 是配色序号，[Flow.SAVED] 等负数有固定颜色。 */
class Stream(val name: String, val cents: Long, val color: Int)

/**
 * 一期的钱从哪来、流向哪。两边总额始终相等：收入多出来的是结余，花超的那部分记在来源一侧。
 * 退款多于支出的分类算来源，销退多于收入的分类算去向。
 */
class Flow(val income: Stats, val expense: Stats) {
    val balance = income.sum - expense.sum
    /** 收入里留下的比例，没有收入或花超了时不给。 */
    val saved: Int? = if (income.sum > 0 && balance >= 0) (balance * 100 / income.sum).toInt() else null
    val sources = side(income, 3) + listOfNotNull(minus(expense, "多出的退款"), if (balance < 0) Stream("超出收入", -balance, OVER) else null)
    val uses = listOfNotNull(if (balance > 0) Stream("结余", balance, SAVED) else null) + side(expense, 5) + listOfNotNull(minus(income, "多出的销退"))
    val total = sources.sumOf { it.cents }

    private fun side(stats: Stats, keep: Int): List<Stream> {
        val all = stats.categories.filter { it.cents > 0 }
        // 只剩一类时直接写它的名字，不必归成其余。
        val top = if (all.size <= keep + 1 && all.size <= Stats.COLORS) all else all.take(keep.coerceAtMost(Stats.COLORS))
        val rest = all.drop(top.size).sumOf { it.cents }
        return top.map { Stream(it.name, it.cents, stats.colors[it.name] ?: REST) } + listOfNotNull(if (rest > 0) Stream(if (stats.income) "其余收入" else "其余支出", rest, REST) else null)
    }
    private fun minus(stats: Stats, name: String) = stats.categories.filter { it.cents < 0 }.sumOf { -it.cents }.takeIf { it > 0 }?.let { Stream(name, it, REST) }

    companion object { const val REST = -1; const val SAVED = -2; const val OVER = -3 }
}

/** 截至某月的连续几个月，每月的收入和净支出。 */
class MonthPair(val month: String, val income: Long, val net: Long)
fun List<Entry>.recentMonths(last: String, count: Int = 6): List<MonthPair> {
    val groups = groupBy { it.fields.month }
    return List(count) { i -> Day.shift(last, (i - count + 1).toLong()).let { m -> Summary(groups[m].orEmpty()).let { MonthPair(m, it.income, it.net) } } }
}

/** 日历格子的深浅，按当月花钱各天的排位分四档，不让房租这类大额把其他日子都压成一个颜色。0 表示没花。 */
fun heat(bars: List<Bar>): Map<String, Int> {
    val used = bars.map { it.cents }.filter { it > 0 }.sorted()
    return bars.associate { b -> b.key to if (b.cents <= 0) 0 else ((used.indexOfLast { it <= b.cents } + 1) * 4 + used.size - 1) / used.size }
}
