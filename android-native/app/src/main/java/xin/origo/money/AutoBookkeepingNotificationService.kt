package xin.origo.money

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** 可选通知监听服务：补充捕获微信支付凭证、支付宝交易提醒、免密扣款及可选银行动账短信。 */
class AutoBookkeepingNotificationService : NotificationListenerService() {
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
        if (AutoBookkeeping.activeNotificationService === this) {
            AutoBookkeeping.activeNotificationService = null
            AutoBookkeeping.setNotificationRunning(false)
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.isOngoing) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (!AutoBookkeepingPrefs.isEnabled(this)) return
        if (!AutoBookkeeping.hasSessionHint(this)) return

        val includeSms = AutoBookkeepingPrefs.isSmsEnabled(this)
        if (!NotificationParser.isSupportedPackage(pkg, includeSms)) return
        val app = PaymentApp.fromPackage(pkg)
        if (app != null && !AutoBookkeepingPrefs.isAppEnabled(this, app)) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        // 微信通知前置按标题拦截，绝不读取普通好友或群聊正文。
        if (app == PaymentApp.Wechat && !NotificationParser.isWechatTitleAllowed(title)) return

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = bigText.ifBlank { extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
        if (title.isBlank() && text.isBlank()) return

        val parsed = NotificationParser.parse(
            pkg = pkg,
            titleRaw = title,
            textRaw = text,
            now = Day.now(),
            includeSms = includeSms,
            merchantCategoryLookup = AutoBookkeeping.merchantCategoryLookup
        ) ?: return

        val sourceLabel = app?.label?.plus("通知") ?: "动账短信"
        AutoBookkeeping.presentFromNotification(this, parsed, sourceLabel)
    }
}
