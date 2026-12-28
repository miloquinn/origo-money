package xin.origo.money

import java.text.Normalizer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** 支持无障碍识别的支付应用包名。与 res/xml/accessibility_bookkeeping.xml 保持一致。 */
enum class PaymentApp(
    val id: String,
    val label: String,
    val packages: Set<String>,
    val defaultWallet: String? = null
) {
    Wechat("wechat", "微信", setOf("com.tencent.mm"), "微信支付"),
    Alipay("alipay", "支付宝", setOf("com.eg.android.AlipayGphone"), "支付宝"),
    Jd("jd", "京东", setOf("com.jingdong.app.mall", "com.jd.jrapp"), "京东支付"),
    Douyin("douyin", "抖音", setOf("com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite"), "抖音支付"),
    Unionpay("unionpay", "云闪付", setOf("com.unionpay"), "云闪付"),
    Meituan("meituan", "美团", setOf("com.sankuai.meituan")),
    Pinduoduo("pinduoduo", "拼多多", setOf("com.xunmeng.pinduoduo")),
    Taobao("taobao", "淘宝", setOf("com.taobao.taobao"));

    companion object {
        fun fromPackage(pkg: String): PaymentApp? = entries.firstOrNull { pkg in it.packages }
    }
}

sealed interface ParsedPayment {
    val app: PaymentApp?
    val merchant: String
    val channel: String
    val fingerprint: String
    val dedupKind: Kind
    val dedupCents: Long

    data class Expense(
        override val app: PaymentApp?,
        val cents: Long,
        override val merchant: String,
        val category: String,
        val time: String,
        val hasExplicitTime: Boolean,
        override val channel: String,
        val note: String
    ) : ParsedPayment {
        override val dedupKind: Kind get() = Kind.Expense
        override val dedupCents: Long get() = cents
        override val fingerprint: String
            get() = listOf(
                app?.id ?: "other",
                "expense",
                cents,
                merchant,
                if (hasExplicitTime) time else "live"
            ).joinToString("|")
    }

    data class Transfer(
        override val app: PaymentApp?,
        val cents: Long,
        override val merchant: String,
        val category: String,
        val time: String,
        val hasExplicitTime: Boolean,
        override val channel: String,
        val note: String
    ) : ParsedPayment {
        override val dedupKind: Kind get() = Kind.Transfer
        override val dedupCents: Long get() = cents
        override val fingerprint: String
            get() = listOf(
                app?.id ?: "other",
                "transfer",
                cents,
                merchant,
                if (hasExplicitTime) time else "live"
            ).joinToString("|")
    }

    data class Refund(
        override val app: PaymentApp?,
        val cents: Long,
        override val merchant: String,
        val time: String,
        val hasExplicitTime: Boolean,
        override val channel: String,
        val note: String
    ) : ParsedPayment {
        override val dedupKind: Kind get() = Kind.Refund
        override val dedupCents: Long get() = cents
        override val fingerprint: String
            get() = listOf(
                app?.id ?: "other",
                "refund",
                cents,
                merchant,
                if (hasExplicitTime) time else "live"
            ).joinToString("|")
    }

    data class RefundDetail(
        override val app: PaymentApp?,
        val paidCents: Long,
        val refundedCents: Long,
        override val merchant: String,
        val paidCategory: String,
        val paidTime: String,
        val refundTime: String,
        override val channel: String
    ) : ParsedPayment {
        val netCents: Long get() = paidCents - refundedCents
        override val dedupKind: Kind get() = Kind.Refund
        override val dedupCents: Long get() = refundedCents
        override val fingerprint: String
            get() = listOf(
                app?.id ?: "other",
                "refund_detail",
                paidCents,
                refundedCents,
                merchant,
                paidTime,
                refundTime
            ).joinToString("|")
    }
}

/** 微信发红包确认弹窗的短期快照，仅在确认返回聊天页并新增红包气泡时才触发提示，绝不单独触发。 */
data class RedPacketCheckout(
    val cents: Long,
    val channel: String,
    val capturedAtElapsed: Long
)

