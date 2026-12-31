package xin.origo.money

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.shape.mochiFocusRing

private fun intro(task: AccountTask) = when (task) {
    AccountTask.Login -> "登录后查看自己的流水。"
    AccountTask.Legacy -> "只用于还没设置登录账号的原账本。设置后，访问码不再有效。"
    AccountTask.Register -> "用收到的一次性邀请码建立自己的账本，其他人看不到你的流水。"
    AccountTask.Recover -> "用离线保存的恢复码设一个新密码。完成后，其他设备和快捷指令都要重新登录。"
    AccountTask.Setup -> "以后用用户名和密码登录，现有流水都会保留。完成后，原访问码在所有设备上失效。"
    AccountTask.Profile -> null
    AccountTask.Password -> "修改后，其他设备需要重新登录。"
    AccountTask.Recovery -> "旧恢复码会立即失效，新恢复码只显示一次。"
}

/** 各项账号操作共用的输入框，按操作决定出现哪些。 */
@Composable
private fun AccountFields(f: AccountForm, submit: () -> Unit) {
    val focus = LocalFocusManager.current
    val t = f.task
    val last = when { t.asksName -> "name"; t.asksNewPassword -> "new"; t.asksPassword -> "password"; else -> "code" }
    @Composable fun field(id: String, label: String, value: String, change: (String) -> Unit, error: String?, secret: Boolean = false, content: ContentType? = null, help: String? = null) =
        Input(label, value, { change(it); f.error = null }, error.takeIf { f.tried }, !f.busy, if (id == last) ImeAction.Done else ImeAction.Next,
            { if (id == last) { focus.clearFocus(); submit() } else focus.moveFocus(FocusDirection.Down) }, secret = secret, content = content, help = help)

    f.codeLabel?.let { field("code", it, f.code, { v -> f.code = v }, f.codeError, secret = t == AccountTask.Legacy) }
    if (t.asksUsername) field("username", "用户名", f.username, { f.username = it }, f.usernameError, content = ContentType.Username,
        help = if (t == AccountTask.Register || t == AccountTask.Setup) "3 到 32 位字母或数字，不区分大小写" else null)
    if (t.asksPassword) field("password", if (t == AccountTask.Login) "密码" else "当前密码", f.password, { f.password = it }, f.passwordError, true, ContentType.Password)
    if (t.asksNewPassword) field("new", if (t == AccountTask.Password || t == AccountTask.Recover) "新密码" else "密码", f.newPassword, { f.newPassword = it }, f.newPasswordError, true, ContentType.NewPassword, "至少 12 个字符")
    if (t.asksName) field("name", if (t == AccountTask.Profile) "昵称" else "昵称（可不填）", f.name, { f.name = it }, f.nameError)
}

@Composable
private fun EntranceFrame(title: String, note: String, error: String?, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = Serif.copy(fontSize = 38.sp, lineHeight = 46.sp))
            Text(note, Modifier.padding(bottom = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Notice(it, error = true) }
            content()
        }
    }
}

@Composable
fun LoginScreen(model: MoneyModel, hint: String?) {
    val note = hint?.ifBlank { null }
    if (model.origoLogin) OrigoEntrance(model, note) else LocalEntrance(model, note)
}

/** 官方服务器：元知邮箱和密码，需要时再填验证码或邀请码。 */
@Composable
private fun OrigoEntrance(model: MoneyModel, hint: String?) {
    val f = model.origoEntrance
    val focus = LocalFocusManager.current
    val first = f.step == OrigoStep.Email
    val submit = { focus.clearFocus(); model.submitOrigo(f) }
    BackHandler(!first || f.busy) { model.restartOrigo() }
    EntranceFrame(f.step.title, when (f.step) {
        OrigoStep.Email -> hint ?: "用元知邮箱和密码登录，查看自己的流水。"
        OrigoStep.Mfa -> "这个元知账号开启了二步验证，请输入当前的验证码。"
        OrigoStep.Invite -> "第一次使用记元，需要填写收到的邀请码。以后登录不用再填。"
    }, f.error) {
        val label = f.step.codeLabel
        if (label == null) {
            val password = remember { FocusRequester() }
            PlainInput("元知邮箱", f.email, { f.email = it; f.error = null }, f.emailError.takeIf { f.tried }, !f.busy, KeyboardType.Email, ImeAction.Next, ContentType.Username) { password.requestFocus() }
            Input("密码", f.password, { f.password = it; f.error = null }, f.passwordError.takeIf { f.tried }, !f.busy, ImeAction.Done, submit, secret = true, content = ContentType.Password, requester = password)
        } else PlainInput(label, f.code, { f.code = it; f.error = null }, f.codeError.takeIf { f.tried }, !f.busy, KeyboardType.Ascii, ImeAction.Done, done = submit)
        PrimaryButton(f.step.action, Modifier.fillMaxWidth().padding(top = 4.dp), busy = f.busy, onClick = submit)
        if (!first || f.busy) ActionText({ focus.clearFocus(); model.restartOrigo() }, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) { Text(if (first) "取消" else "返回登录") }
        ServerEntry(model, !f.busy)
    }
}

