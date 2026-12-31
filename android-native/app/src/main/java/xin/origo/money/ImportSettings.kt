package xin.origo.money

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick as clickLabel
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiAvatar
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.mochiListDivider
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.shape.mochiFocusRing
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

@Composable
private fun Screen(title: String, padding: PaddingValues, gap: Dp = 14.dp, back: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    // 全页面统一走悬浮渐进模糊顶栏与边到边滚动：内容自然穿出顶栏与悬浮玻璃底栏，滚到底部时由 padding 留足操作区。
    FloatingBarViewport(
        offset = { scroll.value },
        header = {
            Box(Modifier.fillMaxWidth(), Alignment.Center) {
                if (back == null) {
                    PageBar(title, Modifier.widthIn(max = 680.dp).padding(horizontal = 20.dp))
                } else {
                    SubPageBar(title, back, Modifier.widthIn(max = 680.dp))
                }
            }
        }
    ) { inset ->
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(top = inset + 6.dp)
                    .padding(horizontal = 16.dp)
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(Modifier.widthIn(max = 680.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    content()
                }
            }
        }
    }
}

@Composable
fun ImportScreen(model: MoneyModel, padding: PaddingValues) {
    // 各家文件管理器给 CSV、XLSX 的类型不一致，这里不限类型，由后端核对内容。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.openBill(uri) }
    val choose = { picker.launch(arrayOf("*/*")) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Screen("导入账单", padding) {
        Text("导入到：${model.book.name}", Modifier.fillMaxWidth().padding(horizontal = 4.dp), color = quiet)
        when (val stage = model.importing) {
            ImportStage.Pick -> Panel(padding = PaddingValues(26.dp)) {
                Icon(Icons.File, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                Text("选择账单文件", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleLarge.merge(Serif))
                Text("选择微信支付、支付宝等导出的 CSV 或 XLSX 文件。先预览，确认后再导入。", Modifier.padding(top = 6.dp, bottom = 20.dp), color = quiet)
                PrimaryButton("选择文件", Modifier.fillMaxWidth()) { choose() }
            }
            ImportStage.Reading -> Panel { Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) { MochiProgressRing(null, Modifier.size(24.dp), strokeWidth = 2.5.dp); Text("正在核对账单") } }
            is ImportStage.Failed -> {
                Notice(stage.message, error = true)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("换一个文件") { choose() }
                    if (model.bill != null) SecondaryButton("重试") { model.preview() }
                }
            }
            is ImportStage.Preview -> Preview(model, stage, choose)
            is ImportStage.Done -> {
                Panel {
                    Text("已导入 ${stage.result.added} 笔", style = MaterialTheme.typography.titleLarge.merge(Serif))
                    if (stage.result.skipped > 0) Text("跳过 ${stage.result.skipped} 笔。", Modifier.padding(top = 4.dp), color = quiet)
                    Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        stage.month?.let { PrimaryButton("查看明细") { model.month = it; model.resetImport(); model.openLedger(Filter()) } }
                        SecondaryButton("继续导入") { model.resetImport(); choose() }
                    }
                }
                Warnings(stage.result.warnings)
            }
        }
    }
}

