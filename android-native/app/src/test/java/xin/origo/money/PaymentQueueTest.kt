package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentQueueTest {
    private fun key(source: String, cents: Long = 1850, at: Long = 0, kind: Kind = Kind.Expense) = PayKey(source, kind, cents, at)
    private fun draft(kind: String = "expense", amount: String = "18.50", note: String = "", date: String = "2026-12-31 10:20") =
        ChatDraft(kind = kind, amount = amount, date = date, merchant = " 示例咖啡馆 ", category = "餐饮", note = note)

    @Test fun 截图和两种通知说的是同一笔时只记一次() {
        val seen = PaySightings()
        assertFalse(seen.merge(key("screen")))
        seen.add(key("screen"))
        assertTrue(seen.merge(key("alipay", at = 3_000)))
        assertTrue(seen.merge(key("bank", at = 8_000)))
    }

    @Test fun 同一来源再次看到同额付款是新的一笔() {
        val seen = PaySightings()
        seen.add(key("screen"))
        assertTrue(seen.merge(key("alipay", at = 1_000)))
        assertFalse(seen.merge(key("screen", at = 20_000)))
        seen.add(key("screen", at = 20_000))
        // 第二笔的通知并到第二笔上，不会被当成第三笔。
        assertTrue(seen.merge(key("alipay", at = 21_000)))
        assertFalse(seen.merge(key("alipay", at = 22_000)))
    }

    @Test fun 金额类型不同或隔得太久都不算同一笔() {
        val seen = PaySightings()
        seen.add(key("screen"))
        assertFalse(seen.merge(key("alipay", cents = 1851)))
        assertFalse(seen.merge(key("alipay", kind = Kind.Refund)))
        assertFalse(seen.merge(key("alipay", at = PayKey.WINDOW_MS + 1)))
    }

    @Test fun 截图认成转账而银行写支出仍是同一笔() {
        val seen = PaySightings()
        seen.add(key("screen", kind = Kind.Transfer))
        assertTrue(seen.merge(key("bank", at = 2_000)))
    }

    @Test fun 微信和支付宝各付同额是两笔() {
        val seen = PaySightings()
        seen.add(PayKey("bank", Kind.Expense, 1000, 0))
        assertTrue(seen.merge(PayKey("screen:wechat", Kind.Expense, 1000, 1_000, PaymentApp.Wechat)))
        assertFalse(seen.merge(PayKey("alipay", Kind.Expense, 1000, 20_000, PaymentApp.Alipay)))
    }

    @Test fun 隔几分钟重看同一结果页认得出来() {
        val seen = PaySightings()
        seen.add(key("screen"))
        assertTrue(seen.revisited(key("screen", at = 5 * 60_000)))
        assertFalse(seen.revisited(key("screen", at = PayKey.REVISIT_MS + 1)))
        assertFalse(seen.revisited(key("screen", cents = 1900, at = 60_000)))
        assertFalse(seen.revisited(key("alipay", at = 60_000)))
    }

    @Test fun 模型说已付款也要和通知原文核对() {
        val notice = PayNotice("alipay", PaymentApp.Alipay, "支付宝通知", "支付宝", "你已成功付款18.50元")
        fun paid(vararg d: ChatDraft) = VisionCaptureResult(VisionStatus.PAID, "", d.toList(), "测试")
        assertTrue(notice.confirms(paid(draft())))
        assertFalse(notice.confirms(paid(draft(amount = "18.05"))))
        assertFalse(notice.confirms(paid(draft(kind = "income"))))
        assertFalse(notice.confirms(paid(draft(), draft())))
    }

    @Test fun 没记成的可以由别的来源接手() {
        val seen = PaySightings()
        seen.add(key("screen"))
        seen.remove(key("screen"))
        assertFalse(seen.merge(key("alipay")))
    }

    @Test fun 写明付款成功且金额唯一才免确认() {
        assertTrue(NotificationGate.confirmsPaid("支付宝\n你已成功付款18.50元", 1850))
        assertTrue(NotificationGate.confirmsPaid("付款成功\n￥1,280.00 示例商店", 128_000))
        assertTrue(NotificationGate.confirmsPaid("交易提醒\n你有一笔1.00元的支出，点此查看", 100))
        assertTrue(NotificationGate.confirmsPaid("支付成功\n实付18.50元，已优惠2.00元", 1850))
        assertTrue(NotificationGate.confirmsPaid("扣款成功\n18.50元，余额100.00元", 1850))
        assertTrue(NotificationGate.confirmsPaid("招商银行\n您尾号1234的卡12月31日消费人民币18.50元，余额100.00元", 1850))
        assertTrue(NotificationGate.confirmsPaid("微信支付\n付款金额￥18.50", 1850))
    }

    @Test fun 金额对不上或不是已付款都要确认() {
        assertFalse(NotificationGate.confirmsPaid("支付宝\n你已成功付款18.50元", 1805))
        assertFalse(NotificationGate.confirmsPaid("支付成功\n商品20.00元，运费5.00元", 2500))
        assertFalse(NotificationGate.confirmsPaid("支付成功\n商品20.00元，运费5.00元", 2000))
        assertFalse(NotificationGate.confirmsPaid("支付宝\n付款成功，点此查看", 1850))
        assertFalse(NotificationGate.confirmsPaid("退款到账\n此前付款成功的18.50元已退款", 1850))
        assertFalse(NotificationGate.confirmsPaid("支付宝\n支付失败，18.50元未付款", 1850))
        assertFalse(NotificationGate.confirmsPaid("自动扣款\n将于明天扣款18.50元", 1850))
        assertFalse(NotificationGate.confirmsPaid("支付宝\n18.50元", 1850))
    }

    @Test fun 促销不算付款() {
        assertFalse(NotificationGate.saysPaid("支付宝\n消费满100元可享优惠"))
        assertFalse(NotificationGate.saysPaid("支付宝\n消费100元立享返现"))
    }

    @Test fun 草稿转成入账内容() {
        val f = draftFields(draft(), "")!!
        assertEquals("2026-12-31T10:20:00", f.time)
        assertEquals("示例咖啡馆", f.merchant)
        assertEquals("其他", f.category)
        assertEquals(1850L, f.cents)
        val due = draftFields(draft(kind = "receivable", note = "尾款"), "转账")!!
        assertEquals(Kind.Transfer, due.kind)
        assertEquals(DUE_MARK + "尾款", due.note)
        assertNull(draftFields(draft(amount = "0"), "餐饮"))
    }

    @Test fun 卡片副标题只有时间和来源() {
        assertEquals("今天 10:20 · 支付宝", cardSubtitle("2026-12-31 10:20", "2026-12-31", "支付宝"))
        assertEquals("1月5日 09:03", cardSubtitle("2026-01-05T09:03:00", "2026-12-31", ""))
        assertEquals("微信", cardSubtitle("2026-12-31", "2026-12-31", "微信"))
    }

    @Test fun 识别出的分类排第一且不重复() {
        assertEquals(listOf("购物", "餐饮", "交通"), cardCategories("expense", "购物").take(3))
        assertEquals("宠物", cardCategories("expense", "宠物").first())
        assertEquals(1, cardCategories("expense", "餐饮").count { it == "餐饮" })
        assertEquals("转账", cardCategories("transfer", "转账").first())
        assertTrue(cardCategories("refund", "退款").isEmpty())
    }

    @Test fun 后台进度随时可换_等用户处理的不能顶掉() {
        val r = VisionCaptureResult(VisionStatus.PAID, "", listOf(draft()), "测试")
        assertTrue(OverlayMode.Scanning("").isProgress && OverlayMode.Saving(r, auto = true).isProgress)
        assertTrue(OverlayMode.Saving(r).needsUser && OverlayMode.Ready(r).needsUser && OverlayMode.Failed("").needsUser)
        assertFalse(OverlayMode.AutoRecorded(draft(), null).needsUser || OverlayMode.Saved("").needsUser)
    }
}