/** 纯 Kotlin 支付页面解析器。仅在手机本机运行，不保存原文。 */
object PaymentParser {
    private const val MAX_CENTS = 999_999_999_999L
    private const val AMOUNT_PATTERN = """([0-9]{1,3}(?:,[0-9]{3})*|[0-9]+)(?:\.([0-9]{1,2}))?(?![\d.]|,\d)"""
    private val DETAIL_DATE = Regex("""(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})日?\s*(\d{1,2}):(\d{2})(?::(\d{2}))?(?!\d)""")
    private val DETAIL_PRICE_LINE = Regex("""^[ \t]*-[ \t]*¥?[ \t]*$AMOUNT_PATTERN[ \t]*元?[ \t]*$""", RegexOption.MULTILINE)
    private val DETAIL_REFUND = Regex("""(?:已退款|退款成功)\s*[:(]?\s*¥?\s*$AMOUNT_PATTERN""")
    private val DETAIL_REFUND_BLOCK = Regex(
        """退款记录\s*[:>]?\s*(?:已退款|退款成功)\s*[:(]?\s*¥?\s*$AMOUNT_PATTERN\s*元?\s*\)?\s*[>›〉]?\s*(?:退款时间\s*:?\s*)?""" +
            """(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})日?\s*(\d{1,2}):(\d{2})(?::(\d{2}))?(?!\d)"""
    )
    private val EXPLICIT_AMOUNT = Regex("""(?:实付(?:金额)?|付款金额|支付金额|合计实付|实际支付|转账金额|红包金额)\s*[:：]?\s*[¥￥]?\s*$AMOUNT_PATTERN""")
    private val CURRENCY_AMOUNT = Regex("""[¥￥]\s*$AMOUNT_PATTERN""")
    private val YUAN_AMOUNT = Regex("""(?<![送满减\d.,])$AMOUNT_PATTERN\s*元(?!券|红包)""")
    private val SIGNED_EXPENSE_AMOUNT = Regex("""^-\s*[¥￥]?\s*$AMOUNT_PATTERN$""")
    private val PAYMENT_TIME = Regex("""(?:支付时间|付款时间|交易时间|转账时间)\s*[:：]?\s*(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})日?\s*(\d{1,2}):(\d{2})(?::(\d{2}))?(?!\d)""")
    private val MERCHANT_LABEL = Regex("""(?:商户(?:名称|全称)?|商家(?:名称)?|付款给|交易对方|收款方|对方户名|转账给)(?:\s*[:：]\s*|\s+)([^\n]+)""")
    private val COMPACT_MERCHANT = Regex("""(?:支付成功|付款成功|交易成功|转账成功)\s*\n([^\n]{2,60})\n\s*[¥￥]\s*[0-9]""")
    private val COMPACT_NO_YUAN = Regex("""(?:支付成功|付款成功|交易成功|转账成功)\s*\n([^\n]{2,60})\n\s*[0-9]+(?:\.[0-9]{1,2})?\s*元""")