@Composable
private fun ColumnScope.Preview(model: MoneyModel, stage: ImportStage.Preview, choose: () -> Unit) {
    val r = stage.result; val c = MaterialTheme.colorScheme
    val count = r.added + stage.chosen.size; val skipped = r.skipped - stage.chosen.size
    Panel {
        Text(if (count > 0) "将新增 $count 笔流水" else if (r.similar.isNotEmpty()) "请核对相近流水" else "没有需要新增的流水", style = MaterialTheme.typography.titleLarge.merge(Serif))
        Text(model.bill?.name.orEmpty(), Modifier.padding(top = 4.dp), fontSize = 14.sp, color = c.onSurfaceVariant)
        if (skipped > 0) Text("跳过 $skipped 笔。", Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (count > 0) PrimaryButton("导入 $count 笔", busy = stage.busy) { model.commitImport() }
            SecondaryButton("换一个文件", enabled = !stage.busy) { choose() }
        }
    }
    stage.error?.let { Notice(it, error = true) }
    if (r.similar.isNotEmpty()) Panel(title = "${r.similar.size} 笔金额相同、时间相近") {
        Text("默认跳过。确认是另一笔时再勾选。", Modifier.padding(bottom = 6.dp), fontSize = 14.sp, color = c.onSurfaceVariant)
        for (pair in r.similar) {
            val on = pair.index in stage.chosen
            val shape = RoundedCornerShape(14.dp)
            Row(Modifier.fillMaxWidth().mochiFocusRing(shape).clip(shape).toggleable(on, null, mochiPressIndication(shape), !stage.busy, Role.Checkbox) { model.choose(pair.index, it) }.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                MochiCheckbox(on, null, enabled = !stage.busy)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(pair.item.signed, fontWeight = FontWeight.SemiBold)
                    Text("账单：${pair.item.merchant}，${pair.item.day} ${pair.item.clock}", fontSize = 14.sp)
                    Text("已有：${pair.previousMerchant}，${pair.previousTime.drop(11).take(5)}，${sourceDetail(pair.previousDevice, pair.previousSource)}", fontSize = 14.sp, color = c.onSurfaceVariant)
                }
            }
        }
    }
    Warnings(r.warnings)
    if (r.rows.isNotEmpty()) Panel(title = if (r.added > r.rows.size) "待新增的前 ${r.rows.size} 笔" else "待新增的流水") {
        r.rows.forEachIndexed { i, f ->
            if (i > 0) MochiHorizontalDivider(color = c.outlineVariant)
            Column(Modifier.padding(vertical = 10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Text(f.merchant, Modifier.weight(1f)); Text(f.signed, fontWeight = FontWeight.SemiBold) }
                Text("${f.day} ${f.clock} · ${f.kind.label} · ${f.category}", fontSize = 13.sp, color = c.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Warnings(list: List<String>) {
    if (list.isEmpty()) return
    val t = LocalTones.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.warnSoft).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${list.size} 条提醒，不影响导入", color = t.warnInk, fontWeight = FontWeight.SemiBold)
        for (w in list) Text(w, fontSize = 14.sp)
    }
}

/* 设置 */

internal fun settingIcon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
internal val SyncIcon = settingIcon("sync", "M19.5 11.5a7.5 7.5 0 0 0-13.4-4L4.5 9.25M4.5 5v4.25h4.25M4.5 12.5a7.5 7.5 0 0 0 13.4 4l1.6-1.75M19.5 19v-4.25h-4.25")
private val UpdateIcon = settingIcon("update", "M12 4v10M8 10.25 12 14.25l4-4M5 19.5h14")
private val ThemeIcon = settingIcon("theme", "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M12 4v16M12 8.5h7.1M12 12h8M12 15.5h7.1")

/** 设置里的各级页面。up 是上一级，返回时逐级退回。 */
private enum class SettingsPage(val up: SettingsPage?) {
    Home(null), Account(Home), Devices(Account), Activity(Account), Look(Home), AutoBook(Home), AutoGuide(AutoBook), Ai(Home), Mcp(Home), Server(Home);
    val depth: Int get() = if (up == null) 0 else up.depth + 1
    /** 需要读取账号详情的页面。 */
    val aboutAccount get() = this == Account || up == Account
}

/** 设置列表的配色，底色与 Panel 相同。 */
@Composable
private fun settingColors(color: Color = Color.Unspecified): MochiListColors {
    val c = MaterialTheme.colorScheme
    return MochiListDefaults.colors(container = c.surfaceContainerLow, content = color.takeOrElse { c.onSurface }, secondary = c.onSurfaceVariant, divider = c.outlineVariant,
        accent = color.takeOrElse { c.onSurfaceVariant }, destructive = c.error, chevron = c.onSurfaceVariant)
}

/** 一组设置行，行间自动画分隔线。组名写在底板外面，action 与组名同行靠右。 */
@Composable
internal fun SettingGroup(title: String? = null, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        if (title != null) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, bottom = if (action == null) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c.onSurfaceVariant)
            action?.invoke()
        }
        MochiListCard(Modifier.border(0.8.dp, c.outlineVariant, MochiRoundedRectangle(MochiListDefaults.SectionCorner)), colors = settingColors(), content = content)
    }
}

/** 自定义内容里的分隔线。SettingGroup 会自己画，不用加。 */
@Composable
internal fun SettingRule() = MochiHorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** 图标列的宽度跟随字号，与 MochiListRow 一致。 */
@Composable
private fun settingIconWidth() = with(LocalDensity.current) { MochiListDefaults.SymbolWidth.value.sp.toDp() }

