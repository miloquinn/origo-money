package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AISettingsAndVisionTest {
    private val visionCustom = AIProvider(
        id = "p-vision",
        kind = AIProviderKind.CUSTOM,
        name = "自定义视觉",
        base = "https://api.example.org/v1",
        model = "gpt-4o-mini",
        key = "sk-test-vision",
        supportsVision = true,
        enabled = true
    )

    private val textOnlyCustom = AIProvider(
        id = "p-text",
        kind = AIProviderKind.CUSTOM,
        name = "DeepSeek 文本",
        base = "https://api.deepseek.com/v1",
        model = "deepseek-chat",
        key = "sk-test-text",
        supportsVision = false,
        enabled = true
    )

    @Test fun mergedAndSeparateModeOrderingAndVisionFiltering() {
        val merged = AIModelSettings(
            separateModes = false,
            providers = listOf(AIProvider.origoDefault, textOnlyCustom, visionCustom)
        ).normalized(origoUser = true)

        assertEquals(listOf(AIProvider.ORIGO_ID, "p-vision"), merged.runnableProviders(AISlot.VISION, origoUser = true).map { it.id })
        assertEquals(listOf(AIProvider.ORIGO_ID, "p-text", "p-vision"), merged.runnableProviders(AISlot.CHAT, origoUser = true).map { it.id })

        val split = merged.copy(
            separateModes = true,
            visionOrder = listOf("p-vision", AIProvider.ORIGO_ID, "p-text"),
            chatOrder = listOf("p-text", AIProvider.ORIGO_ID, "p-vision"),
            visionDisabled = setOf(AIProvider.ORIGO_ID),
            chatDisabled = setOf("p-vision"),
            origoVisionModel = "deepseek-flash",
            origoChatModel = "deepseek-v4-pro"
        ).normalized(origoUser = true)

        assertEquals(listOf("p-vision"), split.runnableProviders(AISlot.VISION, origoUser = true).map { it.id })
        assertEquals(listOf("p-text", AIProvider.ORIGO_ID), split.runnableProviders(AISlot.CHAT, origoUser = true).map { it.id })
        assertEquals("deepseek-v4-pro", split.runnableProviders(AISlot.CHAT, origoUser = true).last().model)

        // JSON 往返一致
        val restored = AIModelSettings.fromJson(split.toJson(), origoUser = true)
        assertEquals(split.separateModes, restored.separateModes)
        assertEquals(split.visionOrder, restored.visionOrder)
        assertEquals(split.chatOrder, restored.chatOrder)
        assertEquals(split.visionDisabled, restored.visionDisabled)
        assertEquals(split.chatDisabled, restored.chatDisabled)
        assertEquals("deepseek-flash", restored.origoVisionModel)
        assertEquals("deepseek-v4-pro", restored.origoChatModel)
    }

    @Test fun legacyCustomModePreservesPriority() {
        val raw = """{"custom":true,"base":"https://api.example.org/v1/","model":"m1","key":"sk-1","yuan":false}"""
        val migrated = AIModelSettings.fromJson(raw, origoUser = true)
        assertEquals(listOf("legacy-custom"), migrated.runnableProviders(AISlot.CHAT, origoUser = true).map { it.id })
        assertFalse(migrated.isEnabled(AIProvider.ORIGO_ID, null, origoUser = true))
    }

    @Test fun visionJsonParserCleansAmountsAndFences() {
        assertEquals("18.90", VisionJsonParser.cleanAmount(18.9))
        assertEquals("2.75", VisionJsonParser.cleanAmount("-2.75"))
        assertEquals("1234.50", VisionJsonParser.cleanAmount("¥1,234.5元"))
        assertEquals("19.20", VisionJsonParser.cleanAmount("RMB 19.2块"))
        assertEquals("", VisionJsonParser.cleanAmount("0.001"))
        assertEquals("", VisionJsonParser.cleanAmount("4200001234567890123456789012"))
        assertEquals("", VisionJsonParser.cleanAmount(Double.NaN))
        assertEquals("", VisionJsonParser.cleanAmount(true))

        val fenced = """
            ```json
            {"status":"paid","summary":"街角便利店付款成功","drafts":[{"kind":"expense","amount":-2.75,"date":"2026-12-29 16:41","merchant":"街角便利店","category":"购物","note":"微信零钱"}]}
            ```
            补充说明 {not json}
        """.trimIndent()
        val parsed = VisionJsonParser.parseVision(fenced, companyBook = false, nowText = "2026-12-29 17:00", usedModel = "元知 AI")
        assertEquals(VisionStatus.PAID, parsed.status)
        assertEquals(1, parsed.drafts.size)
        assertEquals("2.75", parsed.drafts[0].amount)
        assertEquals("街角便利店", parsed.drafts[0].merchant)
    }

    @Test fun visionJsonParserDowngradesPaidWhenDraftFilteredOrTooMany() {
        // personal 账本不允许 sales_return，被过滤后 paid 必须降级为 review，禁止自动入账
        val raw = """{"status":"paid","summary":"ok","drafts":[
            {"kind":"expense","amount":"10.00","date":"2026-12-29 12:00","merchant":"A","category":"餐饮","note":""},
            {"kind":"sales_return","amount":"5.00","date":"2026-12-29 12:00","merchant":"B","category":"销售退款","note":""}
        ]}"""
        val res = VisionJsonParser.parseVision(raw, companyBook = false, nowText = "2026-12-29 12:00", usedModel = "测试")
        assertEquals(VisionStatus.REVIEW, res.status)
        assertEquals(1, res.drafts.size)

        val pending = """{"status":"pending","summary":"待支付 ¥28.20","drafts":[{"kind":"expense","amount":"28.20","date":"2026-12-29 14:15","merchant":"示例餐厅","category":"餐饮","note":"待支付"}]}"""
        val pendingRes = VisionJsonParser.parseVision(pending, companyBook = false, nowText = "2026-12-29 14:15", usedModel = "测试")
        assertEquals(VisionStatus.PENDING, pendingRes.status)
        assertEquals(1, pendingRes.drafts.size)
    }

    @Test fun notificationGateBlocksChatAndOtpAllowsOfficialPayments() {
        // 普通微信聊天与群聊绝对拦截
        assertFalse(NotificationGate.isWechatTitleAllowed("张三"))
        assertFalse(NotificationGate.shouldSendToAI("com.tencent.mm", "张三", "我刚支付成功了 88 元", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.tencent.mm", "微信", "张三：刚才消费了 50 元", includeSms = false))

        // 官方微信支付与零钱通知放行（含红包/发出）
        assertTrue(NotificationGate.isWechatTitleAllowed("微信支付"))
        assertTrue(NotificationGate.isWechatTitleAllowed("微信零钱"))
        assertTrue(NotificationGate.shouldSendToAI("com.tencent.mm", "微信支付", "微信支付凭证：已支付 ¥28.20，收款方示例餐厅", includeSms = false))
        assertTrue(NotificationGate.shouldSendToAI("com.tencent.mm", "微信零钱", "发出红包 1.00 元", includeSms = false))
        assertTrue(NotificationGate.shouldSendToAI("com.tencent.mm", "微信", "[2条]微信支付: 已支付 ¥12.00", includeSms = false))

        // 微信多行混合摘要与普通好友聊天（即使含红包字样）绝对拦截
        assertFalse(NotificationGate.shouldSendToAI("com.tencent.mm", "微信", "[2条]微信支付: 已支付 ¥12.00\n张三: 今晚吃饭吗", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.tencent.mm", "张三", "我刚发了 1 元红包", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.tencent.mm", "微信支付", "好友领红包活动点击领取", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.tencent.mm", "微信支付", "整点红包雨抽奖", includeSms = false))

        // 非微信应用的普通私聊/好友消息拦截，仅放行官方支付/账单通知
        assertFalse(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "老王", "刚给你转账 50 元", includeSms = false))
        assertTrue(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "支付宝", "你有一笔 28.20 元的支出，付款成功", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.ss.android.ugc.aweme", "小红", "我消费了 99 元", includeSms = false))
        assertTrue(NotificationGate.shouldSendToAI("com.ss.android.ugc.aweme", "抖音支付", "付款成功 ¥39.90", includeSms = false))

        // 验证码（中/英文）、待支付/待付款、广告全部拦截
        assertFalse(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "支付宝", "付款验证码 123456，请勿泄露", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "支付宝", "Your payment OTP is 884210", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "支付宝", "待支付订单 ¥19.90 请尽快付款", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "支付宝", "您有一笔待付款订单 ¥19.90", includeSms = false))
        assertFalse(NotificationGate.shouldSendToAI("com.eg.android.AlipayGphone", "支付宝", "限时满减优惠券点击领取消费立减", includeSms = false))

        // 银行动账短信与主流银行 App 通知仅在 includeSms=true 时放行，验证码始终拦截
        assertFalse(NotificationGate.shouldSendToAI("com.oplus.mms", "95588", "您尾号1234卡支出人民币25.00元", includeSms = false))
        assertTrue(NotificationGate.shouldSendToAI("com.oplus.mms", "95588", "您尾号1234卡支出人民币25.00元", includeSms = true))
        assertFalse(NotificationGate.shouldSendToAI("cmb.pb", "招商银行", "动账提醒：消费 1.00 元", includeSms = false))
        assertTrue(NotificationGate.shouldSendToAI("cmb.pb", "招商银行", "动账提醒：消费 1.00 元", includeSms = true))
        assertFalse(NotificationGate.shouldSendToAI("com.oplus.mms", "95588", "您尾号1234卡消费验证码 889911", includeSms = true))
    }

    @Test fun optNonNullStringHandlesJsonNull() {
        val obj = org.json.JSONObject("""{"content":null,"label":"  有效  "}""")
        assertEquals("", obj.optNonNullString("content"))
        assertEquals("有效", obj.optNonNullString("label"))
        assertEquals("", obj.optNonNullString("missing"))
    }

    @Test fun paymentWindowHintMatchesResultScreensAndRedPacketFlow() {
        assertTrue(PaymentWindowHint.isPaymentResultWindow(PaymentApp.Wechat, "com.tencent.mm.plugin.wallet_core.ui.WalletPaidOrderUI"))
        assertTrue(PaymentWindowHint.isPaymentResultWindow(PaymentApp.Alipay, "com.alipay.android.msp.ui.views.MspResultActivity"))
        assertFalse(PaymentWindowHint.isPaymentResultWindow(PaymentApp.Wechat, "com.tencent.mm.ui.LauncherUI"))
        assertFalse(PaymentWindowHint.isPaymentResultWindow(PaymentApp.Alipay, "com.eg.android.AlipayGphone.AlipayLogin"))

        // 微信发红包与转账流程识别（仅在流程→收银台→返回聊天时触发）
        assertTrue(PaymentWindowHint.isPaymentFlowWindow(PaymentApp.Wechat, "com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyNewPrepareUI"))
        assertTrue(PaymentWindowHint.isKindaContainerWindow(PaymentApp.Wechat, "com.tencent.mm.framework.app.UIPageFragmentActivity"))
        assertFalse(PaymentWindowHint.isPaymentFlowWindow(PaymentApp.Wechat, "com.tencent.mm.framework.app.UIPageFragmentActivity"))
        assertFalse(PaymentWindowHint.isPaymentResultWindow(PaymentApp.Wechat, "com.tencent.mm.framework.app.UIPageFragmentActivity"))
        assertTrue(PaymentWindowHint.isFlowReturnWindow(PaymentApp.Wechat, "com.tencent.mm.ui.chatting.ChattingMainUI"))
        assertTrue(PaymentWindowHint.isPaymentFlowWindow(PaymentApp.Wechat, "com.tencent.mm.plugin.remittance.ui.RemittanceUI"))
        assertTrue(PaymentWindowHint.isCashierWindow(PaymentApp.Wechat, "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI"))
        assertTrue(PaymentWindowHint.isFlowReturnWindow(PaymentApp.Wechat, "com.tencent.mm.ui.LauncherUI"))
        assertEquals(PayWindow.Other, PaymentWindowHint.payWindow(PaymentApp.Wechat, "com.tencent.mm.ui.widget.dialog.CustomDialog"))
        assertFalse(PaymentWindowHint.isCashierWindow(PaymentApp.Wechat, "com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyNewPrepareUI"))

        assertNull(ServiceURL.baseError("https://api.deepseek.com/v1"))
        assertTrue(ServiceURL.baseError("https://api.deepseek.com/v1/chat/completions") != null)
    }

    @Test fun visionFlowPromoterPromotesConfirmedRedPacketOnlyWhenValid() {
        val pendingRedPacket = VisionCaptureResult(
            status = VisionStatus.PENDING,
            summary = "待支付红包 ¥1.00",
            drafts = listOf(ChatDraft(kind = "expense", amount = "1.00", date = "2026-12-30 11:41", merchant = "", category = "其他", note = "")),
            usedModel = "元知 AI"
        )
        val promoted = VisionFlowPromoter.promoteIfConfirmed(pendingRedPacket, "LuckyMoneyNewPrepareUI")
        assertEquals(VisionStatus.PAID, promoted.status)
        assertEquals("微信红包", promoted.drafts[0].merchant)
        assertEquals("人情往来", promoted.drafts[0].category)
        assertEquals("微信发红包", promoted.drafts[0].note)

        // invalid / 多笔 / 退款绝不误升为 paid
        val invalid = pendingRedPacket.copy(status = VisionStatus.INVALID, drafts = emptyList())
        assertEquals(VisionStatus.INVALID, VisionFlowPromoter.promoteIfConfirmed(invalid, "LuckyMoneyNewPrepareUI").status)

        val refund = pendingRedPacket.copy(status = VisionStatus.REFUND)
        assertEquals(VisionStatus.REFUND, VisionFlowPromoter.promoteIfConfirmed(refund, "LuckyMoneyNewPrepareUI").status)

        val multi = pendingRedPacket.copy(drafts = listOf(pendingRedPacket.drafts[0], pendingRedPacket.drafts[0]))
        assertEquals(VisionStatus.PENDING, VisionFlowPromoter.promoteIfConfirmed(multi, "LuckyMoneyNewPrepareUI").status)

        // 发红包页未输出商户名时：普通识图保持严格过滤，已确认红包流程使用 defaultMerchant 兜底后可顺利升级为 paid
        val emptyMerchantRaw = """{"status":"pending","summary":"待发送红包 ¥1.00","drafts":[{"kind":"expense","amount":"1.00","date":"2026-12-30 11:48","merchant":"","category":"其他","note":""}]}"""
        val strictParsed = VisionJsonParser.parseVision(emptyMerchantRaw, companyBook = false, nowText = "2026-12-30 11:48", usedModel = "测试")
        assertTrue(strictParsed.drafts.isEmpty())
        val fallbackParsed = VisionJsonParser.parseVision(
            emptyMerchantRaw,
            companyBook = false,
            nowText = "2026-12-30 11:48",
            usedModel = "测试",
            defaultMerchant = "微信红包"
        )
        val finalPromoted = VisionFlowPromoter.promoteIfConfirmed(fallbackParsed, "LuckyMoneyNewPrepareUI")
        assertEquals(VisionStatus.PAID, finalPromoted.status)
        assertEquals("微信红包", finalPromoted.drafts[0].merchant)
        assertEquals("人情往来", finalPromoted.drafts[0].category)
    }

    @Test
    fun deepSeekPresetIsReadyExceptKeyAndSkipsThinking() {
        val preset = AIPreset.DeepSeek
        val provider = AIProvider("p-ds", AIProviderKind.CUSTOM, preset.name, preset.base, preset.model, "", true, true)
        assertEquals("请填写 Key", provider.validationError)
        assertNull(provider.copy(key = "sk-test").validationError)

        val messages = org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("content", "回复OK"))
        val body = provider.chatBody(messages, maxTokens = 64)
        assertEquals("deepseek-flash", body.getString("model"))
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertEquals(64, body.getInt("max_tokens"))

        // 其他服务和 DeepSeek 其他模型不带这个专有参数
        assertTrue(!provider.copy(base = "https://api.example.org/v1").chatBody(messages).has("thinking"))
        assertTrue(!provider.copy(model = "deepseek-v4-pro").chatBody(messages).has("thinking"))
        assertTrue(!provider.chatBody(messages).has("max_tokens"))
        // 手动填写时常带 /v1
        assertTrue(provider.copy(base = "https://api.deepseek.com/v1/").chatBody(messages).has("thinking"))
    }

    @Test fun typedAddressGetsHttpsOnlyWhenSchemeMissing() {
        assertEquals("https://api.example.org/v1", ServiceURL.typed(" api.example.org/v1/ "))
        assertEquals("http://api.example.org", ServiceURL.typed("http://api.example.org"))
        assertEquals("", ServiceURL.typed("  "))
    }

    @Test fun currentSkipsDisabledAndIncompleteModels() {
        val base = AIModelSettings(providers = listOf(AIProvider.origoDefault, textOnlyCustom, visionCustom)).normalized(true)
        assertEquals(AIProvider.ORIGO_ID, base.current(null, true)?.id)
        val off = base.settingEnabled(false, AIProvider.ORIGO_ID, null)
        assertEquals("p-text", off.current(null, true)?.id)
        // 合并设置下截图跳过只会文字的模型
        assertEquals("p-vision", off.current(AISlot.VISION, true)?.id)
        assertNull(AIModelSettings(providers = listOf(visionCustom.copy(key = ""))).normalized(false).current(null, false))
    }

    @Test fun addingUpdatingAndRemovingKeepOrderAndSwitches() {
        val start = AIModelSettings.initial(true).adding(textOnlyCustom, true).adding(visionCustom, true)
        assertEquals(listOf(AIProvider.ORIGO_ID, "p-text", "p-vision"), start.visionOrder)
        assertEquals(setOf("p-text"), start.visionDisabled)

        // 开启识图后，识图列表里也能用
        val sees = start.updating(textOnlyCustom.copy(supportsVision = true), true, null, true)
        assertTrue(sees.visionDisabled.isEmpty())

        // 分开设置时只动当前用途的开关
        val split = start.copy(separateModes = true)
        val chatOff = split.updating(visionCustom, false, AISlot.CHAT, true)
        assertEquals(setOf("p-vision"), chatOff.chatDisabled)
        assertTrue(chatOff.isEnabled("p-vision", AISlot.VISION, true))
        assertTrue(chatOff.providers.first { it.id == "p-vision" }.enabled)
        // 识图页里关掉识图能力，不会被开关重新打开
        assertEquals(setOf("p-text", "p-vision"), split.updating(visionCustom.copy(supportsVision = false), true, AISlot.VISION, true).visionDisabled)

        val removed = chatOff.removing("p-vision", true)
        assertEquals(listOf(AIProvider.ORIGO_ID, "p-text"), removed.chatOrder)
        assertTrue(removed.chatDisabled.isEmpty())
        // 元知 AI 只能停用，不能删除
        assertEquals(start.providers, start.removing(AIProvider.ORIGO_ID, true).providers)
    }

    @Test fun spentNoteNamesWhoTakesOver() {
        fun note(vararg rest: AIProvider, slot: AISlot? = null) =
            AIModelSettings(providers = rest.toList(), separateModes = slot != null).normalized(true).spentNote(slot, true)
        val origo = AIProvider.origoDefault
        assertEquals("积分已用完", note(origo))
        assertEquals("积分已用完，会改用「自定义视觉」", note(origo, visionCustom))
        assertEquals("积分已用完，对话会改用「DeepSeek 文本」，截图暂时没有模型可用", note(origo, textOnlyCustom))
        assertEquals("积分已用完，对话会改用「DeepSeek 文本」，截图会改用「自定义视觉」", note(origo, textOnlyCustom, visionCustom))
        assertEquals("积分已用完，会改用「自定义视觉」", note(origo, visionCustom, slot = AISlot.VISION))
        // 元知 AI 只是备用时，没有谁需要接手
        assertEquals("积分已用完", note(visionCustom, origo))
    }

    @Test fun modelNoteOnlyShowsWhatTheNameDoesNot() {
        val preset = AIPreset.DeepSeek
        val deepSeek = visionCustom.copy(name = preset.name, base = preset.base, model = preset.model)
        assertEquals("自己的 Key", deepSeek.note(true))
        assertEquals("gpt-4o-mini", visionCustom.note(true))
        assertEquals("自己的 Key", visionCustom.copy(name = "").note(true))
        assertEquals("deepseek-chat · 仅对话 · 已停用", textOnlyCustom.note(false))
        assertEquals("没填完整，暂时用不了", visionCustom.copy(key = "").note(true))
    }
}
