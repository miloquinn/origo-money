package xin.origo.money

import java.text.Normalizer

/** 支持无障碍纯视觉快捷识图的支付与消费应用列表。 */
enum class PaymentApp(
    val id: String,
    val label: String,
    val packages: Set<String>
) {
    Wechat("wechat", "微信", setOf("com.tencent.mm")),
    Alipay("alipay", "支付宝", setOf("com.eg.android.AlipayGphone")),
    Meituan("meituan", "美团", setOf("com.sankuai.meituan")),
    Jd("jd", "京东", setOf("com.jingdong.app.mall", "com.jd.jrapp")),
    Taobao("taobao", "淘宝", setOf("com.taobao.taobao")),
    Douyin("douyin", "抖音", setOf("com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite")),
    Pinduoduo("pinduoduo", "拼多多", setOf("com.xunmeng.pinduoduo")),
    Unionpay("unionpay", "云闪付", setOf("com.unionpay"));

    companion object {
        fun fromPackage(pkg: String): PaymentApp? = entries.firstOrNull { pkg in it.packages }
    }
}

/** 轻量级窗口类名白名单：仅用于判断是否切入已知付款结果页或付款/红包流程，不做任何屏幕文字抓取或正则解析。 */
object PaymentWindowHint {
    private val WECHAT_RESULT_CLASSES = listOf(
        "WalletPaidOrderUI",
        "WalletOrderInfoNewUI",
        "WalletOrderInfoOldUI",
        "WalletOrderInfoUI",
        "RemittanceResultNewUI",
        "RemittanceResultUI",
        "RemittanceDetailUI",
        "MallTransactionDetailUI",
        "LuckyMoneyDetailUI"
    )

    // 发红包/转账等无独立结果页的发起界面（离开前必须经过收银台/密码弹窗或 Kinda 支付容器才会触发回退截屏）。
    private val WECHAT_FLOW_CLASSES = listOf(
        "LuckyMoneyPrepareUI",
        "LuckyMoneyNewPrepareUI",
        "LuckyMoneyBusiPrepareUI",
        "RemittanceUI",
        "RemittanceAdapterUI",
        "RemittanceOSUI"
    )

    // 微信 8.0+ Kinda 跨端支付容器：从发红包/转账流程进入时即视为拉起了收银台/密码页；
    // 单独打开时不直接当成结果页，避免浏览钱包设置误截私聊。
    private val WECHAT_KINDA_CLASSES = listOf(
        "UIPageFragmentActivity"
    )

    private val WECHAT_CASHIER_CLASSES = listOf(
        "WalletPayUI",
        "WCPayCashier",
        "PayPwd",
        "PwdInput",
        "Cashier"
    )

    private val WECHAT_RETURN_CLASSES = listOf(
        "LauncherUI",
        "ChattingUI",
        "ChattingMainUI"
    )

    private val ALIPAY_RESULT_CLASSES = listOf(
        "PayResultActivity",
        "MspResultActivity",
        "BillDetailActivity",
        "TradeResultActivity",
        "PaymentResultActivity",
        "CashierResultActivity",
        "TransferResultActivity"
    )

    private val ALIPAY_FLOW_CLASSES = listOf(
        "MspCashierActivity",
        "CashierActivity",
        "PayActivity"
    )

    private val GENERIC_RESULT_HINTS = listOf(
        "PayResult",
        "PaymentResult",
        "PaySuccess",
        "OrderPayResult",
        "TradeSuccess",
        "BillDetail"
    )

    fun isPaymentResultWindow(app: PaymentApp, className: String): Boolean {
        if (className.isBlank()) return false
        return when (app) {
            PaymentApp.Wechat -> WECHAT_RESULT_CLASSES.any { className.contains(it, ignoreCase = true) }
            PaymentApp.Alipay -> ALIPAY_RESULT_CLASSES.any { className.contains(it, ignoreCase = true) }
            else -> GENERIC_RESULT_HINTS.any { className.contains(it, ignoreCase = true) }
        }
    }

    fun isPaymentFlowWindow(app: PaymentApp, className: String): Boolean {
        if (className.isBlank()) return false
        return when (app) {
            PaymentApp.Wechat -> WECHAT_FLOW_CLASSES.any { className.contains(it, ignoreCase = true) }
            PaymentApp.Alipay -> ALIPAY_FLOW_CLASSES.any { className.contains(it, ignoreCase = true) }
            else -> false
        }
    }

    fun isKindaContainerWindow(app: PaymentApp, className: String): Boolean {
        if (className.isBlank()) return false
        return app == PaymentApp.Wechat &&
            WECHAT_KINDA_CLASSES.any { className.contains(it, ignoreCase = true) }
    }

    fun isCashierWindow(app: PaymentApp, className: String): Boolean {
        if (className.isBlank()) return false
        return when (app) {
            PaymentApp.Wechat -> WECHAT_CASHIER_CLASSES.any { className.contains(it, ignoreCase = true) }
            PaymentApp.Alipay -> ALIPAY_FLOW_CLASSES.any { className.contains(it, ignoreCase = true) }
            else -> false
        }
    }