/** 自定义行的分隔线从文字处开始。 */
@Composable
internal fun Modifier.settingDivider(icon: Boolean = true) = mochiListDivider(MochiListDefaults.RowPadding + if (icon) settingIconWidth() + MochiListDefaults.SymbolGap else 0.dp)

/** 组下方的一句补充。 */
@Composable
internal fun SettingNote(text: String) = Text(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp), fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** 设置里的一行。value 是右侧的短状态，note 在标题下方，长内容自动换行。 */
@Composable
internal fun SettingRow(title: String, icon: ImageVector? = null, value: String? = null, note: String? = null, noteColor: Color = Color.Unspecified,
    color: Color = Color.Unspecified, copyable: Boolean = false, trailing: ImageVector? = Icons.Right, enabled: Boolean = true, loading: Boolean = false, hint: String? = null, onClick: (() -> Unit)? = null) {
    val colors = settingColors(color)
    val large = LocalDensity.current.fontScale > 1.3f
    val end = trailing.takeIf { onClick != null }
    // MochiListRow 会截断长标题和说明。有说明或字号很大时改用可换行的版式，尺寸与它一致。
    if (note == null && !large) {
        MochiListRow(title, if (hint != null && onClick != null) Modifier.semantics { clickLabel(hint, null) } else Modifier, onClick, value = value,
            leading = icon?.let { { Icon(it, null, Modifier.size(22.dp), tint = colors.accent) } },
            trailing = end?.takeIf { it != Icons.Right }?.let { { Icon(it, null, Modifier.size(18.dp), tint = colors.secondary) } },
            chevron = end == Icons.Right, loading = loading, enabled = enabled, colors = colors)
        return
    }
    val action = if (onClick != null) Modifier.mochiFocusRing(RoundedCornerShape(MochiListDefaults.SectionCorner))
        .clickable(null, mochiPressIndication(overlay = colors.highlight, glow = Color.Transparent), enabled, onClickLabel = hint, role = Role.Button, onClick = onClick)
        else if (copyable) Modifier else Modifier.semantics(mergeDescendants = true) {}
    Row(Modifier.settingDivider(icon != null).fillMaxWidth().then(action).alpha(if (enabled) 1f else MochiDefaults.DisabledAlpha)
        .heightIn(min = MochiListDefaults.RowMinHeight).padding(horizontal = MochiListDefaults.RowPadding, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Box(Modifier.padding(end = MochiListDefaults.SymbolGap).width(settingIconWidth()), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = colors.accent) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MochiTheme.textStyles.body, color = colors.content)
            if (note != null) {
                val text = @Composable { Text(note, fontSize = 14.sp, lineHeight = 20.sp, color = noteColor.takeOrElse { colors.secondary }) }
                if (copyable) SelectionContainer { text() } else text()
            }
            // 大字时状态放到标题下方，两边都不会被挤掉。
            if (value != null && large) Text(value, fontSize = 14.sp, lineHeight = 20.sp, color = colors.secondary)
        }
        if (value != null && !large) Text(value, Modifier.padding(start = 12.dp), fontSize = 14.sp, color = colors.secondary, maxLines = 1)
        if (loading) MochiActivityIndicator(Modifier.padding(start = 8.dp), color = colors.secondary)
        if (end != null) Icon(end, null, Modifier.padding(start = 8.dp).size(18.dp), tint = colors.secondary)
    }
}

