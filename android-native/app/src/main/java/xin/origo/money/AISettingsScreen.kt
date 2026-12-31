package xin.origo.money

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.mochiListDivider
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

internal val SparkIcon = settingIcon(
    "spark",
    "M12 3l1.9 5.6L19.5 10.5l-5.6 1.9L12 18l-1.9-5.6L4.5 10.5l5.6-1.9L12 3ZM18.5 16l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8.8-2.2Z"
)
private val UpArrowIcon = settingIcon("up_arrow", "M12 19V5M6.5 10.5L12 5l5.5 5.5")
private val DownArrowIcon = settingIcon("down_arrow", "M12 5v14M6.5 13.5L12 19l5.5-5.5")
private val MoreIcon = settingIcon("more", "M6 12h.1M12 12h.1M18 12h.1")

/** AI 模型设置：正在用哪个，用不了时换哪个。单个模型的开关、选模、测试和删除都在它自己的弹窗里。 */
@Composable
fun AISettingsContent(model: MoneyModel, onChanged: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current

    var settings by remember(model.session, model.user?.id, model.serverAddress) { mutableStateOf(model.aiSettings()) }
    var selectedSlot by remember { mutableStateOf(AISlot.VISION) }
    var origoStatus by remember { mutableStateOf<OrigoAIStatus?>(null) }
    var loadingOrigo by remember { mutableStateOf(false) }
    var origoError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<AIProvider?>(null) }
    var showingOrigo by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var sortMode by remember { mutableStateOf(false) }
    var confirmingReset by remember { mutableStateOf(false) }

    val slot: AISlot? = if (settings.separateModes) selectedSlot else null
    val usable = !settings.unavailable
    val ordered = remember(settings, slot, model.origoUser) { settings.displayedProviders(slot, model.origoUser) }
    val current = remember(settings, slot, model.origoUser) { settings.current(slot, model.origoUser) }
    val sorting = sortMode && ordered.size > 1

    /** 保存成功返回 null，失败返回原因。填写页用它决定要不要留在原处，不在主页面留下提示。 */
    fun commit(next: AIModelSettings): String? {
        val clean = next.normalized(model.origoUser)
        try {
            model.saveAISettings(clean)
            settings = clean
            onChanged?.invoke()
            return null
        } catch (e: Exception) {
            return e.message ?: "保存失败，请重试。"
        }
    }

    fun persist(next: AIModelSettings) { saveError = commit(next) }

    fun refreshOrigo() {
        if (!model.origoUser || loadingOrigo) return
        loadingOrigo = true
        origoError = null
        scope.launch {
            try {
                origoStatus = model.api.origoAIStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                origoError = (e as? ApiError)?.message ?: "暂时无法查询元知 AI 额度"
            } finally {
                loadingOrigo = false
            }
        }
    }

    LaunchedEffect(model.origoUser, model.session) {
        settings = model.aiSettings()
        if (model.origoUser && origoStatus == null) refreshOrigo()
    }

    if (settings.unavailable) {
        Notice("无法读取原模型设置，请解锁手机后重新读取，或重置原配置。", error = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("重新读取", Modifier.weight(1f)) {
                saveError = null
                settings = model.aiSettings()
            }
            PrimaryButton("重置配置", Modifier.weight(1f)) { confirmingReset = true }
        }
    }

    saveError?.let { Notice(it, error = true) }

    if (settings.separateModes) {
        Segments(listOf(AISlot.VISION.title, AISlot.CHAT.title), selectedSlot.ordinal) { selectedSlot = AISlot.entries[it] }
    }

    val origoModel = ordered.firstOrNull { it.isOrigo }?.model ?: "auto"

    @Composable
    fun row(provider: AIProvider) {
        val on = settings.isEnabled(provider.id, slot, model.origoUser)
        if (provider.isOrigo) {
            val name = if (origoModel == "auto") "自动选择" else origoStatus?.models?.firstOrNull { it.id == origoModel }?.label ?: origoModel
            val status = origoStatus
            val spent = on && status != null && !status.hasQuota
            val note = when {
                !on -> "已停用"
                status == null -> if (loadingOrigo) "正在查询额度…" else if (origoError == null) name else "$name · 没查到额度"
                status.hasQuota -> "$name · 剩余 ${status.pointsText} 积分"
                else -> settings.spentNote(slot, model.origoUser)
            }
            ModelRow(provider.displayName, note, SparkIcon, accent = on, dimmed = !on, noteColor = if (spent) t.warnInk else c.onSurfaceVariant, enabled = usable) { saveError = null; showingOrigo = true }
        } else {
            ModelRow(provider.displayName, provider.note(on || (slot == AISlot.VISION && !provider.supportsVision)), dimmed = !on, enabled = usable) { saveError = null; editing = provider }
        }
    }

    if (sorting) {
        SettingGroup("使用顺序", action = { ActionText({ sortMode = false }) { Text("排好了", fontWeight = FontWeight.SemiBold) } }) {
            ordered.forEachIndexed { index, provider ->
                Row(
                    Modifier.settingDivider(icon = false).fillMaxWidth().heightIn(min = MochiListDefaults.RowMinHeight)
                        .padding(start = MochiListDefaults.RowPadding, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(provider.displayName, Modifier.weight(1f).padding(vertical = 12.dp), style = MochiTheme.textStyles.body, color = c.onSurface)
                    MoveButton(UpArrowIcon, "上移${provider.displayName}", index > 0) { persist(moveProvider(settings, slot, model.origoUser, index, index - 1)) }
                    MoveButton(DownArrowIcon, "下移${provider.displayName}", index < ordered.lastIndex) { persist(moveProvider(settings, slot, model.origoUser, index, index + 1)) }
                }
            }
        }
        SettingNote("从上到下依次使用。")
    } else {
        SettingGroup("正在使用", action = if (ordered.size > 1 && usable) ({ ActionText({ sortMode = true }) { Text("排序") } }) else null) {
            if (current != null) row(current)
            else SettingRow("没有可用的模型", note = "添加或启用一个，才能截屏识图和对话记账。")
        }
        // 合并设置时，排在最前的模型可能只会文字，截图其实交给了后面的。
        if (slot == null && current != null && !current.supportsVision) {
            val eyes = settings.current(AISlot.VISION, model.origoUser)
            SettingNote(
                if (eyes != null) "${current.displayName} 不能识图，截图会交给「${eyes.displayName}」。"
                else "${current.displayName} 不能识图，截屏记账还需要一个能识图的模型。"
            )
        }

        SettingGroup(if (current == null) "全部模型" else "备用") {
            ordered.forEach { if (it.id != current?.id) row(it) }
            ModelRow(if (current == null) "添加模型" else "添加备用模型", null, Icons.Plus, accent = true, chevron = false, color = t.clayText, enabled = usable) { adding = true }
        }
        if (current != null) SettingNote(
            if (settings.runnableProviders(slot ?: AISlot.CHAT, model.origoUser).size > 1) "${current.displayName} 用不了时，自动换备用模型。"
            else "添加后，${current.displayName} 用不了时会自动换过去。"
        )

        SettingGroup("更多") {
            AiSwitchRow("已付款的单笔自动入账", "待支付和退款仍要你确认", settings.autoRecordQuickCapture, usable) {
                persist(settings.copy(autoRecordQuickCapture = it))
            }
            AiSwitchRow("识图和对话用不同模型", checked = settings.separateModes, enabled = usable) { next ->
                val norm = settings.normalized(model.origoUser)
                var updated = norm.copy(separateModes = next)
                if (next) {
                    val baseOrder = norm.providers.map { it.id }
                    // 继承合并模式下被禁用的渠道，避免切换时静默重新开启已关闭模型。
                    val globallyDisabled = norm.providers.filter { !it.enabled }.mapTo(HashSet()) { it.id }
                    val mergedModel = norm.providers.firstOrNull { it.isOrigo }?.model ?: "auto"
                    updated = updated.copy(
                        visionOrder = norm.visionOrder.ifEmpty { baseOrder },
                        chatOrder = norm.chatOrder.ifEmpty { baseOrder },
                        visionDisabled = norm.visionDisabled + globallyDisabled,
                        chatDisabled = norm.chatDisabled + globallyDisabled,
                        origoVisionModel = if (norm.origoVisionModel == "auto") mergedModel else norm.origoVisionModel,
                        origoChatModel = if (norm.origoChatModel == "auto") mergedModel else norm.origoChatModel
                    )
                }
                persist(updated)
            }
        }
    }

    if (showingOrigo) {
        OrigoModelDialog(
            slot = slot,
            status = origoStatus,
            loading = loadingOrigo,
            error = saveError ?: origoError,
            enabled = settings.isEnabled(AIProvider.ORIGO_ID, slot, model.origoUser),
            selected = origoModel,
            onDismiss = { showingOrigo = false },
            onRefresh = { refreshOrigo() },
            onEnable = { persist(settings.normalized(model.origoUser).settingEnabled(it, AIProvider.ORIGO_ID, slot)) },
            onSelect = { id ->
                val norm = settings.normalized(model.origoUser)
                persist(
                    when (slot) {
                        AISlot.VISION -> norm.copy(origoVisionModel = id)
                        AISlot.CHAT -> norm.copy(origoChatModel = id)
                        null -> norm.copy(providers = norm.providers.map { if (it.isOrigo) it.copy(model = id) else it })
                    }
                )
            }
        )
    }

    if (adding) {
        AddModelDialog(onDismiss = { adding = false }) { commit(settings.adding(it, model.origoUser)) }
    }

    editing?.let { item ->
        AIProviderDialog(
            title = item.displayName,
            start = item,
            existing = true,
            slot = slot,
            initiallyEnabled = settings.isEnabled(item.id, slot, model.origoUser),
            onBack = { editing = null },
            onClose = { editing = null },
            onSave = { edited, enabled -> commit(settings.updating(edited, enabled, slot, model.origoUser)) },
            onDelete = { commit(settings.removing(item.id, model.origoUser)) }
        )
    }

    if (confirmingReset) {
        Confirm(
            title = "确认清空原有模型配置？",
            text = "原有无法读取的自定义模型和 Key 将被移除，无法恢复。",
            yes = "清空并重置",
            no = "取消",
            close = { confirmingReset = false }
        ) {
            persist(AIModelSettings.initial(model.origoUser))
        }
    }
}

