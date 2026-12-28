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

    /** 进行中的一期只和上一期同样进度比。上一期没有流水，或去年不是从年初记起时不比。 */
    val comparison: String? = run {
        val last = period.shift(-1, today); val current = today in period
        val until = if (current) minOf(last.end, today.minus(1, period.span.unit)) else last.end
        val base = entries.filter { last.covers(it) && it.fields.day <= "$until" }
        if (base.isEmpty() || period.span == Span.Year && entries.minOf { it.fields.month } > "${last.start}".take(7)) return@run null
        val now = if (current) value(list.filter { it.fields.day <= "$today" }) else sum
        val diff = now - value(base)
        val label = when (period.span) { Span.Week -> if (current) "上周同期" else "前一周"; Span.Month -> if (current) "上月同期" else "上月"; Span.Year -> if (current) "去年同期" else "上一年" }
        if (diff == 0L) "与${label}持平" else "比$label${if (diff > 0) "多" else "少"} ${Money.full(abs(diff))}"
    }

    companion object { const val COLORS = 5 }
}
