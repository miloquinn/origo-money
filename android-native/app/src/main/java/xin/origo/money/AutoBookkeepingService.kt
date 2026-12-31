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
import android.os.PowerManager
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 纯视觉 AI 无障碍记账服务（Android 11+ takeScreenshot）：
 * 绝不抓取页面文字做正则解析；通过下拉磁贴、支付应用边缘快记浮标或支付结果页自动截屏，
 * 将压缩 JPEG 直传当前「识图模型」链（支持元知 AI 与自定义模型自动回退）。
 *
 * 截到画面或收到付款通知后排进队列，逐笔识别、入账。锁屏只会收起显示，不打断队列。
 */
class AutoBookkeepingService : AccessibilityService() {
    companion object {
        private const val AUTO_SETTLE_DELAY_MS = 650L
        private const val FLOW_RETURN_SETTLE_DELAY_MS = 180L
        private const val FLOW_CANCEL_GRACE_MS = 400L
        private const val TILE_DISMISS_DELAY_MS = 420L
        private const val SCREENSHOT_HIDE_SETTLE_MS = 90L
        /** 撤下系统通知是异步的，胶囊还有收起动画，比撤自己的窗口慢。 */
        private const val ISLAND_HIDE_SETTLE_MS = 450L
        private const val AUTO_WINDOW_COOLDOWN_MS = 35_000L
        /** 结果页还没截到就锁屏时，这段时间内解锁会补截。 */
        private const val MISSED_SHOT_TTL_MS = 120_000L
        private const val MISSED_SHOT_DELAY_MS = 900L
        private const val MAX_QUEUE = 12
        /** 单笔处理的唤醒上限，识别和入账都算在内。 */
        private const val WAKE_MS = 180_000L
        private const val SAVED_FINGERPRINT_MS = 300_000L
        private const val AI_RETRY_DELAY_MS = 4_000L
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
    private val queue = ArrayDeque<PayItem>()
    private val sightings = PaySightings()
    private var worker: Job? = null
    private var current: Job? = null
    private var skipCurrent: CompletableDeferred<Unit>? = null
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "origo-money:bookkeeping")
            .apply { setReferenceCounted(false) }
    }
    private var tileCaptureTask: Runnable? = null
    private var screenshotSettleTask: Runnable? = null
    private var currentPkg: String = ""
    private var currentClass: String = ""
    private var lastTraceKey: String = ""
    private val payFlow = PayFlow()
    private var flowSeq: Long = 0L
    private var snapshotSeq: Long = 0L
    /** 序号不大于它的截图已作废，回调晚到也不能再用。 */
    private var droppedSnapshotSeq: Long = 0L
    private var flowJpeg: Deferred<ByteArray?>? = null
    /** 已向系统要了画面、还没拿到。付款确认时仍可认领。 */
    private class FlowShot { val jpeg = CompletableDeferred<ByteArray?>(); var claimed = false }
    private var flowShot: FlowShot? = null
    private var confirmedFlowTask: Runnable? = null
    private var flowCancelTask: Runnable? = null
    private var screenReceiverRegistered = false
    private var edgeTriggerView: View? = null
    private var edgeTriggerParams: WindowManager.LayoutParams? = null
    /** 正在截屏的一小段时间，不含识别。 */
    private var capturing = false
    private var captureSeq = 0L
    /** 屏幕关了或锁着。 */
    private var away = false
    /** 上次自动截屏后又见过付款窗口，说明接下来的结果页是新的一笔。 */
    private var paidSinceShot = false
    /** 结果页出现到截图完成之间的窗口。 */
    private var expectedShot: String? = null
    private var missedShot: String? = null
    private var missedShotAt = 0L
    private val releasePaying = Runnable { overlay?.resume(OverlayHold.Paying) }

    private val autoCaptureTask = Runnable {
        val pkg = currentPkg
        val cls = currentClass
        val app = PaymentApp.fromPackage(pkg) ?: return@Runnable
        if (!AutoBookkeepingPrefs.isEnabled(this) || !AutoBookkeepingPrefs.isAutoCaptureEnabled(this)) return@Runnable
        if (!AutoBookkeepingPrefs.isAppEnabled(this, app)) return@Runnable
        val key = "$pkg|$cls"
        if (isWindowCoolingDown(key) && !paidSinceShot) {
            expectedShot = null
            AutoBookkeeping.recordDiagnostic(app.label, "冷却跳过 ${cls.substringAfterLast('.')}")
            return@Runnable
        }
        recordWindowCooldown(key, AUTO_WINDOW_COOLDOWN_MS)
        startVisionCapture(manual = false, sourceLabel = app.label)
    }

    /** 解锁后还停在那个结果页才补截，已经离开就算了。 */
    private val missedShotTask = Runnable {
        val key = missedShot ?: return@Runnable
        missedShot = null
        if (isAway() || SystemClock.elapsedRealtime() - missedShotAt > MISSED_SHOT_TTL_MS || key != "$currentPkg|$currentClass") return@Runnable
        val front = try { rootInActiveWindow?.packageName?.toString() } catch (_: RuntimeException) { null }
        if (front != currentPkg) return@Runnable
        expectedShot = key
        autoCaptureTask.run()
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) leave() else comeBack()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AutoBookkeeping.activeService = this
        AutoBookkeeping.setServiceRunning(true)
        AutoBookkeepingPrefs.watchAccessibility(this, true)
        LiveIsland.cancel(this) // 上次进程被杀时可能留下的
        overlay = AutoBookkeepingOverlay(this) { fp, cooldownMs ->
            if (fp != null && cooldownMs > 0L) recordFingerprintCooldown(fp, cooldownMs)
            refreshTriggerVisibility()
        }
        if (isKeyguardLocked()) leave()
        if (!screenReceiverRegistered) {
            runCatching {
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(screenReceiver, filter)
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
        // 自己的浮标和卡片也会上报窗口变化，不代表离开了支付应用，不能因此清掉付款流程。
        if (pkg == packageName && !cls.endsWith("Activity")) return

        if (isKeyguardLocked()) {
            leave()
            return
        }
        comeBack() // 个别系统解锁时不发广播，靠窗口变化兜底

        if (pkg != currentPkg) {
            main.removeCallbacks(autoCaptureTask)
            expectedShot = null
            if (pkg != payFlow.pkg) clearPayFlow()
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
        if (payFlow.expired(now)) clearPayFlow()

        // 1. 已知支付结果/账单详情页：直接延迟截屏交视觉 AI。
        if (PaymentWindowHint.isPaymentResultWindow(app, cls)) {
            clearPayFlow()
            AutoBookkeeping.recordDiagnostic(app.label, "命中结果页 $shortCls")
            expectedShot = "$pkg|$cls"
            main.removeCallbacks(autoCaptureTask)
            main.postDelayed(autoCaptureTask, AUTO_SETTLE_DELAY_MS)
            return
        }

        // 2. 发红包、转账等没有结果页的付款流程，按窗口顺序判断，见 PayFlow。
        val window = PaymentWindowHint.payWindow(app, cls)
        if (window == PayWindow.Prepare || window == PayWindow.Cashier || PaymentWindowHint.isPayingWindow(cls)) paidSinceShot = true
        val step = payFlow.on(window, pkg, shortCls, now, ::dropFlowSnapshot, ::hasPasswordFieldOnly)
        if (step != PayStep.None) lastTraceKey = ""
        // 取消计时只由「闪回填写页」启动，之后任何流程内的窗口变化都使它失效。
        if (step != PayStep.None && step != PayStep.MaybeCancelled) stopFlowCancel()
        when (step) {
            PayStep.None -> Unit
            PayStep.Started -> {
                if (window == PayWindow.Prepare && app == PaymentApp.Wechat) holdForPaying() // 填写页停留时就收起，不挡付款，也不会被截进画面
                val what = if (window == PayWindow.Kinda) "进入Kinda容器" else "进入付款流程"
                AutoBookkeeping.recordDiagnostic(app.label, "$what $shortCls")
                return
            }
            PayStep.Resumed -> {
                AutoBookkeeping.recordDiagnostic(app.label, "填写页再次出现，保留画面")
                return
            }
            PayStep.Capture -> {
                // 只截一帧压缩小图暂存内存，不上传、不落盘；付款完成才提交识别，取消则丢弃。
                AutoBookkeeping.recordDiagnostic(app.label, "过渡窗口 $shortCls，预存金额画面")
                captureFlowSnapshotInMemory(app.label)
                return
            }
            PayStep.CashierOpened -> {
                AutoBookkeeping.recordDiagnostic(app.label, "进入收银台 $shortCls")
                return
            }
            PayStep.MaybeCancelled -> {
                stopFlowCancel()
                val expectedSeq = flowSeq
                val cancelTask = Runnable {
                    flowCancelTask = null
                    if (expectedSeq != flowSeq) return@Runnable
                    clearPayFlow()
                    payFlow.restart(pkg, shortCls, SystemClock.elapsedRealtime())
                    holdForPaying()
                    AutoBookkeeping.recordDiagnostic(app.label, "付款取消，已丢弃预存画面")
                }
                flowCancelTask = cancelTask
                main.postDelayed(cancelTask, FLOW_CANCEL_GRACE_MS)
                return
            }
            PayStep.Abandoned -> {
                clearPayFlow()
                AutoBookkeeping.recordDiagnostic(app.label, "未付款，已返回 $shortCls")
                return
            }
            PayStep.Paid -> Unit
        }

        // 3. 走完收银台回到聊天页：用预存的金额画面识别，不截聊天内容；
        // 只有非红包流程且没有预存画面时，才回退截取当前页。
        if (step == PayStep.Paid) {
            if (confirmedFlowTask != null) return
            val from = payFlow.cls.ifBlank { "付款流程" }
            val sourceLabel = app.label
            paidSinceShot = false
            AutoBookkeeping.recordDiagnostic(sourceLabel, "从 $from 返回 $shortCls，确认已付")
            val jpeg = flowJpeg ?: flowShot?.run { claimed = true; this.jpeg }
            if (jpeg != null) {
                // 画面已经在手，立刻入队，之后锁屏也不影响。每次走完收银台都是新的一笔。
                flowJpeg = null
                clearPayFlow()
                enqueue(PayItem(sourceLabel, AutoBookkeeping.sessionEpoch, repeatable = true, flowClass = from, app = app, jpeg = jpeg))
                return
            }
            if (PaymentWindowHint.isLuckyMoneyFlowClass(from)) {
                clearPayFlow()
                AutoBookkeeping.recordDiagnostic(sourceLabel, "未预存到红包金额画面")
                fail("没有拿到付款金额", manual = false, label = sourceLabel)
                return
            }
            val expectedFlowSeq = flowSeq
            val task = Runnable {
                confirmedFlowTask = null
                if (!serviceScope.isActive || isAway() || expectedFlowSeq != flowSeq) return@Runnable
                clearPayFlow()
                if (AutoBookkeepingPrefs.isEnabled(this) && AutoBookkeepingPrefs.isAutoCaptureEnabled(this)) {
                    startVisionCapture(manual = false, sourceLabel = sourceLabel)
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
        stopFlowCancel()
        confirmedFlowTask?.let { main.removeCallbacks(it) }
        confirmedFlowTask = null
        dropFlowSnapshot()
        payFlow.reset()
        lastTraceKey = ""
        main.removeCallbacks(releasePaying)
        overlay?.resume(OverlayHold.Paying)
    }

    /** 付款途中先不显示结果和卡片，付完或离开后接着显示。 */
    private fun holdForPaying() {
        overlay?.suspend(OverlayHold.Paying)
        main.removeCallbacks(releasePaying)
        main.postDelayed(releasePaying, PayFlow.TTL_MS)
    }

    private fun stopFlowCancel() {
        flowCancelTask?.let { main.removeCallbacks(it) }
        flowCancelTask = null
    }

    private fun dropFlowSnapshot() {
        droppedSnapshotSeq = snapshotSeq
        flowJpeg?.cancel()
        flowJpeg = null
        flowShot = null
    }

    /** 仅在发红包/转账点击提交的过渡期截取一帧小图暂存内存，不弹窗、不上传、不落盘；严禁截取含密码框画面。 */
    private fun captureFlowSnapshotInMemory(sourceLabel: String) {
        if (Build.VERSION.SDK_INT < 30 || isAway() || capturing) return
        if (hasPasswordFieldOnly()) {
            AutoBookkeeping.recordDiagnostic(sourceLabel, "检测到密码框，跳过预存")
            return
        }
        val shot = ++snapshotSeq
        val pending = FlowShot()
        flowShot = pending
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
                    if (flowShot === pending) flowShot = null
                    if (pending.claimed && bitmap != null) {
                        val late = compress(bitmap)
                        serviceScope.launch { pending.jpeg.complete(late.await()) }
                        return
                    }
                    pending.jpeg.complete(null)
                    if (bitmap == null) return
                    if (shot <= droppedSnapshotSeq || !serviceScope.isActive || isAway()) {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        return
                    }
                    flowJpeg?.cancel()
                    flowJpeg = compress(bitmap)
                    AutoBookkeeping.recordDiagnostic(sourceLabel, "已预存金额画面")
                }

                override fun onFailure(errorCode: Int) {
                    if (flowShot === pending) flowShot = null
                    pending.jpeg.complete(null)
                    if (shot > droppedSnapshotSeq) {
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "预存画面受限($errorCode)")
                    }
                }
            }
        )
    }

    private fun compress(bitmap: Bitmap): Deferred<ByteArray?> = serviceScope.async(Dispatchers.Default) {
        try {
            VisionImageCoder.prepareJPEG(bitmap)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    // MARK: 逐笔识别并入账。锁屏、切换应用都不影响，只有关闭自动记账或切换账号才清空。

    internal fun enqueueNotice(notice: PayNotice) {
        val epoch = AutoBookkeeping.sessionEpoch
        main.post { if (epoch == AutoBookkeeping.sessionEpoch) enqueue(PayItem(notice.label, epoch, notice = notice)) }
    }

    private fun enqueue(item: PayItem) {
        if (!serviceScope.isActive) return
        if (queue.size >= MAX_QUEUE) {
            if (item.loud) fail("一下子太多笔，请手动记", manual = item.manual, label = item.label)
            return
        }
        queue.addLast(item)
        if (worker?.isActive == true) return
        worker = serviceScope.launch {
            try {
                while (queue.isNotEmpty()) {
                    val item = queue.removeFirst()
                    keepAwake()
                    // 取消后不等还没返回的网络请求，马上接着处理下一笔。
                    val done = CompletableDeferred<Unit>()
                    skipCurrent = done
                    val job = serviceScope.launch { process(item) }
                    current = job
                    job.invokeOnCompletion { done.complete(Unit) }
                    done.await()
                    overlay?.endProgress()
                }
            } finally {
                current = null
                skipCurrent = null
                runCatching { if (wakeLock.isHeld) wakeLock.release() }
            }
        }
    }

    private fun keepAwake() { runCatching { wakeLock.acquire(WAKE_MS) } }

    private fun skipCurrent() {
        current?.cancel()
        skipCurrent?.complete(Unit)
    }

    private suspend fun process(item: PayItem) {
        try {
            if (item.epoch != AutoBookkeeping.sessionEpoch || !AutoBookkeepingPrefs.isEnabled(this)) return
            if (item.loud) overlay?.progress(OverlayMode.Scanning("视觉 AI")) { skipCurrent() }
            val ctx = withContext(Dispatchers.IO) { AutoBookkeeping.backgroundAiContext(this@AutoBookkeepingService, item.epoch) }
            if (item.epoch != AutoBookkeeping.sessionEpoch) return
            if (ctx == null) {
                if (item.loud) fail("请打开记元检查登录和网络", item, needsLogin = true)
                return
            }
            val result = recognize(item, ctx)
            if (item.epoch != AutoBookkeeping.sessionEpoch) return
            settle(item, result, ctx.settings.autoRecordQuickCapture)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (item.epoch != AutoBookkeeping.sessionEpoch) return
            val message = e.message ?: "识别没有完成"
            AutoBookkeeping.recordDiagnostic(item.label, message)
            // 已经付了款却没记上，要让用户知道，不能悄悄收起。
            if (item.loud) fail(message, item, needsLogin = (e as? ApiError)?.status == 401)
        }
    }

    private suspend fun recognize(item: PayItem, ctx: BackgroundAIContext): VisionCaptureResult {
        val notice = item.notice
        val jpeg = if (notice == null) item.jpeg?.await() ?: throw ApiError(null, "没有拿到付款画面") else ByteArray(0)
        suspend fun once(): VisionCaptureResult = if (notice != null) {
            AIEngine.parseNotificationWithAI(ctx.settings, notice.label, notice.title, notice.body, ctx.api, ctx.origoUser)
        } else {
            AIEngine.recognizeScreenshot(
                settings = ctx.settings,
                jpeg = jpeg,
                companyBook = false,
                api = ctx.api,
                origoUser = ctx.origoUser,
                defaultMerchant = when {
                    PaymentWindowHint.isLuckyMoneyFlowClass(item.flowClass) -> "微信红包"
                    PaymentWindowHint.isRemittanceFlowClass(item.flowClass) -> "微信转账"
                    else -> ""
                },
                onAttempt = { name -> main.post { overlay?.updateScanningModel(name) } }
            )
        }
        val raw = try {
            once()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            // 锁屏瞬间常会断一下网，等一等再试一次。手动识图由用户自己决定要不要重试。
            if (item.manual || e.status != null) throw e
            delay(AI_RETRY_DELAY_MS)
            once()
        }
        if (item.flowClass.isEmpty()) return raw
        // 填写页上没有时间，按付款那一刻记，重试多久都不变。
        val at = Day.text(item.paidAt).take(16).replace('T', ' ')
        return VisionFlowPromoter.promoteIfConfirmed(raw, item.flowClass).let { r -> r.copy(drafts = r.drafts.map { it.copy(date = at) }) }
    }

    /** 认出是不是已经处理过的同一笔，再决定直接入账还是请用户确认。 */
    private suspend fun settle(item: PayItem, result: VisionCaptureResult, autoRecord: Boolean) {
        val label = item.label
        if (isKeyguardLocked()) leave()
        if (!item.manual && (result.status == VisionStatus.INVALID || result.drafts.isEmpty())) {
            AutoBookkeeping.recordDiagnostic(label, "AI 判定无需记账（${result.status.wire}）")
            if (item.flowClass.isNotEmpty()) fail("没有识别到付款金额", item)
            return
        }
        val fingerprint = resultFingerprint(result)
        if (!item.manual && !item.repeatable && item.notice == null && fingerprint != null && isFingerprintCoolingDown(fingerprint)) {
            AutoBookkeeping.recordDiagnostic(label, "刚处理过，跳过")
            return
        }
        val key = PayKey.of(item, result)
        val revisit = !item.manual && item.notice == null && !item.repeatable && key != null && sightings.revisited(key)
        val record = autoRecord && result.status == VisionStatus.PAID && result.drafts.size == 1 && !revisit &&
            item.notice?.confirms(result) != false
        if (key != null) {
            AutoBookkeeping.recordDiagnostic(label, "识别到 ${Money.full(key.cents)}")
            val pending = overlay?.findPending(key, take = record)
            val same = sightings.merge(key)
            if (pending != null && !record || pending == null && same && !item.manual) {
                AutoBookkeeping.recordDiagnostic(label, "和刚才是同一笔，跳过")
                return
            }
            if (!same) sightings.add(key)
        }
        fun show(mode: OverlayMode) = overlay?.deliver(
            VisionOverlayState(mode, manual = item.manual, source = label, fingerprint = fingerprint, sessionEpoch = item.epoch, key = key)
        )
        val draft = result.drafts.singleOrNull()
        if (!record || draft == null) {
            AutoBookkeeping.recordDiagnostic(label, "需要确认，已弹出卡片")
            show(OverlayMode.Ready(result))
            return
        }
        keepAwake()
        overlay?.progress(OverlayMode.Saving(result, auto = true))
        when (val outcome = saveDraft(this, draft, draft.category, item.epoch, retries = 2, findEntry = true)) {
            is SaveOutcome.Saved -> {
                AutoBookkeeping.recordDiagnostic(label, "已记账")
                AutoBookkeeping.onEntrySaved?.invoke()
                if (fingerprint != null) recordFingerprintCooldown(fingerprint, SAVED_FINGERPRINT_MS)
                show(OverlayMode.AutoRecorded(draft, outcome.entryId))
            }
            is SaveOutcome.Duplicate -> show(OverlayMode.DuplicateFound(result, draft, outcome.fields, outcome.existing, outcome.confirmation))
            is SaveOutcome.Failed -> {
                AutoBookkeeping.recordDiagnostic(label, outcome.message)
                key?.let(sightings::remove)
                show(OverlayMode.Failed(outcome.message, outcome.expired, result, draft))
            }
        }
    }

    private fun fail(message: String, item: PayItem, needsLogin: Boolean = false) {
        overlay?.deliver(
            VisionOverlayState(
                OverlayMode.Failed(message, needsLogin), manual = item.manual, source = item.label, sessionEpoch = item.epoch,
                retry = { enqueue(item) }
            )
        )
    }

    private fun fail(message: String, manual: Boolean, label: String) {
        overlay?.deliver(VisionOverlayState(OverlayMode.Failed(message), manual = manual, source = label))
    }

    override fun onInterrupt() = cancelCapture()

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    /** 只取消还没截到画面的部分，已经入队的继续。 */
    private fun cancelCapture() {
        captureSeq++
        main.removeCallbacks(autoCaptureTask)
        main.removeCallbacks(missedShotTask)
        clearPayFlow()
        tileCaptureTask?.let { main.removeCallbacks(it) }
        tileCaptureTask = null
        screenshotSettleTask?.let { main.removeCallbacks(it) }
        screenshotSettleTask = null
        endCapture()
    }

    private fun endCapture() {
        expectedShot = null
        capturing = false
        overlay?.resume(OverlayHold.Shot)
        refreshTriggerVisibility()
    }

    /** 全部停下：关闭自动记账、切换账号或服务结束。 */
    private fun abandonAll() {
        cancelCapture()
        missedShot = null
        queue.clear()
        worker?.cancel()
        worker = null
        current?.cancel()
        sightings.clear()
        hideEdgeTrigger()
        overlay?.clear()
    }

    /** 屏幕关了或锁上：收起显示，队列照常走完。 */
    private fun leave() {
        if (away) return
        away = true
        overlay?.suspend(OverlayHold.Lock)
        if (confirmedFlowTask != null) fail("锁屏太快，没来得及看到金额", manual = false, label = PaymentApp.fromPackage(currentPkg)?.label.orEmpty())
        val shot = expectedShot
        // 钱可能已经付了、只差回到聊天页，保留到解锁后继续判断。
        if (payFlow.cashier && confirmedFlowTask == null) {
            stopFlowCancel()
            main.removeCallbacks(autoCaptureTask)
        } else cancelCapture()
        if (shot != null) {
            missedShot = shot
            missedShotAt = SystemClock.elapsedRealtime()
            windowCooldowns.remove(shot)
        }
        hideEdgeTrigger()
    }

    private fun comeBack() {
        if (!away || isKeyguardLocked() || getSystemService(PowerManager::class.java)?.isInteractive == false) return
        away = false
        overlay?.resume(OverlayHold.Lock)
        refreshTriggerVisibility()
        if (missedShot != null) {
            main.removeCallbacks(missedShotTask)
            main.postDelayed(missedShotTask, MISSED_SHOT_DELAY_MS)
        }
    }

    private fun isAway() = away || isKeyguardLocked()

    private fun teardown() {
        abandonAll()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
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
        main.post { abandonAll() }
    }

    fun resetSessionState() {
        main.post {
            abandonAll()
            lastTraceKey = ""
            windowCooldowns.clear()
            fingerprintCooldowns.clear()
            AutoBookkeeping.clearDiagnostics()
        }
    }

    fun onIslandAction(action: String, token: Long) {
        main.post { overlay?.onIslandAction(action, token) }
    }

    fun onIslandOpened() {
        main.post { overlay?.onIslandOpened() }
    }

    fun showPreview(origoUser: Boolean = false) {
        main.post {
            overlay?.deliver(VisionOverlayState(OverlayMode.Ready(AutoBookkeeping.demoVisionResult(origoUser)), preview = true, manual = true))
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
                if (!serviceScope.isActive || isAway()) return@Runnable
                startVisionCapture(manual = true, sourceLabel = "快捷识图")
            }
            tileCaptureTask = task
            main.postDelayed(task, TILE_DISMISS_DELAY_MS)
        }
    }

    fun refreshTriggerVisibility() {
        main.post {
            val app = PaymentApp.fromPackage(currentPkg)
            val shouldShow = !isAway() &&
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
        if (isAway()) {
            if (manual) AutoBookkeeping.recordDiagnostic(sourceLabel, "锁屏状态下不截屏")
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            if (manual) fail("当前系统低于 Android 11，请改用「分享截图 → 记元」", manual = true, label = sourceLabel)
            return
        }
        if (hasSensitiveFieldOnScreen()) {
            expectedShot = null
            AutoBookkeeping.recordDiagnostic(sourceLabel, "检测到密码或输入状态，已跳过截屏")
            if (manual) fail("当前处于输入或密码界面，已保护隐私未截屏", manual = true, label = sourceLabel)
            return
        }

        capturing = true
        val seq = ++captureSeq
        val epoch = AutoBookkeeping.sessionEpoch
        // 自动截屏前见过付款窗口，说明是新的一笔，不受“刚处理过”限制。
        val fresh = !manual && paidSinceShot
        val shotPkg = currentPkg
        hideEdgeTrigger()
        // 卡片和岛先收起，截完再放回来，没处理的那笔不会丢。
        val hidIsland = overlay?.suspend(OverlayHold.Shot) == true

        // 等待隐藏生效后再截屏，确保画面干净无遮挡。
        screenshotSettleTask?.let { main.removeCallbacks(it) }
        val settle = Runnable {
            screenshotSettleTask = null
            if (seq != captureSeq) return@Runnable
            if (!serviceScope.isActive || epoch != AutoBookkeeping.sessionEpoch || isAway()) {
                endCapture()
                return@Runnable
            }
            if (hasSensitiveFieldOnScreen()) {
                AutoBookkeeping.recordDiagnostic(sourceLabel, "截屏前复检到输入/密码框，已跳过")
                if (manual) fail("当前处于输入或密码界面，已保护隐私未截屏", manual = true, label = sourceLabel)
                endCapture()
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
                        // 锁屏时可能截到锁屏画面，不能用；自动截屏会在解锁后补一次。
                        if (seq != captureSeq || !serviceScope.isActive || epoch != AutoBookkeeping.sessionEpoch || isAway()) {
                            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                            if (seq == captureSeq) endCapture()
                            return
                        }
                        if (bitmap == null) {
                            if (manual) fail("未能获取屏幕画面，请重试", manual = true, label = sourceLabel)
                        } else {
                            if (!manual) paidSinceShot = false
                            enqueue(PayItem(sourceLabel, epoch, manual = manual, repeatable = fresh, app = PaymentApp.fromPackage(shotPkg), jpeg = compress(bitmap)))
                        }
                        endCapture()
                    }

                    override fun onFailure(errorCode: Int) {
                        if (seq != captureSeq) return
                        AutoBookkeeping.recordDiagnostic(sourceLabel, "系统截屏受限（$errorCode）")
                        if (manual && !isAway()) fail("当前页面禁止截屏（安全保护），可改用对话记账", manual = true, label = sourceLabel)
                        endCapture()
                    }
                }
            )
        }
        screenshotSettleTask = settle
        main.postDelayed(settle, if (hidIsland) ISLAND_HIDE_SETTLE_MS else SCREENSHOT_HIDE_SETTLE_MS)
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