private val OrigoAIStatus.pointsText: String get() = String.format("%.2f", availablePoints)

/** 从对话页顶部弹出的模型设置窗口。 */
@Composable
fun AISettingsDialog(model: MoneyModel, onDismiss: () -> Unit, onChanged: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
            shape = MochiRoundedRectangle(28.dp),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("AI 模型", Modifier.weight(1f).semantics { heading() }, style = Serif.copy(fontSize = 24.sp))
                    ActionText(onDismiss) { Text("完成", fontWeight = FontWeight.SemiBold) }
                }
                AISettingsContent(model, onChanged = onChanged)
            }
        }
    }
}

private fun moveProvider(settings: AIModelSettings, slot: AISlot?, origoUser: Boolean, from: Int, to: Int): AIModelSettings {
    val norm = settings.normalized(origoUser)
    return when (slot) {
        AISlot.VISION -> {
            val list = norm.visionOrder.toMutableList()
            if (from in list.indices && to in list.indices) list.add(to, list.removeAt(from))
            norm.copy(visionOrder = list)
        }
        AISlot.CHAT -> {
            val list = norm.chatOrder.toMutableList()
            if (from in list.indices && to in list.indices) list.add(to, list.removeAt(from))
            norm.copy(chatOrder = list)
        }
        null -> {
            val list = norm.providers.toMutableList()
            if (from in list.indices && to in list.indices) list.add(to, list.removeAt(from))
            val ids = list.map { it.id }
            norm.copy(providers = list, visionOrder = ids, chatOrder = ids)
        }
    }
}