/** 自建服务器：本地账号的登录、注册和找回。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalEntrance(model: MoneyModel, hint: String?) {
    val f = model.entrance
    val focus = LocalFocusManager.current
    BackHandler(f.task != AccountTask.Login) { model.enterBy(AccountTask.Login) }
    EntranceFrame(f.task.title, (if (f.task == AccountTask.Login) hint else null) ?: intro(f.task).orEmpty(), f.error) {
        AccountFields(f) { model.submit(f) }
        PrimaryButton(f.task.action, Modifier.fillMaxWidth().padding(top = 4.dp), busy = f.busy) { focus.clearFocus(); model.submit(f) }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            @Composable fun other(text: String, task: AccountTask) = ActionText({ focus.clearFocus(); model.enterBy(task) }, Modifier.heightIn(min = 48.dp), enabled = !f.busy) { Text(text) }
            if (f.task == AccountTask.Login) {
                other("忘记密码", AccountTask.Recover)
                other("邀请码注册", AccountTask.Register)
                other("原访问码", AccountTask.Legacy)
            } else other("返回登录", AccountTask.Login)
        }
        ServerEntry(model, !f.busy)
    }
}

@Composable
fun AccountFormScreen(model: MoneyModel, f: AccountForm) {
    // 请求途中不能关，否则会错过只返回一次的恢复码。
    fun leave() { if (!f.busy) model.form = null }
    BackHandler(model.form != null) { leave() }
    EditSheet(f.task.title, f.task.action, f.busy, { leave() }, { model.submit(f) }) {
        intro(f.task)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        f.error?.let { Notice(it, error = true) }
        AccountFields(f) { model.submit(f) }
    }
}

/** 恢复码只显示这一次，确认保存后才能关闭，且不允许截屏。 */
@Composable
fun RecoveryCode(code: String, close: () -> Unit) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var saved by remember(code) { mutableStateOf(false) }
    var copied by remember(code) { mutableStateOf(false) }
    AlertDialog({}, { ActionText(close, enabled = saved) { Text("完成") } },
        dismissButton = { ActionText({ copySecret(context, code); copied = true }) { Text(if (copied) "已复制" else "复制") } },
        title = { Text("保存恢复码", style = Serif.copy(fontSize = 24.sp)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("忘记密码时，要靠它重设。只显示这一次，请抄在纸上或离线保管，不要发给别人。")
                SelectionContainer {
                    Text(code, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surfaceContainerHighest).padding(16.dp),
                        color = c.onSurface, fontFamily = FontFamily.Monospace, fontSize = 17.sp, lineHeight = 26.sp)
                }
                val shape = RoundedCornerShape(14.dp)
                Row(Modifier.fillMaxWidth().mochiFocusRing(shape).clip(shape).toggleable(saved, null, mochiPressIndication(shape), role = Role.Checkbox) { saved = it }.heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    MochiCheckbox(saved, null); Text("我已离线保存", Modifier.weight(1f), color = c.onSurface)
                }
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn))
}
internal fun copySecret(context: Context, text: String, label: String = "恢复码") {
    val clip = ClipData.newPlainText(label, text)
    // 系统剪贴板预览里不显示内容。
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

/** 官方服务器不再管理本地用户名和密码。 */
private val MoneyModel.localAccount get() = !origoUser && !origoLogin
/** 还在用原访问码，没有设置登录账号。 */
internal val MoneyModel.needsLogin get() = user?.needsSetup == true && localAccount

/** 独立用户名，不带 @，没有时为空。 */
internal val User.shownHandle get() = handle.trim().removePrefix("@")

private val MailIcon = settingIcon("mail", "M5.5 5.5h13a1.75 1.75 0 0 1 1.75 1.75v9.5a1.75 1.75 0 0 1-1.75 1.75h-13a1.75 1.75 0 0 1-1.75-1.75v-9.5a1.75 1.75 0 0 1 1.75-1.75ZM4.25 7.5l7.75 5.5 7.75-5.5")
private val EditIcon = settingIcon("edit", "M4.75 19.25l.9-4.1L15.9 4.9a1.6 1.6 0 0 1 2.25 0l.95.95a1.6 1.6 0 0 1 0 2.25L8.85 18.35ZM13.9 6.9l3.2 3.2")
internal val LockIcon = settingIcon("lock", "M6.5 10.75h11a1.5 1.5 0 0 1 1.5 1.5v6.5a1.5 1.5 0 0 1-1.5 1.5h-11a1.5 1.5 0 0 1-1.5-1.5v-6.5a1.5 1.5 0 0 1 1.5-1.5ZM8.25 10.75V7.5a3.75 3.75 0 0 1 7.5 0v3.25M12 14.5v2")
internal val KeyIcon = settingIcon("key", "M4 15.25a4.25 4.25 0 1 0 8.5 0a4.25 4.25 0 1 0-8.5 0M11.25 12.25 19 4.5M15.5 8l2.75 2.75")
private val PhoneIcon = settingIcon("phone", "M8.5 3.75h7a1.75 1.75 0 0 1 1.75 1.75v13a1.75 1.75 0 0 1-1.75 1.75h-7a1.75 1.75 0 0 1-1.75-1.75v-13a1.75 1.75 0 0 1 1.75-1.75ZM11 17.25h2")
private val ComputerIcon = settingIcon("computer", "M6.5 5.5h11a1.25 1.25 0 0 1 1.25 1.25v8.5H5.25v-8.5a1.25 1.25 0 0 1 1.25-1.25ZM3.25 18.5h17.5")
internal val ClockIcon = settingIcon("clock", "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M12 7.5V12l3 2")
private val GlobeIcon = settingIcon("globe", "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M4 12h16M12 4c2.4 2.3 3.5 5 3.5 8s-1.1 5.7-3.5 8c-2.4-2.3-3.5-5-3.5-8s1.1-5.7 3.5-8Z")
internal val OutsideIcon = settingIcon("outside", "M8 16l8.5-8.5M9.5 7.5h7v7")
internal val CopyIcon = settingIcon("copy", "M10 8.75h7.5a1.5 1.5 0 0 1 1.5 1.5v7.5a1.5 1.5 0 0 1-1.5 1.5H10a1.5 1.5 0 0 1-1.5-1.5v-7.5a1.5 1.5 0 0 1 1.5-1.5ZM5.25 15.25a1 1 0 0 1-1-1v-8a1.5 1.5 0 0 1 1.5-1.5h8a1 1 0 0 1 1 1")
private val LeaveIcon = settingIcon("leave", "M10.5 4.75H6.25a1.5 1.5 0 0 0-1.5 1.5v11.5a1.5 1.5 0 0 0 1.5 1.5h4.25M10 12h9.25M15.75 8.5l3.5 3.5-3.5 3.5")

/** 设置里的账号管理页。账号详情由外层读取，设备和活动各在下一级。 */
@Composable
fun AccountSettings(model: MoneyModel, openDevices: () -> Unit, openActivity: () -> Unit) {
    val user = model.user ?: return
    val context = LocalContext.current
    ProfileHeader(user)

    if (model.needsLogin) {
        SettingNote("设好用户名和密码后，才能找回密码、管理登录设备。")
        PrimaryButton("设置登录账号", Modifier.fillMaxWidth()) { model.open(AccountTask.Setup) }
        return
    }

    SettingGroup {
        if ('@' in user.username) {
            SettingRow("邮箱", MailIcon, note = user.username, trailing = CopyIcon, hint = "复制") {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("邮箱", user.username))
                // Android 13 起系统自己会提示。
                if (Build.VERSION.SDK_INT < 33) model.toast = "已复制邮箱"
            }
        }
        SettingRow("修改昵称", EditIcon) { model.open(AccountTask.Profile) }
        if (model.localAccount) {
            SettingRow("修改密码", LockIcon) { model.open(AccountTask.Password) }
            SettingRow("更换恢复码", KeyIcon) { model.open(AccountTask.Recovery) }
        }
    }

    // 未设置登录账号的旧会话读不到设备和活动。
    if (!user.needsSetup) {
        AccountFailure(model)
        val account = model.account
        SettingGroup {
            SettingRow("登录设备", PhoneIcon, value = if (account != null) "${account.devices.size} 台" else if (model.accountError == null) "正在读取" else null, onClick = openDevices)
            if (account == null || account.activity.isNotEmpty()) {
                SettingRow("最近活动", ClockIcon, onClick = openActivity)
            }
        }
    }

    SettingGroup {
        SettingRow("在网页中管理", GlobeIcon, trailing = OutsideIcon, hint = "打开浏览器") {
            // 只打开当前服务器的地址，不带任何凭证，网页需要自行登录。
            val page = Uri.parse(model.serverAddress.trimEnd('/') + "/#settings")
            try { context.startActivity(Intent(Intent.ACTION_VIEW, page)) } catch (e: ActivityNotFoundException) { model.toast = "没有可用的浏览器" }
        }
    }
}