    fun isFlowReturnWindow(app: PaymentApp, className: String): Boolean {
        if (className.isBlank()) return false
        return when (app) {
            PaymentApp.Wechat -> WECHAT_RETURN_CLASSES.any { className.contains(it, ignoreCase = true) }
            else -> false
        }
    }

    fun payWindow(app: PaymentApp, className: String): PayWindow = when {
        isPaymentFlowWindow(app, className) -> PayWindow.Prepare
        isKindaContainerWindow(app, className) -> PayWindow.Kinda
        isCashierWindow(app, className) -> PayWindow.Cashier
        isFlowReturnWindow(app, className) -> PayWindow.Chat
        else -> PayWindow.Other
    }

    /** 输密码、收银台这类只在付款途中出现的窗口。 */
    fun isPayingWindow(className: String): Boolean =
        listOf("PayPwd", "Cashier", "MspContainer").any { className.contains(it, ignoreCase = true) }

    fun isLuckyMoneyFlowClass(className: String): Boolean =
        className.contains("LuckyMoney", ignoreCase = true)

    fun isRemittanceFlowClass(className: String): Boolean =
        className.contains("Remittance", ignoreCase = true)
}

/**
 * 微信发红包/转账二段式确认升级器：
 * 聊天页气泡本身不含金额，因此只能在点击「塞钱进红包」后的加载过渡期将发起页小图暂存内存，
 * 待收银台完成付款返回聊天页后才送视觉 AI；若 AI 按发起页形态判为 pending/review 且只有 1 笔有效草稿，
 * 结合收银台已完成的系统事件将其升级为 paid，并补齐红包/转账默认商户与分类。
 */
object VisionFlowPromoter {
    fun promoteIfConfirmed(result: VisionCaptureResult, flowClass: String): VisionCaptureResult {
        if (result.drafts.size != 1) return result
        if (result.status != VisionStatus.PAID &&
            result.status != VisionStatus.PENDING &&
            result.status != VisionStatus.REVIEW
        ) {
            return result
        }
        val d = result.drafts[0]
        val cents = Money.parse(d.amount) ?: return result
        if (cents <= 0L) return result
        val isRedPacket = PaymentWindowHint.isLuckyMoneyFlowClass(flowClass)
        val isRemittance = PaymentWindowHint.isRemittanceFlowClass(flowClass)
        val merchant = d.merchant.trim().ifEmpty {
            when {
                isRedPacket -> "微信红包"
                isRemittance -> "微信转账"
                else -> d.merchant
            }
        }
        val category = when {
            isRedPacket && (d.category.isBlank() || d.category == "其他" || d.category == "转账") -> "人情往来"
            isRemittance && (d.category.isBlank() || d.category == "其他") -> "转账"
            else -> d.category
        }
        val note = d.note.trim().ifEmpty {
            when {
                isRedPacket -> "微信发红包"
                isRemittance -> "微信转账"
                else -> ""
            }
        }
        val summary = if (isRedPacket) "已发出微信红包 ${Money.full(cents)}" else result.summary
        return result.copy(
            status = VisionStatus.PAID,
            summary = summary,
            drafts = listOf(d.copy(merchant = merchant, category = category, note = note))
        )
    }
}

/** 支付通知前置隐私门禁：只放行官方支付通知与可选银行动账短信/通知，绝不向 AI 发送普通聊天或验证码。 */
object NotificationGate {
    val SMS_PACKAGES = setOf(
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.oplus.mms",
        "com.coloros.mms"
    )

    val BANK_PACKAGES = setOf(
        "com.icbc",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.chinamworld.bocmbci",
        "cmb.pb",
        "com.bankcomm.Bankcomm",
        "com.yitong.mbank.psbc",
        "com.cgbchina.xpt",
        "com.ecitic.bank.mobile",
        "com.cebbank.mobile.cemb",
        "cn.com.spdb.mobilebank.per",
        "com.pingan.paces.ccms"
    )

