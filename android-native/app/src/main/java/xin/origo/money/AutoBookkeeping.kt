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
    private const val KEY_APPS = "apps"
    private const val KEY_SMS = "sms_debit"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) AutoBookkeeping.onDisabled(context)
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
    }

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
    val createdAtElapsed: Long = SystemClock.elapsedRealtime(),
    val ttlMs: Long = 120_000L
) {
    fun isFresh(nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean =
        nowElapsed - createdAtElapsed <= ttlMs
}

enum class DetectionChannel { SCREEN, NOTIF }

object AutoBookkeeping {
    const val EXTRA_AUTO_DRAFT = "xin.origo.money.extra.AUTO_DRAFT"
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

    /** 每次退出、切换账号或换站时同步递增，防止异步提交或刷新串号。 */
    @Volatile
    var sessionEpoch: Long = 0L
        private set

    @Volatile
    private var sessionPresentHint: Boolean? = null

    @Volatile
    private var pendingDraft: AutoDraft? = null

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

    /** 无障碍与通知监听共用短期去重表（仅抑制对端通道重复，不拦截同通道连续不同商户同额交易）。 */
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
        val clock = Day.text(Day.now()).drop(11).take(5)
        val line = "$clock $source · $detail"
        onMain { lastDiagnostic = line }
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

    /** 轻量检查是否已保存会话，避免在无障碍/通知回调里反复触发 KeyStore 解密和同步落盘。 */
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

    /** 仅在 IO 线程中调用：构造 Api 与读取加密凭据。 */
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

    fun hasPostNotificationsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun presentFromNotification(context: Context, parsed: ParsedPayment, sourceLabel: String) {
        if (!AutoBookkeepingPrefs.isEnabled(context) || !hasSessionHint(context)) return
        if (isRecentlyDetectedByOther(DetectionChannel.NOTIF, parsed.dedupKind, parsed.dedupCents)) {
            recordDiagnostic(sourceLabel, "已由屏幕识别捕获，跳过重复")
            return
        }
        val epoch = sessionEpoch
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val service = activeService
        if (service != null && !locked && service.presentExternal(parsed, epoch)) {
            markDetected(DetectionChannel.NOTIF, parsed.dedupKind, parsed.dedupCents)
            recordDiagnostic(sourceLabel, "通知已弹出确认卡片")
            return
        }
        if (postFallbackNotification(context, parsed, locked)) {
            markDetected(DetectionChannel.NOTIF, parsed.dedupKind, parsed.dedupCents)
            recordDiagnostic(sourceLabel, "已发记账提醒通知")
        } else {
            recordDiagnostic(sourceLabel, "缺少通知权限，未弹出提醒")
        }
    }

    private fun postFallbackNotification(context: Context, parsed: ParsedPayment, locked: Boolean): Boolean {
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
        val draft = toDraft(parsed, ttlMs = NOTIF_DRAFT_TTL_MS)
        handoffDraft(draft)
        val intent = Intent(app, RootActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_AUTO_DRAFT, true)
        val pending = PendingIntent.getActivity(
            app,
            NOTIF_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val kindLabel = when (parsed) {
            is ParsedPayment.Expense -> "支出"
            is ParsedPayment.Transfer -> "转账"
            is ParsedPayment.Refund, is ParsedPayment.RefundDetail -> "退款"
        }
        // 锁屏与外设脱敏版，避免在锁屏或手表上直接露出金额和商户。
        val publicNotification = Notification.Builder(app, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coin)
            .setContentTitle("检测到一笔新交易")
            .setContentText("解锁后点按打开记元核对")
            .setLocalOnly(true)
            .build()
        val builder = Notification.Builder(app, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coin)
            .setContentTitle(if (locked) "检测到一笔新交易" else "记一笔 · ${Money.full(parsed.dedupCents)}（$kindLabel）")
            .setContentText(if (locked) "解锁后点按打开记元核对" else "${parsed.merchant} · 点按打开记元核对")
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setTimeoutAfter(NOTIF_DRAFT_TTL_MS)
            .setContentIntent(pending)
        return runCatching { nm.notify(NOTIF_ID, builder.build()) }.isSuccess
    }

    fun toDraft(
        parsed: ParsedPayment,
        overrideCategory: String? = null,
        requestId: String = UUID.randomUUID().toString(),
        ttlMs: Long = OVERLAY_DRAFT_TTL_MS
    ): AutoDraft =
        when (parsed) {
            is ParsedPayment.Expense -> AutoDraft(
                kind = Kind.Expense,
                cents = parsed.cents,
                merchant = parsed.merchant,
                category = overrideCategory ?: parsed.category,
                time = parsed.time,
                note = parsed.note,
                requestId = requestId,
                ttlMs = ttlMs
            )
            is ParsedPayment.Transfer -> AutoDraft(
                kind = Kind.Transfer,
                cents = parsed.cents,
                merchant = parsed.merchant,
                category = overrideCategory ?: parsed.category,
                time = parsed.time,
                note = parsed.note,
                requestId = requestId,
                ttlMs = ttlMs
            )
            is ParsedPayment.Refund -> AutoDraft(
                kind = Kind.Refund,
                cents = parsed.cents,
                merchant = parsed.merchant,
                category = "退款",
                time = parsed.time,
                note = parsed.note,
                requestId = requestId,
                ttlMs = ttlMs
            )
            is ParsedPayment.RefundDetail -> AutoDraft(
                kind = Kind.Refund,
                cents = parsed.refundedCents,
                merchant = parsed.merchant,
                category = "退款",
                time = parsed.refundTime,
                note = listOf("退款详情", parsed.channel).filter { it.isNotBlank() }.joinToString(" · "),
                requestId = requestId,
                ttlMs = ttlMs
            )
        }

    fun handoffDraft(draft: AutoDraft) {
        pendingDraft = draft
    }

    fun hasFreshDraft(): Boolean = pendingDraft?.isFresh() == true

    fun consumeDraft(): AutoDraft? {
        val current = pendingDraft ?: return null
        pendingDraft = null
        return current.takeIf { it.isFresh() }
    }

    fun onDisabled(context: Context) {
        pendingDraft = null
        runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
        activeService?.dismissImmediate()
    }

    fun showPreviewOverlay(): Boolean {
        val service = activeService ?: return false
        service.showPreview()
        return true
    }

    /** 切换账号、退出或切站时同步作废会话序号与内存态，防止跨账号串账。 */
    fun onSessionChanged(context: Context) {
        sessionEpoch++
        sessionPresentHint = false
        pendingDraft = null
        merchantCategoryLookup = null
        categoryIconsProvider = null
        synchronized(this) { recentDetections.clear() }
        onMain { lastDiagnostic = "" }
        runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
        activeService?.resetSessionState()
    }

    fun demoPayment(): ParsedPayment.Expense = ParsedPayment.Expense(
        app = PaymentApp.Wechat,
        cents = 1850L,
        merchant = "示例咖啡馆",
        category = "餐饮",
        time = Day.text(Day.now()),
        hasExplicitTime = true,
        channel = "微信支付",
        note = "微信支付"
    )
}
