package xin.origo.money

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import ui.feice.mochi.basic.MochiHeroIconButton
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiTabBar
import ui.feice.mochi.basic.MochiTabBarDefaults
import ui.feice.mochi.basic.MochiTabItem
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBackdrop
import ui.feice.mochi.theme.MochiGlassDefaults

class RootActivity : ComponentActivity() {
    private val model by viewModels<MoneyModel>()

    /** 界面只有中文，系统日期与时间选择器也跟着用中文。 */
    override fun attachBaseContext(base: Context) = super.attachBaseContext(
        base.createConfigurationContext(Configuration().apply { setLocale(Locale.SIMPLIFIED_CHINESE) })
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparent = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(transparent, transparent)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        // 部分厂商默认把应用限在 90Hz。申请屏幕当前分辨率下的最高刷新率，用户在系统里选的上限仍然有效。
        ContextCompat.getDisplayOrDefault(this).run {
            val top = supportedModes.filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }.maxOfOrNull { it.refreshRate }
            if (top != null) window.attributes = window.attributes.apply { preferredRefreshRate = top }
        }
        if (BuildConfig.DEBUG) model.qaOrigo = intent.getBooleanExtra("qa_origo", false)
        if (savedInstanceState == null) { receive(intent); AppIcon.finish(this, model) }
        setContent {
            val dark = isDark(model.appearance)
            SideEffect {
                // 图标跟随应用内主题；切换时不重新安装全屏布局。
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MoneyTheme(dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { CompositionLocalProvider(LocalCategoryIcons provides model.icons) { App(model) } } }
        }
    }
    override fun onResume() {
        super.onResume()
        model.wake()
        AutoBookkeeping.requestNotificationRebind(this)
        if (AutoBookkeeping.takeAccessibilityLoss(this)) model.toast = "无障碍已关闭，请到设置里重新开启"
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); receive(intent) }

    private fun receive(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(AutoBookkeeping.EXTRA_AUTO_DRAFT, false)) {
            intent.removeExtra(AutoBookkeeping.EXTRA_AUTO_DRAFT)
            model.consumeAutoDraft()
            return
        }
        if (intent.getBooleanExtra(AutoBookkeeping.EXTRA_ISLAND_DRAFT, false)) {
            intent.removeExtra(AutoBookkeeping.EXTRA_ISLAND_DRAFT)
            if (AutoBookkeeping.openIslandDraft()) model.consumeAutoDraft()
            else model.toast = "这笔已记入个人账本，可在明细里修改"
            return
        }
        if (intent.getBooleanExtra(AutoBookkeeping.EXTRA_OPEN_AUTO_SETTINGS, false)) {
            intent.removeExtra(AutoBookkeeping.EXTRA_OPEN_AUTO_SETTINGS)
            model.page = Page.Settings
            model.toast = "请先在「设置 → 自动记账」开启无障碍服务"
            return
        }
        if (intent.action != Intent.ACTION_SEND) return
        val uri = runCatching {
            val clip = intent.clipData
            if (clip != null && clip.itemCount != 1) return
            @Suppress("DEPRECATION")
            val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)
            stream ?: clip?.getItemAt(0)?.uri
        }.getOrNull() ?: return
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() || uri.authority?.substringAfterLast('@') == "$packageName.chat.camera") return
        if (intent.type?.startsWith("image/") == true) model.openScreenshot(uri)
        else model.openBill(uri)
    }
}

@Composable
private fun App(model: MoneyModel) {
    // 告诉系统什么时候真正能用了，系统据此计时并优化下次启动。
    ReportDrawnWhen { model.phase != Phase.Boot }
    when (val phase = model.phase) {
        Phase.Boot -> {
            // 本机有账本时一眨眼就好，不闪一下转圈。
            var slow by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(350); slow = true }
            Box(Modifier.fillMaxSize(), Alignment.Center) { if (slow) MochiProgressRing(null) }
        }
        is Phase.Failed -> Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.Center) { Empty("账本没有打开", phase.message) {
            ActionText({ model.logout() }) { Text("退出登录") }
            PrimaryButton("重试") { model.boot() }
        } }
        is Phase.Login -> LoginScreen(model, phase.hint)
        // 换账号或换账本后界面从头建立，不沿用之前的滚动、展开和弹窗。
        Phase.Ready -> key(model.session, model.user?.id, model.book.id) { Main(model) }
    }
    model.recoveryCode?.let { code -> RecoveryCode(code) { model.recoveryCode = null } }
}