@Composable
private fun AccountFailure(model: MoneyModel) {
    model.accountError?.let { Notice(it, error = true, action = "重试") { model.loadAccount() } }
}

/** 还没读到时的占位。失败时只留上方的错误提示。 */
@Composable
private fun AccountLoading(model: MoneyModel) {
    if (model.accountError == null) Box(Modifier.fillMaxWidth().padding(vertical = 40.dp).semantics { contentDescription = "正在读取" }, Alignment.Center) { MochiProgressRing(null, Modifier.size(24.dp), strokeWidth = 2.5.dp) }
}

private fun deviceIcon(name: String) = if (listOf("手机", "安卓", "Android", "iPhone", "iOS", "鸿蒙").any { name.contains(it, ignoreCase = true) }) PhoneIcon else ComputerIcon

/** 登录设备：本机在前，点一行可重命名，其他设备可以逐台或全部撤销。 */
@Composable
fun DeviceSettings(model: MoneyModel) {
    var target by remember { mutableStateOf<Device?>(null) }
    var everyone by remember { mutableStateOf(false) }
    AccountFailure(model)
    val account = model.account ?: return AccountLoading(model)
    val (mine, others) = account.devices.partition { it.current }
    @Composable fun list(devices: List<Device>) = devices.forEach { device ->
        Row(Modifier.settingDivider(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                SettingRow(deviceLabel(device.name), if (device.current) PhoneIcon else deviceIcon(device.name), note = "${Day.moment(device.createdAt)} 登录\n${Day.moment(device.expiresAt)} 到期",
                    trailing = EditIcon, hint = "重命名") { model.naming = DeviceNaming(device) }
            }
            if (!device.current) ActionText({ target = device }, Modifier.padding(end = 4.dp).heightIn(min = 48.dp), enabled = !model.revoking) { Text("撤销") }
        }
    }
    if (mine.isNotEmpty()) SettingGroup("本机") { list(mine) }
    if (others.isNotEmpty()) {
        SettingGroup("其他设备") { list(others) }
        SettingGroup {
            SettingRow("撤销其他全部设备", LeaveIcon, color = MaterialTheme.colorScheme.error, trailing = null, enabled = !model.revoking) { everyone = true }
        }
    }

    model.naming?.let { DeviceNameDialog(model, it) }
    target?.let { device -> Confirm("撤销这台设备？", "${deviceLabel(device.name)}需要重新登录才能查看流水。", "撤销", "取消", { target = null }) { model.revoke(device) } }
    if (everyone) Confirm("撤销其他全部设备？", "只保留本机登录，其他设备需要重新登录。", "全部撤销", "取消", { everyone = false }) { model.revoke(null) }
}