    private val EXPENSE_MARKERS = listOf("支付成功", "交易成功", "付款成功", "已支付")
    private val TRANSFER_MARKERS = listOf("转账成功", "待对方收款", "已存入对方零钱")
    private val ALL_SUCCESS_MARKERS = EXPENSE_MARKERS + TRANSFER_MARKERS
    private val REFUND_FLOW_MARKERS = Regex("已退款|退款成功|退款记录|退款中|退款失败|待退款|退款申请中")
    private val RECEIPT_CONTEXT = listOf(
        "完成", "商家小票", "账单详情", "付款方式", "支付方式", "实付", "支付时间", "付款时间",
        "交易时间", "交易单号", "商户全称", "收款方", "返回商家", "订单详情", "查看订单", "查看详情",
        "知道了", "零钱", "零钱通", "余额宝", "花呗", "储蓄卡", "信用卡", "微信支付", "支付宝",
        "待对方收款", "已存入对方零钱", "转账时间", "转账说明"
    )
    private val REJECT_WORDS = Regex("未支付|待支付|未付款|支付失败|付款失败|交易失败|去支付|立即支付|确认付款|确认支付|输入密码|输入支付密码|验证密码|请验证指纹|指纹验证|请刷脸|面容验证|请输入6位|已撤销|收款成功|已收款|交易关闭|已取消|已过期|已退还")
    private val CHAT_WORDS = Regex("按住说话|按住 说话|切换为键盘|更多功能按钮")
    private val LIST_WORDS = Regex("全部账单|本月支出|收支明细|收支统计|账单筛选|我的订单|全部订单|历史订单|消费记录|交易记录|聊天记录")
    private val NON_PAID_LINE = Regex("优惠|折扣|余额|剩余|还剩|抵扣|立减|立省|原价|红包抵扣|红包立减|优惠红包|满减红包|领红包|手续费|减免|满减|预计|最多|可用|可抵|积分|返现|卡券|已省|共省|共减|总价|商品金额|运费|包装费|代金券|优惠券|抵用券|订单金额|应付|应收|券后|补贴|配送费|餐盒费|服务费")
    private val NOISE_MERCHANT = Regex("优惠|折扣|余额|到账|支付成功|支付失败|支付方式|付款方式|待支付|未支付|已支付|立即支付|去支付|确认支付|确认付款|付款成功|付款失败|交易成功|交易失败|转账成功|待对方收款|订单|银行卡|广告|完成|查看|返回|小票|账单|详情|服务通知|客户服务|客服|隐私服务|服务条款|\\d{8,}|^[¥￥+\\-0-9.,元\\s]+$")
    private val GENERIC_MERCHANTS = setOf("商家", "商户", "信息", "零钱", "零钱通", "余额", "余额宝", "花呗", "备注", "金额", "实付", "合计", "总计", "时间", "方式", "当前状态", "交易详情", "付款方式", "支付方式", "知道了", "好")
    private val WALLETS = Regex("微信支付|支付宝|京东支付|京东白条|抖音支付|抖音月付|云闪付")
    private val BANKS = listOf(
        "工商" to "工行",
        "工行" to "工行",
        "农业" to "农行",
        "农行" to "农行",
        "中国" to "中行",
        "中行" to "中行",
        "建设" to "建行",
        "建行" to "建行",
        "交通" to "交行",
        "交行" to "交行",
        "招商" to "招行",
        "招行" to "招行",
        "邮政储蓄" to "邮储",
        "邮储" to "邮储",
        "浦发" to "浦发",
        "中信" to "中信银行",
        "光大" to "光大银行",
        "民生" to "民生银行",
        "兴业" to "兴业银行",
        "平安" to "平安银行",
        "广发" to "广发银行"
    )
    private val BANK_PATTERN = Regex("(" + BANKS.joinToString("|") { it.first } + ")(?:银行)?\\s*(?:储蓄卡|信用卡|借记卡|[(（]\\d{4})")
    private val COUNTERPARTY_LINE = Regex("收款|到账|提现|对方|付款给|商户|商家")

    private val CATEGORY_RULES: List<Pair<Regex, String>> = listOf(
        Regex("微信红包|支付宝红包|发红包|红包") to "人情往来",
        Regex("充电桩|充电|特来电|星星充电|国家电网|小桔充电|蔚来加电") to "充电出行",
        Regex("早餐|午饭|晚饭|咖啡|瑞幸|星巴克|库迪|餐|面馆|奶茶|霸王茶姬|喜茶|蜜雪|外卖|火锅|烧烤|食堂|面包|烘焙|麦当劳|肯德基|KFC|Kfc|餐厅|饭店|小吃") to "餐饮",
        Regex("地铁|公交|打车|滴滴|高德打车|出行|高铁|12306|铁路|停车|加油|中石化|中石油|高速|过路费|单车|哈啰") to "交通",
        Regex("超市|便利店|全家|罗森|7-11|7-Eleven|盒马|山姆|沃尔玛|永辉|购物|淘宝|京东|拼多多|天猫|唯品会|屈臣氏|名创") to "购物",
        Regex("水费|电费|燃气|宽带|物业|房租|话费|联通|移动|电信") to "居家",
        Regex("医院|药店|药房|诊所|挂号|体检|口腔|眼科") to "医疗",
        Regex("电影|影院|猫眼|淘票票|网易云|音乐|视频|会员|Steam|游戏|书城") to "娱乐"
    )

