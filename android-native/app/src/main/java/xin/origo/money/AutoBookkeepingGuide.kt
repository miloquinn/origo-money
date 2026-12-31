package xin.origo.money

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.effect.glow.mochiPressIndication

internal enum class GuideStep(val title: String, val note: String) {
    Access("开启无障碍", "付款后识别金额，不读密码"),
    Island("打开流体云", "在系统页打开「实时动态」开关"),
    Alive("防止被系统关闭", "允许自启动，锁定最近任务"),
    Preview("看一次预览", "用示例走一遍，不会入账")
}

/** 教程各步的完成情况。自启动和任务锁定应用读不到，由用户自己确认。 */
internal data class GuideProgress(
    val access: Boolean,
    val islandSupported: Boolean,
    val island: Boolean,
    val alive: Boolean,
    val previewed: Boolean
) {
    val steps: List<GuideStep> get() = GuideStep.entries.filter { it != GuideStep.Island || islandSupported }
    fun done(step: GuideStep): Boolean = when (step) {
        GuideStep.Access -> access
        GuideStep.Island -> island
        GuideStep.Alive -> alive
        GuideStep.Preview -> previewed
    }
    val finished: Int get() = steps.count(::done)
    val current: GuideStep? get() = steps.firstOrNull { !done(it) }

    companion object {
        fun read(context: Context) = GuideProgress(
            access = AutoBookkeepingPrefs.isEnabled(context) && AutoBookkeeping.isAccessibilityEnabled(context),
            islandSupported = LiveIsland.supported(),
            island = LiveIsland.allowed(context),
            alive = AutoBookkeepingPrefs.isKeepAliveDone(context),
            previewed = AutoBookkeepingPrefs.isPreviewed(context)
        )
    }
}

internal fun openAppInfo(context: Context): Boolean = try {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    true
} catch (_: ActivityNotFoundException) {
    false
}

internal fun openAccessibilitySettings(context: Context): Boolean = try {
    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    true
} catch (_: ActivityNotFoundException) {
    false
}

/** 自动记账页顶部的入口，没设完时才显示成卡片。 */
@Composable
internal fun GuideEntry(progress: GuideProgress, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(CardShape)
            .background(Brush.linearGradient(listOf(c.primaryContainer, c.surfaceContainerLow)))
            .border(0.8.dp, c.outlineVariant, CardShape)
            .clickable(null, mochiPressIndication(CardShape), role = Role.Button, onClick = open)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(c.primary), Alignment.Center) {
            Icon(AutoBookIcon, null, Modifier.size(24.dp), tint = c.onPrimary)
        }
        Column(Modifier.weight(1f)) {
            Text("新手教程", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
            Text("已完成 ${progress.finished} / ${progress.steps.size}，继续设置", fontSize = 14.sp, color = LocalTones.current.clayText)
        }
        Icon(Icons.Right, null, Modifier.size(18.dp), tint = LocalTones.current.clayText)
    }
}

@Composable
internal fun AutoBookkeepingGuide(model: MoneyModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var progress by remember { mutableStateOf(GuideProgress.read(context)) }
    var showCard by remember { mutableStateOf(false) }
    // 系统弹窗期间页面可能重建，要记住是哪一步在等结果。
    var asking by rememberSaveable { mutableStateOf<GuideStep?>(null) }
    var visitedAlive by rememberSaveable { mutableStateOf(false) }
    fun refresh() { progress = GuideProgress.read(context) }
    LaunchedEffect(Unit) { AutoBookkeepingPrefs.setGuideSeen(context) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun openIsland() {
        LiveIsland.retry()
        if (!LiveIsland.openSettings(context)) model.toast = "无法打开系统通知设置"
    }
    fun openAccess() {
        if (!AutoBookkeeping.isAccessibilityEnabled(context) && !openAccessibilitySettings(context)) model.toast = "无法打开系统无障碍设置"
    }
    val requestNotification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val step = asking
        asking = null
        when {
            step == GuideStep.Access -> openAccess()
            step != GuideStep.Island -> Unit
            AutoBookkeeping.hasPostNotificationsPermission(context) -> openIsland()
            else -> {
                // 没有通知权限时，实时动态开关打开了也不起作用。
                model.toast = "请先允许记元发送通知"
                LiveIsland.openNotificationSettings(context)
            }
        }
        refresh()
    }
    fun ask(step: GuideStep) {
        asking = step
        requestNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun act(step: GuideStep) {
        when (step) {
            GuideStep.Access -> {
                AutoBookkeepingPrefs.setEnabled(context, true)
                // 有流体云那一步时在那里要通知权限，没有就在这里要，锁屏提醒会用到。
                if (progress.islandSupported || AutoBookkeeping.hasPostNotificationsPermission(context)) openAccess() else ask(step)
            }
            GuideStep.Island ->
                if (AutoBookkeeping.hasPostNotificationsPermission(context)) openIsland()
                else ask(step)
            GuideStep.Alive ->
                if (visitedAlive) AutoBookkeepingPrefs.setKeepAliveDone(context)
                else if (openAppInfo(context)) visitedAlive = true
                else model.toast = "无法打开应用信息"
            GuideStep.Preview -> {
                if (!LiveIsland.preview(context) { showCard = true }) showCard = true
                AutoBookkeepingPrefs.setPreviewed(context)
            }
        }
        refresh()
    }

    GuideHero()
    GuideBar(progress)
    SettingGroup {
        progress.steps.forEachIndexed { index, step ->
            val done = progress.done(step)
            GuideRow(
                number = index + 1,
                step = step,
                done = done,
                current = step == progress.current,
                button = when (step) {
                    GuideStep.Access -> if (done) "已开启" else "去开启"
                    GuideStep.Island -> if (done) "已打开" else "去打开"
                    GuideStep.Alive -> if (done) "已设置" else if (visitedAlive) "我设好了" else "去设置"
                    GuideStep.Preview -> if (done) "再看一次" else "看预览"
                }
            ) { act(step) }
        }
    }
    SettingNote(
        if (progress.current == null) "都设好了，可以付一笔小额试试。认错了，点「修改这笔」就能改。"
        else "认错了也没关系，点「修改这笔」就能改。"
    )
    if (showCard) PreviewCardDialog(model) { showCard = false }
    if (!progress.access) SettingNote("系统提示「受限制的设置」时，先到应用信息右上角菜单里允许，再开启无障碍。")
}

private val PayIcon = settingIcon(
    "pay",
    "M7 3.5h10A1.5 1.5 0 0 1 18.5 5v14a1.5 1.5 0 0 1-1.5 1.5H7A1.5 1.5 0 0 1 5.5 19V5A1.5 1.5 0 0 1 7 3.5ZM9 7.5l3 4 3-4M12 11.5v5M9.5 12h5M9.5 14.3h5"
)

/** 一眼看懂会发生什么：付款、识别、记好。 */
@Composable
private fun GuideHero() {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(c.primaryContainer).padding(horizontal = 14.dp, vertical = 20.dp)
            .clearAndSetSemantics { contentDescription = "正常付款，记元自动识别金额，然后记好" },
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            HeroItem("正常付款", Modifier.weight(1f)) { Icon(PayIcon, null, Modifier.size(28.dp), tint = c.onPrimaryContainer) }
            Icon(Icons.Right, null, Modifier.size(16.dp), tint = c.onPrimaryContainer.copy(alpha = .4f))
            HeroItem("自动识别", Modifier.weight(1f)) { Capsule(null, "识别中") }
            Icon(Icons.Right, null, Modifier.size(16.dp), tint = c.onPrimaryContainer.copy(alpha = .4f))
            HeroItem("记好了", Modifier.weight(1f)) { Capsule(shapes[CategoryGroup.Food], "¥18.50") }
        }
        Text("付款照常，记账交给记元", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.onPrimaryContainer, textAlign = TextAlign.Center)
    }
}