private val BadgeSize = 34.dp
private val BadgeGap = 12.dp

/** 模型列表的一行：圆形标记、名称和一句说明。没有图标时标记用名称首字。 */
@Composable
private fun ModelRow(
    title: String,
    note: String?,
    icon: ImageVector? = null,
    accent: Boolean = false,
    dimmed: Boolean = false,
    chevron: Boolean = true,
    tag: String? = null,
    color: Color = Color.Unspecified,
    noteColor: Color = Color.Unspecified,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current
    val ink = if (accent) t.clayText else c.onSurfaceVariant
    Row(
        Modifier.mochiListDivider(MochiListDefaults.RowPadding + BadgeSize + BadgeGap).fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = MochiListDefaults.RowMinHeight)
            .padding(horizontal = MochiListDefaults.RowPadding, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(BadgeSize).clip(CircleShape).background(if (accent) t.mark.copy(alpha = .15f) else t.track), Alignment.Center) {
            if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = ink)
            else Text(title.take(1).uppercase(), Modifier.clearAndSetSemantics {}, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = ink)
        }
        Column(Modifier.weight(1f).padding(start = BadgeGap), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false), style = MochiTheme.textStyles.body, color = color.takeOrElse { if (dimmed) c.onSurfaceVariant else c.onSurface }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (tag != null) Text(tag, Modifier.clip(CircleShape).background(t.mark.copy(alpha = .15f)).padding(horizontal = 7.dp, vertical = 1.dp), fontSize = 12.sp, color = t.clayText)
            }
            if (note != null) Text(note, fontSize = 14.sp, lineHeight = 20.sp, color = noteColor.takeOrElse { c.onSurfaceVariant })
        }
        if (chevron) Icon(Icons.Right, null, Modifier.padding(start = 8.dp).size(18.dp), tint = c.onSurfaceVariant)
    }
}

