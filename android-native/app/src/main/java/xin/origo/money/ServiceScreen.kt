package xin.origo.money

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.shape.mochiFocusRing

/** HTTPS 是默认前提，不重复写出。 */
private val MoneyModel.serverLabel get() = serverAddress.removePrefix("https://")

@Composable
private fun ServiceDialog(title: String, action: String, note: String, busy: Boolean, error: String?, close: () -> Unit, submit: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog({ if (!busy) close() }, { PrimaryButton(action, busy = busy, onClick = submit) },
        dismissButton = { ActionText(close, Modifier.heightIn(min = 50.dp), enabled = !busy) { Text("取消") } },
        title = { Text(title, style = Serif.copy(fontSize = 24.sp)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(note)
                if (error != null) Notice(error, error = true)
                content()
            }
        },
        properties = DialogProperties(dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn))
}

/** 邮箱、地址、验证码：关掉自动大写和纠错，按内容选键盘。 */
@Composable
internal fun PlainInput(label: String, value: String, change: (String) -> Unit, error: String?, enabled: Boolean, keyboard: KeyboardType, action: ImeAction, content: ContentType? = null, done: () -> Unit) {
    EntryField(label, value, change, error, enabled, content, false, null,
        KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard, imeAction = action),
        KeyboardActions(onNext = { done() }, onDone = { done() }))
}

@Composable
private fun ServerDialog(model: MoneyModel, close: () -> Unit) {
    var custom by remember { mutableStateOf(!model.official) }
    var address by remember { mutableStateOf(if (model.official) "https://" else model.serverAddress) }
    var error by remember { mutableStateOf<String?>(null) }
    fun submit() {
        val value = address.trim()
        if (custom && (value.isEmpty() || value == "https://")) { error = "请填写服务器地址"; return }
        val before = model.serverAddress
        try { model.selectServer(if (custom) value else "") } catch (e: Exception) { error = e.message ?: "没有换成这个服务器，请检查地址。"; return }
        if (model.serverAddress != before) {
            // 填给上一个服务器的内容一律清掉。
            model.enterBy(AccountTask.Login); model.entrance.username = ""
        }
        close()
    }
    ServiceDialog("选择服务器", "使用", if (custom) "填写 HTTPS 站点根地址，不要带 /api。更换后，已填写的账号和密码会清空。" else "使用记元官方服务器。更换后，已填写的账号和密码会清空。",
        false, null, close, { submit() }) {
        Segments(listOf("官方", "自建"), if (custom) 1 else 0) { custom = it == 1; error = null }
        if (custom) {
            PlainInput("服务器地址", address, { address = it; error = null }, error, true, KeyboardType.Uri, ImeAction.Done) { submit() }
            Notice("你的密码和流水会发送到这个服务器，请只填写自己信任的地址。")
        } else error?.let { Notice(it, error = true) }
    }
}

/** 登录页底部的当前服务器，点开切换。 */
@Composable
fun ServerEntry(model: MoneyModel, enabled: Boolean) {
    var choosing by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Column {
        MochiHorizontalDivider(color = c.outlineVariant)
        val shape = RoundedCornerShape(14.dp)
        Row(Modifier.fillMaxWidth().mochiFocusRing(shape).clip(shape).clickable(null, mochiPressIndication(shape), enabled, role = Role.Button) { choosing = true }.heightIn(min = 60.dp).padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (model.official) "官方服务器" else "自建服务器", fontSize = 13.sp, color = c.onSurfaceVariant)
                Text(model.serverLabel, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
            Text("更换", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = LocalTones.current.clayText)
        }
    }
    if (choosing) ServerDialog(model) { choosing = false }
}

internal val MoneyModel.serverKind get() = if (official) "官方" else "自建"
/** 设置里的元知 AI 页。 */
@Composable
fun AiSettings(model: MoneyModel) {
    if (!model.origoUser) return
    SettingGroup {
        SettingRow("状态", Icons.Connection, value = "可用")
        SettingRow("打开对话", Icons.Chat) { model.page = Page.Chat }
    }
    SettingNote("元知 AI 会计入用量并保存对话。")
}

/** 设置里的服务器页。 */
@Composable
fun ServerSettings(model: MoneyModel) {
    SettingGroup {
        SettingRow("类型", Icons.Host, value = model.serverKind)
        SettingRow("地址", Icons.Address, note = model.serverLabel, copyable = true)
    }
    SettingNote("退出登录后可切换服务器，账本不会自动迁移。")
    if (!model.official) SettingNote("如需使用 AI，请在对话页顶部选择自定义模型，填写自己的 API 地址、模型名和 Key。")
}
