package xin.origo.money

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID

/** 仅保存开关与勾选的应用，不保存账目、商户或凭据。 */
object AutoBookkeepingPrefs {
    private const val FILE = "auto_bookkeeping"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_AUTO_CAPTURE = "auto_capture"
    private const val KEY_FLOATING_TRIGGER = "floating_trigger"
    private const val KEY_APPS = "apps"
    private const val KEY_SMS = "sms_debit"
    private const val KEY_WATCH_A11Y = "watch_accessibility"
    private const val KEY_GUIDE_SEEN = "guide_seen"
    private const val KEY_KEEP_ALIVE = "guide_keep_alive"
    private const val KEY_PREVIEWED = "guide_previewed"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) AutoBookkeeping.onDisabled(context)
        else AutoBookkeeping.activeService?.refreshTriggerVisibility()
    }

    /** 支付结果页自动截屏识图，默认开启（可按需关闭，仅用磁贴或侧边浮标）。 */
    fun isAutoCaptureEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_CAPTURE, true)

    fun setAutoCaptureEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_CAPTURE, enabled).apply()
    }

    /** 支付应用边缘轻浮标：点一下立刻截屏交视觉 AI，离开支付应用自动隐藏。 */
    fun isFloatingTriggerEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_FLOATING_TRIGGER, true)

    fun setFloatingTriggerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLOATING_TRIGGER, enabled).apply()
        AutoBookkeeping.activeService?.refreshTriggerVisibility()
    }

    fun enabledApps(context: Context): Set<PaymentApp> {
        val raw = prefs(context).getStringSet(KEY_APPS, null) ?: return PaymentApp.entries.toSet()
        return PaymentApp.entries.filterTo(mutableSetOf()) { it.id in raw }
    }

    fun isAppEnabled(context: Context, app: PaymentApp): Boolean = app in enabledApps(context)

    fun setAppEnabled(context: Context, app: PaymentApp, enabled: Boolean) {
        val next = enabledApps(context).mapTo(mutableSetOf()) { it.id }
        if (enabled) next += app.id else next -= app.id
        prefs(context).edit().putStringSet(KEY_APPS, next).apply()
        AutoBookkeeping.activeService?.refreshTriggerVisibility()
    }

    /** 无障碍运行过就为 true，提醒过一次「已关闭」后置回 false，避免每次打开都弹。 */
    fun isWatchingAccessibility(context: Context): Boolean = prefs(context).getBoolean(KEY_WATCH_A11Y, false)

    fun watchAccessibility(context: Context, watch: Boolean) {
        prefs(context).edit().putBoolean(KEY_WATCH_A11Y, watch).apply()
    }

    /** 新手教程：第一次开启时自动打开一次，后两步由用户自己完成。 */
    fun isGuideSeen(context: Context): Boolean = prefs(context).getBoolean(KEY_GUIDE_SEEN, false)
    fun setGuideSeen(context: Context) = prefs(context).edit().putBoolean(KEY_GUIDE_SEEN, true).apply()
    fun isKeepAliveDone(context: Context): Boolean = prefs(context).getBoolean(KEY_KEEP_ALIVE, false)
    fun setKeepAliveDone(context: Context) = prefs(context).edit().putBoolean(KEY_KEEP_ALIVE, true).apply()
    fun isPreviewed(context: Context): Boolean = prefs(context).getBoolean(KEY_PREVIEWED, false)
    fun setPreviewed(context: Context) = prefs(context).edit().putBoolean(KEY_PREVIEWED, true).apply()

    /** 银行动账短信默认关闭，需用户显式开启。 */
    fun isSmsEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SMS, false)

    fun setSmsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SMS, enabled).apply()
    }
}