@Composable
private fun MoveButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick), Alignment.Center) {
        Icon(icon, label, Modifier.size(20.dp), tint = if (enabled) c.onSurface else c.outlineVariant)
    }
}

@Composable
internal fun AiSwitchRow(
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
            if (note != null) Text(note, fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant)
        }
        MochiSwitch(checked, onToggle, Modifier, enabled)
    }
}

// MARK: 模型弹窗

/** 模型设置里的弹窗外壳：返回或关闭、标题、右侧操作，下面是可滚动内容。含 Key，禁止截屏。 */
@Composable
private fun ModelDialog(
    title: String,
    onDismiss: () -> Unit,
    leading: ImageVector = Icons.Close,
    leadingLabel: String = "关闭",
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 20.dp),
            shape = MochiRoundedRectangle(28.dp),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(onDismiss) { Icon(leading, leadingLabel, Modifier.size(20.dp)) }
                    Text(
                        title,
                        Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    action?.invoke()
                }
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun OrigoModelDialog(
    slot: AISlot?,
    status: OrigoAIStatus?,
    loading: Boolean,
    error: String?,
    enabled: Boolean,
    selected: String,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onEnable: (Boolean) -> Unit,
    onSelect: (String) -> Unit
) {
    // 合并设置时截图也走这里，只列能识图的。
    val models = status?.models.orEmpty().filter { slot == AISlot.CHAT || it.vision }
    ModelDialog("元知 AI", onDismiss) {
        error?.let { Notice(it, error = true) }
        SettingGroup {
            SettingRow("剩余积分", value = status?.pointsText, trailing = SyncIcon, enabled = !loading, loading = loading, hint = "刷新剩余积分", onClick = onRefresh)
            AiSwitchRow(slot?.toggleTitle ?: "启用", checked = enabled, onToggle = onEnable)
        }
        SettingGroup("使用的模型") {
            @Composable
            fun choice(title: String, id: String, value: String? = null) =
                SettingRow(title, value = value, trailing = if (selected == id) Icons.Check else null, hint = if (selected == id) "已选中" else "选用") { onSelect(id) }
            choice("自动选择", "auto", "推荐")
            models.forEach { choice(it.label, it.id) }
            if (selected != "auto" && models.none { it.id == selected }) choice(selected, selected)
        }
    }
}

private enum class NewModel { DeepSeek, Other }

@Composable
private fun AddModelDialog(onDismiss: () -> Unit, onSave: (AIProvider) -> String?) {
    var picked by remember { mutableStateOf<NewModel?>(null) }
    // 两条路各有自己的表单，退回再选会重新开始，填过的 Key 不会带到另一家服务。
    when (picked) {
        null -> ModelDialog("添加模型", onDismiss) {
            SettingGroup {
                ModelRow("DeepSeek", "识图和对话都能用，只需填 Key", accent = true, tag = "推荐") { picked = NewModel.DeepSeek }
                ModelRow("其他服务", "自己填地址、Key 和模型", MoreIcon) { picked = NewModel.Other }
            }
        }
        else -> {
            val preset = AIPreset.DeepSeek.takeIf { picked == NewModel.DeepSeek }
            val start = remember {
                AIProvider(
                    id = UUID.randomUUID().toString().lowercase(),
                    kind = AIProviderKind.CUSTOM,
                    name = preset?.name.orEmpty(),
                    base = preset?.base.orEmpty(),
                    model = preset?.model.orEmpty(),
                    key = "",
                    supportsVision = true,
                    enabled = true
                )
            }
            AIProviderDialog(
                title = if (preset != null) "DeepSeek" else "其他服务",
                start = start,
                preset = preset,
                onBack = { picked = null },
                onClose = onDismiss,
                onSave = { created, _ -> onSave(created) }
            )
        }
    }
}

