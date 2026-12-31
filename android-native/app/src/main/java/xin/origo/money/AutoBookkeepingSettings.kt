package xin.origo.money

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal val AutoBookIcon = settingIcon(
    "autobook",
    "M13 3L5 14h6l-1 7 8-11h-6l1-7Z"
)

internal fun autoBookkeepingStatus(context: Context): String {
    val enabled = AutoBookkeepingPrefs.isEnabled(context)
    val a11y = AutoBookkeeping.isAccessibilityEnabled(context)
    val notif = AutoBookkeeping.isNotificationListenerEnabled(context)
    return when {
        enabled && a11y -> "已开启"
        enabled && notif -> "无障碍未开"
        enabled -> "待授权"
        else -> "未开启"
    }
}

@Composable
fun AutoBookkeepingSettings(model: MoneyModel, openGuide: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(AutoBookkeepingPrefs.isEnabled(context)) }
    var autoCapture by remember { mutableStateOf(AutoBookkeepingPrefs.isAutoCaptureEnabled(context)) }
    var floatingTrigger by remember { mutableStateOf(AutoBookkeepingPrefs.isFloatingTriggerEnabled(context)) }
    var a11yGranted by remember { mutableStateOf(AutoBookkeeping.isAccessibilityEnabled(context)) }
    var notifGranted by remember { mutableStateOf(AutoBookkeeping.isNotificationListenerEnabled(context)) }
    var postNotifGranted by remember { mutableStateOf(AutoBookkeeping.hasPostNotificationsPermission(context)) }
    var islandAllowed by remember { mutableStateOf(LiveIsland.allowed(context)) }
    var guide by remember { mutableStateOf(GuideProgress.read(context)) }
    var guideAfterPermission by rememberSaveable { mutableStateOf(false) }
    var apps by remember { mutableStateOf(AutoBookkeepingPrefs.enabledApps(context)) }
    var smsEnabled by remember { mutableStateOf(AutoBookkeepingPrefs.isSmsEnabled(context)) }
    var localPreview by remember { mutableStateOf(false) }

    val requestPostNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        postNotifGranted = ok || AutoBookkeeping.hasPostNotificationsPermission(context)
        islandAllowed = LiveIsland.allowed(context)
        if (guideAfterPermission) {
            guideAfterPermission = false
            openGuide()
        } else if (!postNotifGranted) model.toast = "未允许通知提醒，锁屏捕获将无法弹出提示"
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AutoBookkeeping.requestNotificationRebind(context)
                a11yGranted = AutoBookkeeping.isAccessibilityEnabled(context)
                notifGranted = AutoBookkeeping.isNotificationListenerEnabled(context)
                postNotifGranted = AutoBookkeeping.hasPostNotificationsPermission(context)
                islandAllowed = LiveIsland.allowed(context)
                guide = GuideProgress.read(context)
                enabled = AutoBookkeepingPrefs.isEnabled(context)
                autoCapture = AutoBookkeepingPrefs.isAutoCaptureEnabled(context)
                floatingTrigger = AutoBookkeepingPrefs.isFloatingTriggerEnabled(context)
                apps = AutoBookkeepingPrefs.enabledApps(context)
                smsEnabled = AutoBookkeepingPrefs.isSmsEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun openAccessibility() {
        if (!openAccessibilitySettings(context)) model.toast = "无法打开系统无障碍设置"
    }

    fun openNotificationAccess() {
        if (Build.VERSION.SDK_INT >= 33 && !postNotifGranted) {
            requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        try {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            model.toast = "无法打开系统通知读取设置"
        }
    }

    fun openInfo() {
        if (!openAppInfo(context)) model.toast = "无法打开应用信息"
    }

    if (guide.current != null) GuideEntry(guide, openGuide)

    SettingGroup {
        AiSwitchRow(
            title = "启用自动记账",
            note = "付款后自动识别并记入个人账本。",
            checked = enabled
        ) { next ->
            enabled = next
            AutoBookkeepingPrefs.setEnabled(context, next)
            guide = GuideProgress.read(context)
            val first = next && guide.current != null && !AutoBookkeepingPrefs.isGuideSeen(context)
            if (next && Build.VERSION.SDK_INT >= 33 && !postNotifGranted) {
                guideAfterPermission = first // 先处理完系统弹窗再进教程
                requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (first) openGuide()
        }
        SettingRow(
            title = "无障碍服务",
            note = "付款后截取画面，不读密码框和锁屏。",
            value = when {
                !a11yGranted -> "未授权"
                enabled && AutoBookkeeping.serviceRunning -> "运行中"
                enabled -> "已开启"
                else -> "已暂停"
            },
            onClick = ::openAccessibility
        )
        SettingRow(
            title = "通知读取（可选补充）",
            note = "补充免密扣款和锁屏时的付款，不读私聊。",
            value = when {
                !notifGranted -> "未授权"
                enabled && AutoBookkeeping.notificationRunning -> "运行中"
                enabled -> "已开启"
                else -> "已暂停"
            },
            onClick = ::openNotificationAccess
        )
        if (enabled && LiveIsland.supported()) {
            SettingRow(
                title = "实时动态（流体云）",
                note = "在状态栏显示识别和记账结果，没开时改用卡片。",
                value = when {
                    !islandAllowed -> "未开启"
                    LiveIsland.refused -> "系统未放行"
                    else -> "已开启"
                },
                onClick = {
                    LiveIsland.retry()
                    if (!postNotifGranted) requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else if (!LiveIsland.openSettings(context)) model.toast = "无法打开系统通知设置"
                }
            )
        }
        if (enabled) {
            SettingRow(
                title = "后台保活",
                note = "允许自启动和完全后台行为，并在最近任务里锁定记元。",
                value = "去设置",
                onClick = ::openInfo
            )
        }
        if (Build.VERSION.SDK_INT >= 33 && notifGranted && !postNotifGranted) {
            SettingRow(
                title = "允许记账提醒通知",
                note = "锁屏时提醒你记账，不显示金额和商家。",
                value = "去开启",
                onClick = { requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )
        }
    }

    if (!a11yGranted) {
        Notice("开启无障碍后才能自动记账。")
        PrimaryButton("前往系统无障碍开启", Modifier.fillMaxWidth()) { openAccessibility() }
        SettingGroup {
            SettingRow(
                title = "打开应用信息",
                note = "系统提示「受限制的设置」时，在右上角菜单里允许。",
                onClick = ::openInfo
            )
        }
    }

    SettingGroup("识别方式") {
        AiSwitchRow(
            title = "侧边快记按钮",
            note = "在支付应用边缘显示小圆钮，点一下就识别当前页面。",
            checked = floatingTrigger,
            enabled = enabled
        ) { next ->
            floatingTrigger = next
            AutoBookkeepingPrefs.setFloatingTriggerEnabled(context, next)
        }
        AiSwitchRow(
            title = "付款后自动识别",
            note = "付款成功或打开账单详情时自动识别，其他页面不会打扰。",
            checked = autoCapture,
            enabled = enabled
        ) { next ->
            autoCapture = next
            AutoBookkeepingPrefs.setAutoCaptureEnabled(context, next)
        }
        SettingRow(
            title = "控制中心快捷开关",
            note = "在控制中心添加「记元识图」，任何页面都能下拉点一下记账。",
            trailing = null
        )
    }

    SettingGroup("适用支付应用") {
        PaymentApp.entries.forEach { app ->
            AiSwitchRow(
                title = app.label,
                checked = app in apps,
                enabled = enabled
            ) { next ->
                AutoBookkeepingPrefs.setAppEnabled(context, app, next)
                apps = AutoBookkeepingPrefs.enabledApps(context)
            }
        }
        AiSwitchRow(
            title = "银行动账短信与通知",
            note = "需要先开启通知读取，会过滤验证码和广告。",
            checked = smsEnabled,
            enabled = enabled && notifGranted
        ) { next ->
            smsEnabled = next
            AutoBookkeepingPrefs.setSmsEnabled(context, next)
        }
    }

    SettingGroup {
        if (guide.current == null) SettingRow("新手教程", onClick = openGuide)
        SettingRow("预览确认卡片", note = "用示例看看效果，不会入账。") {
            if (!enabled || !a11yGranted || !AutoBookkeeping.showPreviewOverlay(model.origoUser)) {
                localPreview = true
            }
        }
    }
    if (enabled && islandAllowed) {
        SettingGroup {
            SettingRow("预览实时动态", note = "用示例看看效果，不会入账。") {
                LiveIsland.retry()
                val shown = LiveIsland.preview(context) { model.toast = "系统没有放行实时动态，将继续使用卡片" }
                if (!shown) model.toast = "实时动态暂不可用"
            }
        }
    }
    if (AutoBookkeeping.diagnosticLog.isNotEmpty()) {
        SettingGroup("最近识别与排查日志") {
            AutoBookkeeping.diagnosticLog.take(10).forEach { entry ->
                androidx.compose.material3.Text(
                    text = entry,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            SettingRow("清空排查日志") { AutoBookkeeping.clearDiagnostics() }
        }
    }
    SettingNote("识别使用「设置 → AI 模型」里排好的模型。相册里的截图也可以分享给记元识别。")

    if (localPreview) PreviewCardDialog(model) { localPreview = false }
}

/** 在应用内显示示例确认卡片，不依赖无障碍服务。 */
@Composable
internal fun PreviewCardDialog(model: MoneyModel, close: () -> Unit) {
    val state = remember {
        VisionOverlayState(
            initialMode = OverlayMode.Ready(AutoBookkeeping.demoVisionResult(model.origoUser)),
            preview = true
        ).apply { visible = true }
    }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier.fillMaxWidth().clickable(onClick = close).padding(vertical = 24.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            VisionOverlayCard(
                state = state,
                onCategoryPick = { state.category = it },
                onSelectDraft = {},
                onSaveCurrent = {
                    model.toast = "预览已确认，未写入账本"
                    close()
                },
                onEditDraft = { _, _ -> close() },
                onKeepDuplicate = close,
                onCancelDuplicate = close,
                onRetry = close,
                onOpenApp = close,
                onDismiss = close
            )
        }
    }
}