/** 仅在进程内存中短期传递到编辑页，不写入 Intent 或磁盘。 */
data class AutoDraft(
    val kind: Kind,
    val cents: Long,
    val merchant: String,
    val category: String,
    val time: String,
    val note: String,
    val requestId: String = UUID.randomUUID().toString(),
    val existingEntryId: Long? = null,
    val createdAtElapsed: Long = SystemClock.elapsedRealtime(),
    val ttlMs: Long = 120_000L
) {
    fun isFresh(nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean =
        nowElapsed - createdAtElapsed <= ttlMs
}

data class BackgroundAIContext(
    val api: Api,
    val settings: AIModelSettings,
    val origoUser: Boolean
)

enum class DetectionChannel { SCREEN, NOTIF }
enum class ExternalOverlayOutcome { SHOWN, COOLDOWN_SKIPPED, UNAVAILABLE }

object AutoBookkeeping {
    const val EXTRA_AUTO_DRAFT = "xin.origo.money.extra.AUTO_DRAFT"
    const val EXTRA_ISLAND_DRAFT = "xin.origo.money.extra.ISLAND_DRAFT"
    const val EXTRA_OPEN_AUTO_SETTINGS = "xin.origo.money.extra.OPEN_AUTO_SETTINGS"
    private const val OVERLAY_DRAFT_TTL_MS = 120_000L
    private const val NOTIF_DRAFT_TTL_MS = 15 * 60_000L
    private const val CROSS_CHANNEL_DEDUP_MS = 90_000L
    private const val NOTIF_CHANNEL_ID = "auto_bookkeeping"
    private const val NOTIF_ID = 4201

    private val mainHandler = Handler(Looper.getMainLooper())

    var serviceRunning by mutableStateOf(false)
        private set

    var notificationRunning by mutableStateOf(false)
        private set

    /** 仅存内存的非敏感状态提示（不含屏幕原文或商户名），退出时清空。 */
    var lastDiagnostic by mutableStateOf("")
        private set

    /** 最近 16 条仅含时间、来源与纯窗口类名/状态的内存排查日志（不含任何聊天文字、商户或金额）。 */
    var diagnosticLog by mutableStateOf<List<String>>(emptyList())
        private set

    /** 每次退出、切换账号或换站时同步递增，防止异步提交或刷新串号。 */
    @Volatile
    var sessionEpoch: Long = 0L
        private set

    @Volatile
    private var sessionPresentHint: Boolean? = null

    @Volatile
    private var pendingDraft: AutoDraft? = null

    /** 岛上刚记的那笔，点「修改这笔」才转成 [pendingDraft]，避免顶掉通知里还没处理的草稿。 */
    @Volatile
    private var islandDraft: AutoDraft? = null

    @Volatile
    internal var activeService: AutoBookkeepingService? = null

    @Volatile
    internal var activeNotificationService: AutoBookkeepingNotificationService? = null

    /** 主界面存活时由 MoneyModel 注册，保存成功后触发静默刷新。 */
    @Volatile
    var onEntrySaved: (() -> Unit)? = null

    /** 主界面存活时由 MoneyModel 提供历史商户分类查询，退出登录时清空。 */
    @Volatile
    var merchantCategoryLookup: ((String, Kind) -> String?)? = null

    /** 当前账本自选分类图标，仅在主界面存活时提供。 */
    @Volatile
    var categoryIconsProvider: (() -> Map<String, String>)? = null

    private data class DetectionRecord(val source: DetectionChannel, val expiresAt: Long)

    private val recentDetections = LinkedHashMap<String, DetectionRecord>()

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    internal fun setServiceRunning(running: Boolean) {
        onMain { serviceRunning = running }
    }

    internal fun setNotificationRunning(running: Boolean) {
        onMain { notificationRunning = running }
    }

    @Synchronized
    fun isRecentlyDetectedByOther(source: DetectionChannel, kind: Kind, cents: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        recentDetections.entries.removeAll { it.value.expiresAt <= now }
        val hit = recentDetections["${kind.key}:$cents"] ?: return false
        return hit.source != source && hit.expiresAt > now
    }

    @Synchronized
    fun markDetected(source: DetectionChannel, kind: Kind, cents: Long, durationMs: Long = CROSS_CHANNEL_DEDUP_MS) {
        val now = SystemClock.elapsedRealtime()
        recentDetections.entries.removeAll { it.value.expiresAt <= now }
        recentDetections["${kind.key}:$cents"] = DetectionRecord(source, now + durationMs)
        while (recentDetections.size > 40) {
            val first = recentDetections.entries.firstOrNull() ?: break
            recentDetections.remove(first.key)
        }
    }

    fun recordDiagnostic(source: String, detail: String) {
        val clock = Day.text(Day.now()).drop(11)
        val line = "$clock $source · $detail"
        onMain {
            lastDiagnostic = line
            diagnosticLog = (listOf(line) + diagnosticLog).take(16)
        }
    }

    fun clearDiagnostics() {
        onMain {
            lastDiagnostic = ""
            diagnosticLog = emptyList()
        }
    }

    private fun serverAndStoreName(context: Context): Pair<String, String> {
        val app = context.applicationContext
        val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val standard = BuildConfig.API.removeSuffix("/api")
        val root = settings.getString("server", null)?.let { runCatching { serverRoot(it) }.getOrNull() } ?: standard
        val storeName = if (root == standard) "session" else {
            "session_" + Base64.encodeToString(root.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
        }
        return root to storeName
    }

    fun hasSessionHint(context: Context): Boolean {
        sessionPresentHint?.let { return it }
        val (_, storeName) = serverAndStoreName(context)
        val present = context.applicationContext.getSharedPreferences(storeName, Context.MODE_PRIVATE).contains("code")
        sessionPresentHint = present
        return present
    }

    fun markSessionPresent(present: Boolean) {
        sessionPresentHint = present
    }

    /** 仅在 IO 线程中调用：构造当前账号的 Api。 */
    fun sessionApi(context: Context): Pair<TokenStore, Api>? {
        val app = context.applicationContext
        val (root, storeName) = serverAndStoreName(app)
        val tokens = TokenStore(app, storeName)
        if (tokens.read() == null) {
            sessionPresentHint = false
            return null
        }
        sessionPresentHint = true
        return tokens to Api(tokens, "$root/api", InstallIds(app).of(root))
    }

    /** 仅在 IO 线程中调用：获取当前账号的 Api 与加密 AI 模型配置（供无障碍与通知后台识图使用）。 */
    suspend fun backgroundAiContext(context: Context, epoch: Long): BackgroundAIContext? {
        if (epoch != sessionEpoch) return null
        val app = context.applicationContext
        val (root, _) = serverAndStoreName(app)
        val (_, api) = sessionApi(app) ?: return null
        if (epoch != sessionEpoch) return null
        val standard = BuildConfig.API.removeSuffix("/api")
        val scope = AISettingsStore.activeUserScope(app, root) ?: run {
            val u = runCatching { api.session() }.getOrNull() ?: return null
            if (epoch != sessionEpoch) return null
            val isOrigo = root == standard && u.origo
            AISettingsStore.recordActiveAccount(app, root, u.id, isOrigo)
            u.id to isOrigo
        }
        if (epoch != sessionEpoch) return null
        val origoUser = root == standard && scope.second
        val settings = AISettingsStore.load(app, root, scope.first, origoUser)
        if (epoch != sessionEpoch) return null
        return BackgroundAIContext(api = api, settings = settings, origoUser = origoUser)
    }

    fun appearance(context: Context): Int =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("appearance", 0)

    fun isAccessibilityEnabled(context: Context): Boolean {
        val target = ComponentName(context, AutoBookkeepingService::class.java)
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
        val enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        if (enabled.any { it.resolveInfo.serviceInfo.let { info -> info.packageName == target.packageName && info.name == target.className } }) {
            return true
        }
        val raw = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        return raw.split(':').any { ComponentName.unflattenFromString(it) == target }
    }

    /** 部分系统清理后台时会连同无障碍一起关掉，应用自己无法恢复，只能提醒。每次关闭只返回一次 true。 */
    fun takeAccessibilityLoss(context: Context): Boolean {
        if (!AutoBookkeepingPrefs.isEnabled(context) || !AutoBookkeepingPrefs.isWatchingAccessibility(context)) return false
        if (isAccessibilityEnabled(context)) return false
        AutoBookkeepingPrefs.watchAccessibility(context, false)
        return true
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val target = ComponentName(context, AutoBookkeepingNotificationService::class.java)
        if (Build.VERSION.SDK_INT >= 27) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm != null && nm.isNotificationListenerAccessGranted(target)) return true
        }
        val raw = runCatching {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        }.getOrNull().orEmpty()
        return raw.split(':').any { ComponentName.unflattenFromString(it) == target }
    }

    @Volatile
    private var lastNotificationRebindAtMs: Long = 0L

    /** 已授权通知读取但升级/被系统回收导致未绑定（app=null）时，主动请求系统重绑监听服务。 */
    fun requestNotificationRebind(context: Context) {
        if (!AutoBookkeepingPrefs.isEnabled(context)) return
        if (!isNotificationListenerEnabled(context)) return
        if (notificationRunning) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotificationRebindAtMs < 5_000L) return
        lastNotificationRebindAtMs = now
        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(context.applicationContext, AutoBookkeepingNotificationService::class.java)
            )
            recordDiagnostic("通知监听", "已请求系统重新绑定")
        }
    }

    fun hasPostNotificationsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** 下拉快捷磁贴点击触发：自动收起控制中心后截屏并交视觉 AI 识图。 */
    fun requestManualVisionCapture(context: Context): Boolean {
        val service = activeService ?: return false
        service.triggerFromQuickTile()
        return true
    }

    fun presentVisionResultFromNotification(
        context: Context,
        result: VisionCaptureResult,
        autoRecord: Boolean,
        sourceLabel: String,
        epoch: Long
    ) {
        if (!AutoBookkeepingPrefs.isEnabled(context) || !hasSessionHint(context)) return
        if (epoch != sessionEpoch) return
        val primary = result.drafts.firstOrNull() ?: return
        val cents = Money.parse(primary.amount) ?: return
        val kind = if (primary.kind == "receivable") Kind.Transfer else Kind.of(primary.kind)
        if (isRecentlyDetectedByOther(DetectionChannel.NOTIF, kind, cents)) {
            recordDiagnostic(sourceLabel, "已由视觉截屏捕获，跳过重复")
            return
        }
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val service = activeService
        fun fallbackNotify() {
            if (epoch != sessionEpoch || !AutoBookkeepingPrefs.isEnabled(context) || !hasSessionHint(context)) return
            val lockedNow = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            if (postFallbackNotification(context, primary, kind, cents, lockedNow)) {
                markDetected(DetectionChannel.NOTIF, kind, cents)
                recordDiagnostic(sourceLabel, "已发记账提醒通知")
            } else {
                recordDiagnostic(sourceLabel, "缺少通知权限，未弹出提醒")
            }
        }
        if (service != null && !locked) {
            service.presentExternalVision(result, autoRecord, epoch) { outcome ->
                when (outcome) {
                    ExternalOverlayOutcome.SHOWN -> {
                        markDetected(DetectionChannel.NOTIF, kind, cents)
                        recordDiagnostic(sourceLabel, "通知 AI 已弹出确认卡片")
                    }
                    ExternalOverlayOutcome.COOLDOWN_SKIPPED -> Unit
                    ExternalOverlayOutcome.UNAVAILABLE -> fallbackNotify()
                }
            }
            return
        }
        fallbackNotify()
    }

    private fun postFallbackNotification(
        context: Context,
        draft: ChatDraft,
        kind: Kind,
        cents: Long,
        locked: Boolean
    ): Boolean {
        val app = context.applicationContext
        if (!hasPostNotificationsPermission(app)) return false
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        if (nm.getNotificationChannel(NOTIF_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL_ID, "自动记账提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "检测到支付或动账通知时提醒核对记账"
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
        val autoDraft = draftToAutoDraft(draft, ttlMs = NOTIF_DRAFT_TTL_MS)
        handoffDraft(autoDraft)
        val intent = Intent(app, RootActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_AUTO_DRAFT, true)
        val pending = PendingIntent.getActivity(
            app,
            NOTIF_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val publicNotification = Notification.Builder(app, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coin)
            .setContentTitle("检测到一笔新交易")
            .setContentText("解锁后点按打开记元核对")
            .setLocalOnly(true)
            .build()
        val builder = Notification.Builder(app, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coin)
            .setContentTitle(if (locked) "检测到一笔新交易" else "记一笔 · ${Money.full(cents)}（${kind.label}）")
            .setContentText(if (locked) "解锁后点按打开记元核对" else "${draft.merchant} · 点按打开记元核对")
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setTimeoutAfter(NOTIF_DRAFT_TTL_MS)
            .setContentIntent(pending)
        return runCatching { nm.notify(NOTIF_ID, builder.build()) }.isSuccess
    }

    fun draftToAutoDraft(
        draft: ChatDraft,
        overrideCategory: String? = null,
        existingEntryId: Long? = null,
        ttlMs: Long = OVERLAY_DRAFT_TTL_MS
    ): AutoDraft {
        val receivable = draft.kind == "receivable"
        val kind = if (receivable) Kind.Transfer else Kind.of(draft.kind)
        val cents = Money.parse(draft.amount) ?: 0L
        val time = runCatching { Day.text(Day.parse(draft.date.replace(' ', 'T'))) }.getOrElse { Day.text(Day.now()) }
        val note = (if (receivable) DUE_MARK else "") + draft.note.trim()
        return AutoDraft(
            kind = kind,
            cents = cents,
            merchant = draft.merchant.trim(),
            category = overrideCategory ?: draft.category.trim().ifEmpty { "其他" },
            time = time,
            note = note.take(500),
            requestId = draft.requestId,
            existingEntryId = existingEntryId,
            ttlMs = ttlMs
        )
    }

    fun handoffDraft(draft: AutoDraft) {
        pendingDraft = draft
    }

    internal fun handoffIslandDraft(draft: AutoDraft?) {
        islandDraft = draft
    }

    /** 从岛上点进来：取出那笔待编辑，并收起岛。点晚了已经没有这笔时返回 false，不能去打开别的草稿。 */
    fun openIslandDraft(): Boolean {
        val draft = islandDraft ?: return false
        islandDraft = null
        handoffDraft(draft)
        activeService?.onIslandOpened()
        return true
    }

    fun hasFreshDraft(): Boolean = pendingDraft?.isFresh() == true

    fun consumeDraft(): AutoDraft? {
        val current = pendingDraft ?: return null
        pendingDraft = null
        return current.takeIf { it.isFresh() }
    }

    fun onDisabled(context: Context) {
        pendingDraft = null
        islandDraft = null
        runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
        activeService?.dismissImmediate()
    }

    fun showPreviewOverlay(origoUser: Boolean = false): Boolean {
        val service = activeService ?: return false
        service.showPreview(origoUser)
        return true
    }

    fun onSessionChanged(context: Context) {
        sessionEpoch++
        sessionPresentHint = false
        pendingDraft = null
        islandDraft = null
        merchantCategoryLookup = null
        categoryIconsProvider = null
        synchronized(this) { recentDetections.clear() }
        onMain { lastDiagnostic = "" }
        runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
        activeService?.resetSessionState()
    }

    fun demoVisionResult(origoUser: Boolean = false): VisionCaptureResult = VisionCaptureResult(
        status = VisionStatus.PAID,
        summary = "示例咖啡馆支付成功 ¥18.50",
        drafts = listOf(
            ChatDraft(
                kind = Kind.Expense.key,
                amount = "18.50",
                date = Day.text(Day.now()).take(16).replace('T', ' '),
                merchant = "示例咖啡馆",
                category = "餐饮",
                note = "微信支付"
            )
        ),
        usedModel = if (origoUser) "元知 AI（示例）" else "视觉 AI（示例）"
    )
}
