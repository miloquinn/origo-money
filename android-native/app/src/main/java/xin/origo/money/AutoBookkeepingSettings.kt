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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.theme.MochiTheme

internal val AutoBookIcon = settingIcon(
    "autobook",
    "M13 3L5 14h6l-1 7 8-11h-6l1-7Z"
)

internal fun autoBookkeepingStatus(context: Context): String {
    val enabled = AutoBookkeepingPrefs.isEnabled(context)
    val a11y = AutoBookkeeping.isAccessibilityEnabled(context)
    val notif = AutoBookkeeping.isNotificationListenerEnabled(context)
    return when {
        enabled && (a11y || notif) -> "已开启"
        enabled -> "待授权"
        else -> "未开启"
    }
}

@Composable
fun AutoBookkeepingSettings(model: MoneyModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember { mutableStateOf(AutoBookkeepingPrefs.isEnabled(context)) }
    var a11yGranted by remember { mutableStateOf(AutoBookkeeping.isAccessibilityEnabled(context)) }
    var notifGranted by remember { mutableStateOf(AutoBookkeeping.isNotificationListenerEnabled(context)) }
    var postNotifGranted by remember { mutableStateOf(AutoBookkeeping.hasPostNotificationsPermission(context)) }
    var apps by remember { mutableStateOf(AutoBookkeepingPrefs.enabledApps(context)) }
    var smsEnabled by remember { mutableStateOf(AutoBookkeepingPrefs.isSmsEnabled(context)) }
    var localPreview by remember { mutableStateOf<OverlayState?>(null) }

    val requestPostNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        postNotifGranted = ok || AutoBookkeeping.hasPostNotificationsPermission(context)
        if (!postNotifGranted) model.toast = "未允许通知提醒，锁屏捕获将无法弹出提示"
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                a11yGranted = AutoBookkeeping.isAccessibilityEnabled(context)
                notifGranted = AutoBookkeeping.isNotificationListenerEnabled(context)
                postNotifGranted = AutoBookkeeping.hasPostNotificationsPermission(context)
                enabled = AutoBookkeepingPrefs.isEnabled(context)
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
        SwitchRow(
            title = "启用自动记账",
            note = "检测到付款成功后弹出确认卡片，点按后才入账。",
            checked = enabled,
            onToggle = { next ->
                enabled = next
                AutoBookkeepingPrefs.setEnabled(context, next)
                if (next && Build.VERSION.SDK_INT >= 33 && !postNotifGranted) {
                    requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )
        SettingRow(
            title = "无障碍服务",
            note = "识别付款成功页、转账、发红包与退款详情。",
            value = when {
                !a11yGranted -> "未授权"
                enabled && AutoBookkeeping.serviceRunning -> "运行中"
                enabled -> "已开启"
                else -> "已暂停"
            },
            onClick = ::openAccessibility
        )
        SettingRow(
            title = "通知读取（推荐）",
            note = "补充捕获免密扣款、微信支付凭证与支付宝交易提醒，不读普通聊天。",
            value = when {
                !notifGranted -> "未授权"
                enabled && AutoBookkeeping.notificationRunning -> "运行中"
                enabled -> "已开启"
                else -> "已暂停"
            },
            onClick = ::openNotificationAccess
        )
        if (Build.VERSION.SDK_INT >= 33 && notifGranted && !postNotifGranted) {
            SettingRow(
                title = "允许记账提醒通知",
                note = "锁屏或未开无障碍时用于弹出点按记账提醒（锁屏隐藏金额与商户）。",
                value = "去开启",
                onClick = { requestPostNotif.launch(Manifest.permission.POST_NOTIFICATIONS) }
            )
        }
    }

    if (!a11yGranted || !notifGranted) {
        Notice("仅在勾选的支付应用与支付通知内本机识别，不上传页面或通知原文，不读取密码框，也不会自动保存。")
        if (!a11yGranted) {
            PrimaryButton("前往系统无障碍开启", Modifier.fillMaxWidth()) { openAccessibility() }
        } else {
            SecondaryButton("前往开启通知读取", Modifier.fillMaxWidth()) { openNotificationAccess() }
        }
        SettingGroup {
            SettingRow(
                title = "打开应用信息",
                note = "若系统提示“受限制的设置”，请在右上角菜单中允许后再开启无障碍或通知读取。",
                onClick = ::openAppInfo
            )
        }
    }

    SettingGroup("识别范围") {
        PaymentApp.entries.forEach { app ->
            SwitchRow(
                title = app.label,
                checked = app in apps,
                enabled = enabled,
                onToggle = { next ->
                    AutoBookkeepingPrefs.setAppEnabled(context, app, next)
                    apps = AutoBookkeepingPrefs.enabledApps(context)
                }
            )
        }
        SwitchRow(
            title = "银行动账短信",
            note = "默认关闭，需开启通知读取；自动过滤验证码、退款与广告短信。",
            checked = smsEnabled,
            enabled = enabled && notifGranted,
            onToggle = { next ->
                smsEnabled = next
                AutoBookkeepingPrefs.setSmsEnabled(context, next)
            }
        )
    }

    SettingGroup {
        SettingRow("预览确认卡片", note = "用示例数据看看效果，不会入账。") {
            if (!enabled || !a11yGranted || !AutoBookkeeping.showPreviewOverlay()) {
                localPreview = OverlayState(AutoBookkeeping.demoPayment(), preview = true).apply { visible = true }
            }
        }
    }
    if (AutoBookkeeping.lastDiagnostic.isNotBlank()) {
        SettingNote("最近识别：${AutoBookkeeping.lastDiagnostic}")
    }
    SettingNote("默认记入个人账本。若主界面当前在其他账本，点“编辑”会先提醒核对所属账本。也可以继续用「分享 → 记元」识别截图。")

    localPreview?.let { previewState ->
        Dialog(
            onDismissRequest = { localPreview = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable { localPreview = null }
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                AutoBookkeepingCard(
                    state = previewState,
                    onCategoryPick = { previewState.category = it },
                    onSaveSingle = {
                        model.toast = "预览已确认，未写入账本"
                        localPreview = null
                    },
                    onSaveRefundOnly = { localPreview = null },
                    onSaveRefundBoth = { localPreview = null },
                    onKeepDuplicate = { localPreview = null },
                    onRetry = { localPreview = null },
                    onCancelDuplicate = { localPreview = null },
                    onEdit = { localPreview = null },
                    onOpenApp = { localPreview = null },
                    onDismiss = { localPreview = null }
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    note: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onToggle: (Boolean) -> Unit
) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .settingDivider(icon = false)
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Switch) { onToggle(!checked) }
            .heightIn(min = MochiListDefaults.RowMinHeight)
            .padding(horizontal = MochiListDefaults.RowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MochiTheme.textStyles.body, color = if (enabled) c.onSurface else c.onSurfaceVariant)
            if (note != null) {
                Text(note, fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant)
            }
        }
        MochiSwitch(checked, onToggle, Modifier, enabled)
    }
}
