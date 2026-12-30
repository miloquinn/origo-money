package xin.origo.money

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 纯视觉 AI 无障碍记账服务（Android 11+ takeScreenshot）：
 * 绝不抓取页面文字做正则解析；通过下拉磁贴、支付应用边缘快记浮标或支付结果页自动截屏，
 * 将压缩 JPEG 直传当前「识图模型」链（支持元知 AI 与自定义模型自动回退）。
 */
class AutoBookkeepingService : AccessibilityService() {
    companion object {
        private const val AUTO_SETTLE_DELAY_MS = 650L
        private const val FLOW_RETURN_SETTLE_DELAY_MS = 180L
        private const val FLOW_CANCEL_GRACE_MS = 400L
        private const val PAY_FLOW_TTL_MS = 30_000L
        private const val TILE_DISMISS_DELAY_MS = 420L
        private const val SCREENSHOT_HIDE_SETTLE_MS = 90L
        private const val AUTO_WINDOW_COOLDOWN_MS = 35_000L
        private val TRANSIENT_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.coloros.securepay",
            "com.oplus.biometrics",
            "com.oplus.securitykeyboard",
            "com.android.biometric"
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windowCooldowns = LinkedHashMap<String, Long>()
    private val fingerprintCooldowns = LinkedHashMap<String, Long>()

    private var overlay: AutoBookkeepingOverlay? = null
    private var captureJob: Job? = null
    private var tileCaptureTask: Runnable? = null
    private var screenshotSettleTask: Runnable? = null
    private var captureSeq: Long = 0L
    private var currentPkg: String = ""
    private var currentClass: String = ""
    private var lastTraceKey: String = ""
    private var lastPayFlowPkg: String = ""
    private var lastPayFlowClass: String = ""
    private var lastPayFlowAtMs: Long = 0L
    private var sawCashierInFlow: Boolean = false
    private var flowSeq: Long = 0L
    private var pendingFlowJpeg: ByteArray? = null
    private var pendingFlowSnapshotJob: Job? = null
    private var confirmedFlowTask: Runnable? = null
    private var flowCancelTask: Runnable? = null
    private var screenReceiverRegistered = false
    private var edgeTriggerView: View? = null
    private var edgeTriggerParams: WindowManager.LayoutParams? = null
    private var capturing = false

    private val autoCaptureTask = Runnable {
        val pkg = currentPkg
        val cls = currentClass
        val app = PaymentApp.fromPackage(pkg) ?: return@Runnable
        if (!AutoBookkeepingPrefs.isEnabled(this) || !AutoBookkeepingPrefs.isAutoCaptureEnabled(this)) return@Runnable
        if (!AutoBookkeepingPrefs.isAppEnabled(this, app)) return@Runnable
        val key = "$pkg|$cls"
        if (isWindowCoolingDown(key)) {
            AutoBookkeeping.recordDiagnostic(app.label, "冷却跳过 ${cls.substringAfterLast('.')}")
            return@Runnable
        }
        recordWindowCooldown(key, AUTO_WINDOW_COOLDOWN_MS)
        startVisionCapture(manual = false, sourceLabel = app.label)
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                cancelPendingWork()
                hideEdgeTrigger()
                overlay?.dismissImmediate()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AutoBookkeeping.activeService = this
        AutoBookkeeping.setServiceRunning(true)
        overlay = AutoBookkeepingOverlay(this) { fp, cooldownMs ->
            if (fp != null && cooldownMs > 0L) recordFingerprintCooldown(fp, cooldownMs)
            refreshTriggerVisibility()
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
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString().orEmpty()
        if (pkg in TRANSIENT_SYSTEM_PACKAGES) return

        if (isKeyguardLocked()) {
            cancelPendingWork()
            hideEdgeTrigger()
            overlay?.dismissImmediate()
            return
        }

        if (pkg != currentPkg) {
            main.removeCallbacks(autoCaptureTask)
            if (pkg != lastPayFlowPkg) clearPayFlow()
        }
        currentPkg = pkg
        if (cls.isNotBlank()) currentClass = cls

        val app = PaymentApp.fromPackage(pkg)
        if (app == null || pkg == packageName || !AutoBookkeepingPrefs.isEnabled(this) ||
            !AutoBookkeepingPrefs.isAppEnabled(this, app) || !AutoBookkeeping.hasSessionHint(this)
        ) {
            clearPayFlow()
            hideEdgeTrigger()
            return
        }

        refreshTriggerVisibility()

        if (!AutoBookkeepingPrefs.isAutoCaptureEnabled(this)) return

        val shortCls = cls.substringAfterLast('.').ifBlank { "未知窗口" }
        val now = SystemClock.elapsedRealtime()
        if (lastPayFlowAtMs > 0L && now - lastPayFlowAtMs > PAY_FLOW_TTL_MS) {
            clearPayFlow()
        }

        // 1. 已知支付结果/账单详情页：直接延迟截屏交视觉 AI。
        if (PaymentWindowHint.isPaymentResultWindow(app, cls)) {
            clearPayFlow()
            AutoBookkeeping.recordDiagnostic(app.label, "命中结果页 $shortCls")
            main.removeCallbacks(autoCaptureTask)
            main.postDelayed(autoCaptureTask, AUTO_SETTLE_DELAY_MS)
            return
        }

        // 2. 微信发红包/转账发起页：
        // 若此前已进入收银台，付款成功关闭收银台时会短暂闪回发起页约 18ms 再立即跳回聊天页；
        // 因此改用 400ms 取消宽限，400ms 内回到聊天页则继续确认已付，真取消留在发起页才丢弃预存图。
        if (PaymentWindowHint.isPaymentFlowWindow(app, cls)) {
            lastTraceKey = ""
            if (lastPayFlowAtMs > 0L && lastPayFlowPkg == pkg && sawCashierInFlow) {
                lastPayFlowAtMs = now
                flowCancelTask?.let { main.removeCallbacks(it) }
                val expectedSeq = flowSeq
                val cancelTask = Runnable {
                    flowCancelTask = null
                    if (expectedSeq != flowSeq) return@Runnable
                    clearPayFlow()
                    lastPayFlowPkg = pkg
                    lastPayFlowClass = shortCls
                    lastPayFlowAtMs = SystemClock.elapsedRealtime()
                    sawCashierInFlow = false
                    AutoBookkeeping.recordDiagnostic(app.label, "付款取消，已丢弃预存画面")
                }
                flowCancelTask = cancelTask
                main.postDelayed(cancelTask, FLOW_CANCEL_GRACE_MS)
                return
            }
            clearPayFlow()
            lastPayFlowPkg = pkg
            lastPayFlowClass = shortCls
            lastPayFlowAtMs = now
            sawCashierInFlow = false
            AutoBookkeeping.recordDiagnostic(app.label, "进入付款流程 $shortCls")
            return
        }

        // 2b. 微信 8.0+ Kinda 支付容器（UIPageFragmentActivity）：
        // 若已处在发红包/转账流程内（如 LuckyMoneyNewPrepareUI → k2 → UIPageFragmentActivity），即为拉起收银台/密码页；
        // 若单独打开（如扫码或钱包），仅登记流程起点并等待弹窗/密码框确认。
        if (PaymentWindowHint.isKindaContainerWindow(app, cls)) {
            lastTraceKey = ""
            flowCancelTask?.let { main.removeCallbacks(it) }
            flowCancelTask = null
            if (lastPayFlowAtMs > 0L && lastPayFlowPkg == pkg) {
                sawCashierInFlow = true
                lastPayFlowAtMs = now
                AutoBookkeeping.recordDiagnostic(app.label, "进入Kinda收银台 $shortCls")
            } else {
                clearPayFlow()
                lastPayFlowPkg = pkg
                lastPayFlowClass = shortCls
                lastPayFlowAtMs = now
                sawCashierInFlow = false
                AutoBookkeeping.recordDiagnostic(app.label, "进入Kinda容器 $shortCls")
            }
            return
        }

        // 3. 支付收银台或流程内的确认弹窗/密码框（仅判断布尔属性，绝不读输入文字）。
        if (PaymentWindowHint.isCashierWindow(app, cls)) {
            lastTraceKey = ""
            flowCancelTask?.let { main.removeCallbacks(it) }
            flowCancelTask = null
            lastPayFlowPkg = pkg
            if (lastPayFlowClass.isBlank()) lastPayFlowClass = shortCls
            lastPayFlowAtMs = now
            sawCashierInFlow = true
            AutoBookkeeping.recordDiagnostic(app.label, "进入收银台 $shortCls")
            return
        }

        // 3b. 微信发红包/转账点击「塞钱进红包」后的加载过渡弹窗（如 k2 / 混淆 Dialog），位于收银台弹出之前：
        // 此时金额清晰可见且尚无密码框，仅截取一帧压缩小图暂存内存，绝不上传、不落盘；
        // 只有后续收银台完成付款并跳回聊天页才提交给视觉 AI，取消则直接丢弃。
        if (lastPayFlowAtMs > 0L && lastPayFlowPkg == pkg && !sawCashierInFlow &&
            !PaymentWindowHint.isFlowReturnWindow(app, cls)
        ) {
            lastTraceKey = ""
            lastPayFlowAtMs = now
            if (hasPasswordFieldOnly()) {
                sawCashierInFlow = true
                AutoBookkeeping.recordDiagnostic(app.label, "检测到密码框 $shortCls")
            } else {
                AutoBookkeeping.recordDiagnostic(app.label, "过渡窗口 $shortCls，预存金额画面")
                captureFlowSnapshotInMemory(app.label)
                if (PaymentWindowHint.isLikelyDialogWindow(shortCls)) {
                    sawCashierInFlow = true
                }
            }
            return
        }

        // 4. 从已进入收银台/密码框的发红包或转账流程返回聊天页：
        // 优先直接用预存在内存中的发红包/转账金额画面交 AI 识别（绝不截私聊内容，且金额完整）；
        // 仅非发红包流程且无预存图时才回退截取当前页。
        if (lastPayFlowAtMs > 0L && lastPayFlowPkg == pkg && sawCashierInFlow &&
            PaymentWindowHint.isFlowReturnWindow(app, cls)
        ) {
            lastTraceKey = ""
            flowCancelTask?.let { main.removeCallbacks(it) }
            flowCancelTask = null
            if (confirmedFlowTask != null) return
            val from = lastPayFlowClass.ifBlank { "付款流程" }
            val expectedFlowSeq = flowSeq
            val sourceLabel = app.label
            AutoBookkeeping.recordDiagnostic(sourceLabel, "从 $from 返回 $shortCls，确认已付")
            val task = Runnable {
                confirmedFlowTask = null
                if (!serviceScope.isActive || isKeyguardLocked() || expectedFlowSeq != flowSeq) return@Runnable
                if (!AutoBookkeepingPrefs.isEnabled(this) || !AutoBookkeepingPrefs.isAutoCaptureEnabled(this)) {
                    clearPayFlow()
                    return@Runnable
                }
                val preJob = pendingFlowSnapshotJob
                val readyJpeg = pendingFlowJpeg
                val epoch = AutoBookkeeping.sessionEpoch
                if (readyJpeg != null || preJob != null) {
                    serviceScope.launch {
                        preJob?.join()
                        if (expectedFlowSeq != flowSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch
                        val jpeg = pendingFlowJpeg
                        clearPayFlow()
                        if (jpeg != null) {
                            val key = "$pkg|flow|$from"
                            if (isWindowCoolingDown(key)) {
                                AutoBookkeeping.recordDiagnostic(sourceLabel, "冷却跳过 $from")
                                return@launch
                            }
                            recordWindowCooldown(key, AUTO_WINDOW_COOLDOWN_MS)
                            startVisionCaptureWithPreloadedJpeg(jpeg, sourceLabel, from, epoch)
                        } else if (!PaymentWindowHint.isLuckyMoneyFlowClass(from)) {
                            startVisionCapture(manual = false, sourceLabel = sourceLabel)
                        } else {
                            AutoBookkeeping.recordDiagnostic(sourceLabel, "未预存到红包金额画面，已跳过")
                        }
                    }
                } else {
                    clearPayFlow()
                    if (PaymentWindowHint.isLuckyMoneyFlowClass(from)) {
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "未预存到红包金额画面，已跳过")
                    } else {
                        startVisionCapture(manual = false, sourceLabel = sourceLabel)
                    }
                }
            }
            confirmedFlowTask = task
            main.postDelayed(task, FLOW_RETURN_SETTLE_DELAY_MS)
            return
        }

        // 记录已勾选支付应用的纯窗口类名切换（不含任何文本/聊天/金额），便于现场核对真实页面序列。
        val traceKey = "$pkg|$shortCls"
        if (traceKey != lastTraceKey) {
            lastTraceKey = traceKey
            AutoBookkeeping.recordDiagnostic(app.label, "窗口 $shortCls")
        }
    }

    private fun clearPayFlow() {
        flowSeq++
        flowCancelTask?.let { main.removeCallbacks(it) }
        flowCancelTask = null
        confirmedFlowTask?.let { main.removeCallbacks(it) }
        confirmedFlowTask = null
        pendingFlowSnapshotJob?.cancel()
        pendingFlowSnapshotJob = null
        pendingFlowJpeg = null
        lastPayFlowPkg = ""
        lastPayFlowClass = ""
        lastPayFlowAtMs = 0L
        sawCashierInFlow = false
        lastTraceKey = ""
    }

    /** 仅在发红包/转账点击提交的过渡期截取一帧小图暂存内存，不弹窗、不上传、不落盘；严禁截取含密码框画面。 */
    private fun captureFlowSnapshotInMemory(sourceLabel: String) {
        if (Build.VERSION.SDK_INT < 30 || isKeyguardLocked() || capturing) return
        if (hasPasswordFieldOnly()) {
            AutoBookkeeping.recordDiagnostic(sourceLabel, "检测到密码框，跳过预存")
            return
        }
        val expectedFlowSeq = flowSeq
        hideEdgeTrigger()
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    } finally {
                        buffer.close()
                    }
                    if (bitmap == null) return
                    if (expectedFlowSeq != flowSeq || !serviceScope.isActive || isKeyguardLocked()) {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        return
                    }
                    pendingFlowSnapshotJob?.cancel()
                    pendingFlowSnapshotJob = serviceScope.launch {
                        val jpeg = withContext(Dispatchers.Default) {
                            try {
                                VisionImageCoder.prepareJPEG(bitmap)
                            } finally {
                                if (!bitmap.isRecycled) bitmap.recycle()
                            }
                        }
                        if (expectedFlowSeq == flowSeq && jpeg != null) {
                            pendingFlowJpeg = jpeg
                            AutoBookkeeping.recordDiagnostic(sourceLabel, "已预存金额画面(${jpeg.size / 1024}KB)")
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (expectedFlowSeq == flowSeq) {
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "预存画面受限($errorCode)")
                    }
                }
            }
        )
    }

    private fun startVisionCaptureWithPreloadedJpeg(
        jpeg: ByteArray,
        sourceLabel: String,
        flowClass: String,
        epoch: Long
    ) {
        if (capturing || isKeyguardLocked() || overlay?.isCriticalActive == true) return
        capturing = true
        val seq = ++captureSeq
        hideEdgeTrigger()
        overlay?.dismissImmediate()
        overlay?.showScanning("视觉 AI") {
            if (seq == captureSeq) {
                captureSeq++
                captureJob?.cancel()
                captureJob = null
                capturing = false
                refreshTriggerVisibility()
            }
        }
        captureJob?.cancel()
        captureJob = serviceScope.launch {
            try {
                if (seq != captureSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch
                val ctx = withContext(Dispatchers.IO) { AutoBookkeeping.backgroundAiContext(this@AutoBookkeepingService, epoch) }
                if (seq != captureSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch
                if (ctx == null) {
                    overlay?.dismissImmediate()
                    return@launch
                }
                val defaultMerchant = when {
                    PaymentWindowHint.isLuckyMoneyFlowClass(flowClass) -> "微信红包"
                    PaymentWindowHint.isRemittanceFlowClass(flowClass) -> "微信转账"
                    else -> ""
                }
                val rawResult = AIEngine.recognizeScreenshot(
                    settings = ctx.settings,
                    jpeg = jpeg,
                    companyBook = false,
                    api = ctx.api,
                    origoUser = ctx.origoUser,
                    defaultMerchant = defaultMerchant,
                    onAttempt = { name -> main.post { if (seq == captureSeq) overlay?.updateScanningModel(name) } }
                )
                if (seq != captureSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch
                val result = VisionFlowPromoter.promoteIfConfirmed(rawResult, flowClass)
                if (result.status == VisionStatus.INVALID || result.drafts.isEmpty()) {
                    AutoBookkeeping.recordDiagnostic(sourceLabel, "预存图AI判定无需记账(${result.status.wire})")
                    overlay?.dismissImmediate()
                    return@launch
                }
                val fp = resultFingerprint(result)
                if (fp != null && isFingerprintCoolingDown(fp)) {
                    overlay?.dismissImmediate()
                    return@launch
                }
                result.drafts.firstOrNull()?.let { d ->
                    val cents = Money.parse(d.amount)
                    if (cents != null) {
                        val kind = if (d.kind == "receivable") Kind.Transfer else Kind.of(d.kind)
                        AutoBookkeeping.markDetected(DetectionChannel.SCREEN, kind, cents)
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "${result.usedModel} 识别 ${Money.full(cents)}")
                    }
                }
                overlay?.showResult(
                    result = result,
                    autoRecord = ctx.settings.autoRecordQuickCapture,
                    preview = false,
                    manual = false,
                    fingerprint = fp
                )
            } catch (_: CancellationException) {
                if (seq == captureSeq) overlay?.dismissImmediate()
            } catch (e: Exception) {
                if (seq != captureSeq) return@launch
                val msg = (e as? ApiError)?.message ?: e.message ?: "视觉识图失败"
                AutoBookkeeping.recordDiagnostic(sourceLabel, msg)
                overlay?.dismissImmediate()
            } finally {
                if (seq == captureSeq) {
                    capturing = false
                    captureJob = null
                    refreshTriggerVisibility()
                }
            }
        }
    }

    override fun onInterrupt() {
        cancelPendingWork()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun cancelPendingWork() {
        captureSeq++
        main.removeCallbacks(autoCaptureTask)
        clearPayFlow()
        tileCaptureTask?.let { main.removeCallbacks(it) }
        tileCaptureTask = null
        screenshotSettleTask?.let { main.removeCallbacks(it) }
        screenshotSettleTask = null
        captureJob?.cancel()
        captureJob = null
        capturing = false
    }

    private fun teardown() {
        cancelPendingWork()
        hideEdgeTrigger()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenReceiverRegistered = false
        }
        overlay?.destroy()
        overlay = null
        serviceScope.cancel()
        if (AutoBookkeeping.activeService === this) {
            AutoBookkeeping.activeService = null
            AutoBookkeeping.setServiceRunning(false)
        }
    }

    fun dismissImmediate() {
        main.post {
            cancelPendingWork()
            hideEdgeTrigger()
            overlay?.dismissImmediate()
        }
    }

    fun resetSessionState() {
        main.post {
            cancelPendingWork()
            clearPayFlow()
            lastTraceKey = ""
            windowCooldowns.clear()
            fingerprintCooldowns.clear()
            AutoBookkeeping.clearDiagnostics()
            hideEdgeTrigger()
            overlay?.dismissImmediate()
        }
    }

    fun showPreview(origoUser: Boolean = false) {
        main.post {
            overlay?.showResult(AutoBookkeeping.demoVisionResult(origoUser), autoRecord = false, preview = true, manual = true)
        }
    }

    /** 下拉快捷磁贴点击：先收起控制中心，再执行无障碍纯视觉截屏识图。 */
    fun triggerFromQuickTile() {
        main.post {
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) }
            } else if (Build.VERSION.SDK_INT == 30) {
                runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
            }
            tileCaptureTask?.let { main.removeCallbacks(it) }
            val task = Runnable {
                tileCaptureTask = null
                if (!serviceScope.isActive || isKeyguardLocked()) return@Runnable
                startVisionCapture(manual = true, sourceLabel = "快捷识图")
            }
            tileCaptureTask = task
            main.postDelayed(task, TILE_DISMISS_DELAY_MS)
        }
    }

    fun presentExternalVision(
        result: VisionCaptureResult,
        autoRecord: Boolean,
        epoch: Long,
        onOutcome: (ExternalOverlayOutcome) -> Unit
    ) {
        main.post {
            if (!serviceScope.isActive || isKeyguardLocked() || !AutoBookkeepingPrefs.isEnabled(this)) {
                onOutcome(ExternalOverlayOutcome.UNAVAILABLE)
                return@post
            }
            if (epoch != AutoBookkeeping.sessionEpoch || !AutoBookkeeping.hasSessionHint(this)) {
                onOutcome(ExternalOverlayOutcome.UNAVAILABLE)
                return@post
            }
            if (overlay?.isCriticalActive == true || capturing) {
                onOutcome(ExternalOverlayOutcome.UNAVAILABLE)
                return@post
            }
            val fp = resultFingerprint(result)
            if (fp != null && isFingerprintCoolingDown(fp)) {
                onOutcome(ExternalOverlayOutcome.COOLDOWN_SKIPPED)
                return@post
            }
            hideEdgeTrigger()
            overlay?.showResult(result, autoRecord = autoRecord, preview = false, manual = false, fingerprint = fp)
            onOutcome(ExternalOverlayOutcome.SHOWN)
        }
    }

    fun refreshTriggerVisibility() {
        main.post {
            val app = PaymentApp.fromPackage(currentPkg)
            val shouldShow = !isKeyguardLocked() &&
                !capturing &&
                overlay?.isShowing != true &&
                AutoBookkeepingPrefs.isEnabled(this) &&
                AutoBookkeepingPrefs.isFloatingTriggerEnabled(this) &&
                AutoBookkeeping.hasSessionHint(this) &&
                app != null &&
                AutoBookkeepingPrefs.isAppEnabled(this, app)
            if (shouldShow) showEdgeTrigger() else hideEdgeTrigger()
        }
    }

    private fun startVisionCapture(manual: Boolean, sourceLabel: String) {
        if (capturing) return
        if (isKeyguardLocked()) {
            if (manual) AutoBookkeeping.recordDiagnostic(sourceLabel, "锁屏状态下不截屏")
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            if (manual) overlay?.showFailure("当前系统低于 Android 11，请改用「分享截图 → 记元」", needsLogin = false)
            return
        }
        if (hasSensitiveFieldOnScreen()) {
            AutoBookkeeping.recordDiagnostic(sourceLabel, "检测到密码或输入状态，已跳过截屏")
            if (manual) overlay?.showFailure("当前处于输入或密码界面，已保护隐私未截屏", needsLogin = false)
            return
        }
        if (overlay?.isCriticalActive == true) return

        capturing = true
        val seq = ++captureSeq
        val epoch = AutoBookkeeping.sessionEpoch
        hideEdgeTrigger()
        overlay?.dismissImmediate()

        // 等待浮标隐藏生效后再截屏，确保画面干净无遮挡。
        screenshotSettleTask?.let { main.removeCallbacks(it) }
        val settle = Runnable {
            screenshotSettleTask = null
            if (seq != captureSeq || !serviceScope.isActive || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) {
                if (seq == captureSeq) {
                    capturing = false
                    refreshTriggerVisibility()
                }
                return@Runnable
            }
            if (hasSensitiveFieldOnScreen()) {
                capturing = false
                AutoBookkeeping.recordDiagnostic(sourceLabel, "截屏前复检到输入/密码框，已跳过")
                if (manual) overlay?.showFailure("当前处于输入或密码界面，已保护隐私未截屏", needsLogin = false)
                refreshTriggerVisibility()
                return@Runnable
            }
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val bitmap = try {
                            Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        } finally {
                            buffer.close()
                        }
                        if (seq != captureSeq || !serviceScope.isActive || !capturing ||
                            epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()
                        ) {
                            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                            if (seq == captureSeq) {
                                capturing = false
                                refreshTriggerVisibility()
                            }
                            return
                        }
                        if (bitmap == null) {
                            capturing = false
                            if (manual) overlay?.showFailure("未能获取屏幕画面，请重试", needsLogin = false)
                            refreshTriggerVisibility()
                            return
                        }
                        runVisionPipeline(bitmap, manual, sourceLabel, epoch, seq)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (seq != captureSeq) return
                        capturing = false
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "系统截屏受限（$errorCode）")
                        if (manual && serviceScope.isActive && !isKeyguardLocked()) {
                            overlay?.showFailure("当前页面禁止截屏（安全保护），可改用对话记账", needsLogin = false)
                        }
                        refreshTriggerVisibility()
                    }
                }
            )
        }
        screenshotSettleTask = settle
        main.postDelayed(settle, SCREENSHOT_HIDE_SETTLE_MS)
    }

    private fun runVisionPipeline(bitmap: Bitmap, manual: Boolean, sourceLabel: String, epoch: Long, seq: Long) {
        if (!serviceScope.isActive || seq != captureSeq) {
            if (!bitmap.isRecycled) bitmap.recycle()
            if (seq == captureSeq) capturing = false
            return
        }
        overlay?.showScanning("视觉 AI") {
            if (seq == captureSeq) {
                captureSeq++
                captureJob?.cancel()
                captureJob = null
                capturing = false
                refreshTriggerVisibility()
            }
        }
        captureJob?.cancel()
        captureJob = serviceScope.launch {
            try {
                val jpeg = withContext(Dispatchers.Default) {
                    try {
                        VisionImageCoder.prepareJPEG(bitmap)
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                } ?: throw ApiError(null, "截屏压缩失败，请重试")

                if (seq != captureSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch
                val ctx = withContext(Dispatchers.IO) { AutoBookkeeping.backgroundAiContext(this@AutoBookkeepingService, epoch) }
                if (seq != captureSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch
                if (ctx == null) {
                    if (manual) overlay?.showFailure("请先登录记元", needsLogin = true) else overlay?.dismissImmediate()
                    return@launch
                }

                val result = AIEngine.recognizeScreenshot(
                    settings = ctx.settings,
                    jpeg = jpeg,
                    companyBook = false,
                    api = ctx.api,
                    origoUser = ctx.origoUser,
                    onAttempt = { name -> main.post { if (seq == captureSeq) overlay?.updateScanningModel(name) } }
                )
                if (seq != captureSeq || epoch != AutoBookkeeping.sessionEpoch || isKeyguardLocked()) return@launch

                // 自动捕获模式下，若画面非交易或无草稿则静默收起，绝不打扰用户。
                if (!manual && (result.status == VisionStatus.INVALID || result.drafts.isEmpty())) {
                    AutoBookkeeping.recordDiagnostic(sourceLabel, "AI 判定无需记账（${result.status.wire}）")
                    overlay?.dismissImmediate()
                    return@launch
                }

                val fp = resultFingerprint(result)
                if (!manual && fp != null && isFingerprintCoolingDown(fp)) {
                    overlay?.dismissImmediate()
                    return@launch
                }
                result.drafts.firstOrNull()?.let { d ->
                    val cents = Money.parse(d.amount)
                    if (cents != null) {
                        val kind = if (d.kind == "receivable") Kind.Transfer else Kind.of(d.kind)
                        AutoBookkeeping.markDetected(DetectionChannel.SCREEN, kind, cents)
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "${result.usedModel} 识别 ${Money.full(cents)}")
                    }
                }
                overlay?.showResult(
                    result = result,
                    autoRecord = ctx.settings.autoRecordQuickCapture,
                    preview = false,
                    manual = manual,
                    fingerprint = fp
                )
            } catch (_: CancellationException) {
                if (seq == captureSeq) overlay?.dismissImmediate()
            } catch (e: Exception) {
                if (seq != captureSeq) return@launch
                val msg = (e as? ApiError)?.message ?: e.message ?: "视觉识图失败"
                AutoBookkeeping.recordDiagnostic(sourceLabel, msg)
                if (manual && !isKeyguardLocked()) {
                    val needsLogin = (e as? ApiError)?.status == 401
                    overlay?.showFailure(msg, needsLogin = needsLogin)
                } else {
                    overlay?.dismissImmediate()
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
                if (seq == captureSeq) {
                    capturing = false
                    captureJob = null
                    refreshTriggerVisibility()
                }
            }
        }
    }

    private fun resultFingerprint(result: VisionCaptureResult): String? {
        val d = result.drafts.firstOrNull() ?: return null
        return listOf(result.status.wire, d.kind, d.amount, d.merchant, d.date.take(16)).joinToString("|")
    }

    /** 仅检查密码框布尔标记以判断支付弹窗，绝不读取任何文本内容。 */
    private fun hasPasswordFieldOnly(): Boolean {
        val root = try { rootInActiveWindow } catch (_: RuntimeException) { null } ?: return false
        try {
            var visited = 0
            fun walk(node: AccessibilityNodeInfo?, depth: Int): Boolean {
                if (node == null || depth > 24 || visited >= 400) return false
                visited++
                if (!node.isVisibleToUser) return false
                if (node.isPassword) return true
                val count = node.childCount
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: RuntimeException) { null }
                    if (child != null) {
                        try {
                            if (walk(child, depth + 1)) return true
                        } finally {
                            @Suppress("DEPRECATION")
                            if (Build.VERSION.SDK_INT < 33) runCatching { child.recycle() }
                        }
                    }
                }
                return false
            }
            return walk(root, 0)
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) runCatching { root.recycle() }
        }
    }

    /** 仅检查密码框或聚焦输入框以保护隐私，绝不读取任何文字内容。 */
    private fun hasSensitiveFieldOnScreen(): Boolean {
        val root = try { rootInActiveWindow } catch (_: RuntimeException) { null } ?: return false
        try {
            val focused = try { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (_: RuntimeException) { null }
            if (focused != null) {
                try {
                    if (focused.isVisibleToUser && (focused.isPassword || focused.isEditable)) return true
                } finally {
                    @Suppress("DEPRECATION")
                    if (Build.VERSION.SDK_INT < 33) runCatching { focused.recycle() }
                }
            }
            var visited = 0
            fun walk(node: AccessibilityNodeInfo?, depth: Int): Boolean {
                if (node == null || depth > 28 || visited >= 600) return false
                visited++
                if (!node.isVisibleToUser) return false
                if (node.isPassword) return true
                if (node.isEditable && node.isFocused) return true
                val count = node.childCount
                for (i in 0 until count) {
                    val child = try { node.getChild(i) } catch (_: RuntimeException) { null }
                    if (child != null) {
                        try {
                            if (walk(child, depth + 1)) return true
                        } finally {
                            @Suppress("DEPRECATION")
                            if (Build.VERSION.SDK_INT < 33) runCatching { child.recycle() }
                        }
                    }
                }
                return false
            }
            return walk(root, 0)
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) runCatching { root.recycle() }
        }
    }

    // MARK: 支付应用侧边轻浮标（零额外权限 TYPE_ACCESSIBILITY_OVERLAY，可上下拖动，点一下截屏识图）

    @SuppressLint("ClickableViewAccessibility")
    private fun showEdgeTrigger() {
        if (edgeTriggerView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val size = dp(44)
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_coin)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            contentDescription = "点按 AI 识图记账"
            alpha = 0.88f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xE6B85733.toInt())
                setStroke(dp(1), 0x44FFFFFF)
            }
            elevation = dp(4).toFloat()
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = dp(8)
            y = dp(90)
        }
        var downRawY = 0f
        var startY = 0
        var moved = false
        val slop = dp(8)
        icon.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = ev.rawY
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (ev.rawY - downRawY).toInt()
                    if (kotlin.math.abs(dy) > slop) moved = true
                    if (moved) {
                        params.y = startY + dy
                        runCatching { wm.updateViewLayout(icon, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val appLabel = PaymentApp.fromPackage(currentPkg)?.label ?: "快捷识图"
                        startVisionCapture(manual = true, sourceLabel = appLabel)
                    }
                    true
                }
                else -> false
            }
        }
        if (runCatching { wm.addView(icon, params) }.isSuccess) {
            edgeTriggerView = icon
            edgeTriggerParams = params
        }
    }

    private fun hideEdgeTrigger() {
        val v = edgeTriggerView ?: return
        edgeTriggerView = null
        edgeTriggerParams = null
        val wm = getSystemService(WindowManager::class.java) ?: return
        runCatching { wm.removeViewImmediate(v) }
    }

    private fun isKeyguardLocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun isWindowCoolingDown(key: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        windowCooldowns.entries.removeAll { it.value <= now }
        return (windowCooldowns[key] ?: 0L) > now
    }

    private fun recordWindowCooldown(key: String, durationMs: Long) {
        windowCooldowns[key] = SystemClock.elapsedRealtime() + durationMs
        while (windowCooldowns.size > 24) {
            val first = windowCooldowns.entries.firstOrNull() ?: break
            windowCooldowns.remove(first.key)
        }
    }

    private fun isFingerprintCoolingDown(fp: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        fingerprintCooldowns.entries.removeAll { it.value <= now }
        return (fingerprintCooldowns[fp] ?: 0L) > now
    }

    private fun recordFingerprintCooldown(fp: String, durationMs: Long) {
        fingerprintCooldowns[fp] = SystemClock.elapsedRealtime() + durationMs
        while (fingerprintCooldowns.size > 40) {
            val first = fingerprintCooldowns.entries.firstOrNull() ?: break
            fingerprintCooldowns.remove(first.key)
        }
    }
}
