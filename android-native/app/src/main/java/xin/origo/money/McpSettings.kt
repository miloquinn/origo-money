package xin.origo.money

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.rememberMochiSheetState

internal val AgentIcon = settingIcon("agent", "M5 8.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 1 0 0 5M19 8.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 1 0 0 5M12 21a2.5 2.5 0 1 0 0-5 2.5 2.5 0 1 0 0 5M5 8.5v1.25q0 2.25 2.25 2.25h9.5Q19 12 19 9.75V8.5M12 12v4")

data class GrantPermissions(
    val canCreate: Boolean = false,
    val canCategorize: Boolean = false,
    val canEdit: Boolean = false,
    val canDelete: Boolean = false,
    val canReadNotes: Boolean = false
) {
    val effectiveCategorize get() = canCategorize || canEdit
    val hasWrite get() = canCreate || effectiveCategorize || canEdit || canDelete
    val summary: String get() {
        val tags = buildList {
            if (canCreate) add("记账")
            if (canEdit) add("改账")
            else if (canCategorize) add("改分类")
            if (canDelete) add("删除")
            if (canReadNotes) add("备注")
        }
        return if (tags.isEmpty()) "只读" else tags.joinToString(" / ")
    }
}

enum class GrantPreset(val title: String, val perms: GrantPermissions?) {
    Read("只读", GrantPermissions()),
    Create("记账", GrantPermissions(canCreate = true)),
    Manage("记账与改账", GrantPermissions(canCreate = true, canCategorize = true, canEdit = true)),
    Full("完全读写", GrantPermissions(canCreate = true, canCategorize = true, canEdit = true, canDelete = true, canReadNotes = true));

    companion object {
        fun matchIndex(p: GrantPermissions): Int = entries.indexOfFirst { it.perms == p }
    }
}

data class AgentGrant(
    val id: Long,
    val name: String,
    val month: String,
    val expires: Long,
    val allBooks: Boolean = false,
    val perms: GrantPermissions = GrantPermissions()
)

private fun periodLabel(period: String): String = when {
    period == "all" -> "全部时间"
    period.length == 4 -> "${period}年"
    else -> Day.monthName(period)
}

