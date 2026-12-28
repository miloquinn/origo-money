package xin.origo.money

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** 仅监听配置中指定的支付应用窗口，本机识别付款成功、转账、发红包完成与退款详情。 */
class AutoBookkeepingService : AccessibilityService() {
    companion object {
        private const val WINDOW_SCAN_DELAY_MS = 180L
        private const val THROTTLE_INTERVAL_MS = 260L
        private const val TRAILING_SCAN_DELAY_MS = 280L
        private const val RED_PACKET_PREPARE_WINDOW_MS = 60_000L
        private const val RED_PACKET_CHECKOUT_WINDOW_MS = 10_000L
        private const val RED_PACKET_CANCEL_SETTLE_MS = 600L
    }

    private val main = Handler(Looper.getMainLooper())
    private val cooldowns = LinkedHashMap<String, Long>()
    private var lastObservedPkg: String? = null
    private var lastActivityClass: String = ""
    private var lastActiveFingerprint: String? = null
    private var pendingPkg: String? = null
    private var overlay: AutoBookkeepingOverlay? = null
    private var screenReceiverRegistered = false

    private var lastScanElapsed = 0L
    private var scanScheduled = false
    private var sawRedPacketPrepareAt = 0L
    private var redPacketBubbleCountBefore = 0
    private var lastLauncherRedPacketCount = 0
    private var pendingRedPacket: RedPacketCheckout? = null
    private var pendingExternalTask: Runnable? = null

    private val redPacketCancelTask = Runnable {
        if (lastActivityClass.contains("LuckyMoneyNewPrepareUI")) {
            pendingRedPacket = null
        }
    }

    private val scanTask = Runnable {
        scanScheduled = false
        lastScanElapsed = SystemClock.elapsedRealtime()
        scanActiveWindow()
    }
    private val trailingScanTask = Runnable {
        lastScanElapsed = SystemClock.elapsedRealtime()
        scanActiveWindow()
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                cancelScans()
                pendingRedPacket = null
                overlay?.dismissImmediate()
                lastActiveFingerprint = null
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AutoBookkeeping.activeService = this
        AutoBookkeeping.setServiceRunning(true)
        overlay = AutoBookkeepingOverlay(this) { fingerprint, dismissCooldownMs ->
            if (fingerprint != null) recordCooldown(fingerprint, dismissCooldownMs)
        }
        if (!screenReceiverRegistered) {
            runCatching {
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(screenOffReceiver, filter)
                }
                screenReceiverRegistered = true
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return

        val app = PaymentApp.fromPackage(pkg) ?: return
        if (isKeyguardLocked()) {
            cancelScans()
            pendingRedPacket = null
            overlay?.dismissImmediate()
            lastActiveFingerprint = null
            return
        }
        if (!AutoBookkeepingPrefs.isEnabled(this)) return
        if (!AutoBookkeepingPrefs.isAppEnabled(this, app)) return
        if (!AutoBookkeeping.hasSessionHint(this)) return

        val windowChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (windowChanged) {
            val cls = event.className?.toString().orEmpty()
            if (cls.endsWith("UI") || cls.endsWith("Activity")) {
                val previousClass = lastActivityClass
                lastActivityClass = cls
                if (pkg == "com.tencent.mm") {
                    if (cls.contains("LuckyMoneyNewPrepareUI")) {
                        if (previousClass.endsWith("LauncherUI")) {
                            redPacketBubbleCountBefore = lastLauncherRedPacketCount
                        }
                        sawRedPacketPrepareAt = SystemClock.elapsedRealtime()
                        // 若用户取消支付停留在准备页超过 600ms，则清空待确认红包快照；正常发送成功时会瞬退回 LauncherUI。
                        if (pendingRedPacket != null) {
                            main.removeCallbacks(redPacketCancelTask)
                            main.postDelayed(redPacketCancelTask, RED_PACKET_CANCEL_SETTLE_MS)
                        }
                    } else {
                        main.removeCallbacks(redPacketCancelTask)
                    }
                }
            }
            if (pkg != lastObservedPkg) {
                lastObservedPkg = pkg
                lastActiveFingerprint = null
                pendingRedPacket = null
                main.removeCallbacks(redPacketCancelTask)
            }
        }
        pendingPkg = pkg

        // 节流 + 尾扫：支付页存在勾号动效或倒计时时，每 260ms 必扫一次，绝不饿死。
        if (windowChanged) {
            main.removeCallbacks(scanTask)
            main.removeCallbacks(trailingScanTask)
            scanScheduled = true
            main.postDelayed(scanTask, WINDOW_SCAN_DELAY_MS)
        } else {
            if (!scanScheduled) {
                val wait = (THROTTLE_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastScanElapsed)).coerceAtLeast(0L)
                scanScheduled = true
                main.postDelayed(scanTask, wait)
            }
            main.removeCallbacks(trailingScanTask)
            main.postDelayed(trailingScanTask, TRAILING_SCAN_DELAY_MS)
        }
    }

