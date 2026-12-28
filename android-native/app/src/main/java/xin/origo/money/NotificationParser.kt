package xin.origo.money

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** 纯 Kotlin 通知栏支付消息解析器。仅在手机本机运行，绝不读取普通微信聊天通知或验证码短信。 */
object NotificationParser {
    val SMS_PACKAGES = setOf(
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.oplus.mms",
        "com.coloros.mms"
    )

    private const val AMOUNT = """([0-9]{1,3}(?:,[0-9]{3})*|[0-9]+)(?:\.([0-9]{1,2}))?(?![\d.]|,\d)"""
    private val STAMP_OUT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    private val WECHAT_EXACT_TITLES = setOf("微信支付", "服务通知", "微信支付凭证")
    private val WECHAT_SUMMARY_PREFIX = Regex("""^(?:\[\d+条]\s*)?(?:微信支付|服务通知)\s*[:：]""")

    private val REJECT_NOISE = Regex(
        "验证码|校验码|动态密码|动态口令|动态码|口令|确认码|安全码|授权码|短信密码|交易密码|登录密码|请勿泄露|切勿告知|请勿向他人泄露|" +
            "待支付|未支付|支付失败|付款失败|扣款失败|交易失败|消费失败|余额不足|账单已出|还款提醒|广告|满减|优惠券|抵用券|" +
            "领红包|红包雨|促销|限时|点击领取|最高立减|邀你|抽奖|签到|到账提醒|收到一笔转账|向你转账|收款通知|收款到账|已收款|转入"
    )
    private val SMS_REJECT_EXTRA = Regex("退货|退款|撤销|冲正|开通|签约|解约|分期|额度|账单|还款|最低还款|致电|客服|热?线")
    private val REFUND_ACTION = Regex("退款成功|已退款|收到一笔退款|退款到账|退回.*?(?:¥|$AMOUNT\\s*元)")
    private val TRANSFER_ACTION = Regex("转账成功|已向.+?转账|向.+?转账成功|转账支出")
    private val EXPENSE_ACTION = Regex("微信支付凭证|支付成功|付款成功|已支付|已付款|扣款成功|免密扣款|自动扣款|消费|支出|向.+?付款|成功付款")

    // 银行短信强制要求人民币币种前缀或“元”后缀，绝不匹配裸数字（如验证码、日期、客服号或外币）。
    private val BANK_SMS_DEBIT = Regex(
        "(?:尾号\\d{4}|储蓄卡|信用卡|借记卡|账户).*?(?:支出|消费|扣款|快捷支付|网上支付|POS消费|银联消费).*?" +
            "(?:(?:人民币|RMB|CNY|[¥￥])\\s*$AMOUNT(?:\\s*元)?|(?<![送满减\\d.,A-Za-z])$AMOUNT\\s*元(?!券|红包))"
    )
    private val FOREIGN_CURRENCY = Regex("""\b(?:USD|EUR|GBP|JPY|HKD|KRW|AUD|CAD|SGD|THB|美元|欧元|港币|日元)\b""", RegexOption.IGNORE_CASE)

    // 显式金额标签（带“金额/人民币/RMB”）允许无符号但排除日期/次数单位；裸动词后必须带 ¥ 或 元。
    private val EXPLICIT_TAG_MONEY = Regex("""(?:实付金额|支付金额|付款金额|支出金额|扣款金额|消费金额|退款金额|转账金额|金额|人民币|RMB|CNY)\s*[:：]?\s*[¥￥]?\s*$AMOUNT(?:\s*元)?(?![年月日时分秒笔次个天%折件])""")
    private val VERB_CURRENCY_MONEY = Regex("""(?:实付|支付|付款|支出|扣款|消费|退款|转账)\s*[:：]?\s*(?:[¥￥]\s*$AMOUNT(?:\s*元)?|$AMOUNT\s*元(?!券|红包))""")
    private val CURRENCY_MONEY = Regex("""[¥￥]\s*$AMOUNT""")
    private val YUAN_MONEY = Regex("""(?<![送满减\d.,])$AMOUNT\s*元(?!券|红包)""")