@Composable
private fun Main(model: MoneyModel) {
    val chat = model.chatSession
    val background = MaterialTheme.colorScheme.background
    val backdrop = if (Build.VERSION.SDK_INT >= 31) rememberMochiBackdrop(background) else null
    val holder = rememberSaveableStateHolder()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    BackHandler(model.page != Page.Overview && model.editor == null && model.form == null) { model.page = Page.Overview }

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().mochiBackdropSource(backdrop)) {
            Crossfade(model.page, label = "page") { page ->
                holder.SaveableStateProvider(page) {
                    val padding = PaddingValues(bottom = bottom + 104.dp)
                    when (page) {
                        Page.Overview -> Overview(model, padding)
                        Page.Ledger -> LedgerScreen(model, padding)
                        Page.Chat -> ChatScreen(model,chat)
                        Page.Import -> ImportScreen(model, padding)
                        Page.Settings -> SettingsScreen(model, padding)
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottom + 92.dp).background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background.copy(alpha = .92f)))))
        FloatingBar(model, backdrop, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp))
        Toast(model, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 96.dp))

        var last by remember { mutableStateOf(model.editor) }
        model.editor?.let { last = it }
        AnimatedVisibility(model.editor != null, enter = slideInVertically { it / 6 } + fadeIn(), exit = slideOutVertically { it / 6 } + fadeOut()) {
            last?.let { EditorScreen(model, it) }
        }
        var lastForm by remember { mutableStateOf(model.form) }
        model.form?.let { lastForm = it }
        AnimatedVisibility(model.form != null, enter = slideInVertically { it / 6 } + fadeIn(), exit = slideOutVertically { it / 6 } + fadeOut()) {
            lastForm?.let { AccountFormScreen(model, it) }
        }
        LaunchedEffect(Unit) { model.updater.autoCheck() }
        // 正在记账或看恢复码时先不打断。
        if (model.updater.asking && model.editor == null && model.form == null && model.quickCapture == null && model.recoveryCode == null) UpdateDialog(model.updater)
        model.quickCapture?.let { session ->
            QuickCaptureDialog(model, session) { model.closeQuickCapture() }
        }
    }
}

private val tabs = listOf(Page.Overview, Page.Ledger, Page.Chat, Page.Settings)
private val tabItems = persistentListOf(
    MochiTabItem(Page.Overview.label, Icons.Overview), MochiTabItem(Page.Ledger.label, Icons.Ledger),
    MochiTabItem(Page.Chat.label, Icons.Chat), MochiTabItem(Page.Settings.label, Icons.Settings)
)

@Composable
private fun FloatingBar(model: MoneyModel, backdrop: MochiBackdrop?, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val selected = tabs.indexOf(if (model.page == Page.Import) Page.Settings else model.page)
    Row(modifier.widthIn(max = 428.dp).fillMaxWidth().padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        MochiTabBar(selected, { model.page = tabs[it] }, tabItems, Modifier.weight(1f),
            onReselect = { model.page = tabs[it] },
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = MochiTabBarDefaults.colors(container = c.surfaceContainerLow, indicator = c.primaryContainer,
                selectedContent = c.onPrimaryContainer, content = c.onSurfaceVariant),
            behavior = MochiTabBarDefaults.behavior(itemWidth = 78.dp, pressScale = 1.06f),
            backdrop = backdrop, material = if (backdrop != null) MochiGlassDefaults.Regular else null)
        MochiHeroIconButton({ model.compose() }, size = 60.dp) {
            Icon(Icons.Plus, "记一笔", Modifier.size(28.dp), tint = c.onPrimary)
        }
    }
}

@Composable
private fun Toast(model: MoneyModel, modifier: Modifier) {
    val text = model.toast
    var shown by remember { mutableStateOf("") }
    if (text != null) shown = text
    LaunchedEffect(text) { if (text != null) { delay(2800); model.toast = null } }
    AnimatedVisibility(text != null, modifier.padding(horizontal = 24.dp), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp) {
            Text(shown, Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, fontWeight = FontWeight.Medium)
        }
    }
}