@Composable
internal fun McpSettings(model: MoneyModel) {
    val api = model.api
    val book = model.book
    val context = LocalContext.current
    var showGuide by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var revoking by remember { mutableStateOf<AgentGrant?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var grants by remember { mutableStateOf<List<AgentGrant>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(api, book.id, revision) {
        failure = null
        grants = null
        try { grants = api.grants(book.id) }
        catch (e: ApiError) { if (!model.expired(e)) failure = e.message }
    }

    SettingGroup("连接智能体") {
        SettingRow("复制服务地址", Icons.Address, note = api.mcpUrl, trailing = CopyIcon) {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("MCP", api.mcpUrl))
            model.toast = "已复制 MCP 地址"
        }
        SettingRow("如何接入", Icons.File) { showGuide = true }
    }
    if (showGuide) McpGuide { showGuide = false }
    Panel {
        Text(book.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        if (model.needsLogin) Text("先在账号管理中设置登录账号。")
        else PrimaryButton("新建授权", Modifier.fillMaxWidth(), enabled = !busy) { creating = true }
    }
    failure?.let { Notice(it, error = true, action = "重试") { revision++ } }
    if (failure == null) SettingGroup("当前及全账本授权") {
        SettingRow(when (grants?.size) {
            null -> "正在读取"
            0 -> "暂无授权"
            else -> "有效授权 · ${grants?.size}"
        }, AgentIcon, trailing = SyncIcon, enabled = !busy && grants != null, loading = grants == null, hint = "刷新授权") { revision++ }
        grants?.forEach { item ->
            val prefix = if (item.allBooks) "全部账本 · " else ""
            SettingRow(item.name, KeyIcon, note = "${prefix}${periodLabel(item.month)} · ${item.perms.summary}\n${Day.moment(item.expires)} 到期",
                value = "撤销", trailing = null, hint = "查看并撤销授权", enabled = !busy) { revoking = item }
        }
    }
    revoking?.let { item ->
        val bookLabel = if (item.allBooks) "全部账本" else book.name
        Confirm("撤销「${item.name}」？", "$bookLabel · ${periodLabel(item.month)} · ${item.perms.summary}\n原授权码将立即失效。", "撤销授权", "取消", { revoking = null }) {
            if (!busy) {
                busy = true
                scope.launch {
                    try { api.revokeGrant(item.id); model.toast = "已撤销授权"; revision++ }
                    catch (e: ApiError) { if (!model.expired(e)) failure = e.message }
                    finally { busy = false }
                }
            }
        }
    }
    if (creating) GrantDialog(model, book, { revision++ }) { creating = false }
}

/** 说明单独滚动，避免长文和列表行共享展开动画的测量空间。 */
@Composable
private fun McpGuide(close: () -> Unit) {
    val sheet = rememberMochiSheetState()
    LaunchedEffect(sheet) { sheet.show() }
    MochiSheet(sheet, onDismiss = close, color = MaterialTheme.colorScheme.surfaceContainerLow, hideNavigationBar = false) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp)) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("如何接入", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                ActionText(sheet::hide) { Text("完成") }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                GuideStep("1  添加服务", "复制服务地址，在智能体中新增远程 MCP，选择 Streamable HTTP，粘贴地址。")
                GuideStep("2  填入授权码", "每个应用单独新建授权，按需选择账本、时间范围与权限，填入 Bearer Token。手动配置请求头时使用 Authorization: Bearer <授权码>。")
                GuideStep("3  试着提问或记账", "「这个月餐饮花了多少？」或「记一笔午饭 32.4 元」。")
                Text("请勿将授权码发到聊天里。修改元知密码后，已有授权仍需在这里撤销。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun GuideStep(title: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PermToggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun GrantDialog(model: MoneyModel, book: Book, refresh: () -> Unit, close: () -> Unit) {
    val api = model.api
    val unified = model.origoUser || model.origoLogin
    var app by remember { mutableStateOf("") }
    var allBooks by remember { mutableStateOf(false) }
    var timeMode by remember { mutableIntStateOf(0) } // 0: 单月, 1: 整年, 2: 不限时间
    var month by remember { mutableStateOf(model.month) }
    var year by remember { mutableIntStateOf(model.month.take(4).toIntOrNull() ?: 2026) }
    var perms by remember { mutableStateOf(GrantPermissions()) }
    var expiry by remember { mutableIntStateOf(0) }
    var password by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var issued by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val dismiss = { if (!busy && issued == null) close() }
    val period = when (timeMode) { 0 -> month; 1 -> year.toString(); else -> "all" }
    val hoursList = listOf(24, 168, 720, 2160, 8760)
    Dialog(dismiss, DialogProperties(dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        MochiSurface(Modifier.imePadding().padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = CardShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (issued == null) "新建授权" else "授权码", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(if (allBooks) "全部账本" else book.name, color = LocalTones.current.clayText)
                val token = issued
                if (token != null) {
                    Text("${app.trim()} · ${periodLabel(period)} · ${perms.summary}")
                    Text("仅本次可复制。请存入客户端的 Bearer Token。")
                    PrimaryButton(if (copied) "再次复制授权码" else "复制授权码", Modifier.fillMaxWidth()) {
                        copySecret(context, token, "MCP 授权码")
                        copied = true
                    }
                    ActionText(close, Modifier.align(Alignment.CenterHorizontally)) { Text(if (copied) "完成" else "放弃复制并关闭") }
                } else {
                    Input("应用名称", app, { app = it }, if (app.trim().length > 40) "最多 40 个字符" else null, !busy, ImeAction.Done, { focus.clearFocus() })
                    Text("账本范围", style = MaterialTheme.typography.labelLarge)
                    TapChoices(listOf("仅当前账本", "全部账本"), if (allBooks) 1 else 0, !busy) { allBooks = it == 1 }
                    Text("时间范围", style = MaterialTheme.typography.labelLarge)
                    TapChoices(listOf("单月", "整年", "全部时间"), timeMode, !busy) { timeMode = it }
                    if (timeMode == 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ActionIcon({ month = Day.shift(month, -1) }, enabled = !busy && month > "1000-01") { Icon(Icons.Left, "上个月") }
                            Box(Modifier.weight(1f), Alignment.Center) { Text(Day.monthName(month)) }
                            ActionIcon({ month = Day.shift(month, 1) }, enabled = !busy && month < model.lastMonth) { Icon(Icons.Right, "下个月") }
                        }
                    } else if (timeMode == 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ActionIcon({ year = (year - 1).coerceAtLeast(2000) }, enabled = !busy && year > 2000) { Icon(Icons.Left, "上一年") }
                            Box(Modifier.weight(1f), Alignment.Center) { Text("${year}年") }
                            ActionIcon({ year = (year + 1).coerceAtMost(2100) }, enabled = !busy && year < 2100) { Icon(Icons.Right, "下一年") }
                        }
                    }
                    Text("权限预设", style = MaterialTheme.typography.labelLarge)
                    TapChoices(GrantPreset.entries.map { it.title }, GrantPreset.matchIndex(perms), !busy) { idx ->
                        GrantPreset.entries[idx].perms?.let { perms = it }
                    }
                    PermToggle("新增流水", perms.canCreate, !busy) { perms = perms.copy(canCreate = it) }
                    PermToggle("整理分类", perms.canCategorize, !busy) { perms = perms.copy(canCategorize = it, canEdit = if (!it) false else perms.canEdit) }
                    PermToggle("修改流水与确认到账", perms.canEdit, !busy) { perms = perms.copy(canEdit = it, canCategorize = if (it) true else perms.canCategorize) }
                    PermToggle("软删除流水", perms.canDelete, !busy) { perms = perms.copy(canDelete = it) }
                    PermToggle("读取和修改备注", perms.canReadNotes, !busy) { perms = perms.copy(canReadNotes = it) }
                    Text(
                        when {
                            perms.hasWrite -> "智能体持有写入授权后可直接提交，所有写入均记入安全记录。"
                            perms.canReadNotes -> "只读权限，可查询授权范围内的汇总、明细、备注、分类和待收款。"
                            else -> "只读权限，可查询授权范围内的汇总、明细、分类和待收款，不含备注。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (perms.hasWrite) LocalTones.current.warnInk else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("有效期", style = MaterialTheme.typography.labelLarge)
                    TapChoices(listOf("24 小时", "7 天", "30 天", "90 天", "365 天"), expiry, !busy) { expiry = it }
                    Input(if (unified) "元知密码" else "登录密码", password, { password = it }, if (password.length > 128) "密码过长" else null, !busy, ImeAction.Done, { focus.clearFocus() }, secret = true)
                    if (unified) PlainInput("二步验证码（如已开启）", otp, { otp = it }, if (otp.trim().length > 11) "请检查验证码" else null, !busy, androidx.compose.ui.text.input.KeyboardType.Ascii, ImeAction.Done) { focus.clearFocus() }
                    error?.let { Notice(it, error = true) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        ActionText(dismiss, enabled = !busy) { Text("取消") }
                        PrimaryButton("生成授权码", enabled = app.trim().length in 1..40 && password.isNotEmpty() && password.length <= 128 && otp.trim().length <= 11, busy = busy) {
                            if (busy) return@PrimaryButton
                            focus.clearFocus()
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    issued = api.issueGrant(book.id, allBooks, app, period, perms, hoursList[expiry], unified, password, otp)
                                    refresh()
                                } catch (e: ApiError) {
                                    if (!model.expired(e)) error = if (e.status == null) "未能核实授权结果，请关闭后检查授权列表。" else e.message
                                    if (e.status == null) refresh()
                                } finally { busy = false; password = ""; otp = "" }
                            }
                        }
                    }
                }
            }
        }
    }
}