    override fun onInterrupt() {
        cancelScans()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun cancelScans() {
        main.removeCallbacks(scanTask)
        main.removeCallbacks(trailingScanTask)
        main.removeCallbacks(redPacketCancelTask)
        pendingExternalTask?.let { main.removeCallbacks(it) }
        pendingExternalTask = null
        scanScheduled = false
    }

    private fun teardown() {
        cancelScans()
        pendingRedPacket = null
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenReceiverRegistered = false
        }
        overlay?.destroy()
        overlay = null
        if (AutoBookkeeping.activeService === this) {
            AutoBookkeeping.activeService = null
            AutoBookkeeping.setServiceRunning(false)
        }
    }

    fun dismissImmediate() {
        val action = Runnable {
            cancelScans()
            pendingRedPacket = null
            overlay?.dismissImmediate()
            lastActiveFingerprint = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else main.post(action)
    }

    fun resetSessionState() {
        val clear = Runnable {
            cancelScans()
            cooldowns.clear()
            lastActiveFingerprint = null
            pendingRedPacket = null
            overlay?.dismissImmediate()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) clear.run() else main.post(clear)
    }

    fun showPreview() {
        main.post {
            overlay?.show(AutoBookkeeping.demoPayment(), preview = true)
        }
    }

    /** 通知通道请求展示悬浮窗；若当前正在保存或处于关键交互状态则返回 false，由调用方改发通知提醒。 */
    fun presentExternal(parsed: ParsedPayment, epoch: Long): Boolean {
        if (isKeyguardLocked() || !AutoBookkeepingPrefs.isEnabled(this)) return false
        if (epoch != AutoBookkeeping.sessionEpoch || !AutoBookkeeping.hasSessionHint(this)) return false
        if (overlay?.isCriticalActive == true) return false
        val task = Runnable {
            pendingExternalTask = null
            if (isKeyguardLocked() || !AutoBookkeepingPrefs.isEnabled(this)) return@Runnable
            if (epoch != AutoBookkeeping.sessionEpoch || !AutoBookkeeping.hasSessionHint(this)) return@Runnable
            if (overlay?.isCriticalActive == true) return@Runnable
            val fp = parsed.fingerprint
            if (isCoolingDown(fp)) return@Runnable
            lastActiveFingerprint = fp
            overlay?.show(parsed, preview = false)
        }
        pendingExternalTask?.let { main.removeCallbacks(it) }
        pendingExternalTask = task
        if (Looper.myLooper() == Looper.getMainLooper()) task.run() else main.post(task)
        return true
    }

    private fun scanActiveWindow() {
        if (isKeyguardLocked()) {
            overlay?.dismissImmediate()
            lastActiveFingerprint = null
            return
        }
        if (!AutoBookkeepingPrefs.isEnabled(this) || !AutoBookkeeping.hasSessionHint(this)) return
        val root = try { rootInActiveWindow } catch (_: RuntimeException) { null } ?: return
        try {
            val rootPkg = root.packageName?.toString() ?: pendingPkg ?: return
            val app = PaymentApp.fromPackage(rootPkg) ?: return
            if (!AutoBookkeepingPrefs.isAppEnabled(this, app)) return

            val nowElapsed = SystemClock.elapsedRealtime()
            val isWechatLauncher = app == PaymentApp.Wechat && lastActivityClass.endsWith("LauncherUI")
            val collected = collectWindow(root, isWechatLauncher)
            if (collected.tokens.isEmpty()) {
                lastActiveFingerprint = null
                return
            }
            val merged = PaymentParser.mergeNodes(collected.tokens)

            if (app == PaymentApp.Wechat) {
                if (isWechatLauncher) {
                    val currentBubbles = countOccurrences(merged, "微信红包")
                    val rp = pendingRedPacket
                    if (rp != null) {
                        if (nowElapsed - rp.capturedAtElapsed > RED_PACKET_CHECKOUT_WINDOW_MS) {
                            pendingRedPacket = null
                        } else if (currentBubbles > redPacketBubbleCountBefore || (redPacketBubbleCountBefore == 0 && currentBubbles >= 1)) {
                            pendingRedPacket = null
                            sawRedPacketPrepareAt = 0L
                            lastLauncherRedPacketCount = currentBubbles
                            val parsed = ParsedPayment.Expense(
                                app = PaymentApp.Wechat,
                                cents = rp.cents,
                                merchant = "微信红包",
                                category = AutoBookkeeping.merchantCategoryLookup?.invoke("微信红包", Kind.Expense) ?: "人情往来",
                                time = Day.text(Day.now()),
                                hasExplicitTime = false,
                                channel = rp.channel,
                                note = rp.channel
                            )
                            presentIfFresh(parsed, app.label)
                            return
                        }
                    }
                    lastLauncherRedPacketCount = currentBubbles
                } else if (nowElapsed - sawRedPacketPrepareAt <= RED_PACKET_PREPARE_WINDOW_MS &&
                    lastActivityClass.contains("UIPageFragmentActivity")
                ) {
                    // 仅当确实是发红包确认弹窗时记录并返回；普通商户付款成功页继续走下方常规解析。
                    val checkout = PaymentParser.parseWechatRedPacketCheckout(merged, nowElapsed)
                    if (checkout != null) {
                        pendingRedPacket = checkout
                        AutoBookkeeping.recordDiagnostic(app.label, "检测到红包付款确认")
                        return
                    }
                }
            }

            if (collected.hasBlockedInput) {
                lastActiveFingerprint = null
                return
            }

            val parsed = PaymentParser.parse(
                rawText = merged,
                app = app,
                now = Day.now(),
                hasInputField = false,
                merchantCategoryLookup = AutoBookkeeping.merchantCategoryLookup
            ) ?: run {
                lastActiveFingerprint = null
                return
            }

            presentIfFresh(parsed, app.label)
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) runCatching { root.recycle() }
        }
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val idx = haystack.indexOf(needle, from)
            if (idx < 0) return count
            count++
            from = idx + needle.length
        }
    }

    private fun presentIfFresh(parsed: ParsedPayment, sourceLabel: String) {
        if (overlay?.isCriticalActive == true) return
        val fp = parsed.fingerprint
        if (fp == lastActiveFingerprint && overlay?.isShowing == true) return
        if (isCoolingDown(fp)) return
        // RefundDetail 需核对原付款+退款两笔，不被对端单笔退款通知拦截。
        if (parsed !is ParsedPayment.RefundDetail &&
            AutoBookkeeping.isRecentlyDetectedByOther(DetectionChannel.SCREEN, parsed.dedupKind, parsed.dedupCents)
        ) return
        AutoBookkeeping.markDetected(DetectionChannel.SCREEN, parsed.dedupKind, parsed.dedupCents)
        AutoBookkeeping.recordDiagnostic(sourceLabel, "屏幕已识别 ${Money.full(parsed.dedupCents)}")
        lastActiveFingerprint = fp
        overlay?.show(parsed, preview = false)
    }

    private class CollectedWindow(val tokens: List<String>, val hasBlockedInput: Boolean)

    private fun collectWindow(root: AccessibilityNodeInfo, blockUnfocusedEditable: Boolean): CollectedWindow {
        val tokens = mutableListOf<String>()
        var hasBlockedInput = false
        var visited = 0

        fun appendToken(value: String?) {
            val clean = value?.trim() ?: return
            if (clean.isEmpty() || clean.length > 160) return
            if (tokens.lastOrNull() != clean) tokens += clean
        }

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 34 || visited >= 520) return
            visited++
            if (!node.isVisibleToUser) return
            if (node.isPassword) return
            if (node.isEditable) {
                if (blockUnfocusedEditable || node.isFocused) hasBlockedInput = true
                return
            }
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                appendToken(text)
            } else {
                val desc = node.contentDescription?.toString()?.trim()
                if (!desc.isNullOrEmpty() && desc.length <= 120 && node.childCount <= 4) {
                    appendToken(desc)
                }
            }
            val count = node.childCount
            for (i in 0 until count) {
                val child = try { node.getChild(i) } catch (_: RuntimeException) { null }
                if (child != null) {
                    try {
                        walk(child, depth + 1)
                    } finally {
                        @Suppress("DEPRECATION")
                        if (Build.VERSION.SDK_INT < 33) runCatching { child.recycle() }
                    }
                }
            }
        }
        walk(root, 0)
        return CollectedWindow(tokens, hasBlockedInput)
    }

    private fun isKeyguardLocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun isCoolingDown(fingerprint: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        cooldowns.entries.removeAll { it.value <= now }
        return (cooldowns[fingerprint] ?: 0L) > now
    }

    private fun recordCooldown(fingerprint: String, durationMs: Long) {
        cooldowns[fingerprint] = SystemClock.elapsedRealtime() + durationMs
        while (cooldowns.size > 40) {
            val first = cooldowns.entries.firstOrNull() ?: break
            cooldowns.remove(first.key)
        }
    }
}