    private val STAMP_OUT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val SIGN_TOKENS = setOf("-", "−", "+")
    private val CURRENCY_TOKENS = setOf("¥", "￥")
    private val NUMERIC_PART = Regex("""[0-9,]+(?:\.[0-9]{0,2})?|\.[0-9]{1,2}|[.,]""")
    private val DECIMAL_COMPLETE = Regex("""\.\d+$""")

    /** 把相邻拆分的符号、千分位和小数节点拼成自然文本行（如 ["¥","12",".","50"] → "¥12.50"），同时避免拼接独立的相邻数字节点。 */
    fun mergeNodes(rawTokens: List<String>): String {
        val cleaned = rawTokens
            .map { Normalizer.normalize(it, Normalizer.Form.NFKC).replace('\u00A0', ' ').trim() }
            .filter { it.isNotEmpty() }
            .take(220)
        val lines = mutableListOf<String>()
        var i = 0
        while (i < cleaned.size) {
            val amount = foldAmount(cleaned, i)
            if (amount != null) {
                lines += amount.first
                i = amount.second
                continue
            }
            val cur = cleaned[i]
            val next = cleaned.getOrNull(i + 1)
            if ((cur.endsWith(":") || cur.endsWith("：")) && next != null && next.length <= 40 && !next.endsWith(":") && !next.endsWith("：")) {
                lines += "$cur $next"
                i += 2
            } else {
                lines += cur
                i++
            }
        }
        return lines.joinToString("\n")
    }

    private fun foldAmount(tokens: List<String>, start: Int): Pair<String, Int>? {
        var idx = start
        val out = StringBuilder()
        var hasSignOrCurrency = false
        var hasDigits = false

        val first = tokens.getOrNull(idx) ?: return null
        if (first in SIGN_TOKENS) {
            out.append(if (first == "−") "-" else first)
            hasSignOrCurrency = true
            idx++
        }
        val cur = tokens.getOrNull(idx)
        if (cur != null && cur in CURRENCY_TOKENS) {
            out.append("¥")
            hasSignOrCurrency = true
            idx++
        } else if (cur != null && cur in setOf("-¥", "−¥", "-￥", "−￥") && out.isEmpty()) {
            out.append("-¥")
            hasSignOrCurrency = true
            idx++
        } else if (cur != null && (cur.startsWith("¥") || cur.startsWith("￥")) && cur.length > 1 && NUMERIC_PART.matches(cur.drop(1))) {
            out.append("¥").append(cur.drop(1))
            hasSignOrCurrency = true
            hasDigits = cur.drop(1).any { it.isDigit() }
            idx++
        }

        while (idx < tokens.size) {
            val tok = tokens[idx]
            if (!NUMERIC_PART.matches(tok)) break
            // 已有完整小数部分，绝不继续吞并相邻的卡尾号或数量节点。
            if (DECIMAL_COMPLETE.containsMatchIn(out)) break
            if (tok.startsWith(".") && out.contains(".")) break
            // 两个相邻独立数字节点（如 ["¥","18","2"]）不能硬拼成 "¥182"。
            if (hasDigits && out.isNotEmpty() && out.last().isDigit() && tok.first().isDigit()) break
            if (tok == "," && (!hasDigits || tokens.getOrNull(idx + 1)?.firstOrNull()?.isDigit() != true)) break
            if (tok == "." && (out.contains(".") || tokens.getOrNull(idx + 1)?.matches(Regex("""\d{1,2}""")) != true)) break
            out.append(tok)
            if (tok.any { it.isDigit() }) hasDigits = true
            idx++
        }

        if (!hasDigits) return null
        if (tokens.getOrNull(idx) == "元") {
            out.append("元")
            idx++
        }
        return if (idx - start >= 2 && (hasSignOrCurrency || out.contains(".") || out.contains(",") || out.endsWith("元"))) {
            out.toString() to idx
        } else null
    }