@Composable
private fun HeroItem(label: String, modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.height(44.dp), Alignment.Center) { content() }
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = TextAlign.Center)
    }
}

/** 示意状态栏胶囊，深浅色下都是黑底。字号固定，免得大字时撑破示意图。 */
@Composable
private fun Capsule(icon: ImageVector?, text: String) {
    val fixed = with(LocalDensity.current) { 12.dp.toSp() }
    Row(
        Modifier.clip(CircleShape).background(Color.Black).padding(start = 8.dp, end = 10.dp).height(28.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(14.dp), tint = Color(CategoryTone.Clay.darkInk))
        else Icon(painterResource(R.drawable.ic_coin), null, Modifier.size(24.dp), tint = Color.White)
        Text(text, fontSize = fixed, lineHeight = fixed, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
    }
}

@Composable
private fun GuideBar(progress: GuideProgress) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("已完成 ${progress.finished} / ${progress.steps.size}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(c.surfaceContainerHighest)) {
            Box(Modifier.fillMaxWidth(progress.finished.toFloat() / progress.steps.size).height(6.dp).clip(CircleShape).background(c.primary))
        }
    }
}

@Composable
private fun GuideRow(number: Int, step: GuideStep, done: Boolean, current: Boolean, button: String, act: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val large = LocalDensity.current.fontScale > 1.3f
    val sage = Color(if (LocalTones.current.dark) CategoryTone.Sage.darkInk else CategoryTone.Sage.ink)
    val spoken = Modifier.semantics { contentDescription = "${step.title}，$button" }
    val action = @Composable {
        // 预览可以反复看，其余完成后只显示状态。
        if (done && step != GuideStep.Preview) Text(button, fontSize = 14.sp, color = sage, maxLines = 1)
        else if (current) PrimaryButton(button, spoken, compact = true, onClick = act)
        else MochiButton(act, spoken, style = MochiButtonStyle.Tonal, minHeight = 44.dp) {
            Text(button, color = c.onSurface, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
    Row(
        Modifier.settingDivider(icon = false).fillMaxWidth().background(if (current) c.primaryContainer.copy(alpha = .3f) else Color.Transparent)
            .heightIn(min = 76.dp).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (done) sage else if (current) c.primaryContainer else c.surfaceContainerHighest)
                .clearAndSetSemantics { if (done) contentDescription = "已完成" },
            Alignment.Center
        ) {
            if (done) Icon(Icons.Check, null, Modifier.size(16.dp), tint = c.surfaceContainerLow)
            else Text("$number", fontSize = with(LocalDensity.current) { 14.dp.toSp() }, fontWeight = FontWeight.SemiBold, color = if (current) c.onPrimaryContainer else c.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(step.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
            Text(step.note, fontSize = 13.sp, lineHeight = 18.sp, color = c.onSurfaceVariant)
            if (large) Box(Modifier.padding(top = 6.dp)) { action() }
        }
        if (!large) action()
    }
}