    private val WECHAT_EXACT_TITLES = setOf("微信支付", "服务通知", "微信支付凭证", "微信零钱", "零钱通")
    private val WECHAT_SUMMARY_PREFIX = Regex("""^(?:\[\d+条]\s*)?(?:微信支付|服务通知|微信零钱|零钱通)\s*[:：]""")
    private val APP_OFFICIAL_TITLES = mapOf(
        PaymentApp.Alipay to Regex("支付宝|付款|支付|账单|交易|动账|花呗|余额宝|网商|退款|转账|扣款|红包|通知|消息助手"),
        PaymentApp.Douyin to Regex("抖音支付|抖音月付|抖音商城|交易|付款|支付|扣款|退款|订单|账单"),
        PaymentApp.Taobao to Regex("淘宝|天猫|交易|付款|支付|扣款|退款|订单|账单"),
        PaymentApp.Pinduoduo to Regex("拼多多|多多钱包|多多支付|交易|付款|支付|扣款|退款|订单"),
        PaymentApp.Jd to Regex("京东|白条|交易|付款|支付|扣款|退款|订单|账单"),
        PaymentApp.Meituan to Regex("美团|美团支付|交易|付款|支付|扣款|退款|订单|账单")
    )
    private val BLOCK_PRIVACY_OR_NOISE = Regex(
        "验证码|校验码|动态密码|动态口令|动态码|口令|确认码|安全码|授权码|短信密码|交易密码|登录密码|请勿泄露|切勿告知|请勿向他人泄露|" +
            "(?i)\\b(?:otp|cvv|passcode|verification\\s*code)\\b|" +
            "待支付|待付款|未支付|未付款|支付失败|付款失败|扣款失败|交易失败|消费失败|余额不足|账单已出|还款提醒|广告|满减|优惠券|抵用券|领红包|红包雨|促销|限时|点击领取|抽奖|签到"
    )
    private val PAYMENT_SIGNAL = Regex(
        "微信支付凭证|支付成功|付款成功|已支付|已付款|扣款成功|免密扣款|自动扣款|消费提醒|交易提醒|动账|红包|发出|扣费|零钱|消费|支出|转账|退款|退回|付款|支付"
    )

    private val PAID = Regex("(?:付款|支付|扣款|消费)成功|成功(?:付款|支付|扣款|消费)|已付款|已支付|已成功付|付款金额|(?:消费|支出)(?:人民币)?:?¥?\\s*\\d|有一笔[^\\n]{0,20}支出")
    private val NOT_PAID = Regex("退款|退回|退还|待付|待支付|失败|未支付|未付款|未成功|即将|将于|预授权|撤销|取消|分期|还款|到账|已收款|收款成功|向你付款|向您付款|可享|立享|满\\d|满¥|收入|转入")
    /** 余额、优惠这类金额不是付款金额。 */
    private val SIDE_AMOUNT = Regex("(?:余额|优惠|立减|减免|抵扣|已省|节省|原价|积分|额度)[^\\d¥]{0,6}¥?\\s*\\d[\\d,]*(?:\\.\\d+)?")
    private val AMOUNT = Regex("¥\\s*(\\d[\\d,]*(?:\\.\\d+)?)|(\\d[\\d,]*(?:\\.\\d+)?)\\s*元")

    /** 通知原文明确写了已经付款。 */
    fun saysPaid(raw: String): Boolean = normalize(raw).let { PAID.containsMatchIn(it) && !NOT_PAID.containsMatchIn(it) }

    /** 原文写明已付款，且唯一的付款金额就是 [cents]，才可以不经确认直接入账。 */
    fun confirmsPaid(raw: String, cents: Long): Boolean {
        if (!saysPaid(raw)) return false
        val amounts = AMOUNT.findAll(SIDE_AMOUNT.replace(normalize(raw), " "))
            .map { m -> Money.parse(m.groupValues[1].ifEmpty { m.groupValues[2] }) }.toSet()
        return amounts == setOf<Long?>(cents)
    }

    fun normalize(raw: String): String = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()

    fun isSupportedPackage(pkg: String, includeSms: Boolean): Boolean =
        PaymentApp.fromPackage(pkg) != null || (includeSms && (pkg in SMS_PACKAGES || pkg in BANK_PACKAGES))

    /** 微信通知前置按标题拦截，绝不读取普通好友或群聊正文。 */
    fun isWechatTitleAllowed(titleRaw: String): Boolean {
        val title = normalize(titleRaw)
        return title in WECHAT_EXACT_TITLES || title == "微信"
    }

    /** 检查是否值得交由 AI 解析的支付通知（通过隐私门禁 + 含明确支付信号）。 */
    fun shouldSendToAI(pkg: String, titleRaw: String, bodyRaw: String, includeSms: Boolean): Boolean {
        val isSmsOrBank = pkg in SMS_PACKAGES || pkg in BANK_PACKAGES
        if (isSmsOrBank && !includeSms) return false
        val app = PaymentApp.fromPackage(pkg)
        if (app == null && !isSmsOrBank) return false

        val title = normalize(titleRaw)
        val body = normalize(bodyRaw)
        if (title.isBlank() && body.isBlank()) return false

        if (app == PaymentApp.Wechat) {
            val allowed = title in WECHAT_EXACT_TITLES ||
                (title == "微信" && !body.contains('\n') && WECHAT_SUMMARY_PREFIX.containsMatchIn(body))
            if (!allowed) return false
        } else if (app != null) {
            val titleRule = APP_OFFICIAL_TITLES[app]
            if (titleRule != null && !titleRule.containsMatchIn(title)) return false
        }

        val combined = "$title\n$body"
        if (BLOCK_PRIVACY_OR_NOISE.containsMatchIn(combined)) return false
        return PAYMENT_SIGNAL.containsMatchIn(combined)
    }
}
