package xin.origo.money

import android.content.ClipData
import android.content.ClipboardManager
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.rememberMochiSheetState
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
import ui.feice.mochi.basic.MochiSurface

internal val AgentIcon = settingIcon("agent", "M5 8.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 1 0 0 5M19 8.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 1 0 0 5M12 21a2.5 2.5 0 1 0 0-5 2.5 2.5 0 1 0 0 5M5 8.5v1.25q0 2.25 2.25 2.25h9.5Q19 12 19 9.75V8.5M12 12v4")

enum class GrantScope(val title: String, val explanation: String) {
    Read("只读", "可查询当月汇总和明细，不含备注。"),
    Category("改分类", "可直接批量修改分类，无需再次确认。"),
    Edit("改账", "可直接改金额、商家、分类、类型和时间。不能新增或删除。")
}
data class AgentGrant(val id: Long, val name: String, val month: String, val expires: Long, val scope: GrantScope)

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
    if (failure == null) SettingGroup("当前账本的授权") {
        SettingRow(when (grants?.size) {
            null -> "正在读取"
            0 -> "暂无授权"
            else -> "有效授权 · ${grants?.size}"
        }, AgentIcon, trailing = SyncIcon, enabled = !busy && grants != null, loading = grants == null, hint = "刷新授权") { revision++ }
        grants?.forEach { item ->
            SettingRow(item.name, KeyIcon, note = "${item.month} · ${item.scope.title}\n${Day.moment(item.expires)} 到期",
                value = "撤销", trailing = null, hint = "查看并撤销授权", enabled = !busy) { revoking = item }
        }
    }
    revoking?.let { item ->
        Confirm("撤销「${item.name}」？", "${book.name} · ${item.month} · ${item.scope.title}\n原授权码将立即失效。", "撤销授权", "取消", { revoking = null }) {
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
                GuideStep("2  填入授权码", "每个应用单独新建授权，填入 Bearer Token。手动配置请求头时使用 Authorization: Bearer <授权码>。")
                GuideStep("3  试着提问", "「这个月餐饮花了多少？」换月后需重新授权。")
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
private fun GrantDialog(model: MoneyModel, book: Book, refresh: () -> Unit, close: () -> Unit) {
    val api = model.api
    val unified = model.origoUser || model.origoLogin
    var app by remember { mutableStateOf("") }
    var month by remember { mutableStateOf(model.month) }
    var access by remember { mutableStateOf(GrantScope.Read) }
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
    Dialog(dismiss, DialogProperties(dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        MochiSurface(Modifier.imePadding().padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = CardShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (issued == null) "新建授权" else "授权码", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(book.name, color = LocalTones.current.clayText)
                val token = issued
                if (token != null) {
                    Text("${app.trim()} · $month · ${access.title}")
                    Text("仅本次可复制。请存入客户端的 Bearer Token。")
                    PrimaryButton(if (copied) "再次复制授权码" else "复制授权码", Modifier.fillMaxWidth()) {
                        copySecret(context, token, "MCP 授权码")
                        copied = true
                    }
                    ActionText(close, Modifier.align(Alignment.CenterHorizontally)) { Text(if (copied) "完成" else "放弃复制并关闭") }
                } else {
                    Input("应用名称", app, { app = it }, if (app.trim().length > 40) "最多 40 个字符" else null, !busy, ImeAction.Done, { focus.clearFocus() })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ActionIcon({ month = Day.shift(month, -1) }, enabled = !busy && month > "1000-01") { Icon(Icons.Left, "上个月") }
                        Box(Modifier.weight(1f), Alignment.Center) { Text(Day.monthName(month)) }
                        ActionIcon({ month = Day.shift(month, 1) }, enabled = !busy && month < model.lastMonth) { Icon(Icons.Right, "下个月") }
                    }
                    TapChoices(GrantScope.entries.map { it.title }, access.ordinal, !busy) { access = GrantScope.entries[it] }
                    Text(access.explanation, style = MaterialTheme.typography.bodyMedium, color = if (access == GrantScope.Read) MaterialTheme.colorScheme.onSurfaceVariant else LocalTones.current.warnInk)
                    Text("有效期", style = MaterialTheme.typography.labelLarge)
                    TapChoices(listOf("24 小时", "7 天", "30 天"), expiry, !busy) { expiry = it }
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
                                    issued = api.issueGrant(book.id, app, month, access, listOf(24,168,720)[expiry], unified, password, otp)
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
