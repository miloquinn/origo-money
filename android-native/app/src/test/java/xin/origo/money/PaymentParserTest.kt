package xin.origo.money

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentParserTest {
    private val now = LocalDateTime.of(2026, 12, 28, 16, 40, 0)

    @Test fun wechatSplitSymbolAndAmount() {
        val raw = PaymentParser.mergeNodes(
            listOf("完成", "支付成功", "瑞幸咖啡", "¥", "18", ".50", "付款方式", "招商银行储蓄卡(1234)")
        )
        val parsed = PaymentParser.parse(raw, PaymentApp.Wechat, now) as ParsedPayment.Expense
        assertEquals(1850L, parsed.cents)
        assertEquals("瑞幸咖啡", parsed.merchant)
        assertEquals("餐饮", parsed.category)
        assertEquals("微信支付 · 招行", parsed.channel)
        assertEquals("微信支付 · 招行", parsed.note)
        assertEquals("2026-12-28T16:40:00", parsed.time)
        assertTrue(!parsed.hasExplicitTime)
    }

    @Test fun wechatTransferAndFingerprintBannerAndRedPacketCheckout() {
        val transferText = """
            待对方收款
            转账给 张三
            ¥200.00
            付款方式 零钱
            完成
        """.trimIndent()
        val transfer = PaymentParser.parse(transferText, PaymentApp.Wechat, now) as ParsedPayment.Transfer
        assertEquals(20000L, transfer.cents)
        assertEquals("张三", transfer.merchant)
        assertEquals("转账", transfer.category)
        assertEquals("微信支付", transfer.channel)

        val bannerText = """
            支付成功
            全家便利店
            ¥15.50
            开启指纹支付更便捷
            完成
        """.trimIndent()
        val banner = PaymentParser.parse(bannerText, PaymentApp.Wechat, now) as ParsedPayment.Expense
        assertEquals(1550L, banner.cents)
        assertEquals("全家便利店", banner.merchant)

        val checkoutText = """
            微信红包
            ¥0.01
            支付方式
            零钱(剩余¥123.45)
            使用密码
        """.trimIndent()
        val snapshot = PaymentParser.parseWechatRedPacketCheckout(checkoutText, 12345L)!!
        assertEquals(1L, snapshot.cents)
        assertEquals("微信支付", snapshot.channel)

        // 防止把金额旁边的数量/卡尾号拼进金额，防止把“满25元”截成“5元”
        val adjacent = PaymentParser.mergeNodes(listOf("支付成功", "咖啡店", "¥", "18", "2", "完成"))
        assertEquals(1800L, (PaymentParser.parse(adjacent, PaymentApp.Wechat, now) as ParsedPayment.Expense).cents)
        val trailingCard = PaymentParser.mergeNodes(listOf("支付成功", "咖啡店", "¥", "18.50", "1234", "完成"))
        assertEquals(1850L, (PaymentParser.parse(trailingCard, PaymentApp.Wechat, now) as ParsedPayment.Expense).cents)
        assertNull(PaymentParser.parse("支付成功\n咖啡店\n送15元乘车金\n完成", PaymentApp.Wechat, now))
        assertNull(PaymentParser.parse("支付成功\n咖啡店\n满25元\n完成", PaymentApp.Wechat, now))
    }

    @Test fun mergeNodesHandlesSplitDotCommasAndNegativeCurrency() {
        val splitDot = PaymentParser.mergeNodes(
            listOf("支付成功", "奶茶店", "¥", "12", ".", "50", "完成")
        )
        assertEquals(1250L, (PaymentParser.parse(splitDot, PaymentApp.Wechat, now) as ParsedPayment.Expense).cents)

        val splitComma = PaymentParser.mergeNodes(
            listOf("支付成功", "数码店", "¥", "1", ",", "234", ".50", "完成")
        )
        assertEquals(123450L, (PaymentParser.parse(splitComma, PaymentApp.Wechat, now) as ParsedPayment.Expense).cents)

        val negRefund = PaymentParser.mergeNodes(
            listOf(
                "某充电桩",
                "-", "¥", "2.00",
                "当前状态 已退款",
                "已退款", "¥", "0", ".", "57",
                "支付时间 2026年12月28日 12:10:00",
                "退款记录",
                "已退款 ¥0.57",
                "退款时间 2026年12月28日 12:42:05"
            )
        )
        val refund = PaymentParser.parse(negRefund, PaymentApp.Alipay, now) as ParsedPayment.RefundDetail
        assertEquals(200L, refund.paidCents)
        assertEquals(57L, refund.refundedCents)
    }

    @Test fun explicitZeroAmountDoesNotFallThroughToVoucherOrOrderTotal() {
        val text = """
            支付成功
            便利店
            订单金额 ¥20.00
            代金券 ¥20.00
            实付金额：¥0.00
            完成
        """.trimIndent()
        assertNull(PaymentParser.parse(text, PaymentApp.Meituan, now))
    }

    @Test fun wechatDiscountAndOriginalPriceIgnored() {
        val text = """
            支付成功
            全家便利店
            原价 ¥25.00
            优惠立减 ¥5.00
            实付金额：¥20.00
            支付方式 零钱
            完成
        """.trimIndent()
        val parsed = PaymentParser.parse(text, PaymentApp.Wechat, now) as ParsedPayment.Expense
        assertEquals(2000L, parsed.cents)
        assertEquals("全家便利店", parsed.merchant)
        assertEquals("购物", parsed.category)
        assertEquals("微信支付", parsed.channel)
    }

    @Test fun alipayWithExplicitTimeAndYuanUnit() {
        val text = """
            付款成功
            上海地铁
            6.00元
            付款时间 2026年12月28日 08:15:30
            付款方式：工商银行信用卡(8888)
            完成
        """.trimIndent()
        val parsed = PaymentParser.parse(text, PaymentApp.Alipay, now) as ParsedPayment.Expense
        assertEquals(600L, parsed.cents)
        assertEquals("上海地铁", parsed.merchant)
        assertEquals("交通", parsed.category)
        assertEquals("2026-12-28T08:15:30", parsed.time)
        assertTrue(parsed.hasExplicitTime)
        assertEquals("支付宝 · 工行", parsed.channel)
    }

    @Test fun merchantNoiseCounterpartyWalletAndShortBank() {
        val applyRefundFooter = """
            支付成功
            星汇汽车服务
            ¥88.00
            招行储蓄卡(1234)
            申请退款
            完成
        """.trimIndent()
        val service = PaymentParser.parse(applyRefundFooter, PaymentApp.Wechat, now) as ParsedPayment.Expense
        assertEquals("星汇汽车服务", service.merchant)
        assertEquals("微信支付 · 招行", service.channel)

        val walletInCounterparty = """
            支付成功
            收款方：支付宝充值中心
            ¥100.00
            付款方式 零钱
            完成
        """.trimIndent()
        val wallet = PaymentParser.parse(walletInCounterparty, PaymentApp.Wechat, now) as ParsedPayment.Expense
        assertEquals("支付宝充值中心", wallet.merchant)
        assertEquals("微信支付", wallet.channel)

        val labelWithoutSep = """
            支付成功
            付款给商家
            零钱
            ¥12.00
            完成
        """.trimIndent()
        assertNull(PaymentParser.parse(labelWithoutSep, PaymentApp.Wechat, now))
    }

    @Test fun merchantCategoryLookupWinsOverRules() {
        val text = "支付成功\n楼下小店\n¥12.00\n完成"
        val parsed = PaymentParser.parse(text, PaymentApp.Wechat, now) { merchant, kind ->
            if (merchant == "楼下小店" && kind == Kind.Expense) "零食" else null
        } as ParsedPayment.Expense
        assertEquals("零食", parsed.category)
    }

    @Test fun refundDetailReconcilesSingleCompletedRefund() {
        val text = """
            某充电桩
            -2.00
            当前状态 已退款
            已退款 ¥0.57
            支付时间 2026年12月28日 12:10:00
            支付方式 支付宝
            退款记录
            已退款 ¥0.57
            退款时间 2026年12月28日 12:42:05
        """.trimIndent()
        val parsed = PaymentParser.parse(text, PaymentApp.Alipay, now) as ParsedPayment.RefundDetail
        assertEquals(200L, parsed.paidCents)
        assertEquals(57L, parsed.refundedCents)
        assertEquals(143L, parsed.netCents)
        assertEquals("某充电桩", parsed.merchant)
        assertEquals("充电出行", parsed.paidCategory)
        assertEquals("2026-12-28T12:10:00", parsed.paidTime)
        assertEquals("2026-12-28T12:42:05", parsed.refundTime)
        assertEquals("支付宝", parsed.channel)

        val wechatBill = """
            智能自助设备
            -2.00
            退款记录
            已退款¥0.57 >
            2026年12月28日 02:33:55
            当前状态 已退款(¥0.57)
            支付时间 2026年12月27日 19:36:20
            商品 自助服务-充电桩/DEMO-1
            支付方式 零钱
        """.trimIndent()
        val wx = PaymentParser.parse(wechatBill, PaymentApp.Wechat, now) as ParsedPayment.RefundDetail
        assertEquals(200L, wx.paidCents)
        assertEquals(57L, wx.refundedCents)
        assertEquals(143L, wx.netCents)
        assertEquals("智能自助设备", wx.merchant)
        assertEquals("充电出行", wx.paidCategory)
        assertEquals("2026-12-27T19:36:20", wx.paidTime)
        assertEquals("2026-12-28T02:33:55", wx.refundTime)
        assertEquals("微信支付", wx.channel)
    }

    @Test fun ambiguousOrPendingRefundsAreIgnored() {
        val pending = "某店\n-20.00\n退款中 ¥5.00\n支付时间 2026-12-28 10:00:00\n退款记录\n退款中 ¥5.00\n2026-12-28 10:05:00"
        val missingRefundTime = "某店\n-20.00\n已退款 ¥5.00\n支付时间 2026-12-28 10:00:00\n完成"
        val conflict = "某店\n-20.00\n当前状态 已退款\n已退款 ¥5.00\n支付时间 2026-12-28 10:00:00\n退款记录\n已退款 ¥6.00\n2026-12-28 10:05:00"
        assertNull(PaymentParser.parse(pending, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(missingRefundTime, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(conflict, PaymentApp.Alipay, now))
    }

    @Test fun rejectsChatsUnpaidFailuresPasswordsAndLists() {
        val chat = "支付成功\n咖啡\n¥18.00\n按住 说话\n完成"
        val unpaid = "待支付\n咖啡\n¥18.00\n去支付\n实付 ¥18.00"
        val failed = "支付失败\n咖啡\n¥18.00\n完成"
        val password = "支付成功\n咖啡\n¥18.00\n请输入支付密码"
        val list = "全部账单\n支付成功\n咖啡\n¥18.00\n支付成功\n地铁\n¥4.00"
        val orderList = "我的订单\n支付成功\n咖啡\n¥18.00\n完成"
        val multiPrefixed = "支付成功 昨天\n咖啡\n¥18.00\n支付成功 前天\n地铁\n¥4.00\n完成"
        val longSentence = "他刚才发来一句支付成功\n咖啡\n¥18.00\n完成"
        val noContext = "支付成功\n咖啡\n¥18.00"
        assertNull(PaymentParser.parse(chat, PaymentApp.Wechat, now))
        assertNull(PaymentParser.parse(chat, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(chat, PaymentApp.Wechat, now, hasInputField = true))
        assertNull(PaymentParser.parse(unpaid, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(failed, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(password, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(list, PaymentApp.Wechat, now))
        assertNull(PaymentParser.parse(orderList, PaymentApp.Meituan, now))
        assertNull(PaymentParser.parse(multiPrefixed, PaymentApp.Alipay, now))
        assertNull(PaymentParser.parse(longSentence, PaymentApp.Wechat, now))
        assertNull(PaymentParser.parse(noContext, PaymentApp.Wechat, now))
    }

    @Test fun normalizesFullwidthDirectInput() {
        val raw = "支付成功\n咖啡店\n￥１８．５０\n完成"
        val parsed = PaymentParser.parse(raw, PaymentApp.Wechat, now) as ParsedPayment.Expense
        assertEquals(1850L, parsed.cents)
    }

    @Test fun fingerprintsDistinguishExplicitTimes() {
        val a = PaymentParser.parse("支付成功\n咖啡\n¥18.00\n支付时间 2026-12-28 10:00:00\n完成", PaymentApp.Wechat, now)!!
        val b = PaymentParser.parse("支付成功\n咖啡\n¥18.00\n支付时间 2026-12-28 10:01:00\n完成", PaymentApp.Wechat, now)!!
        assertNotEquals(a.fingerprint, b.fingerprint)
    }

    @Test fun jdDouyinAndUnionpayChannels() {
        val jd = PaymentParser.parse("支付成功\n京东自营\n实付 ¥99.00\n京东白条\n完成", PaymentApp.Jd, now) as ParsedPayment.Expense
        assertEquals("京东白条", jd.channel)
        val dy = PaymentParser.parse("支付成功\n小店\n实付 ¥15.00\n抖音支付\n招商银行储蓄卡(0001)\n完成", PaymentApp.Douyin, now) as ParsedPayment.Expense
        assertEquals("抖音支付 · 招行", dy.channel)
        val up = PaymentParser.parse("付款成功\n便利店\n¥8.00\n完成", PaymentApp.Unionpay, now) as ParsedPayment.Expense
        assertEquals("云闪付", up.channel)
    }
}
