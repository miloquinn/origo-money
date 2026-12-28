package xin.origo.money

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiSurface

/* 支付渠道 */

/** 从备注认出的支付渠道。钱包排在银行前面：同一笔两种依据都有时，钱包才是付款入口，银行是出钱的卡。 */
enum class Channel(val label: String, val mark: String, val aliases: List<String>, val tint: Color, val icon: Int? = null, val wallet: Boolean = icon != null) {
    Wechat("微信", "", listOf("微信"), Color.Transparent, R.drawable.wechat_pay),
    Alipay("支付宝", "", listOf("支付宝"), Color.Transparent, R.drawable.alipay),
    Jd("京东支付", "", listOf("京东支付", "京东白条"), Color.Transparent, R.drawable.jd_pay),
    Douyin("抖音支付", "", listOf("抖音支付", "抖音月付"), Color.Transparent, R.drawable.douyin_pay),
    Unionpay("云闪付", "云", listOf("云闪付"), Color(0xFF0F7C86), wallet = true),
    Icbc("工行", "工", listOf("工行", "工商银行"), Color(0xFFB3261E)),
    Abc("农行", "农", listOf("农行", "农业银行"), Color(0xFF1B7F6B)),
    Boc("中行", "中", listOf("中行", "中国银行"), Color(0xFFA3243B)),
    Ccb("建行", "建", listOf("建行", "建设银行"), Color(0xFF2A5CA8)),
    Bocom("交行", "交", listOf("交行", "交通银行"), Color(0xFF2C3E86)),
    Cmb("招行", "招", listOf("招行", "招商银行"), Color(0xFFC0392B)),
    Psbc("邮储", "邮", listOf("邮储", "邮政储蓄"), Color(0xFF2E7D4F)),
    Spdb("浦发", "浦", listOf("浦发"), Color(0xFF1F4E8C)),
    Citic("中信", "信", listOf("中信银行"), Color(0xFFB5332C)),
    Ceb("光大", "光", listOf("光大银行"), Color(0xFF6B3FA0)),
    Cmbc("民生", "民", listOf("民生银行"), Color(0xFF2F7F8C)),
    Cib("兴业", "兴", listOf("兴业银行"), Color(0xFF23508F)),
    Pingan("平安", "平", listOf("平安银行"), Color(0xFFB84F17)),
    Cgb("广发", "广", listOf("广发银行"), Color(0xFFA8322D));

    private val alias = aliases.joinToString("|", "(?:", ")")
    /** 带流水编号的依据，如“微信123”“农行第4页第2笔”。 */
    private val numbered = Regex(
        if (wallet) alias + "(?:支付|账单)?\\s*(?:第\\s*)?[#＃]?\\d+(?![\\d元块年月.])"
        else alias + "(?:银行)?[^\\d\\s·，,、；;]{0,6}第\\s*\\d+\\s*[页笔条]")
    /** 单独成段的渠道名，如“工行月归集”。 */
    private val named = Regex("(?:^|[·，,、；;】]\\s*)" + alias + "(?:银行|支付|付款|收款|账单|流水|月归集|归集|储蓄卡|零钱|余额|卡|尾号\\d{4})*(?=\\s*(?:\$|[·，,、；;（(]))")

    companion object {
        fun of(entry: Entry) = entry.fields.note.let { read(it, true) ?: read(it, false) }
        /** 通过钱包付款时实际出钱的银行。只用于展示，不另算一笔。 */
        fun funding(entry: Entry) = of(entry)?.takeIf { it.wallet }?.let { read(entry.fields.note, false) }
        private fun read(note: String, wallet: Boolean): Channel? {
            val near = entries.filter { c -> c.wallet == wallet && c.aliases.any { it in note } }
            return near.firstOrNull { it.numbered.containsMatchIn(note) } ?: near.firstOrNull { it.named.containsMatchIn(note) }
        }
    }
}

/** 渠道筛选项，channel 为空表示没认出渠道的流水。 */
data class ChannelPick(val channel: Channel?) {
    val label get() = channel?.label ?: "未识别渠道"
}

/** 明细页的渠道条件，离开明细页就清空。 */
object ChannelFilter { var pick by mutableStateOf<ChannelPick?>(null) }

/** 带着条件去明细页，上一次的渠道条件不沿用。 */
fun MoneyModel.drill(next: Filter, month: String? = null, channel: ChannelPick? = null) {
    if (month != null) show(month)
    ChannelFilter.pick = channel
    openLedger(next)
}
/** 明细按年查看时，年份取自当前月份，先把月份移到那一年。 */
private fun MoneyModel.drillYear(year: String, next: Filter = Filter(), channel: ChannelPick? = null) =
    drill(next.copy(scope = LedgerScope.Year), if (month.startsWith(year)) null else entries.map { it.fields.month }.filter { it.startsWith(year) }.maxOrNull(), channel)

