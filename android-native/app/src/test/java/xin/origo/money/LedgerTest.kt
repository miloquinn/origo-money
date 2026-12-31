package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTest {
    private fun entry(id: Long, time: String, kind: Kind, cents: Long, merchant: String = "店", category: String = "餐饮") =
        Entry(id, 1, "manual", Fields(time, kind, cents, merchant, category, ""))

    @Test fun amounts() {
        assertEquals(1250L, Money.parse("12.5")); assertEquals(123400L, Money.parse("￥1,234")); assertEquals(5L, Money.parse(".05")); assertEquals(123456789L, Money.parse("1,234,567.89"))
        assertEquals(1200L, Money.parse("12。")); assertEquals(999_999_999_999L, Money.parse("9999999999.99"))
        for (bad in listOf("", ".", "0", "0.00", "1.234", "-1", "1e3", "12345678901", "12,34", "1,2345", ",100", "1 2")) assertNull(bad, Money.parse(bad))
        assertEquals("−¥1,234.05", Money.full(-123405)); assertEquals("1.9万", Money.short(1_850_000)); assertEquals("<1", Money.short(50))
    }
    @Test fun calendar() {
        assertEquals("2025-12", Day.shift("2026-01", -1)); assertEquals("2027-01", Day.shift("2026-12", 1))
        assertEquals("12月27日 周日", Day.name("2026-12-27"))
    }
    @Test fun categoryFollowsKind() {
        fun fits(kind: Kind): (String) -> Boolean = { name -> kind.sharing.any { name in it.presets } }
        assertEquals("", categoryAfterChange("餐饮", null, fits(Kind.Income)))
        // 误选收入后换回支出，此时分类已空，仍要还原。
        assertEquals("餐饮", categoryAfterChange("", "餐饮", fits(Kind.Expense)))
        assertEquals("餐饮", categoryAfterChange("工资", "餐饮", fits(Kind.Expense)))
        // 退款与支出共用分类，来回换都保留。
        assertEquals("医疗", categoryAfterChange("医疗", null, fits(Kind.Refund))); assertEquals("", categoryAfterChange("", null, fits(Kind.Transfer)))
    }
    @Test fun totals() {
        val list = listOf(entry(1, "2026-12-01T10:00:00", Kind.Expense, 1000), entry(2, "2026-12-02T10:00:00", Kind.Refund, 300),
            entry(3, "2026-12-03T10:00:00", Kind.Income, 5000), entry(4, "2026-12-04T10:00:00", Kind.Transfer, 9999))
        val s = Summary(list)
        assertEquals(700L, s.net); assertEquals(4300L, s.balance); assertEquals(listOf("餐饮" to 700L), list.categories())
    }
    @Test fun compareSamePeriod() {
        val list = listOf(entry(1, "2026-11-05T10:00:00", Kind.Expense, 1000), entry(2, "2026-11-28T10:00:00", Kind.Expense, 9000), entry(3, "2026-12-05T10:00:00", Kind.Expense, 1500))
        assertEquals("比上月同期多 ¥5.00", list.comparison("2026-12", "2026-12-10"))
        assertEquals("比上月少 ¥85.00", list.comparison("2026-12", "2027-01-10"))
        assertNull(list.comparison("2026-11", "2026-12-10"))
    }
    @Test fun search() {
        val e = entry(1, "2026-12-01T10:00:00", Kind.Expense, 1250, "KFC 餐厅")
        assertTrue(e.matches("kfc 12.50")); assertTrue(e.matches("ＫＦＣ")); assertFalse(e.matches("麦当劳"))
    }
    @Test fun categoryChoice() {
        val names = listOf("餐饮", "日用百货", "App 订阅")
        val all = CategoryChoice(names, " "); assertEquals(names, all.matches); assertNull(all.fresh); assertNull(all.exact)
        val part = CategoryChoice(names, "百货"); assertEquals(listOf("日用百货"), part.matches); assertEquals("百货", part.fresh); assertNull(part.exact)
        val same = CategoryChoice(names, " app 订阅 "); assertNull(same.fresh); assertEquals("App 订阅", same.exact)
        val long = CategoryChoice(names, "长".repeat(33)); assertTrue(long.tooLong); assertNull(long.fresh)
    }
    @Test fun categorySections() {
        val names = listOf("餐饮", "正餐", "快递物流", "通信缴费", "交通住宿", "测试", "人情往来", "数码设备", "无分类", "教育")
        val got = categorySections(names, mapOf("餐饮" to "star", "测试" to "pet"))
        assertEquals(listOf(CategorySection.Eat, CategorySection.Move, CategorySection.Life, CategorySection.Play, CategorySection.Rest), got.map { it.first })
        // 换图标不换组；认不出名字时才看图标。
        assertEquals(listOf("正餐", "餐饮"), got[0].second); assertEquals(listOf("快递物流", "测试", "通信缴费"), got[2].second)
        assertEquals(listOf("人情往来", "教育", "无分类"), got.last().second)
        // 顺序与传入的先后无关。
        assertEquals(got, categorySections(names.reversed(), mapOf("餐饮" to "star", "测试" to "pet")))
        for (group in CategoryGroup.entries) assertEquals(1, CategorySection.entries.count { group in it.groups })
    }
    @Test fun categoryUse() {
        val list = listOf(entry(1, "2026-12-01T10:00:00", Kind.Expense, 1, category = "交通"), entry(2, "2026-12-02T10:00:00", Kind.Expense, 1), entry(3, "2026-12-03T10:00:00", Kind.Expense, 1),
            entry(4, "2026-12-04T10:00:00", Kind.Refund, 1), entry(5, "2026-12-05T10:00:00", Kind.Income, 1, category = "工资"))
        val use = CategoryUse(list)
        assertEquals(listOf("餐饮", "交通"), use.ranked[Kind.Expense]); assertEquals(3, use.total["餐饮"]); assertEquals(1, use.total["工资"]); assertNull(use.ranked[Kind.Transfer])
    }
    @Test fun categoryIcons() {
        val want = mapOf("餐饮" to CategoryGroup.Food, "零食" to CategoryGroup.Snack, "日用百货" to CategoryGroup.Daily, "交通住宿" to CategoryGroup.Travel, "充电出行" to CategoryGroup.Charge, "人情往来" to CategoryGroup.Gift,
            "数字服务" to CategoryGroup.Digital, "转账支出" to CategoryGroup.Transfer, "其他消费" to CategoryGroup.Other, "其他收入" to CategoryGroup.Income, "销售退款" to CategoryGroup.Refund, "管理费用" to CategoryGroup.Business, "服务器与算力" to CategoryGroup.Server)
        for ((name, group) in want) assertEquals(name, group, CategoryGroup.of(name))
        for (kind in Kind.entries) for (name in kind.presets) assertTrue(name, CategoryGroup.of(name) != null)
        assertNull(CategoryGroup.of("测试")); assertNull(CategoryGroup.of("测试", "auto")); assertEquals(CategoryGroup.Star, CategoryGroup.of("餐饮", "star")); assertEquals(CategoryGroup.Food, CategoryGroup.of("餐饮", "未来的图标"))
    }
    @Test fun channels() {
        fun read(note: String) = Entry(1, 1, "manual", Fields("2026-12-01T10:00:00", Kind.Expense, 100, "商家", "购物", note)).let { Channel.of(it) to Channel.funding(it) }
        assertEquals(Channel.Jd to Channel.Icbc, read("京东支付 · 工行")); assertEquals(Channel.Douyin to Channel.Cmb, read("【待核对】截图识别 · 抖音支付 · 招商银行储蓄卡(1234)"))
        assertEquals(Channel.Jd to Channel.Icbc, read("工行 · 京东支付")); assertEquals(Channel.Wechat to null, read("微信12")); assertEquals(Channel.Icbc to null, read("工行月归集"))
        assertEquals(Channel.Wechat to Channel.Icbc, read("工行第3页第5笔 · 微信")); assertEquals(Channel.Unionpay to Channel.Cmb, read("云闪付 · 招行")); assertEquals(null to null, read("京东买的耳机"))
    }
    @Test fun periods() {
        val today = java.time.LocalDate.parse("2026-12-28")
        val month = Period(Span.Month, today); assertEquals("2026-12-01..2026-12-31", "${month.start}..${month.end}"); assertEquals("2026年11月", month.shift(-1, today).title(today))
        assertEquals(today, month.shift(-1, today).shift(1, today).anchor)
        val week = Period(Span.Week, today); assertEquals("12月28日–1月3日", week.title(today)); assertEquals("2025年12月29日–1月4日", Period(Span.Week, java.time.LocalDate.parse("2026-01-02")).title(today)); assertEquals("12月21日–27日", week.shift(-1, today).title(today))
        assertEquals("2025年", Period(Span.Year, today).shift(-1, today).title(today))
    }
    @Test fun stats() {
        val today = java.time.LocalDate.parse("2026-12-10")
        val list = listOf(entry(1, "2026-11-05T10:00:00", Kind.Expense, 1000), entry(2, "2026-11-28T10:00:00", Kind.Expense, 9000, category = "购物"), entry(3, "2026-12-05T10:00:00", Kind.Expense, 3000),
            entry(4, "2026-12-05T11:00:00", Kind.Refund, 500), entry(5, "2026-12-06T11:00:00", Kind.Transfer, 99999), entry(6, "2026-12-07T11:00:00", Kind.Income, 700, category = "工资"), entry(7, "2026-12-08T11:00:00", Kind.Refund, 200, category = "购物"))
        val s = Stats(list, Period(Span.Month, today), false, today)
        assertEquals(2300L, s.sum); assertEquals(31, s.bars.size); assertEquals(2500L, s.peak?.cents); assertEquals("2026-12-05", s.peak?.key); assertEquals(230L, s.average)
        assertEquals("比上月同期多 ¥13.00", s.comparison); assertEquals(listOf("100%", "退款"), s.categories.map(s::share))
        // 购物在整个账本里金额最大，占第一个颜色，十二月只有退款时也不让给别人。
        assertEquals(mapOf("餐饮" to 1), s.colors); assertEquals(mapOf("购物" to 0, "餐饮" to 1), Stats(list, s.period.shift(-1, today), false, today).colors)
        assertEquals(700L, Stats(list, s.period, true, today).sum); assertEquals(5, s.all.size)
        val year = Stats(list, Period(Span.Year, today), false, today); assertEquals(12, year.bars.size); assertEquals(10000L, year.average); assertNull(year.comparison)
        val none = Stats(emptyList(), Period(Span.Week, today), false, today); assertNull(none.peak); assertNull(none.comparison); assertEquals(0L, none.average); assertTrue(none.colors.isEmpty())
    }
}
