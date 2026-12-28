package xin.origo.money

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationParserTest {
    private val now = LocalDateTime.of(2026, 12, 28, 17, 40, 0)

    @Test fun wechatPayNotificationParsesAndStrictlyBlocksPersonalAndGroupChats() {
        val paid = NotificationParser.parse(
            "com.tencent.mm",
            "微信支付",
            "微信支付凭证：已向瑞幸咖啡付款18.50元，招商银行储蓄卡(1234)",
            now
        ) as ParsedPayment.Expense
        assertEquals(1850L, paid.cents)
        assertEquals("瑞幸咖啡", paid.merchant)
        assertEquals("餐饮", paid.category)
        assertEquals("微信支付 · 招行", paid.channel)

        // 折叠汇总通知必须以“微信支付:”或“服务通知:”开头
        val summary = NotificationParser.parse(
            "com.tencent.mm",
            "微信",
            "[2条]微信支付：微信支付凭证 ¥12.00",
            now
        ) as ParsedPayment.Expense
        assertEquals(1200L, summary.cents)

        // 普通私聊或群聊哪怕提到“微信支付”也绝对拦截
        assertNull(NotificationParser.parse("com.tencent.mm", "张三", "我刚用微信支付消费了50元", now))
        assertNull(NotificationParser.parse("com.tencent.mm", "小区服务通知群", "支付成功 ¥18.50", now))
        assertNull(NotificationParser.parse("com.tencent.mm", "微信", "张三：刚用微信支付消费了50元", now))
    }

    @Test fun alipayExpenseTransferAndRefundNotifications() {
        val expense = NotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "交易提醒",
            "你已成功向上海地铁付款6.00元",
            now
        ) as ParsedPayment.Expense
        assertEquals(600L, expense.cents)
        assertEquals("上海地铁", expense.merchant)
        assertEquals("交通", expense.category)
        assertEquals("支付宝", expense.channel)

        val transfer = NotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "已向李四转账200.00元",
            now
        ) as ParsedPayment.Transfer
        assertEquals(20000L, transfer.cents)
        assertEquals("李四", transfer.merchant)
        assertEquals("转账", transfer.category)

        val refund = NotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "收到一笔退款 ¥12.30，来自全家便利店",
            now
        ) as ParsedPayment.Refund
        assertEquals(1230L, refund.cents)
        assertEquals("全家便利店", refund.merchant)
    }

    @Test fun amountExtractionDoesNotGrabDatesCountsPointsOrPromoDigits() {
        val withDate = NotificationParser.parse(
            "com.tencent.mm",
            "微信支付",
            "已支付 12月28日 瑞幸咖啡 ¥18.50",
            now
        ) as ParsedPayment.Expense
        assertEquals(1850L, withDate.cents)

        val withDays = NotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "退款成功，3个工作日内退回 ¥18.50，来自瑞幸咖啡",
            now
        ) as ParsedPayment.Refund
        assertEquals(1850L, withDays.cents)

        assertNull(NotificationParser.parse("com.eg.android.AlipayGphone", "支付宝", "消费 100 积分兑换成功", now))
        assertNull(NotificationParser.parse("com.eg.android.AlipayGphone", "支付宝", "支付成功，送15元乘车金", now))
        assertNull(NotificationParser.parse("com.eg.android.AlipayGphone", "支付宝", "支付成功，满25元减5元", now))
    }

    @Test fun bankSmsDebitParsesAndRejectsOtpRefundHotlineAndForeignCurrency() {
        val debit = NotificationParser.parse(
            "com.android.mms",
            "95555",
            "【招商银行】您尾号1234的储蓄卡12月28日在美团外卖快捷支付人民币32.80元。",
            now,
            includeSms = true
        ) as ParsedPayment.Expense
        assertEquals(3280L, debit.cents)
        assertEquals("美团外卖", debit.merchant)
        assertEquals("餐饮", debit.category)
        assertEquals("招行", debit.channel)

        // 默认关闭短信解析
        assertNull(
            NotificationParser.parse(
                "com.android.mms",
                "95555",
                "【招商银行】您尾号1234的储蓄卡12月28日在美团外卖快捷支付人民币32.80元。",
                now
            )
        )

        // OTP 校验码、客服热线、外币、退款/冲正短信全部拦截
        assertNull(
            NotificationParser.parse(
                "com.android.mms",
                "95588",
                "【工商银行】您尾号1234的储蓄卡正在进行网上支付，校验码482910，请勿向他人泄露。",
                now,
                includeSms = true
            )
        )
        assertNull(
            NotificationParser.parse(
                "com.android.mms",
                "95588",
                "【工商银行】您尾号1234的储蓄卡开通快捷支付成功，如有疑问致电95588。",
                now,
                includeSms = true
            )
        )
        assertNull(
            NotificationParser.parse(
                "com.android.mms",
                "95555",
                "【招商银行】您尾号1234的信用卡消费USD 32.80。",
                now,
                includeSms = true
            )
        )
        assertNull(
            NotificationParser.parse(
                "com.android.mms",
                "95555",
                "【招商银行】您尾号1234的储蓄卡消费退款人民币32.80元。",
                now,
                includeSms = true
            )
        )
        assertNull(
            NotificationParser.parse(
                "com.eg.android.AlipayGphone",
                "支付宝",
                "限时领红包，满20元最高立减5元优惠券！",
                now
            )
        )
    }
}