/** 设置首页只列入口和状态，细节都在下级页。 */
@Composable
fun SettingsScreen(model: MoneyModel, padding: PaddingValues) {
    var at by rememberSaveable { mutableStateOf(SettingsPage.Home) }
    val holder = rememberSaveableStateHolder()
    BackHandler(at != SettingsPage.Home && model.page == Page.Settings && model.editor == null && model.form == null) { at = at.up ?: SettingsPage.Home }
    // 在账号各级页之间来回不重复读取。
    LaunchedEffect(model.user?.id, model.user?.needsSetup, at.aboutAccount) { if (at.aboutAccount) model.loadAccount() }
    AnimatedContent(at, Modifier.fillMaxSize(), transitionSpec = {
        // 进入下级从右侧来，返回从左侧来。弹簧可以随时被下一次操作接管。
        val way = if (targetState.depth >= initialState.depth) 1 else -1
        val move = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)
        ((slideInHorizontally(move) { way * it / 4 } + fadeIn(tween(200, 40))) togetherWith (slideOutHorizontally(move) { -way * it / 4 } + fadeOut(tween(140)))) using null
    }, label = "settings") { page ->
        // 正在退场的页面不再响应点击。
        fun open(next: SettingsPage) { if (at == page) at = next }
        val back = { open(page.up ?: page) }
        holder.SaveableStateProvider(page) {
            when (page) {
                SettingsPage.Home -> SettingsHome(model, padding) { open(it) }
                SettingsPage.Account -> Screen("账号管理", padding, 20.dp, back) { AccountSettings(model, { open(SettingsPage.Devices) }) { open(SettingsPage.Activity) } }
                SettingsPage.Devices -> Screen("登录设备", padding, 20.dp, back) { DeviceSettings(model) }
                SettingsPage.Activity -> Screen("最近活动", padding, 20.dp, back) { ActivitySettings(model) }
                SettingsPage.Look -> Screen("外观与图标", padding, 20.dp, back) {
                    Panel(title = "主题") { Segments(listOf("跟随系统", "浅色", "深色"), model.appearance) { model.chooseAppearance(it) } }
                    IconPanel(model)
                }
                SettingsPage.Ai -> Screen("AI 模型", padding, 16.dp, back) { AISettingsContent(model) }
                SettingsPage.AutoBook -> Screen("自动记账", padding, 16.dp, back) { AutoBookkeepingSettings(model) { open(SettingsPage.AutoGuide) } }
                SettingsPage.AutoGuide -> Screen("新手教程", padding, 16.dp, back) { AutoBookkeepingGuide(model) }
                SettingsPage.Mcp -> Screen("MCP 接入", padding, 16.dp, back) { McpSettings(model) }
                SettingsPage.Server -> Screen("服务器", padding, 12.dp, back) { ServerSettings(model) }
            }
        }
    }
}

private val User.cardName get() = name.trim()
    .takeUnless { it.isEmpty() || (shownHandle.isNotEmpty() && '@' in it && it == username) }
    ?: shownHandle.ifEmpty { username }.ifBlank { "我的账号" }

private val avatarPattern = Regex("/api/v1/auth/users/[a-f0-9-]{36}/avatar[?]v=[1-9][0-9]{0,18}")

/** 元知头像是公开的有版本资源，不携带记元凭据，也不跟随重定向。 */
private suspend fun loadAvatar(path: String) = withContext(Dispatchers.IO) {
    if (BuildConfig.DEBUG || !avatarPattern.matches(path)) return@withContext null
    try {
        val connection = URL("https://account.origo.xin$path").openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 7000
            if (connection.responseCode != 200 || connection.contentType?.substringBefore(';') != "image/webp") return@withContext null
            connection.inputStream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
        } finally { connection.disconnect() }
    } catch (_: java.io.IOException) { null }
}

/** 最近一张头像只留在内存，换页时直接沿用，不会先闪出首字。 */
private var lastAvatar: Pair<String, androidx.compose.ui.graphics.ImageBitmap>? = null

