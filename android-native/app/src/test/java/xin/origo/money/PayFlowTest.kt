package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayFlowTest {
    private val flow = PayFlow()
    /** 代替内存中的截图：截取时存入，作废时清空。 */
    private var snapshot: String? = null
    private var password = false

    private fun see(cls: String, at: Long, page: String = ""): PayStep {
        val step = flow.on(PaymentWindowHint.payWindow(PaymentApp.Wechat, cls), "com.tencent.mm", cls, at, { snapshot = null }, { password })
        if (step == PayStep.Capture) snapshot = page
        return step
    }

    /** 2026-12-30 真机发红包的窗口顺序与间隔。过渡窗口关闭后填写页会再次上报，曾因此丢掉画面。 */
    @Test fun keepsSnapshotWhenPrepareReportsAgain() {
        assertEquals(PayStep.Started, see("LuckyMoneyNewPrepareUI", 6_986))
        assertEquals(PayStep.Capture, see("k2", 9_100, "1.00"))
        assertEquals(PayStep.Resumed, see("LuckyMoneyNewPrepareUI", 10_985))
        assertEquals(PayStep.CashierOpened, see("UIPageFragmentActivity", 11_102))
        assertEquals(PayStep.CashierOpened, see("UIPageFragmentActivity", 11_300))
        assertEquals(PayStep.MaybeCancelled, see("LuckyMoneyNewPrepareUI", 13_742))
        assertEquals(PayStep.Paid, see("LauncherUI", 13_808))
        assertEquals("1.00", snapshot)
    }

    @Test fun dialogWithoutCashierIsNotPaid() {
        see("LuckyMoneyNewPrepareUI", 0)
        assertEquals(PayStep.Capture, see("CustomDialog", 3_000, "1.00"))
        assertEquals(PayStep.Abandoned, see("LauncherUI", 5_000))
        assertEquals(null, snapshot)
        assertFalse(flow.active)
    }

    @Test fun cancelledCashierThenLeavingIsNotPaid() {
        see("LuckyMoneyNewPrepareUI", 0)
        see("k2", 2_000, "1.00")
        see("UIPageFragmentActivity", 4_000)
        assertEquals(PayStep.MaybeCancelled, see("LuckyMoneyNewPrepareUI", 6_000))
        flow.restart("com.tencent.mm", "LuckyMoneyNewPrepareUI", 6_400)
        assertEquals(PayStep.Abandoned, see("LauncherUI", 8_000))
    }

    @Test fun resubmitUsesNewAmount() {
        see("LuckyMoneyNewPrepareUI", 0)
        see("k2", 2_000, "1.00")
        see("LuckyMoneyNewPrepareUI", 3_000)
        see("k2", 7_000, "8.00")
        see("UIPageFragmentActivity", 9_000)
        assertEquals("8.00", snapshot)
    }

    /** 改了金额但第二次没截到时，宁可不记也不能用旧金额。 */
    @Test fun failedRecaptureDropsOldAmount() {
        see("LuckyMoneyNewPrepareUI", 0)
        see("k2", 2_000, "1.00")
        flow.on(PayWindow.Other, "com.tencent.mm", "k2", 7_000, { snapshot = null }, { false })
        assertEquals(null, snapshot)
    }

    /** 提交失败后改了金额，再次提交没有过渡窗口可截。 */
    @Test fun editedAmountWithoutRecaptureIsDropped() {
        see("LuckyMoneyNewPrepareUI", 0)
        see("k2", 1_000, "1.00")
        see("LuckyMoneyNewPrepareUI", 2_000)
        see("UIPageFragmentActivity", 6_000)
        assertEquals(null, snapshot)
    }

    @Test fun walletPageAloneIsNotPaid() {
        assertEquals(PayStep.Started, see("UIPageFragmentActivity", 0))
        assertEquals(PayStep.Started, see("UIPageFragmentActivity", 200))
        assertEquals(PayStep.Abandoned, see("LauncherUI", 3_000))
    }

    @Test fun staleSnapshotIsDroppedAtCashier() {
        see("LuckyMoneyNewPrepareUI", 0)
        see("k2", 1_000, "1.00")
        see("UIPageFragmentActivity", 20_000)
        assertEquals(null, snapshot)
    }

    /** 输密码较慢时，收银台重复上报不能丢掉画面。 */
    @Test fun slowPasswordKeepsSnapshot() {
        see("LuckyMoneyNewPrepareUI", 0)
        see("k2", 2_000, "1.00")
        see("UIPageFragmentActivity", 4_000)
        see("UIPageFragmentActivity", 20_000)
        assertEquals("1.00", snapshot)
        assertEquals(PayStep.Paid, see("LauncherUI", 21_000))
    }

    @Test fun passwordIsNeverCaptured() {
        see("LuckyMoneyNewPrepareUI", 0)
        password = true
        assertEquals(PayStep.CashierOpened, see("k2", 2_000, "1.00"))
        assertEquals(null, snapshot)
    }

    @Test fun ignoresChatOutsideFlowAndExpires() {
        assertEquals(PayStep.None, see("LauncherUI", 0))
        assertEquals(PayStep.None, see("MMWebViewUI", 0))
        see("LuckyMoneyNewPrepareUI", 1_000)
        assertFalse(flow.expired(181_000))
        assertTrue(flow.expired(181_001))
    }
}
