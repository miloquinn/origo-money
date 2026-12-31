package xin.origo.money

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.toPersistentList
import ui.feice.mochi.basic.*
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.effect.mask.MochiFadeEdges
import ui.feice.mochi.effect.mask.mochiProgressiveBlur
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiColorScheme
import ui.feice.mochi.theme.MochiTheme

/** Material 角色之外的数据色。series 是分类图的固定顺序，相邻两色经过色觉障碍校验，改动要重新校验。 */
@Immutable
class Tones(val dark: Boolean, val mark: Color, val markSoft: Color, val track: Color, val clayText: Color, val series: List<Color>, val rest: Color, val warnSoft: Color, val warnInk: Color)

private val LightTones = Tones(false, Color(0xFFCF6F4B), Color(0xFFE6D3C6), Color(0xFFF1EFE7), Color(0xFFA04526),
    listOf(Color(0xFFCF6F4B), Color(0xFF2F7FC4), Color(0xFFD39A1C), Color(0xFF8A4AA0), Color(0xFF0F9D88)), Color(0xFFB9B5A7), Color(0xFFF6ECD2), Color(0xFF6F500F))
private val DarkTones = Tones(true, Color(0xFFD97757), Color(0xFF655047), Color(0xFF393835), Color(0xFFEB9D82),
    listOf(Color(0xFFD97757), Color(0xFF4A94D8), Color(0xFFBF8D1F), Color(0xFFA96BC4), Color(0xFF17A08A)), Color(0xFF7A776E), Color(0xFF41371F), Color(0xFFE8C77F))
val LocalTones = staticCompositionLocalOf { LightTones }

private val Light = lightColorScheme(
    primary = Color(0xFFB85733), onPrimary = Color.White, primaryContainer = Color(0xFFF6E6DD), onPrimaryContainer = Color(0xFF7D3219),
    secondary = Color(0xFF69665D), onSecondary = Color.White, secondaryContainer = Color(0xFFEFEDE4), onSecondaryContainer = Color(0xFF1A1918),
    tertiary = Color(0xFF6F500F), background = Color(0xFFFAF9F5), onBackground = Color(0xFF1A1918),
    surface = Color(0xFFFAF9F5), onSurface = Color(0xFF1A1918), surfaceVariant = Color(0xFFEFEDE4), onSurfaceVariant = Color(0xFF69665D),
    surfaceTint = Color(0xFFFAF9F5), inverseSurface = Color(0xFF1F1E1D), inverseOnSurface = Color(0xFFFAF9F5), inversePrimary = Color(0xFFEB9D82),
    error = Color(0xFFA32036), onError = Color.White, errorContainer = Color(0xFFF8E4E5), onErrorContainer = Color(0xFF7D1226),
    outline = Color(0xFFB9B5A7), outlineVariant = Color(0xFFE6E3D8),
    surfaceBright = Color.White, surfaceDim = Color(0xFFEFEDE4), surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF7F5EF), surfaceContainerHigh = Color(0xFFF4F2EA), surfaceContainerHighest = Color(0xFFEFEDE4))
private val Dark = darkColorScheme(
    primary = Color(0xFFD97757), onPrimary = Color(0xFF1F1E1D), primaryContainer = Color(0xFF4A332A), onPrimaryContainer = Color(0xFFF4C9B8),
    secondary = Color(0xFFB3AFA3), onSecondary = Color(0xFF1F1E1D), secondaryContainer = Color(0xFF4A4945), onSecondaryContainer = Color(0xFFF5F4EE),
    tertiary = Color(0xFFE8C77F), background = Color(0xFF262624), onBackground = Color(0xFFF5F4EE),
    surface = Color(0xFF262624), onSurface = Color(0xFFF5F4EE), surfaceVariant = Color(0xFF3B3A37), onSurfaceVariant = Color(0xFFB3AFA3),
    surfaceTint = Color(0xFF262624), inverseSurface = Color(0xFFF5F4EE), inverseOnSurface = Color(0xFF1F1E1D), inversePrimary = Color(0xFFB85733),
    error = Color(0xFFF29AA3), onError = Color(0xFF3B0A14), errorContainer = Color(0xFF472A2E), onErrorContainer = Color(0xFFF9D0D4),
    outline = Color(0xFF706D65), outlineVariant = Color(0xFF403F3B),
    surfaceBright = Color(0xFF3B3A37), surfaceDim = Color(0xFF1F1E1D), surfaceContainerLowest = Color(0xFF1F1E1D), surfaceContainerLow = Color(0xFF30302E),
    surfaceContainer = Color(0xFF333230), surfaceContainerHigh = Color(0xFF383734), surfaceContainerHighest = Color(0xFF3F3E3A))