    /** 捕获微信发红包确认弹窗里的金额与支付渠道。不直接记账，只用于发红包完成切回聊天页且新增红包气泡后的确认提示。 */
    fun parseWechatRedPacketCheckout(rawText: String, elapsedMs: Long): RedPacketCheckout? {
        if (rawText.isBlank()) return null
        val text = normalizeText(rawText)
        if (!text.contains("微信红包")) return null
        if (!Regex("支付方式|付款方式|零钱|零钱通|储蓄卡|信用卡|指纹|面容|支付密码|确认支付|立即支付").containsMatchIn(text)) return null
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val cents = extractExpenseCents(text, lines) ?: return null
        val channel = extractChannel(text, PaymentApp.Wechat)
        return RedPacketCheckout(cents = cents, channel = channel, capturedAtElapsed = elapsedMs)
    }

    /** 解析已拼接好的屏幕文字。hasInputField=true 表示窗口存在可见聊天/聚焦输入框。 */
    fun parse(
        rawText: String,
        app: PaymentApp?,
        now: LocalDateTime,
        hasInputField: Boolean = false,
        merchantCategoryLookup: ((String, Kind) -> String?)? = null
    ): ParsedPayment? {
        if (rawText.isBlank() || hasInputField) return null
        val text = normalizeText(rawText)
        if (LIST_WORDS.containsMatchIn(text) || CHAT_WORDS.containsMatchIn(text)) return null

        if (REFUND_FLOW_MARKERS.containsMatchIn(text)) {
            return parseRefundDetail(text, app, merchantCategoryLookup)
        }

        if (REJECT_WORDS.containsMatchIn(text)) return null
        if (ALL_SUCCESS_MARKERS.none { text.contains(it) }) return null

        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val statusLines = lines.filter(::isStatusLine)
        if (statusLines.size != 1) return null
        if (RECEIPT_CONTEXT.none { text.contains(it) }) return null

        val status = statusLines.first()
        val isTransfer = TRANSFER_MARKERS.any { status == it || status.startsWith("$it ") }

        val cents = extractExpenseCents(text, lines) ?: return null
        val merchant = extractMerchant(text, lines, isTransfer) ?: return null
        val explicitTime = extractTime(text)
        val time = explicitTime ?: now.withNano(0).format(STAMP_OUT)
        val channel = extractChannel(text, app)
        val note = if (channel == merchant) "" else channel

        return if (isTransfer) {
            val category = predictCategory(merchant, text, Kind.Transfer, merchantCategoryLookup)
            ParsedPayment.Transfer(
                app = app,
                cents = cents,
                merchant = merchant,
                category = category,
                time = time,
                hasExplicitTime = explicitTime != null,
                channel = channel,
                note = note
            )
        } else {
            val category = predictCategory(merchant, text, Kind.Expense, merchantCategoryLookup)
            ParsedPayment.Expense(
                app = app,
                cents = cents,
                merchant = merchant,
                category = category,
                time = time,
                hasExplicitTime = explicitTime != null,
                channel = channel,
                note = note
            )
        }
    }

    private fun isStatusLine(line: String): Boolean =
        ALL_SUCCESS_MARKERS.any { line == it || (line.startsWith("$it ") && line.length <= 16) }

