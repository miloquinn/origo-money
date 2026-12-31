package xin.origo.money

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 可选通知监听服务：仅通过 NotificationGate 隐私门禁放行官方支付通知与可选银行动账短信，
 * 随后交由用户配置的 AI 模型链路提取交易（彻底移除本地硬编码正则）。
 */
class AutoBookkeepingNotificationService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recentNotifications = LinkedHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        AutoBookkeeping.activeNotificationService = this
        AutoBookkeeping.setNotificationRunning(true)
    }

    override fun onListenerDisconnected() {
        if (AutoBookkeeping.activeNotificationService === this) {
            AutoBookkeeping.activeNotificationService = null
            AutoBookkeeping.setNotificationRunning(false)
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        scope.cancel()
        if (AutoBookkeeping.activeNotificationService === this) {
            AutoBookkeeping.activeNotificationService = null
            AutoBookkeeping.setNotificationRunning(false)
        }
        super.onDestroy()
    }

    @Synchronized
    private fun isDuplicateNotification(key: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        recentNotifications.entries.removeAll { it.value <= now }
        if ((recentNotifications[key] ?: 0L) > now) return true
        recentNotifications[key] = now + 15_000L
        while (recentNotifications.size > 32) {
            val first = recentNotifications.entries.firstOrNull() ?: break
            recentNotifications.remove(first.key)
        }
        return false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.isOngoing) return
        val notification = sbn.notification ?: return
        // 丢弃分组摘要通知和即时通讯消息样式，严防将普通好友/群聊内容送给 AI 或重复触发。
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (notification.category == Notification.CATEGORY_MESSAGE) return
        val extras = notification.extras ?: return
        if (extras.containsKey(Notification.EXTRA_MESSAGING_PERSON) || extras.containsKey(Notification.EXTRA_MESSAGES)) return

        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (!AutoBookkeepingPrefs.isEnabled(this)) return
        if (!AutoBookkeeping.hasSessionHint(this)) return

        val includeSms = AutoBookkeepingPrefs.isSmsEnabled(this)
        if (!NotificationGate.isSupportedPackage(pkg, includeSms)) return
        val app = PaymentApp.fromPackage(pkg)
        if (app != null && !AutoBookkeepingPrefs.isAppEnabled(this, app)) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        // 微信通知前置按标题严格拦截，绝不读取普通好友或群聊正文。
        if (app == PaymentApp.Wechat && !NotificationGate.isWechatTitleAllowed(title)) return

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = bigText.ifBlank { extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
        if (!NotificationGate.shouldSendToAI(pkg, title, text, includeSms)) return

        val normTitle = NotificationGate.normalize(title)
        val normBody = NotificationGate.normalize(text)
        if (isDuplicateNotification("${sbn.key}|$normTitle|$normBody")) return

        val sourceLabel = app?.label?.plus("通知") ?: "动账短信"
        // 无障碍在运行时和截图排同一条队，锁屏也继续，并能互相认出是同一笔。
        AutoBookkeeping.activeService?.let {
            it.enqueueNotice(PayNotice(pkg, app, sourceLabel, normTitle, normBody))
            return
        }
        val epoch = AutoBookkeeping.sessionEpoch
        scope.launch {
            val ctx = AutoBookkeeping.backgroundAiContext(this@AutoBookkeepingNotificationService, epoch) ?: return@launch
            if (epoch != AutoBookkeeping.sessionEpoch) return@launch
            val result = runCatching {
                AIEngine.parseNotificationWithAI(
                    settings = ctx.settings,
                    appLabel = sourceLabel,
                    title = normTitle,
                    body = normBody,
                    api = ctx.api,
                    origoUser = ctx.origoUser
                )
            }.getOrNull() ?: return@launch
            if (epoch != AutoBookkeeping.sessionEpoch) return@launch
            if (result.status == VisionStatus.INVALID || result.drafts.isEmpty()) return@launch
            AutoBookkeeping.presentVisionResultFromNotification(
                context = this@AutoBookkeepingNotificationService,
                result = result,
                sourceLabel = sourceLabel,
                epoch = epoch
            )
        }
    }
}