@Composable
private fun ProfileAvatar(user: User, size: Dp, modifier: Modifier) {
    val path = user.avatarPath
    androidx.compose.runtime.key(user.id, path) {
        val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(lastAvatar?.takeIf { it.first == path }?.second) {
            if (value == null) value = loadAvatar(path)?.also { lastAvatar = path to it }
        }
        MochiAvatar(modifier.background(MaterialTheme.colorScheme.primary, CircleShape), size) {
            val picture = bitmap
            if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else {
                val name = user.cardName
                Text(name.substring(0, name.offsetByCodePoints(0, 1)).uppercase(), color = Color(0xFFFFF9EE), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** 细边和头像之间留 2dp。 */
@Composable
private fun RingedAvatar(user: User, size: Dp) {
    val c = MaterialTheme.colorScheme
    ProfileAvatar(user, size, Modifier.border(1.dp, lerp(c.outlineVariant, c.primary, .35f), CircleShape).padding(3.dp))
}

/** 账号管理顶部的头像、昵称和用户名。邮箱在下方单独一行，这里不重复。 */
@Composable
internal fun ProfileHeader(user: User) {
    val name = user.cardName.let { if (it == user.username) it.substringBefore('@').ifEmpty { it } else it }
    val account = user.shownHandle.ifEmpty { user.username }.takeUnless { it.isBlank() || '@' in it || it.equals(name, ignoreCase = true) }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        RingedAvatar(user, 84.dp)
        SelectionContainer(Modifier.padding(top = 14.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (account != null) Text("@$account", fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 设置顶部的个人资料，整卡进入账号管理。邮箱只在没有用户名时才出现。 */
@Composable
private fun ProfileCard(user: User, setup: Boolean, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val name = user.cardName
    val account = user.shownHandle.ifEmpty { user.username }
    val line = if (setup) "未设置登录账号" else account.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }?.let { if ('@' in it) it else "@$it" }
    val warm = lerp(c.surfaceContainerLow, c.primaryContainer, if (LocalTones.current.dark) .5f else .7f)
    Row(Modifier.fillMaxWidth().mochiPressDeform(.98f).mochiFocusRing(CardShape).clip(CardShape).background(Brush.linearGradient(listOf(warm, c.surfaceContainerLow))).border(0.8.dp, c.outlineVariant, CardShape)
        .clickable(null, mochiPressIndication(CardShape), onClickLabel = "账号管理", role = Role.Button, onClick = open).padding(start = 18.dp, end = 16.dp, top = 20.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        RingedAvatar(user, 64.dp)
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null) Text(line, fontSize = 14.sp, lineHeight = 20.sp, color = if (setup) LocalTones.current.warnInk else c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
    }
}

@Composable
private fun SettingsHome(model: MoneyModel, padding: PaddingValues, open: (SettingsPage) -> Unit) {
    var leaving by rememberSaveable { mutableStateOf(false) }
    Screen("设置", padding, 20.dp) {
        model.user?.let { ProfileCard(it, model.needsLogin) { open(SettingsPage.Account) } }
        SettingGroup {
            val context = androidx.compose.ui.platform.LocalContext.current
            var autoStatus by remember { mutableStateOf(autoBookkeepingStatus(context)) }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, context) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        autoStatus = autoBookkeepingStatus(context)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            SettingRow("导入账单", Icons.Import) { model.page = Page.Import }
            SettingRow("自动记账", AutoBookIcon, value = autoStatus) { open(SettingsPage.AutoBook) }
            val stale = model.stale
            SettingRow("同步", SyncIcon, value = if (model.syncing) "正在同步" else if (stale == null) "${model.syncedAt} 已同步" else "重试", note = stale, noteColor = LocalTones.current.warnInk,
                trailing = null, enabled = !model.syncing, loading = model.syncing) { model.manualRefresh() }
        }
        SettingGroup {
            var aiSummary by remember(model.session, model.user?.id, model.serverAddress) { mutableStateOf("") }
            LaunchedEffect(model.session, model.user?.id, model.serverAddress, model.aiSettingsVersion) {
                aiSummary = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    model.aiSettings().summaryLabel(AISlot.VISION, model.origoUser)
                }
            }
            SettingRow("外观与图标", ThemeIcon) { open(SettingsPage.Look) }
            SettingRow(
                "AI 模型",
                SparkIcon,
                value = aiSummary
            ) { open(SettingsPage.Ai) }
            SettingRow("MCP 接入", AgentIcon) { open(SettingsPage.Mcp) }
            SettingRow("服务器", Icons.Host, value = model.serverKind) { open(SettingsPage.Server) }
            val updater = model.updater
            SettingRow("检查更新", UpdateIcon, value = if (updater.release != null) "有新版" else "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                trailing = null, enabled = !updater.checking, loading = updater.checking) { updater.manualCheck() }
        }
        ActionText({ leaving = true }, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) { Text("退出登录", color = MaterialTheme.colorScheme.error) }
    }
    if (leaving) Confirm("退出登录？", if (model.origoLogin || model.origoUser) "再次进入需要元知邮箱和密码。没保存的内容会清除。" else if (model.user?.needsSetup == true) "再次进入需要原访问码。" else "再次进入需要用户名和密码。没保存的内容会清除。", "退出登录", "取消", { leaving = false }) { model.logout() }
}