@Composable
fun ChannelIcon(channel: Channel?, size: Dp = 34.dp, mini: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val plain = channel == null || channel.icon != null
    Box(Modifier.size(size).clip(RoundedCornerShape(size * .3f)).background(if (mini && plain) Color.White else if (plain) LocalTones.current.track else channel.tint).clearAndSetSemantics {}, Alignment.Center) {
        when {
            channel == null -> Icon(Icons.Ledger, null, Modifier.size(size * .54f), tint = c.onSurfaceVariant)
            channel.icon != null -> Image(painterResource(channel.icon), null, Modifier.size(if (mini) size else size * .66f))
            else -> Text(channel.mark, fontSize = (size.value * .46f).sp, lineHeight = (size.value * .6f).sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        }
    }
}

/* 年账单 */

/** 今年只和去年同期比。去年不是从一月记起时没有可比性，不比。 */
fun List<Entry>.yearComparison(year: Int, today: String = Day.today): String? {
    val current = today.take(4) == "$year"; val last = "${year - 1}"
    val first = minOfOrNull { it.fields.month } ?: return null
    if (first > "$last-01") return null
    val limit = if (current) today.takeLast(5) else "99"
    fun pick(y: String) = filter { it.fields.time.startsWith(y) && it.fields.day.takeLast(5) <= limit }
    val base = pick(last).ifEmpty { return null }
    val diff = Summary(pick("$year")).net - Summary(base).net
    val label = if (current) "去年同期" else "上一年"
    return if (diff == 0L) "与${label}持平" else "比$label${if (diff > 0) "多" else "少"} ${Money.full(abs(diff))}"
}

private class MonthStat(val month: String, items: List<Entry>) {
    val sum = Summary(items)
    val pending = items.count { it.fields.pending }
    val number get() = month.takeLast(2).toInt()
}

/** 总览里的年账单入口。 */
@Composable
fun YearCard(model: MoneyModel, open: (Int) -> Unit) {
    val year = model.month.take(4)
    val net = remember(model.entries, year) { Money.full(Summary(model.entries.filter { it.fields.time.startsWith(year) }).net) }
    EntranceRow("${year}年账单", "净支出 $net") { open(year.toInt()) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YearScreen(model: MoneyModel, padding: PaddingValues, year: Int, choose: (Int) -> Unit, back: () -> Unit) {
    val key = "$year"
    val list = remember(model.entries, year) { model.entries.filter { it.fields.time.startsWith(key) } }
    val sum = remember(list) { Summary(list) }
    val months = remember(list) { list.groupBy { it.fields.month }.let { g -> List(12) { i -> "$key-${(i + 1).toString().padStart(2, '0')}".let { MonthStat(it, g[it].orEmpty()) } } } }
    val pending = months.sumOf { it.pending }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        YearBar(model, year, choose, back)
        PullToRefreshBox(model.syncing, { model.manualRefresh() }, Modifier.weight(1f)) {
            BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
                val wide = maxWidth >= 720.dp
                Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp).padding(padding), verticalArrangement = Arrangement.spacedBy(30.dp)) {
                    model.stale?.let { Notice(it, action = "重试") { model.manualRefresh() } }
                    if (list.isEmpty()) {
                        Empty("${key}年没有流水", "可以切换到其他年份查看。") {}
                        return@Column
                    }
                    Hero(list, "全年净支出", remember(model.entries, year) { model.entries.yearComparison(year) } ?: "共 ${sum.count} 笔")
                    if (pending > 0) PendingCard(pending) { model.drillYear(key, Filter(pending = true)) }
                    YearMonths(model, year, months)
                    val categories = @Composable { Categories(list, "这一年没有支出或退款。") { model.drillYear(key, Filter(category = it)) } }
                    if (wide) {
                        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) { Box(Modifier.weight(1f)) { categories() }; Box(Modifier.weight(1f)) { YearChannels(model, key, list) } }
                        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) { Box(Modifier.weight(1f)) { Largest(model, list) }; Box(Modifier.weight(1f)) { Breakdown(list) } }
                    } else { categories(); YearChannels(model, key, list); Largest(model, list); Breakdown(list) }
                }
            }
        }
    }
}