@Composable
fun isDark(appearance: Int) = when (appearance) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }

@Composable
fun MoneyTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTones provides if (dark) DarkTones else LightTones) {
        // 图表和平台选择器与 Mochi 使用同一套颜色。系统栏由 Activity 管理。
        val c = if (dark) Dark else Light
        val palette = remember(dark) {
            MochiColorScheme(
                isDark = dark, shadow = Color.Black,
                primary = c.primary, onPrimary = c.onPrimary, primaryContainer = c.primaryContainer,
                onPrimaryContainer = c.onPrimaryContainer, inversePrimary = c.inversePrimary, secondary = c.secondary,
                onSecondary = c.onSecondary, secondaryContainer = c.secondaryContainer, onSecondaryContainer = c.onSecondaryContainer,
                tertiary = c.tertiary, onTertiary = c.onTertiary, tertiaryContainer = c.tertiaryContainer,
                onTertiaryContainer = c.onTertiaryContainer, background = c.background, onBackground = c.onBackground,
                surface = c.surface, onSurface = c.onSurface, surfaceVariant = c.surfaceVariant,
                onSurfaceVariant = c.onSurfaceVariant, surfaceTint = c.surfaceTint, inverseSurface = c.inverseSurface,
                inverseOnSurface = c.inverseOnSurface, error = c.error, onError = c.onError,
                errorContainer = c.errorContainer, onErrorContainer = c.onErrorContainer, outline = c.outline,
                outlineVariant = c.outlineVariant, scrim = c.scrim, surfaceBright = c.surfaceBright,
                surfaceDim = c.surfaceDim, surfaceContainerLowest = c.surfaceContainerLowest, surfaceContainerLow = c.surfaceContainerLow,
                surfaceContainer = c.surfaceContainer, surfaceContainerHigh = c.surfaceContainerHigh, surfaceContainerHighest = c.surfaceContainerHighest
            )
        }
        MaterialTheme(colorScheme = c) {
            MochiTheme(colors = palette, systemBarAppearance = false, content = content)
        }
    }
}

val Serif = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium, letterSpacing = (-0.5).sp)
const val Tabular = "tnum"