    private val MERCHANT_PATTERNS = listOf(
        Regex("""(?:收款方|商户(?:名称)?|商家(?:名称)?|交易对方)\s*[:：]\s*([^，,。\n]{2,40})"""),
        Regex("""(?:已?向|给)\s*([^，,。\n\s¥￥]{2,32}?)\s*(?:付款|支付|转账)"""),
        Regex("""在\s*([^，,。\n\s¥￥]{2,32}?)\s*(?:快捷支付|网上支付|POS消费|银联消费|免密支付|自动扣款|消费|支出|支付|付款)"""),
        Regex("""(?:来自|从)\s*([^，,。\n\s¥￥]{2,32}?)(?:\s*(?:退款|退回)|(?=[，,。\n]|$))""")
    )

    private val BANK_SIGNATURE = Regex("""【([^】]{2,20})】""")

    fun isSupportedPackage(pkg: String, includeSms: Boolean): Boolean =
        PaymentApp.fromPackage(pkg) != null || (includeSms && pkg in SMS_PACKAGES)

    /** 微信通知前置标题门禁：仅放行官方支付通知标题与折叠汇总标题，避免读取任何私聊/群聊正文。 */
    fun isWechatTitleAllowed(titleRaw: String): Boolean {
        val title = PaymentParser.normalizeText(titleRaw).trim()
        return title in WECHAT_EXACT_TITLES || title == "微信"
    }

    fun parse(
        pkg: String,
        titleRaw: String,
        textRaw: String,
        now: LocalDateTime,
        includeSms: Boolean = false,
        merchantCategoryLookup: ((String, Kind) -> String?)? = null
    ): ParsedPayment? {
        val isSms = pkg in SMS_PACKAGES
        if (isSms && !includeSms) return null
        val app = PaymentApp.fromPackage(pkg)
        if (app == null && !isSms) return null

        val title = PaymentParser.normalizeText(titleRaw).trim()
        val body = PaymentParser.normalizeText(textRaw).trim()
        if (body.isBlank() && title.isBlank()) return null

        // 微信严格按精确标题白名单隔离，汇总通知（标题为“微信”）必须以“微信支付/服务通知:”开头。
        if (app == PaymentApp.Wechat) {
            val allowed = title in WECHAT_EXACT_TITLES ||
                (title == "微信" && WECHAT_SUMMARY_PREFIX.containsMatchIn(body))
            if (!allowed) return null
        }

        val combined = listOf(title, body).filter { it.isNotEmpty() }.joinToString("\n")
        if (REJECT_NOISE.containsMatchIn(combined) || FOREIGN_CURRENCY.containsMatchIn(combined)) return null

        if (isSms) {
            return parseBankSms(body, combined, now, merchantCategoryLookup)
        }

        val isRefund = REFUND_ACTION.containsMatchIn(combined)
        val isTransfer = !isRefund && TRANSFER_ACTION.containsMatchIn(combined)
        val isExpense = !isRefund && !isTransfer && EXPENSE_ACTION.containsMatchIn(combined)
        if (!isRefund && !isTransfer && !isExpense) return null

        val cents = extractCents(combined) ?: return null
        val time = now.withNano(0).format(STAMP_OUT)
        val channel = PaymentParser.extractChannel(combined, app)
        val merchant = extractMerchant(combined, app, isTransfer, isRefund)
        val note = if (channel == merchant) "" else channel

        return when {
            isRefund -> ParsedPayment.Refund(
                app = app,
                cents = cents,
                merchant = merchant,
                time = time,
                hasExplicitTime = false,
                channel = channel,
                note = listOf("退款通知", channel).filter { it.isNotBlank() }.joinToString(" · ")
            )
            isTransfer -> ParsedPayment.Transfer(
                app = app,
                cents = cents,
                merchant = merchant,
                category = PaymentParser.predictCategory(merchant, combined, Kind.Transfer, merchantCategoryLookup),
                time = time,
                hasExplicitTime = false,
                channel = channel,
                note = note
            )
            else -> ParsedPayment.Expense(
                app = app,
                cents = cents,
                merchant = merchant,
                category = PaymentParser.predictCategory(merchant, combined, Kind.Expense, merchantCategoryLookup),
                time = time,
                hasExplicitTime = false,
                channel = channel,
                note = note
            )
        }
    }

