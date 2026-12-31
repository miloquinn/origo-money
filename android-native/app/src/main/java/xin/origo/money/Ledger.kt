package xin.origo.money

import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

enum class Kind(val key: String, val label: String, val presets: List<String>) {
    Expense("expense", "支出", listOf("餐饮", "交通", "购物", "居家", "医疗", "娱乐")),
    Income("income", "收入", listOf("工资", "其他收入")),
    Refund("refund", "退款", listOf("购物", "餐饮", "交通")),
    Transfer("transfer", "转账", listOf("转账")),
    SalesReturn("sales_return","销退",listOf("销售退款"));

    /** 分类通用的类型。退款冲减原来的支出，两者共用分类。 */
    val sharing: List<Kind> get() = if (this == Expense || this == Refund) listOf(Expense, Refund) else listOf(this)

    companion object { fun of(key: String) = entries.first { it.key == key } }
}

/** 换类型后的分类：适用就保留，否则还原这个类型上次的分类，没有就留空重选。已经清空时也要能还原。 */
internal fun categoryAfterChange(current: String, remembered: String?, fits: (String) -> Boolean) =
    if (current.isNotEmpty() && fits(current)) current else remembered.orEmpty()

data class Book(val id: Long, val name: String, val company: Boolean) {
    val type get() = if (company) "公司" else "个人"
    /** 每次登录都从个人账本开始。名字只在读到真实名称之前顶替，类型看 id 和 company。 */
    companion object { val Personal = Book(0, "个人账本", false) }
}

/** 待核对只是备注开头的固定标记，标为已核对时仅去掉它。 */
const val DUE_MARK="【待收款】"
const val PENDING_MARK = "【待核对】"

/** 可编辑的内容。金额是整数分，时间是北京时间字符串，都不经过浮点或本机时区。 */
data class Fields(val time: String, val kind: Kind, val cents: Long, val merchant: String, val category: String, val note: String) {
    val receivable get()=kind==Kind.Transfer && note.startsWith(DUE_MARK)
    val pending get() = note.startsWith(PENDING_MARK)
    val month get() = time.take(7)
    val day get() = time.take(10)
    val clock get() = time.drop(11).take(5)
    val signed get() = when (kind) { Kind.Expense, Kind.SalesReturn -> "−"; Kind.Transfer -> ""; else -> "+" } + Money.full(cents)
}

data class Entry(val id: Long, val version: Long, val source: String, val fields: Fields, val device: String = "") {
    val sourceName get() = sourceLabel(source)
    val sourceDetail: String get() = sourceDetail(device, source)
    fun matches(query: String): Boolean {
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val text = fold(with(fields) { listOf(merchant, category, note, kind.label, sourceDetail, Money.input(cents), Money.full(cents)) }.joinToString("\n"))
        return words.all { it in text }
    }
    private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
}

fun sourceLabel(source: String) = when (source) { "manual" -> "手动"; "xiaobu" -> "账单导入"; "shortcut" -> "快捷指令"; "reconcile" -> "对账补录"; "agent" -> "智能体"; else -> "未知" }

fun deviceLabel(device: String) = device.ifBlank { "未知设备" }
/** 在哪台设备上、用什么方式记的。 */
fun sourceDetail(device: String, source: String) = "${deviceLabel(device)} · ${sourceLabel(source)}"

object Money {
    fun full(cents: Long) = "${if (cents < 0) "−" else ""}¥${"%,d".format(Locale.US, abs(cents) / 100)}.${"%02d".format(Locale.US, abs(cents) % 100)}"
    fun input(cents: Long) = "${cents / 100}.${"%02d".format(Locale.US, cents % 100)}"
    fun short(cents: Long): String {
        val yuan = abs(cents) / 100.0
        val sign = if (cents < 0) "−" else ""
        return sign + when {
            yuan > 0 && yuan < 1 -> "<1"
            yuan.roundToLong() < 10_000 -> yuan.roundToLong().toString()
            else -> (if (yuan < 1_000_000) "%.1f" else "%.0f").format(Locale.US, yuan / 10_000).removeSuffix(".0") + "万"
        }
    }
    fun parse(text: String): Long? {
        val clean = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().removePrefix("¥").trim().replace('。', '.')
        // 逗号只当千分位用，12,34 这类写错位置的直接拒绝。
        if (',' in clean && !Regex("[0-9]{1,3}(,[0-9]{3})+(\\.[0-9]{1,2})?").matches(clean)) return null
        val m = Regex("([0-9]{0,10})(?:\\.([0-9]{0,2}))?").matchEntire(clean.replace(",", "")) ?: return null
        val cents = (m.groupValues[1].toLongOrNull() ?: 0) * 100 + m.groupValues[2].padEnd(2, '0').toLong()
        return cents.takeIf { it > 0 }
    }
}

