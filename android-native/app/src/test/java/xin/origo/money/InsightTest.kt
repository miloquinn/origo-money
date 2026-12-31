package xin.origo.money

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightTest {
    private val today = LocalDate.parse("2026-12-10")
    private val month = Period(Span.Month, today)
    private var next = 0L
    private fun entry(day: String, kind: Kind, cents: Long, category: String, merchant: String = "店") =
        Entry(++next, 1, "manual", Fields("${day}T10:00:00", kind, cents, merchant, category, "备注\"\n"), "手机")
    private fun flow(vararg list: Entry) = list.toList().let { Flow(Stats(it, month, true, today), Stats(it, month, false, today)) }
    private fun Flow.even() { assertEquals(sources.sumOf { it.cents }, uses.sumOf { it.cents }); assertEquals(income.sum - expense.sum, balance) }

    @Test fun flowKeepsBothSidesEqual() {
        val f = flow(entry("2026-12-01", Kind.Income, 10000, "工资"), entry("2026-12-02", Kind.Expense, 3000, "餐饮"), entry("2026-12-03", Kind.Expense, 1000, "购物"), entry("2026-12-04", Kind.Transfer, 99999, "转账"))
        f.even(); assertEquals(60, f.saved); assertEquals(listOf("结余", "餐饮", "购物"), f.uses.map { it.name }); assertEquals(6000L, f.uses.first().cents)
    }
    @Test fun flowShowsOverspending() {
        val f = flow(entry("2026-12-01", Kind.Income, 1000, "工资"), entry("2026-12-02", Kind.Expense, 3000, "餐饮"))
        f.even(); assertNull(f.saved); assertEquals(2000L, f.sources.single { it.color == Flow.OVER }.cents)
        val none = flow(entry("2026-12-02", Kind.Expense, 3000, "餐饮")); none.even(); assertNull(none.saved)
    }
    @Test fun flowHandlesRefundsAndReturns() {
        val f = flow(entry("2026-12-01", Kind.Income, 5000, "工资"), entry("2026-12-01", Kind.SalesReturn, 700, "销售退款"), entry("2026-12-02", Kind.Expense, 3000, "餐饮"), entry("2026-12-03", Kind.Refund, 900, "购物"))
        f.even(); assertEquals(2200L, f.balance); assertEquals(900L, f.sources.single { it.name == "多出的退款" }.cents); assertEquals(700L, f.uses.single { it.name == "多出的销退" }.cents)
        val empty = flow(); assertEquals(0L, empty.total); assertTrue(empty.uses.isEmpty())
    }
    @Test fun flowFoldsSmallCategories() {
        val rows = (1..8).map { entry("2026-12-02", Kind.Expense, 1000L * it, "类$it") } + entry("2026-12-01", Kind.Income, 100000, "工资")
        val f = flow(*rows.toTypedArray()); f.even()
        assertEquals(listOf("结余", "类8", "类7", "类6", "类5", "类4", "其余支出"), f.uses.map { it.name }); assertEquals(6000L, f.uses.last().cents)
    }
    @Test fun changesUseSameProgress() {
        val s = Stats(listOf(entry("2026-11-05", Kind.Expense, 1000, "餐饮"), entry("2026-11-28", Kind.Expense, 9000, "餐饮"), entry("2026-11-02", Kind.Expense, 300, "交通"),
            entry("2026-12-05", Kind.Expense, 1500, "餐饮"), entry("2026-12-06", Kind.Expense, 2000, "购物"), entry("2026-12-07", Kind.Income, 8000, "工资")), month, false, today)
        assertEquals("上月同期", s.versus); assertEquals(listOf("购物" to 2000L, "餐饮" to 500L, "交通" to -300L), s.changes.map { it.name to it.cents }); assertEquals(-1, s.changes.last().count)
        assertEquals(s.sum - 1300L, s.changes.sumOf { it.cents })
        assertTrue(Stats(listOf(entry("2026-12-05", Kind.Expense, 1500, "餐饮")), month, false, today).changes.isEmpty())
    }
    @Test fun merchantsAndIdleDays() {
        val s = Stats(listOf(entry("2026-12-01", Kind.Expense, 1000, "餐饮", "食堂"), entry("2026-12-02", Kind.Expense, 1500, "餐饮", "食堂"), entry("2026-12-02", Kind.Refund, 500, "餐饮", "食堂"),
            entry("2026-12-03", Kind.Expense, 1900, "购物", "超市"), entry("2026-12-04", Kind.Refund, 80, "购物", "退货")), month, false, today)
        assertEquals(listOf("食堂" to 2000L, "超市" to 1900L), s.merchants.map { it.name to it.cents }); assertEquals(3, s.merchants.first().count); assertEquals("餐饮", s.merchants.first().category)
        assertEquals(6, s.idle)
    }
    @Test fun heatRanksDays() {
        val h = heat(listOf(0L, 100L, 200L, 300L, 245000L, -50L).mapIndexed { i, v -> Bar("$i", "", v, "") })
        assertEquals(listOf(0, 1, 2, 3, 4, 0), h.values.toList()); assertEquals(setOf(0), heat(listOf(Bar("a", "", 0, ""))).values.toSet())
        assertEquals(setOf(4), heat(List(3) { Bar("$it", "", 500, "") }).values.toSet())
    }
    @Test fun sixMonthsCrossYears() {
        val m = listOf(entry("2025-12-01", Kind.Income, 500, "工资"), entry("2026-02-01", Kind.Expense, 300, "餐饮")).recentMonths("2026-02")
        assertEquals(listOf("2025-09", "2025-10", "2025-11", "2025-12", "2026-01", "2026-02"), m.map { it.month }); assertEquals(500L, m[3].income); assertEquals(300L, m[5].net)
    }
    @Test fun flowLabelsNeverOverlap() {
        for (cents in listOf(listOf(7500L, 2549, 1860, 1240, 420, 631), listOf(1L, 1, 1, 1, 1, 1, 100000), listOf(5L), List(8) { 100L })) {
            val height = maxOf(280f, 40f * cents.size + 120f); val at = flowLayout(cents, cents.sum(), height, 40f)
            at.center.zipWithNext { a, b -> assertTrue("$cents", b - a >= 39.9f) }
            assertTrue("$cents", at.center.first() >= 19.9f && at.center.last() <= height - 19.9f)
            cents.indices.forEach { assertTrue(at.top[it] >= -.1f && at.top[it] + cents[it] * at.scale <= height + .1f) }
        }
    }
    @Test fun snapshotRoundTrip() {
        val s = LedgerSnapshot(User(3, "a@b", "名字", true, false, true, "h", "/x"), listOf(Book.Personal, Book(7, "公司", true)), mapOf("餐饮" to "food"),
            listOf(entry("2026-12-01", Kind.Expense, 1234, "餐饮"), entry("2026-12-02", Kind.SalesReturn, 5, "销售退款")), "2026-12-10T09:08:07")
        val text = LedgerCodec.encode("me", s)
        assertEquals(s, LedgerCodec.decode("me", text)); assertNull(LedgerCodec.decode("别人", text)); assertNull(LedgerCodec.decode("me", text.dropLast(9))); assertNull(LedgerCodec.decode("me", "{}"))
        assertNull(LedgerCodec.decode("me", text.replaceFirst("\"expense\"", "\"unknown\"")))
    }
    @Test fun syncedLabelNamesOtherDays() {
        assertEquals("09:08", syncedLabel("2026-12-10T09:08:07", "2026-12-10")); assertEquals("12月9日 23:01", syncedLabel("2026-12-09T23:01:00", "2026-12-10")); assertFalse(syncedLabel("", "2026-12-10").contains("月"))
    }
}