    private fun parseRefundDetail(
        text: String,
        app: PaymentApp?,
        merchantCategoryLookup: ((String, Kind) -> String?)?
    ): ParsedPayment.RefundDetail? {
        if (!Regex("已退款|退款成功").containsMatchIn(text)) return null
        if (Regex("退款中|退款失败|已撤销|待退款|退款申请中|支付失败|付款失败|转账|退给客户").containsMatchIn(text)) return null

        val prices = DETAIL_PRICE_LINE.findAll(text).toList()
        val refunds = DETAIL_REFUND.findAll(text).toList()
        if (prices.size != 1 || refunds.isEmpty() || refunds.size > 2) return null
        if (refunds.size == 2 && !Regex("""当前状态\s*:?\s*(?:已退款|退款成功)""").containsMatchIn(text)) return null
        if (text.split("退款记录").size - 1 > 1) return null

        val paid = parseAmountGroups(prices[0].groupValues[1], prices[0].groupValues[2]) ?: return null
        val returnedSet = refunds.mapNotNull { parseAmountGroups(it.groupValues[1], it.groupValues[2]) }.toSet()
        if (returnedSet.size != 1) return null
        val returned = returnedSet.first()
        if (returned <= 0L || returned > paid) return null

        val originalDates = Regex("""(?:支付时间|付款时间|交易时间)\s*:?\s*""" + DETAIL_DATE.pattern).findAll(text)
            .mapNotNull { parseDateMatch(it) }.toList()
        if (originalDates.size != 1) return null
        val original = originalDates.first()

        val block = DETAIL_REFUND_BLOCK.find(text) ?: return null
        if (DETAIL_DATE.findAll(text).count() != 2) return null
        val refunded = parseDateGroups(block.groupValues, 3) ?: return null
        if (refunded.isBefore(original)) return null

        val titleLines = text.substring(0, prices[0].range.first).trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val merchant = titleLines.lastOrNull() ?: return null
        if (merchant.length > 60 || Regex("""支付时间|退款|交易单号|\d{6}|¥|:""").containsMatchIn(merchant)) return null

        val channel = extractChannel(text, app)
        val paidCategory = predictCategory(merchant, text, Kind.Expense, merchantCategoryLookup)
        return ParsedPayment.RefundDetail(
            app = app,
            paidCents = paid,
            refundedCents = returned,
            merchant = merchant,
            paidCategory = paidCategory,
            paidTime = original.format(STAMP_OUT),
            refundTime = refunded.format(STAMP_OUT),
            channel = channel
        )
    }