private enum class FormBusy { Models, Testing, Saving }

/** 填写一个模型。preset 只问 Key，existing 时多出开关、测试和删除。 */
@Composable
private fun AIProviderDialog(
    title: String,
    start: AIProvider,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onSave: (AIProvider, Boolean) -> String?,
    preset: AIPreset? = null,
    existing: Boolean = false,
    slot: AISlot? = null,
    initiallyEnabled: Boolean = true,
    onDelete: (() -> String?)? = null
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current

    var name by remember { mutableStateOf(start.name) }
    var base by remember { mutableStateOf(start.base) }
    var key by remember { mutableStateOf(start.key) }
    var modelId by remember { mutableStateOf(start.model) }
    var supportsVision by remember { mutableStateOf(start.supportsVision) }
    // 不能识图的模型在识图列表里本来就关着，打开识图能力后默认启用。
    var enabled by remember { mutableStateOf(initiallyEnabled || (slot == AISlot.VISION && !start.supportsVision)) }
    // 这个 Key 已经交给过哪个地址，换到别家时要拦下。
    var trusted by remember { mutableStateOf(if (start.key.isEmpty()) null else start.key to ServiceURL.host(start.base)?.lowercase()) }
    var error by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<FormBusy?>(null) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var unreachable by remember { mutableStateOf<String?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }
    val idle = busy == null

    fun draft() = start.copy(
        name = name.trim(),
        base = ServiceURL.typed(base),
        model = modelId.trim(),
        key = key.trim(),
        supportsVision = supportsVision,
        enabled = if (existing && slot == null) enabled else start.enabled
    )

    fun trust(item: AIProvider) { trusted = item.key to ServiceURL.host(item.base)?.lowercase() }

    // 换了服务还留着旧 Key 时拦下，免得把它发给另一家。
    fun keyReusedError(item: AIProvider): String? =
        trusted?.takeIf { (key, host) -> key == item.key && host != ServiceURL.host(item.base)?.lowercase() }?.let { "更换地址后请改用对应服务的 Key" }

    // 内容改过，之前的提示和测试结果就不作数了。
    fun edited() { error = null; testStatus = null }

    fun checked(): AIProvider? {
        focus.clearFocus()
        testStatus = null
        val item = draft()
        error = item.validationError ?: keyReusedError(item)
        return item.takeIf { error == null }
    }

    fun finish(item: AIProvider) {
        val failed = onSave(item, enabled)
        if (failed == null) onClose() else error = failed
    }

    fun run(kind: FormBusy, failed: (String) -> Unit, action: suspend () -> Unit) {
        busy = kind
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed((e as? ApiError)?.message ?: "连接失败")
            } finally {
                busy = null
            }
        }
    }

    fun save() {
        val item = checked() ?: return
        // 只改名称或开关时不用再连一次。
        if (existing && start.base == item.base && start.model == item.model && start.key == item.key) return finish(item)
        run(FormBusy.Saving, { unreachable = it }) {
            AIEngine.testProvider(item)
            finish(item)
        }
    }

    fun chooseModel() {
        focus.clearFocus()
        val item = draft()
        error = ServiceURL.baseError(item.base) ?: (if (item.key.isEmpty()) "先填 Key，才能读取可选的模型" else null) ?: keyReusedError(item)
        if (error != null) return
        run(FormBusy.Models, { error = it }) {
            models = ServiceURL.fetchModels(item.base, item.key)
            trust(item)
            choosing = true
        }
    }

    ModelDialog(
        title,
        onBack,
        leading = if (existing) Icons.Close else Icons.Left,
        leadingLabel = if (existing) "关闭" else "返回",
        action = { PrimaryButton("保存", if (busy == FormBusy.Saving) Modifier.semantics { contentDescription = "正在测试连接" } else Modifier, enabled = idle, busy = busy == FormBusy.Saving, compact = true) { save() } }
    ) {
        error?.let { Notice(it, error = true) }

        if (preset != null) {
            Input("API Key", key, { key = it; edited() }, null, idle, ImeAction.Done, { focus.clearFocus() }, secret = true)
            SettingGroup {
                SettingRow("去 DeepSeek 创建 Key", color = t.clayText, trailing = OutsideIcon, enabled = idle, hint = "打开浏览器") {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preset.keyPage))) }
                    catch (e: ActivityNotFoundException) { error = "没有可用的浏览器" }
                }
            }
            SettingNote("Key 只加密存在这台手机。费用由 DeepSeek 收取，识图和对话内容会直接发给 DeepSeek。")
        } else {
            val next = { focus.moveFocus(FocusDirection.Down); Unit }
            PlainInput("地址，如 https://api.openai.com/v1", base, { base = it; edited() }, null, idle, KeyboardType.Uri, ImeAction.Next, done = next)
            Input("Key", key, { key = it; edited() }, null, idle, ImeAction.Next, next, secret = true)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    PlainInput("模型", modelId, { modelId = it; edited() }, null, idle, KeyboardType.Ascii, ImeAction.Next, done = next)
                }
                SecondaryButton(
                    if (busy == FormBusy.Models) "读取中" else "选择",
                    Modifier.semantics { contentDescription = if (busy == FormBusy.Models) "正在读取模型" else "选择模型" },
                    enabled = idle
                ) { chooseModel() }
            }
            Input("名称（可不填）", name, { name = it }, null, idle, ImeAction.Done, { focus.clearFocus() })
            SettingNote("需兼容 OpenAI 接口。Key 只加密存在这台手机。")
            SettingGroup {
                AiSwitchRow("能识别图片", "关闭后只用于文字对话", supportsVision, idle) {
                    supportsVision = it
                }
                if (existing) AiSwitchRow(slot?.toggleTitle ?: "启用", checked = enabled && (slot != AISlot.VISION || supportsVision), enabled = idle && (slot != AISlot.VISION || supportsVision)) { enabled = it }
            }
        }

        if (existing) {
            SettingGroup {
                SettingRow("测试连接", color = t.clayText, trailing = null, enabled = idle, loading = busy == FormBusy.Testing) {
                    checked()?.let { item -> run(FormBusy.Testing, { testStatus = false to it }) { testStatus = true to AIEngine.testProvider(item); trust(item) } }
                }
                if (onDelete != null) SettingRow("删除这个模型", color = c.error, trailing = null, enabled = idle) { confirmingDelete = true }
            }
            testStatus?.let { (ok, text) -> Text(text, Modifier.padding(horizontal = 16.dp), fontSize = 13.sp, lineHeight = 19.sp, color = if (ok) t.clayText else c.error) }
        }
    }

    if (choosing) ModelChooser(models, modelId.trim(), { choosing = false }) { modelId = it; edited(); choosing = false }

    unreachable?.let { reason ->
        AlertDialog(
            onDismissRequest = { unreachable = null },
            confirmButton = { ActionText({ unreachable = null; finish(draft()) }) { Text("仍然保存") } },
            dismissButton = { ActionText({ unreachable = null }) { Text("返回修改", fontWeight = FontWeight.SemiBold) } },
            shape = CardShape,
            containerColor = c.surfaceContainerLow,
            title = { Text("没有连上") },
            text = { Text(reason) }
        )
    }

    if (confirmingDelete) {
        Confirm("删除“${start.displayName}”？", "保存的 Key 会一起删除。", "删除", "取消", { confirmingDelete = false }) {
            val failed = onDelete?.invoke()
            if (failed == null) onClose() else error = failed
        }
    }
}

private const val CHOICE_LIMIT = 80

/** 从服务返回的模型里挑一个。有的服务有几百个，只先列一部分，其余靠搜索。 */
@Composable
private fun ModelChooser(models: List<String>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    val found = remember(models, query) { models.filter { query.trim().lowercase() in it.lowercase() } }
    ModelDialog("选择模型", onDismiss, leading = Icons.Left, leadingLabel = "返回") {
        if (models.size > 8) PlainInput("搜索模型", query, { query = it }, null, true, KeyboardType.Ascii, ImeAction.Done) { focus.clearFocus() }
        if (found.isEmpty()) SettingNote("没有找到，可以返回后手动填写。")
        else SettingGroup {
            found.take(CHOICE_LIMIT).forEach { id ->
                SettingRow(id, trailing = if (id == selected) Icons.Check else null, hint = if (id == selected) "已选中" else "选用") { onPick(id) }
            }
        }
        if (found.size > CHOICE_LIMIT) SettingNote("还有 ${found.size - CHOICE_LIMIT} 个，输入名称查找。")
    }
}