    private fun parseBankSms(
        body: String,
        combined: String,
        now: LocalDateTime,
        merchantCategoryLookup: ((String, Kind) -> String?)?
    ): ParsedPayment.Expense? {
        if (SMS_REJECT_EXTRA.containsMatchIn(combined)) return null
        val m = BANK_SMS_DEBIT.find(body) ?: return null
        val whole = m.groupValues[1].ifEmpty { m.groupValues[3] }
        val frac = if (m.groupValues[1].isNotEmpty()) m.groupValues[2] else m.groupValues[4]
        val cents = PaymentParser.parseAmountGroups(whole, frac) ?: return null
        val sig = BANK_SIGNATURE.find(combined)?.groupValues?.get(1)?.trim()
        val channel = PaymentParser.extractChannel(combined, null).ifBlank { sig?.let(PaymentParser::bankShortName).orEmpty() }
        val merchant = extractMerchant(combined, null, isTransfer = false, isRefund = false)
            .let { if (it == "银行消费" && !sig.isNullOrBlank()) "${sig}消费" else it }
        val category = PaymentParser.predictCategory(merchant, combined, Kind.Expense, merchantCategoryLookup)
        return ParsedPayment.Expense(
            app = null,
            cents = cents,
            merchant = merchant,
            category = category,
            time = now.withNano(0).format(STAMP_OUT),
            hasExplicitTime = false,
            channel = channel,
            note = channel
        )
    }

    private fun extractCents(text: String): Long? {
        val rawTag = EXPLICIT_TAG_MONEY.findAll(text).toList()
        if (rawTag.isNotEmpty()) {
            val values = rawTag.map { PaymentParser.parseAmountGroups(it.groupValues[1], it.groupValues[2]) }
            if (values.any { it == null }) return null
            return values.filterNotNull().toSet().singleOrNull()
        }
        val rawVerb = VERB_CURRENCY_MONEY.findAll(text).toList()
        if (rawVerb.isNotEmpty()) {
            val values = rawVerb.map { m ->
                val w = m.groupValues[1].ifEmpty { m.groupValues[3] }
                val f = if (m.groupValues[1].isNotEmpty()) m.groupValues[2] else m.groupValues[4]
                PaymentParser.parseAmountGroups(w, f)
            }
            if (values.any { it == null }) return null
            return values.filterNotNull().toSet().singleOrNull()
        }
        val currency = CURRENCY_MONEY.findAll(text)
            .mapNotNull { PaymentParser.parseAmountGroups(it.groupValues[1], it.groupValues[2]) }
            .toSet()
        if (currency.size == 1) return currency.first()
        if (currency.size > 1) return null

        val yuan = YUAN_MONEY.findAll(text)
            .mapNotNull { PaymentParser.parseAmountGroups(it.groupValues[1], it.groupValues[2]) }
            .toSet()
        return yuan.singleOrNull()
    }

    private fun extractMerchant(text: String, app: PaymentApp?, isTransfer: Boolean, isRefund: Boolean): String {
        for (pattern in MERCHANT_PATTERNS) {
            val found = pattern.find(text)?.groupValues?.get(1)?.trim()?.trim('「', '」', '"', '“', '”', ' ')
            if (!found.isNullOrEmpty() && PaymentParser.validMerchant(found)) return found.take(60)
        }
        if (text.contains("微信红包")) return "微信红包"
        if (isTransfer) return "${app?.label ?: ""}转账".trim()
        if (isRefund) return "${app?.label ?: ""}退款".trim()
        return when (app) {
            PaymentApp.Wechat -> "微信消费"
            PaymentApp.Alipay -> "支付宝消费"
            PaymentApp.Jd -> "京东消费"
            PaymentApp.Douyin -> "抖音消费"
            PaymentApp.Unionpay -> "云闪付消费"
            PaymentApp.Meituan -> "美团消费"
            PaymentApp.Pinduoduo -> "拼多多消费"
            PaymentApp.Taobao -> "淘宝消费"
            null -> "银行消费"
        }
    }
}
