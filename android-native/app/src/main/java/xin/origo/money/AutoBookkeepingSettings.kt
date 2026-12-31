package xin.origo.money

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
fun AutoBookkeepingSettings(model: MoneyModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(AutoBookkeepingPrefs.isEnabled(context)) }
    var autoCapture by remember { mutableStateOf(AutoBookkeepingPrefs.isAutoCaptureEnabled(context)) }
    var floatingTrigger by remember { mutableStateOf(AutoBookkeepingPrefs.isFloatingTriggerEnabled(context)) }
    var a11yGranted by remember { mutableStateOf(AutoBookkeeping.isAccessibilityEnabled(context)) }
    var notifGranted by remember { mutableStateOf(AutoBookkeeping.isNotificationListenerEnabled(context)) }
    var postNotifGranted by remember { mutableStateOf(AutoBookkeeping.hasPostNotificationsPermission(context)) }
    var islandAllowed by remember { mutableStateOf(LiveIsland.allowed(context)) }
    var apps by remember { mutableStateOf(AutoBookkeepingPrefs.enabledApps(context)) }
    var smsEnabled by remember { mutableStateOf(AutoBookkeepingPrefs.isSmsEnabled(context)) }
    var localPreview by remember { mutableStateOf<VisionOverlayState?>(null) }

    val requestPostNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        postNotifGranted = ok || AutoBookkeeping.hasPostNotificationsPermission(context)
        islandAllowed = LiveIsland.allowed(context)
        if (!postNotifGranted) model.toast = "未允许通知提醒，锁屏捕获将无法弹出提示"
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AutoBookkeeping.requestNotificationRebind(context)
                a11yGranted = AutoBookkeeping.isAccessibilityEnabled(context)
                notifGranted = AutoBookkeeping.isNotificationListenerEnabled(context)
                postNotifGranted = AutoBookkeeping.hasPostNotificationsPermission(context)
                islandAllowed = LiveIsland.allowed(context)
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
        try {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            model.toast = "无法打开系统无障碍设置"
        }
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

    fun openAppInfo() {
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
            )
        } catch (_: ActivityNotFoundException) {
            model.toast = "无法打开应用信息"
        }
    }

    SettingGroup {
        AiSwitchRow(
            title = "启用无障碍视觉记账",
            note = "直接截取付款画面交由你配置的视觉 AI 识别，彻底告别本地文字提取与正则误判。",
            checked = enabled
        ) { next ->
            enabled = next
            AutoBookkeepingPrefs.setEnabled(context, next)
            if (next && Build.VERSION.SDK_INT >= 33 && !postNotifGranted) {
                requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        SettingRow(
            title = "无障碍服务（纯视觉截屏）",
            note = "用于下拉磁贴一键识图、侧边快记浮标与支付结果页自动截屏，不读取密码框或锁屏。",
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
            note = "用于免密扣款与锁屏交易提醒，经微信官方支付标题门禁过滤后交 AI 解析，绝不读私聊。",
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
                note = "识别进度和记账结果显示在状态栏胶囊里，需要你确认时才弹出卡片。未开启时都用卡片。",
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
                title = "后台保活与耗电管理",
                note = "系统清理后台时会关掉无障碍。请在最近任务里锁定记元，并允许自启动和完全后台行为。",
                value = "去设置",
                onClick = ::openAppInfo
            )
        }
        if (Build.VERSION.SDK_INT >= 33 && notifGranted && !postNotifGranted) {
            SettingRow(
                title = "允许记账提醒通知",
                note = "锁屏时用于弹出点按记账提醒（锁屏隐藏金额与商户）。",
                value = "去开启",
                onClick = { requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )
        }
    }

    if (!a11yGranted) {
        Notice("开启无障碍服务后，还可在系统下拉控制中心添加「记元识图」快捷磁贴，在任意支付或外卖订单页一键截屏识图。")
        PrimaryButton("前往系统无障碍开启", Modifier.fillMaxWidth()) { openAccessibility() }
        SettingGroup {
            SettingRow(
                title = "打开应用信息",
                note = "若系统提示“受限制的设置”，请在右上角菜单中允许后再开启无障碍或通知读取。",
                onClick = ::openAppInfo
            )
        }
    }

    SettingGroup("纯视觉触发方式") {
        AiSwitchRow(
            title = "支付应用侧边快记浮标",
            note = "在勾选的支付应用内边缘显示可拖动小圆钮，点一下立刻截屏识图；离开自动隐藏。",
            checked = floatingTrigger,
            enabled = enabled
        ) { next ->
            floatingTrigger = next
            AutoBookkeepingPrefs.setFloatingTriggerEnabled(context, next)
        }
        AiSwitchRow(
            title = "支付结果页自动截屏识图",
            note = "切入已知付款成功或账单详情页时自动截屏交视觉 AI（非交易页自动静默，带窗口防重冷却）。",
            checked = autoCapture,
            enabled = enabled
        ) { next ->
            autoCapture = next
            AutoBookkeepingPrefs.setAutoCaptureEnabled(context, next)
        }
        SettingRow(
            title = "下拉控制中心快捷磁贴",
            note = "在系统控制中心编辑并添加「记元识图」，在任意 App 画面下拉轻点即可截屏记账。",
            value = "推荐",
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
            note = "默认关闭，需开启通知读取；覆盖银行短信与主流银行官方 App，过滤验证码与广告后交 AI 提取。",
            checked = smsEnabled,
            enabled = enabled && notifGranted
        ) { next ->
            smsEnabled = next
            AutoBookkeepingPrefs.setSmsEnabled(context, next)
        }
    }

    SettingGroup {
        SettingRow("预览悬浮确认卡片", note = "用示例数据看看卡片效果，不会入账。") {
            if (!enabled || !a11yGranted || !AutoBookkeeping.showPreviewOverlay(model.origoUser)) {
                localPreview = VisionOverlayState(
                    initialMode = OverlayMode.Ready(AutoBookkeeping.demoVisionResult(model.origoUser)),
                    preview = true
                ).apply { visible = true }
            }
        }
    }
    if (enabled && islandAllowed) {
        SettingGroup {
            SettingRow("预览实时动态", note = "用示例数据看看胶囊效果，不会入账。") {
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
    SettingNote("使用你在「设置 → AI 模型」中排好的识图模型优先级与自动回退规则，默认记入个人账本。也支持直接用「系统分享 → 记元」识别相册截图。")

    localPreview?.let { previewState ->
        Dialog(
            onDismissRequest = { localPreview = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                Modifier.fillMaxWidth().clickable { localPreview = null }.padding(vertical = 24.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                VisionOverlayCard(
                    state = previewState,
                    onCategoryPick = { previewState.category = it },
                    onSelectDraft = {},
                    onSaveCurrent = {
                        model.toast = "预览已确认，未写入账本"
                        localPreview = null
                    },
                    onEditDraft = { _, _ -> localPreview = null },
                    onKeepDuplicate = { localPreview = null },
                    onCancelDuplicate = { localPreview = null },
                    onRetry = { localPreview = null },
                    onOpenApp = { localPreview = null },
                    onDismiss = { localPreview = null }
                )
            }
        }
    }
}
