package xin.origo.money

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.annotation.RequiresApi

/** 岛上能放下的内容。需要用户选择或确认的状态没有对应内容，由底部卡片显示。 */
internal data class IslandContent(
    val chip: String,
    val title: String,
    val text: String,
    val working: Boolean,
    val category: String? = null,
    val stage: Int = 0,
    val cancellable: Boolean = false,
    val editable: Boolean = false
)

internal fun islandContent(mode: OverlayMode): IslandContent? = when (mode) {
    is OverlayMode.Scanning -> IslandContent("识别中", "正在识别付款", "认出金额后自动记账", working = true, stage = 1, cancellable = true)
    is OverlayMode.Saving -> IslandContent("记账中", "正在记账", "记入个人账本", working = true, stage = 2)
    is OverlayMode.AutoRecorded -> {
        val cents = Money.parse(mode.draft.amount)
        // 绝大多数是支出，不写也不会误会；其他类型才注明。
        val kind = when {
            mode.draft.kind == "receivable" -> "待收款"
            Kind.of(mode.draft.kind) == Kind.Expense -> null
            else -> Kind.of(mode.draft.kind).label
        }
        IslandContent(
            chip = islandAmount(cents),
            title = listOfNotNull(if (kind == null) "已记账" else "已记账 · $kind", cents?.let(Money::full)).joinToString(" "),
            text = listOf(mode.draft.merchant.trim(), mode.draft.category.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
                .ifEmpty { "个人账本" },
            working = false,
            category = mode.draft.category.trim(),
            editable = true
        )
    }
    is OverlayMode.Ready, is OverlayMode.DuplicateFound, is OverlayMode.Failed, is OverlayMode.Saved -> null
}

/** 胶囊放不下时系统会截断文字，截断的金额会误导，过长就不显示金额。 */
internal fun islandAmount(cents: Long?): String =
    cents?.let(Money::full)?.takeIf { it.length <= 7 } ?: "已记账"

/**
 * 安卓标准「实时动态」（Android 16+）：ColorOS 显示为流体云，其他系统由各自的状态栏胶囊承接。
 * 不接厂商 SDK。系统不支持或用户没开时 [available] 为 false，调用方改用底部卡片。
 */
internal object LiveIsland {
    private const val CHANNEL_ID = "live_bookkeeping"
    private const val ID = 4202
    private const val PREVIEW_ID = 4203
    private const val EXTRA_PROMOTE = "android.requestPromotedOngoing"
    private const val PROMOTION_CHECK_MS = 600L
    /** 进程被系统杀掉时没人收尾，靠系统超时清掉残留。 */
    private const val WORKING_TIMEOUT_MS = 180_000L
    private const val RESULT_TIMEOUT_MS = 12_000L

    const val ACTION_CANCEL = "xin.origo.money.action.ISLAND_CANCEL"
    const val ACTION_DONE = "xin.origo.money.action.ISLAND_DONE"
    const val EXTRA_TOKEN = "token"

    private val main = Handler(Looper.getMainLooper())

    /** 系统说可以、实际没有放行时置为 true，本次运行内改用卡片。 */
    var refused = false
        private set

    fun retry() { refused = false }

    fun supported(): Boolean = Build.VERSION.SDK_INT >= 36

    fun allowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36 || !AutoBookkeeping.hasPostNotificationsPermission(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = nm.getNotificationChannel(CHANNEL_ID)
        return nm.areNotificationsEnabled() && nm.canPostPromotedNotifications() &&
            (channel == null || channel.importance > NotificationManager.IMPORTANCE_MIN)
    }

    fun available(context: Context): Boolean = !refused && allowed(context)

    fun show(context: Context, content: IslandContent, token: Long): Boolean =
        Build.VERSION.SDK_INT >= 36 && available(context) && post(context, ID, content, token)

    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(ID) }
    }

    /** 发出后回查系统是否真的放行；已被用户划掉的不算。 */
    fun checkPromotion(context: Context, preview: Boolean = false, onRefused: () -> Unit): Runnable {
        val app = context.applicationContext
        val task = Runnable {
            if (Build.VERSION.SDK_INT < 36) return@Runnable
            val id = if (preview) PREVIEW_ID else ID
            val posted = runCatching {
                app.getSystemService(NotificationManager::class.java)?.activeNotifications?.firstOrNull { it.id == id }
            }.getOrNull() ?: return@Runnable
            if (posted.notification.flags and Notification.FLAG_PROMOTED_ONGOING == 0) {
                refused = true
                onRefused()
            }
        }
        main.postDelayed(task, PROMOTION_CHECK_MS)
        return task
    }

    fun stopCheck(task: Runnable) = main.removeCallbacks(task)

    /** 用示例数据走一遍识别中到已记账，不联网、不入账。 */
    fun preview(context: Context, onRefused: () -> Unit): Boolean {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT < 36 || !available(app)) return false
        val demo = AutoBookkeeping.demoVisionResult()
        fun content(mode: OverlayMode) = requireNotNull(islandContent(mode)).copy(cancellable = false, editable = false)
        if (!post(app, PREVIEW_ID, content(OverlayMode.Scanning("")), 0L)) return false
        val next = Runnable {
            val done = content(OverlayMode.AutoRecorded(demo.drafts.first(), null))
            post(app, PREVIEW_ID, done.copy(text = "${done.text} · 示例，不入账"), 0L)
        }
        main.postDelayed(next, 2_500L)
        checkPromotion(app, preview = true) {
            main.removeCallbacks(next)
            runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(PREVIEW_ID) }
            onRefused()
        }
        return true
    }

    fun openNotificationSettings(context: Context): Boolean = runCatching {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }.isSuccess

    fun openSettings(context: Context): Boolean {
        val pkg = context.packageName
        val targets = listOf(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        )
        val promoted = if (Build.VERSION.SDK_INT >= 36) {
            listOf(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg))
        } else emptyList()
        return (promoted + targets).any {
            try {
                context.startActivity(it)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }

    /** 发通知时账可能已经记好，这里出任何错都只能退回卡片，不能让应用崩溃。 */
    @RequiresApi(36)
    private fun post(context: Context, id: Int, content: IslandContent, token: Long): Boolean =
        runCatching { send(context, id, content, token) }.getOrDefault(false)

    @RequiresApi(36)
    private fun send(context: Context, id: Int, content: IslandContent, token: Long): Boolean {
        val app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "记账实时动态", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "在状态栏胶囊里显示识别进度和记账结果"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        )
        // 锁屏时服务会立刻撤下通知，解锁后再显示。这里再兜一层，不带金额与商户。
        val public = Notification.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_coin)
            .setContentTitle("记元")
            .setContentText("正在处理一笔记账")
            .build()
        val builder = Notification.Builder(app, CHANNEL_ID)
            .setSmallIcon(IslandIcon.small(app, content))
            .setLargeIcon(IslandIcon.large(app, content))
            .setColor(IslandIcon.ACCENT)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setShortCriticalText(content.chip)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setCategory(if (content.working) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setTimeoutAfter(if (content.working) WORKING_TIMEOUT_MS else RESULT_TIMEOUT_MS)
            .addExtras(Bundle().apply { putBoolean(EXTRA_PROMOTE, true) })
        if (content.working) {
            // 两段分别是识别和记账，走到哪段亮到哪段。
            builder.setStyle(
                Notification.ProgressStyle()
                    .setProgressSegments(List(2) { Notification.ProgressStyle.Segment(50).setColor(IslandIcon.ACCENT) })
                    .setProgress(content.stage * 50)
                    .setStyledByProgress(true)
            )
        }
        if (content.cancellable) builder.addAction(action("取消", broadcast(app, ACTION_CANCEL, token)))
        if (content.editable) {
            // 通知按钮不能经广播再开页面，必须直接指向 Activity；账目仍只在内存里传。
            val edit = PendingIntent.getActivity(
                app, id,
                Intent(app, RootActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(AutoBookkeeping.EXTRA_ISLAND_DRAFT, true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setContentIntent(edit)
                .addAction(action("修改这笔", edit))
                .addAction(action("完成", broadcast(app, ACTION_DONE, token)))
        }
        nm.notify(id, builder.build())
        return true
    }

    private fun action(label: String, intent: PendingIntent) = Notification.Action.Builder(null, label, intent).build()

    private fun broadcast(app: Context, name: String, token: Long) = PendingIntent.getBroadcast(
        app, token.toInt(), // 每次会话各用一个，旧按钮不会被改写成新的
        Intent(app, LiveIslandReceiver::class.java).setAction(name).putExtra(EXTRA_TOKEN, token),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

/** 岛上「取消」「完成」按钮。服务已不在时只清掉残留通知。 */
class LiveIslandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val service = AutoBookkeeping.activeService
        if (service == null) LiveIsland.cancel(context)
        else service.onIslandAction(intent.action.orEmpty(), intent.getLongExtra(LiveIsland.EXTRA_TOKEN, -1L))
    }
}