    internal fun normalizeText(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .replace('\u00A0', ' ')
            .replace("−", "-")
            .replace("－", "-")
            .replace("￥", "¥")

    internal fun extractExpenseCents(text: String, lines: List<String>): Long? {
        val rawExplicit = EXPLICIT_AMOUNT.findAll(text).toList()
        if (rawExplicit.isNotEmpty()) {
            val parsed = rawExplicit.map { parseAmountGroups(it.groupValues[1], it.groupValues[2]) }
            if (parsed.any { it == null }) return null
            return parsed.filterNotNull().toSet().singleOrNull()
        }

        val nonPromoLines = lines.filterNot { NON_PAID_LINE.containsMatchIn(it) }
        val currency = nonPromoLines.flatMap { line ->
            CURRENCY_AMOUNT.findAll(line).mapNotNull { parseAmountGroups(it.groupValues[1], it.groupValues[2]) }.toList()
        }.toSet()
        if (currency.size == 1) return currency.first()
        if (currency.size > 1) return null

        val signed = nonPromoLines.mapNotNull { line ->
            SIGNED_EXPENSE_AMOUNT.matchEntire(line)?.let { parseAmountGroups(it.groupValues[1], it.groupValues[2]) }
        }.toSet()
        if (signed.size == 1) return signed.first()
        if (signed.size > 1) return null

        val yuan = nonPromoLines.flatMap { line ->
            YUAN_AMOUNT.findAll(line).mapNotNull { parseAmountGroups(it.groupValues[1], it.groupValues[2]) }.toList()
        }.toSet()
        return yuan.singleOrNull()
    }

    private fun extractMerchant(text: String, lines: List<String>, isTransfer: Boolean): String? {
        val labeled = MERCHANT_LABEL.findAll(text)
            .map { it.groupValues[1].trim() }
            .firstOrNull { validMerchant(it) }
        if (labeled != null) return labeled.take(120)

        val compact = COMPACT_MERCHANT.find(text)?.groupValues?.get(1)?.trim()
            ?: COMPACT_NO_YUAN.find(text)?.groupValues?.get(1)?.trim()
        if (!compact.isNullOrEmpty() && validMerchant(compact)) return compact.take(120)

        val statusIndex = lines.indexOfFirst(::isStatusLine)
        if (statusIndex >= 0) {
            val candidate = lines.drop(statusIndex + 1).take(3).firstOrNull { validMerchant(it) }
            if (candidate != null) return candidate.take(120)
        }
        if (isTransfer) return "转账"
        return null
    }

    internal fun validMerchant(text: String): Boolean {
        if (text.length !in 2..60) return false
        if (text in GENERIC_MERCHANTS) return false
        if (text.startsWith("¥") || text.startsWith("￥") || text.contains(":")) return false
        if (Regex("^(?:付款给|收款方|交易对方|商户|商家)").containsMatchIn(text)) return false
        return !NOISE_MERCHANT.containsMatchIn(text)
    }

    private fun extractTime(text: String): String? {
        val match = PAYMENT_TIME.find(text) ?: return null
        return parseDateGroups(match.groupValues, 1)?.format(STAMP_OUT)
    }

    fun bankShortName(raw: String): String {
        val hit = BANKS.firstOrNull { raw.contains(it.first) }
        return hit?.second ?: raw
    }

    fun extractChannel(text: String, app: PaymentApp?): String {
        val own = text.lines().filterNot { COUNTERPARTY_LINE.containsMatchIn(it) }.joinToString("\n")
        val wallet = WALLETS.find(own)?.value ?: app?.defaultWallet
        val bankRaw = BANK_PATTERN.find(own)?.groupValues?.get(1)
        val bank = bankRaw?.let { key -> BANKS.firstOrNull { it.first == key }?.second }
        return listOfNotNull(wallet, bank).distinct().joinToString(" · ")
    }

    fun predictCategory(
        merchant: String,
        text: String,
        kind: Kind,
        lookup: ((String, Kind) -> String?)? = null
    ): String {
        lookup?.invoke(merchant, kind)?.takeIf { it.isNotBlank() }?.let { return it }
        if (kind == Kind.Refund) return "退款"
        if (kind == Kind.Transfer) return "转账"
        val haystack = "$merchant\n$text"
        return CATEGORY_RULES.firstOrNull { it.first.containsMatchIn(haystack) }?.second ?: "其他"
    }

    internal fun parseAmountGroups(whole: String, frac: String): Long? {
        val normalized = whole.replace(",", "")
        val yuan = normalized.toLongOrNull() ?: return null
        val centsPart = frac.padEnd(2, '0').toLongOrNull() ?: return null
        if (yuan > MAX_CENTS / 100L) return null
        val total = yuan * 100L + centsPart
        return total.takeIf { it in 1L..MAX_CENTS }
    }

    private fun parseDateMatch(match: MatchResult): LocalDateTime? = parseDateGroups(match.groupValues, 1)

    private fun parseDateGroups(groups: List<String>, start: Int): LocalDateTime? {
        val y = groups.getOrNull(start)?.toIntOrNull() ?: return null
        val m = groups.getOrNull(start + 1)?.toIntOrNull() ?: return null
        val d = groups.getOrNull(start + 2)?.toIntOrNull() ?: return null
        val h = groups.getOrNull(start + 3)?.toIntOrNull() ?: return null
        val min = groups.getOrNull(start + 4)?.toIntOrNull() ?: return null
        val s = groups.getOrNull(start + 5)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return try {
            LocalDateTime.of(y, m, d, h, min, s)
        } catch (_: RuntimeException) {
            null
        }
    }
}