/* 图标与网页同一套线条 */
internal fun line(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

object Icons {
    val Address = line("address", "M9.5 14.5l5-5M8.5 9.5l-3 3a4.25 4.25 0 0 0 6 6l3-3M15.5 14.5l3-3a4.25 4.25 0 0 0-6-6l-3 3")
    val Connection = line("connection", "M3.5 12h4L10 5l4 14 2.5-7h4")
    val Host = line("host", "M5 4.5h14a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1M5 13.5h14a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1M7.5 7.5h.1M7.5 16.5h.1")

    val Overview = line("overview", "M6 3.75h11.25a1.5 1.5 0 0 1 1.5 1.5v13.5a1.5 1.5 0 0 1-1.5 1.5H6a1.75 1.75 0 0 1-1.75-1.75v-13A1.75 1.75 0 0 1 6 3.75ZM8.25 3.75v16.5M11.75 8.5h3.75M11.75 12h3.75")
    val Ledger = line("ledger", "M4.5 6.5h9M4.5 12h7M4.5 17.5h9M17 6.5h2.5M15 12h4.5M17 17.5h2.5")
    val Chat = line("chat","M4 4h16a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1h-9l-6 4v-4H4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1M7 9h10M7 13h6")
    val Import = line("import", "M12 3.75v10.5M7.75 10.25 12 14.5l4.25-4.25M4.5 15.75v2.5a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-2.5")
    val Settings = line("settings", "M4 7.5h8.5M17.5 7.5H20M4 16.5h2.5M11.5 16.5H20M12.5 7.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M6.5 16.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0")
    val Plus = line("plus", "M12 5v14M5 12h14")
    val Left = line("left", "m14.5 5.5-6.5 6.5 6.5 6.5")
    val Right = line("right", "m9.5 5.5 6.5 6.5-6.5 6.5")
    val Down = line("down", "m7 9.75 5 5 5-5")
    val Search = line("search", "M4.75 10.75a6 6 0 1 0 12 0a6 6 0 1 0-12 0M15.25 15.25l4.5 4.5")
    val Close = line("close", "m6 6 12 12M18 6 6 18")
    val Check = line("check", "m5 12.5 4.5 4.5L19 7.5")
    val Edit = line("edit", "M4.5 19.5l1-4L16 5l3 3L8.5 18.5ZM14 7l3 3")
    val Copy = line("copy", "M9 9h10.5v10.5H9ZM15 9V4.5H4.5V15H9")
    val Shop = line("shop", "M4.5 10v9.5h15V10M3.5 9 5.5 4.5h13L20.5 9a2.85 2.85 0 0 1-5.65 0 2.85 2.85 0 0 1-5.7 0A2.85 2.85 0 0 1 3.5 9ZM10 19.5V14.5h4v5")
    val Clock = line("clock", "M3.75 12a8.25 8.25 0 1 0 16.5 0a8.25 8.25 0 1 0-16.5 0M12 7.25V12l3 2")
    val Note = line("note", "M4.5 6.5h15M4.5 12h15M4.5 17.5h9")
    val Out = line("out", "M7 17 17 7M8.5 7H17v8.5")
    val In = line("in", "M17 7 7 17M15.5 17H7V8.5")
    val File = line("file", "M13.5 3.75H7a1.75 1.75 0 0 0-1.75 1.75v13A1.75 1.75 0 0 0 7 20.25h10a1.75 1.75 0 0 0 1.75-1.75V9ZM13.5 3.75V9h5.25M8.75 13h6.5M8.75 16.5h4")
}

/* 共享组件 */
val CardShape = MochiRoundedRectangle(26.dp)

@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, padding: PaddingValues = PaddingValues(18.dp), content: @Composable ColumnScope.() -> Unit) {
    MochiSurface(modifier.fillMaxWidth(), shape = CardShape, color = MochiTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(padding)) {
            if (title != null) Text(title, Modifier.padding(bottom = 14.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, compact: Boolean = false, onClick: () -> Unit) {
    MochiButton(onClick, modifier, enabled = enabled && !busy, minHeight = if (compact) 44.dp else 52.dp,
        contentPadding = PaddingValues(horizontal = if (compact) 18.dp else 24.dp, vertical = 8.dp)) {
        if (busy) MochiProgressRing(null, size = 20.dp, strokeWidth = 2.dp, color = MochiTheme.colorScheme.onSurfaceVariant)
        else Text(text, color = if (enabled) MochiTheme.colorScheme.onPrimary else MochiTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    MochiButton(onClick, modifier, enabled, style = MochiButtonStyle.Tonal, minHeight = 50.dp) {
        Text(text, color = MochiTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
    }
}

/** 全应用统一的边到边渐进模糊悬浮顶栏容器：内容从顶部模糊栏与底部玻璃栏后方完整穿出。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FloatingBarViewport(
    offset: () -> Int,
    header: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    body: @Composable (Dp) -> Unit
) {
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.background
    val safe = WindowInsets.safeDrawing
    val top = safe.asPaddingValues().calculateTopPadding()
    var headerHeight by remember(density) { mutableStateOf(52.dp) }
    val inset = top + headerHeight
    val blur = Build.VERSION.SDK_INT >= 31

    @Composable
    fun ContentLayer() {
        val material = if (blur) Modifier.mochiProgressiveBlur(MochiFadeEdges(top = inset + 20.dp), 20.dp) else Modifier
        Box(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val height = inset.toPx()
                    val feather = 18.dp.toPx()
                    val reach = height + feather
                    val fade = Brush.verticalGradient(
                        0f to color.copy(alpha = if (blur) .89f else 1f),
                        (height - 16.dp.toPx()).coerceAtLeast(0f) / reach to color.copy(alpha = if (blur) .69f else .99f),
                        height / reach to color.copy(alpha = .44f),
                        1f to color.copy(alpha = 0f),
                        endY = reach
                    )
                    onDrawWithContent {
                        drawContent()
                        val pixels = offset()
                        if (pixels > 0) {
                            drawRect(fade, size = size.copy(height = reach), alpha = (pixels / feather).coerceAtMost(1f))
                        }
                    }
                }
                .then(material),
            contentAlignment = Alignment.TopCenter
        ) { body(inset) }
    }

    Box(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter
    ) {
        if (onRefresh != null) {
            val refresh = rememberPullToRefreshState()
            PullToRefreshBox(
                refreshing,
                onRefresh,
                Modifier.fillMaxSize(),
                state = refresh,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = inset),
                        isRefreshing = refreshing,
                        state = refresh
                    )
                }
            ) { ContentLayer() }
        } else {
            ContentLayer()
        }
        // 顶栏空隙也参与命中，防止点到背后滚过的内容。
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = top)
                .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
            horizontalAlignment = Alignment.CenterHorizontally,
            content = header
        )
    }
}

/** 一级页面共用标题基线。标题和尾部操作各自保留独立触控区。 */
@Composable
internal fun PageBar(
    title: String,
    modifier: Modifier = Modifier,
    minHeight: Dp = 52.dp,
    actions: @Composable RowScope.() -> Unit = {}
) {
    PageBar(modifier, minHeight = minHeight, leading = {
        Text(title, Modifier.weight(1f, fill = false).semantics { heading() },
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }, actions = actions)
}

/** 二级页面共用悬浮顶栏，与 MonthBar / PageBar 保持一致高度、字阶与留白。 */
@Composable
internal fun SubPageBar(
    title: String,
    back: () -> Unit,
    modifier: Modifier = Modifier,
    backLabel: String = "返回",
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    PageBar(
        modifier = modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp),
        minHeight = 52.dp,
        leading = {
            Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
                ActionIcon(back) { Icon(Icons.Left, backLabel, Modifier.size(20.dp)) }
                Column(Modifier.weight(1f, fill = false).padding(end = 8.dp)) {
                    Text(
                        title,
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        actions = actions
    )
}

@Composable
internal fun PageBar(
    modifier: Modifier,
    minHeight: Dp = 52.dp,
    leading: @Composable RowScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    Row(modifier.fillMaxWidth().heightIn(min = minHeight), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        leading()
        actions()
    }
}

@Composable
internal fun ActionIcon(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    MochiIconButton(onClick, modifier, enabled, style = MochiButtonStyle.Text, size = 48.dp) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) MochiTheme.colorScheme.onSurface else MochiTheme.colorScheme.outline, content = content)
    }
}

@Composable
internal fun ActionText(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp), content: @Composable RowScope.() -> Unit) {
    MochiButton(onClick, modifier, enabled, style = MochiButtonStyle.Text, minHeight = 44.dp, contentPadding = contentPadding) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) LocalTones.current.clayText else MochiTheme.colorScheme.outline) { content() }
    }
}

@Composable
fun Notice(text: String, error: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    val ink = if (error) c.onErrorContainer else t.warnInk
    Row(Modifier.fillMaxWidth().clip(MochiRoundedRectangle(16.dp)).background(if (error) c.errorContainer else t.warnSoft).padding(start = 16.dp, end = 6.dp).heightIn(min = 50.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, Modifier.weight(1f).padding(vertical = 12.dp), color = ink, style = MaterialTheme.typography.bodyMedium)
        if (action != null) ActionText(onAction) { Text(action, color = ink, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
fun Empty(title: String, text: String, actions: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Overview, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge.merge(Serif))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { actions() }
    }
}

/** 只读视图的范围切换可滑动。 */
@Composable
fun Segments(options: List<String>, selected: Int, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, pick: (Int) -> Unit) {
    val c = MochiTheme.colorScheme
    MochiSegmentedControl(selected, pick, remember(options) { options.toPersistentList() },
        modifier, enabled,
        colors = MochiSegmentedDefaults.colors().copy(
            track = c.surfaceContainerHighest, thumb = if (c.isDark) lerp(c.secondaryContainer, c.outline, .4f) else c.surfaceBright,
            selectedContent = LocalTones.current.clayText, content = c.onSurfaceVariant
        ),
        behavior = MochiSegmentedBehavior(height = 46.dp,
            segmentPadding = 7.dp, pressScale = 1.05f))
}

/** 影响写入或发送目标的选项只接受点按。大字号放不下时改为纵向。 */
@Composable
internal fun TapChoices(options: List<String>, selected: Int, enabled: Boolean = true, pick: (Int) -> Unit) {
    val c = MochiTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val need = options.maxOf { it.length } * 15 * LocalDensity.current.fontScale + 16
        val stacked = maxWidth.value < need * options.size
        @Composable fun choice(i: Int, modifier: Modifier) {
            val on = i == selected
            val ink = if (on) LocalTones.current.clayText else c.onSurfaceVariant
            val shape = if (stacked) MochiRoundedRectangle(16.dp) else CircleShape
            val fill by androidx.compose.animation.animateColorAsState(
                if (on) c.surfaceContainerLow else Color.Transparent, label = "choice")
            Box(modifier.clip(shape).background(fill)
                .selectable(on, null, mochiPressIndication(shape), enabled, Role.RadioButton) { pick(i) }
                .heightIn(min = 44.dp).padding(vertical = 6.dp), Alignment.Center) {
                Text(options[i], fontSize = 15.sp, color = ink, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
        MochiSurface(Modifier.fillMaxWidth().selectableGroup(), color = c.surfaceContainerHighest,
            shape = if (stacked) CardShape else CircleShape) {
            if (stacked) Column(Modifier.padding(4.dp)) {
                options.indices.forEach { choice(it, Modifier.fillMaxWidth()) }
            } else Row(Modifier.fillMaxWidth().padding(4.dp)) {
                options.indices.forEach { choice(it, Modifier.weight(1f)) }
            }
        }
    }
}
