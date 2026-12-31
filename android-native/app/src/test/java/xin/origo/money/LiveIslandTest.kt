package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveIslandTest {
    private fun draft(amount: String = "1.00", kind: String = "expense", merchant: String = "微信红包", category: String = "人情往来") =
        ChatDraft(kind = kind, amount = amount, date = "2026-12-31 10:00", merchant = merchant, category = category, note = "")

    private fun result(d: ChatDraft) =
        VisionCaptureResult(status = VisionStatus.PAID, summary = "", drafts = listOf(d), usedModel = "测试")

    private fun recorded(d: ChatDraft) = islandContent(OverlayMode.AutoRecorded(result(d), d, 7L))!!

    @Test fun 需要用户处理的状态都交给卡片() {
        val d = draft()
        val fields = Fields(time = "2026-12-31T10:00:00", kind = Kind.Expense, cents = 100, merchant = "", category = "其他", note = "")
        assertNull(islandContent(OverlayMode.Ready(result(d))))
        assertNull(islandContent(OverlayMode.Failed("失败")))
        assertNull(islandContent(OverlayMode.Saved("已记入")))
        assertNull(islandContent(OverlayMode.DuplicateFound(result(d), d, fields, Entry(1L, 1L, "manual", fields), "c")))
    }

    @Test fun 只有识别中能取消_只有结果能修改() {
        val scanning = islandContent(OverlayMode.Scanning("模型"))!!
        assertTrue(scanning.cancellable && scanning.working && !scanning.editable)
        val saving = islandContent(OverlayMode.Saving(result(draft())))!!
        assertTrue(saving.working)
        assertFalse(saving.cancellable || saving.editable)
        val done = recorded(draft())
        assertTrue(done.editable)
        assertFalse(done.working || done.cancellable)
    }

    @Test fun 结果显示金额商家和分类() {
        val c = recorded(draft())
        assertEquals("¥1.00", c.chip)
        assertEquals("已记账 ¥1.00", c.title)
        assertEquals("微信红包 · 人情往来", c.text)
        assertEquals("人情往来", c.category)
        assertEquals("已记账 · 收入 ¥1.00", recorded(draft(kind = "income")).title)
        assertEquals("已记账 · 待收款 ¥1.00", recorded(draft(kind = "receivable")).title)
        assertEquals("餐饮", recorded(draft(merchant = " ", category = "餐饮")).text)
    }

    @Test fun 金额过长时胶囊不显示半截数字() {
        assertEquals("¥128.50", islandAmount(12_850))
        assertEquals("已记账", islandAmount(123_456))
        assertEquals("已记账", islandAmount(null))
    }
}