@Composable
private fun DeviceNameDialog(model: MoneyModel, n: DeviceNaming) {
    val close: () -> Unit = { if (!n.busy) model.naming = null }
    AlertDialog(close, { ActionText({ model.renameDevice(n) }, enabled = !n.busy) { Text(if (n.busy) "正在保存" else "保存") } },
        dismissButton = { ActionText(close, enabled = !n.busy) { Text("取消") } }, shape = CardShape, containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text("重命名设备") }, text = {
            val field = remember { FocusRequester() }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                n.error?.let { Notice(it, error = true) }
                Input("设备名称", n.name, { n.name = it; n.error = null }, n.nameError.takeIf { n.tried }, !n.busy, ImeAction.Done, { model.renameDevice(n) }, requester = field)
            }
            LaunchedEffect(n) { field.requestFocus() }
        })
}

private fun activityIcon(action: String) = when {
    "密码" in action -> LockIcon
    "恢复码" in action -> KeyIcon
    "撤销" in action || "退出" in action -> LeaveIcon
    "登录" in action -> PhoneIcon
    else -> ClockIcon
}

/** 最近的账号活动。 */
@Composable
fun ActivitySettings(model: MoneyModel) {
    AccountFailure(model)
    val account = model.account ?: return AccountLoading(model)
    if (account.activity.isEmpty()) return SettingNote("还没有活动。")
    SettingGroup {
        account.activity.sortedByDescending { it.at }.take(5).forEach { item ->
            SettingRow(item.action, activityIcon(item.action), note = listOf(Day.moment(item.at), item.device).filter { it.isNotBlank() }.joinToString(" · "))
        }
    }
}