object Day {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    fun now(): LocalDateTime = LocalDateTime.now(zone).withNano(0)
    fun text(t: LocalDateTime): String = t.format(stamp)
    fun parse(t: String): LocalDateTime = LocalDateTime.parse(t)
    fun moment(seconds: Long): String = java.time.Instant.ofEpochSecond(seconds).atZone(zone).let {
        "${if (it.year == now().year) "" else "${it.year}年"}${it.monthValue}月${it.dayOfMonth}日 ${text(it.toLocalDateTime()).drop(11).take(5)}"
    }
    val today get() = text(now()).take(10)
    val thisMonth get() = text(now()).take(7)
    fun shift(month: String, delta: Long): String = YearMonth.parse(month).plusMonths(delta).toString()
    fun monthName(month: String) = YearMonth.parse(month).let { "${it.year}年${it.monthValue}月" }
    fun name(day: String, year: Boolean = false) = LocalDate.parse(day).let {
        "${if (year) "${it.year}年" else ""}${it.monthValue}月${it.dayOfMonth}日 周${"一二三四五六日"[it.dayOfWeek.value - 1]}"
    }
}

/** 同步时间只在当天省略日期，隔天打开才不会误会是刚刚。 */
internal fun syncedLabel(at: String, today: String = Day.today): String {
    val clock = at.drop(11).take(5)
    return if (at.take(10) == today || at.length < 16) clock else "${at.substring(5, 7).toInt()}月${at.substring(8, 10).toInt()}日 $clock"
}

class Summary(entries: Iterable<Entry>) {
    var expense = 0L; private set
    var income = 0L; private set
    var refund = 0L; private set
    var transfer = 0L; private set
    var count = 0; private set
    init {
        for (e in entries) {
            count++
            when (e.fields.kind) {
                Kind.Expense -> expense += e.fields.cents
                Kind.Income -> income += e.fields.cents
                Kind.Refund -> refund += e.fields.cents
                Kind.SalesReturn -> income -= e.fields.cents
                Kind.Transfer -> if(!e.fields.receivable) transfer += e.fields.cents
            }
        }
    }
    val net get() = expense - refund
    val balance get() = income - net
}

fun List<Entry>.newestFirst() = sortedWith(compareByDescending<Entry> { it.fields.time }.thenByDescending { it.id })
fun List<Entry>.categories(): List<Pair<String, Long>> =
    filter { it.fields.kind == Kind.Expense || it.fields.kind == Kind.Refund }.groupBy { it.fields.category }
        .map { it.key to Summary(it.value).net }.sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })

/** 本月只和上月同期比，不拿半个月去比整月。 */
fun List<Entry>.comparison(month: String, today: String = Day.today): String? {
    val current = month == today.take(7)
    val limit = if (current) today.takeLast(2) else "99"
    fun pick(m: String) = filter { it.fields.month == m && it.fields.day.takeLast(2) <= limit }
    val base = pick(Day.shift(month, -1)).ifEmpty { return null }
    val diff = Summary(pick(month)).net - Summary(base).net
    val label = if (current) "上月同期" else "上月"
    return if (diff == 0L) "与${label}持平" else "比$label${if (diff > 0) "多" else "少"} ${Money.full(abs(diff))}"
}

/** 一本账里每个分类记过几笔。流水没变就不用重算。 */
class CategoryUse(entries: List<Entry>) {
    private val kinds = entries.groupBy({ it.fields.kind }, { it.fields.category }).mapValues { (_, names) -> names.groupingBy { it }.eachCount() }
    val total: Map<String, Int> = HashMap<String, Int>().apply { for (counts in kinds.values) for ((name, n) in counts) merge(name, n, Int::plus) }
    /** 某个类型用过的分类，笔数多的在前。 */
    val ranked: Map<Kind, List<String>> = kinds.mapValues { (_, counts) -> counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key } }
}

/** 按用途分组，组内顺序固定，不随使用次数变动。 */
fun categorySections(names: List<String>, icons: Map<String, String>): List<Pair<CategorySection, List<String>>> =
    names.groupBy { CategorySection.of(it, icons[it]) }.toSortedMap().map { (section, list) ->
        section to list.sortedWith(compareBy({ name -> section.groups.indexOf(CategoryGroup.of(name)).takeIf { it >= 0 } ?: Int.MAX_VALUE }, { it }))
    }

/** 分类面板的搜索结果。没有同名分类时，键盘上点完成就去新建。 */
class CategoryChoice(names: List<String>, query: String) {
    private val text = query.trim()
    val exact = names.firstOrNull { it.equals(text, ignoreCase = true) }
    val matches = names.filter { it.contains(text, ignoreCase = true) }
    val tooLong = text.codePointCount(0, text.length) > 32
    val fresh = text.takeIf { it.isNotEmpty() && exact == null && !tooLong }
}