@Composable
private fun YearBar(model: MoneyModel, year: Int, choose: (Int) -> Unit, back: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val last = model.lastMonth.take(4).toInt()
    val first = remember(model.entries) { model.entries.minOfOrNull { it.fields.month }?.take(4)?.toInt() ?: last }.coerceAtMost(last)
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon(back) { Icon(Icons.Left, "返回总览") }
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            YearMenu("${year}年账单", year, first, last, Serif.copy(fontSize = 20.sp), choose = choose)
            Text(model.book.name, Modifier.padding(start = 16.dp, top = 2.dp), fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ActionIcon({ choose(year - 1) }, enabled = year > first) { Icon(Icons.Left, "上一年") }
        ActionIcon({ choose(year + 1) }, enabled = year < last) { Icon(Icons.Right, "下一年") }
    }
}

@Composable
private fun PendingCard(count: Int, open: () -> Unit) {
    val t = LocalTones.current
    MochiSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = t.warnSoft, contentColor = t.warnInk, onClick = open) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$count 笔待核对", Modifier.weight(1f), fontSize = 15.sp, color = t.warnInk, fontWeight = FontWeight.Medium)
            Icon(Icons.Right, null, Modifier.size(18.dp), tint = t.warnInk)
        }
    }
}

/** 十二个月的走势。逐月金额默认收起，跟随所选指标，点月份看当月明细。 */
@Composable
private fun YearMonths(model: MoneyModel, year: Int, months: List<MonthStat>) {
    var metric by rememberSaveable { mutableIntStateOf(0) }
    var focus by rememberSaveable(year) { mutableStateOf<String?>(null) }
    val names = listOf("净支出", "收入", "结余"); val name = names[metric]
    val value = { s: Summary -> when (metric) { 0 -> s.net; 1 -> s.income; else -> s.balance } }
    val c = MaterialTheme.colorScheme; val t = LocalTones.current; val now = Day.thisMonth
    val full = months.filter { it.sum.count > 0 && it.month < now }
    val picked = months.firstOrNull { it.month == focus }
    var expanded by rememberSaveable { mutableStateOf(false) }
    PlainSection("逐月走势", Modifier.animateContentSize()) {
        Segments(names, metric) { metric = it }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                picked != null -> "${picked.number}月 ${Money.full(value(picked.sum))}"
                full.isEmpty() -> "满一个月后显示月均"
                else -> "月均 ${Money.full(full.sumOf { value(it.sum) } / full.size)}${if (now.startsWith("$year")) "，不含本月" else ""}"
            }, Modifier.weight(1f), fontSize = 14.sp, color = c.onSurfaceVariant)
            if (picked != null && picked.sum.count > 0) ActionText({ model.drill(Filter(), picked.month) }, contentPadding = PaddingValues(start = 16.dp)) { Text("看明细", color = t.clayText) }
        }
        MonthBars(months.map { it.month to value(it.sum) }, name, focus) { focus = if (focus == it) null else it }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable(role = Role.Button) { expanded = !expanded }.semantics { stateDescription = if (expanded) "已展开" else "已收起" }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("每月$name", Modifier.weight(1f), fontSize = 16.sp)
            Icon(Icons.Down, null, Modifier.size(20.dp).rotate(if (expanded) 180f else 0f), tint = c.onSurfaceVariant)
        }
        for (row in if (expanded) months.filter { it.sum.count > 0 } else emptyList()) {
            val cents = value(row.sum)
            MochiHorizontalDivider(color = c.outlineVariant)
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "查看当月明细", role = Role.Button) { model.drill(Filter(), row.month) }.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${row.number}月", fontSize = 16.sp)
                Text(if (row.pending > 0) "待核 ${row.pending}" else "", Modifier.weight(1f), fontSize = 13.sp, color = t.warnInk, maxLines = 1)
                Text(Money.full(cents), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.Medium, maxLines = 1, color = if (cents < 0) t.clayText else c.onSurface)
                Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
            }
        }
    }
}

/** 各渠道的净支出，只在认出过渠道时显示。 */
@Composable
private fun YearChannels(model: MoneyModel, year: String, list: List<Entry>) {
    val rows = remember(list) {
        // 没认出的排在最后。
        list.filter { it.fields.kind == Kind.Expense || it.fields.kind == Kind.Refund }.groupBy { Channel.of(it) }.map { it.key to Summary(it.value).net }
            .sortedWith(compareBy<Pair<Channel?, Long>> { it.first == null }.thenByDescending { it.second }.thenBy { it.first?.ordinal ?: 0 })
    }
    if (rows.none { it.first != null }) return
    PlainSection("付款渠道") {
        for ((channel, net) in rows) {
            val pick = ChannelPick(channel)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { model.drillYear(year, channel = pick) }.heightIn(min = 50.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ChannelIcon(channel)
                Text(pick.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Money.full(net), fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}
