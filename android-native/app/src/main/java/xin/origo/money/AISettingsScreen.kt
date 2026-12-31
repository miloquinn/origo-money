package xin.origo.money

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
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
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

internal val SparkIcon = settingIcon(
    "spark",
    "M12 3l1.9 5.6L19.5 10.5l-5.6 1.9L12 18l-1.9-5.6L4.5 10.5l5.6-1.9L12 3ZM18.5 16l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8.8-2.2Z"
)
private val UpArrowIcon = settingIcon("up_arrow", "M12 19V5M6.5 10.5L12 5l5.5 5.5")
private val DownArrowIcon = settingIcon("down_arrow", "M12 5v14M6.5 13.5L12 19l5.5-5.5")
private val BoltIcon = settingIcon("bolt", "M13 3L5 14h6l-1 7 8-11h-6l1-7Z")

/** 高自由度 AI 模型设置：合并/分开设置、元知 AI 实时额度与选模、无限自定义接口、排序与自动回退。 */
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
    var testingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var testFeedback by remember { mutableStateOf<Map<String, Pair<Boolean, String>>>(emptyMap()) }
    var editingProvider by remember { mutableStateOf<AIProvider?>(null) }
    var addingCustom by remember { mutableStateOf(false) }
    var confirmingReset by remember { mutableStateOf(false) }
    var origoPickerOpen by remember { mutableStateOf(false) }

    val activeSlot: AISlot? = if (settings.separateModes) selectedSlot else null
    val ordered = remember(settings, activeSlot, model.origoUser) {
        settings.displayedProviders(activeSlot, model.origoUser)
    }

    fun persist(next: AIModelSettings) {
        saveError = null
        val clean = next.normalized(model.origoUser)
        try {
            model.saveAISettings(clean)
            settings = clean
            onChanged?.invoke()
        } catch (e: Exception) {
            saveError = e.message ?: "保存失败，请重试。"
        }
    }

    fun refreshOrigo() {
        if (!model.origoUser || loadingOrigo) return
        loadingOrigo = true
        origoError = null
        scope.launch {
            try {
                origoStatus = model.api.origoAIStatus()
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

    // 1. 合并 / 分开设置
    SettingGroup {
        AiSwitchRow(
            title = "识图与对话分开设置",
            note = if (settings.separateModes) "识图模型与对话模型各自独立排序" else "识图与对话共用同一套优先级",
            checked = settings.separateModes,
            enabled = !settings.unavailable
        ) { next ->
            val norm = settings.normalized(model.origoUser)
            var updated = norm.copy(separateModes = next)
            if (next) {
                val baseOrder = norm.providers.map { it.id }
                val globallyDisabled = norm.providers.filter { !it.enabled }.mapTo(HashSet()) { it.id }
                val origoModel = norm.providers.firstOrNull { it.isOrigo }?.model ?: "auto"
                updated = updated.copy(
                    visionOrder = norm.visionOrder.ifEmpty { baseOrder },
                    chatOrder = norm.chatOrder.ifEmpty { baseOrder },
                    visionDisabled = norm.visionDisabled + globallyDisabled,
                    chatDisabled = norm.chatDisabled + globallyDisabled,
                    origoVisionModel = if (norm.origoVisionModel == "auto") origoModel else norm.origoVisionModel,
                    origoChatModel = if (norm.origoChatModel == "auto") origoModel else norm.origoChatModel
                )
            }
            persist(updated)
        }
        if (settings.separateModes) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Segments(
                    listOf(AISlot.VISION.title, AISlot.CHAT.title),
                    if (selectedSlot == AISlot.VISION) 0 else 1
                ) { selectedSlot = if (it == 0) AISlot.VISION else AISlot.CHAT }
            }
        }
    }
    SettingNote(activeSlot?.subtitle ?: "截屏识图、无障碍识图与对话传图统一使用支持视觉的模型；合并模式下按下方顺序共用。")

    // 2. 官方元知 AI 额度与选模（严格仅官方服务器 + 元知账号可见）
    if (model.origoUser) {
        val currentOrigoModel = when (activeSlot) {
            AISlot.VISION -> settings.origoVisionModel
            AISlot.CHAT -> settings.origoChatModel
            null -> settings.providers.firstOrNull { it.isOrigo }?.model ?: "auto"
        }
        val selectableModels = remember(origoStatus, activeSlot, settings.separateModes) {
            val all = origoStatus?.models.orEmpty()
            if (activeSlot == AISlot.VISION || !settings.separateModes) all.filter { it.vision } else all
        }
        val currentOrigoLabel = if (currentOrigoModel == "auto") {
            "自动选择（推荐）"
        } else {
            selectableModels.firstOrNull { it.id == currentOrigoModel }?.label ?: currentOrigoModel
        }
        val quotaNote = when {
            origoStatus != null -> if (origoStatus!!.hasQuota) {
                "剩余 ${String.format("%.2f", origoStatus!!.availablePoints)} 积分"
            } else {
                "积分已用完，将自动回退至下方模型"
            }
            loadingOrigo -> "正在查询额度…"
            origoError != null -> origoError!!
            else -> "使用当前元知账号自有额度"
        }

        SettingGroup("官方服务") {
            SettingRow(
                title = "元知 AI 额度",
                icon = SparkIcon,
                note = quotaNote,
                noteColor = when {
                    origoStatus?.hasQuota == false -> t.warnInk
                    origoError != null -> c.error
                    else -> c.onSurfaceVariant
                },
                trailing = SyncIcon,
                enabled = !loadingOrigo && !settings.unavailable,
                loading = loadingOrigo,
                hint = "刷新元知 AI 额度"
            ) { refreshOrigo() }

            Box {
                SettingRow(
                    title = if (activeSlot == null) "元知 AI 模型" else "元知 AI（${activeSlot.title}）",
                    value = currentOrigoLabel,
                    enabled = !settings.unavailable
                ) { origoPickerOpen = true }
                DropdownMenu(
                    expanded = origoPickerOpen,
                    onDismissRequest = { origoPickerOpen = false },
                    shape = RoundedCornerShape(20.dp),
                    containerColor = c.surfaceContainerLow
                ) {
                    fun selectModel(id: String) {
                        origoPickerOpen = false
                        val updated = when (activeSlot) {
                            AISlot.VISION -> settings.copy(origoVisionModel = id)
                            AISlot.CHAT -> settings.copy(origoChatModel = id)
                            null -> settings.copy(
                                providers = settings.providers.map { if (it.isOrigo) it.copy(model = id) else it }
                            )
                        }
                        persist(updated)
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                "自动选择（推荐）",
                                fontWeight = if (currentOrigoModel == "auto") FontWeight.SemiBold else FontWeight.Normal,
                                color = if (currentOrigoModel == "auto") t.clayText else c.onSurface
                            )
                        },
                        onClick = { selectModel("auto") }
                    )
                    selectableModels.forEach { item ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    item.label,
                                    fontWeight = if (currentOrigoModel == item.id) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (currentOrigoModel == item.id) t.clayText else c.onSurface
                                )
                            },
                            onClick = { selectModel(item.id) }
                        )
                    }
                }
            }
        }
        SettingNote("官方服务器登录后默认优先使用元知 AI；额度不足（402）时自动切到列表中的下一个自定义模型。")
    }

    // 3. 模型调用顺序（自动回退 + 自由排序 + 单条测试 + 增删改）
    val listHeader = activeSlot?.let { "${it.title}顺序（自动回退）" } ?: "模型调用顺序（自动回退）"
    SettingGroup(listHeader) {
        if (ordered.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("还没有配置任何模型", style = MochiTheme.textStyles.body, color = c.onSurface)
                Text("添加自己的 OpenAI 兼容 API（如视觉大模型），即可使用截屏识图和对话记账。", fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant)
            }
        } else {
            ordered.forEachIndexed { index, provider ->
                val enabled = settings.isEnabled(provider.id, activeSlot, model.origoUser)
                val visionBlocked = activeSlot == AISlot.VISION && !provider.supportsVision
                val feedback = testFeedback[provider.id]
                val testing = provider.id in testingIds

                Column(
                    Modifier
                        .settingDivider(icon = false)
                        .fillMaxWidth()
                        .clickable(enabled = !provider.isOrigo && !settings.unavailable) { editingProvider = provider }
                        .padding(horizontal = MochiListDefaults.RowPadding, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(if (index == 0 && enabled && !visionBlocked) t.clayText else t.track)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                if (index == 0) "主" else "备$index",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (index == 0 && enabled && !visionBlocked) c.onPrimary else c.onSurfaceVariant
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    provider.displayName,
                                    style = MochiTheme.textStyles.body,
                                    color = if (enabled && !visionBlocked) c.onSurface else c.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (visionBlocked) {
                                    Text(
                                        "仅对话",
                                        Modifier.clip(CircleShape).background(t.warnSoft).padding(horizontal = 6.dp, vertical = 1.dp),
                                        fontSize = 11.sp,
                                        color = t.warnInk
                                    )
                                }
                            }
                            Text(
                                provider.detailSubtitle,
                                fontSize = 13.sp,
                                color = c.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (feedback != null) {
                                Text(
                                    feedback.second,
                                    fontSize = 12.sp,
                                    color = if (feedback.first) t.clayText else c.error,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (testing) {
                            MochiProgressRing(null, Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            MochiSwitch(
                                checked = enabled && !visionBlocked,
                                onCheckedChange = { next ->
                                    val updated = when (activeSlot) {
                                        AISlot.VISION -> settings.copy(
                                            visionDisabled = if (next) settings.visionDisabled - provider.id else settings.visionDisabled + provider.id
                                        )
                                        AISlot.CHAT -> settings.copy(
                                            chatDisabled = if (next) settings.chatDisabled - provider.id else settings.chatDisabled + provider.id
                                        )
                                        null -> settings.copy(
                                            providers = settings.providers.map {
                                                if (it.id == provider.id) it.copy(enabled = next) else it
                                            }
                                        )
                                    }
                                    persist(updated)
                                },
                                enabled = !visionBlocked && !settings.unavailable
                            )
                        }
                    }

                    // 排序与单条操作栏（触控友好、不误触）
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (ordered.size > 1 && index > 0) {
                            SmallActionChip("上移", UpArrowIcon, enabled = !settings.unavailable) {
                                persist(moveProvider(settings, activeSlot, model.origoUser, index, index - 1))
                            }
                        }
                        if (ordered.size > 1 && index < ordered.lastIndex) {
                            SmallActionChip("下移", DownArrowIcon, enabled = !settings.unavailable) {
                                persist(moveProvider(settings, activeSlot, model.origoUser, index, index + 1))
                            }
                        }
                        SmallActionChip("测试", BoltIcon, enabled = !testing && !settings.unavailable) {
                            testingIds = testingIds + provider.id
                            scope.launch {
                                try {
                                    val msg = model.testAIProvider(provider)
                                    testFeedback = testFeedback + (provider.id to (true to msg))
                                } catch (e: Exception) {
                                    testFeedback = testFeedback + (provider.id to (false to ((e as? ApiError)?.message ?: e.message ?: "连接失败")))
                                } finally {
                                    testingIds = testingIds - provider.id
                                }
                            }
                        }
                        if (!provider.isOrigo) {
                            SmallActionChip("编辑", null, enabled = !settings.unavailable) {
                                editingProvider = provider
                            }
                        }
                    }
                }
            }
        }

        SettingRow("添加自定义模型", Icons.Plus, enabled = !settings.unavailable) { addingCustom = true }
    }
    SettingNote("从上到下依次尝试。首位无额度、限流或请求失败时自动回退到下一项。")

    // 4. 截屏识图行为
    SettingGroup("识图记账行为") {
        AiSwitchRow(
            title = "已付款单笔自动入账",
            note = "快捷截屏或无障碍识图确认单笔已付款时直接入账并弹卡片，随时点开修改；待支付与退款永不自动入账。",
            checked = settings.autoRecordQuickCapture,
            enabled = !settings.unavailable
        ) { next ->
            persist(settings.copy(autoRecordQuickCapture = next))
        }
    }

    if (addingCustom) {
        AIProviderEditorDialog(
            model = model,
            provider = null,
            onDismiss = { addingCustom = false },
            onSave = { created ->
                val norm = settings.normalized(model.origoUser)
                val updated = norm.copy(
                    providers = norm.providers + created,
                    visionOrder = norm.visionOrder + created.id,
                    chatOrder = norm.chatOrder + created.id,
                    visionDisabled = if (!created.supportsVision) norm.visionDisabled + created.id else norm.visionDisabled
                )
                persist(updated)
                addingCustom = false
            }
        )
    }

    editingProvider?.let { item ->
        AIProviderEditorDialog(
            model = model,
            provider = item,
            onDismiss = { editingProvider = null },
            onSave = { edited ->
                val norm = settings.normalized(model.origoUser)
                val updated = norm.copy(
                    providers = norm.providers.map { if (it.id == edited.id) edited else it },
                    visionDisabled = when {
                        !edited.supportsVision -> norm.visionDisabled + edited.id
                        !item.supportsVision && edited.supportsVision -> norm.visionDisabled - edited.id
                        else -> norm.visionDisabled
                    }
                )
                persist(updated)
                editingProvider = null
            },
            onDelete = {
                val norm = settings.normalized(model.origoUser)
                val updated = norm.copy(
                    providers = norm.providers.filterNot { it.id == item.id && !it.isOrigo },
                    visionOrder = norm.visionOrder.filterNot { it == item.id },
                    chatOrder = norm.chatOrder.filterNot { it == item.id },
                    visionDisabled = norm.visionDisabled - item.id,
                    chatDisabled = norm.chatDisabled - item.id
                )
                testFeedback = testFeedback - item.id
                persist(updated)
                editingProvider = null
            }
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

@Composable
private fun SmallActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(c.surfaceContainerHighest)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(14.dp), tint = c.onSurfaceVariant)
        Text(label, fontSize = 12.sp, color = c.onSurfaceVariant, fontWeight = FontWeight.Medium)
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

// MARK: 新增 / 编辑自定义 OpenAI 兼容模型弹窗

@Composable
private fun AIProviderEditorDialog(
    model: MoneyModel,
    provider: AIProvider?,
    onDismiss: () -> Unit,
    onSave: (AIProvider) -> Unit,
    onDelete: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current

    var name by remember { mutableStateOf(provider?.name.orEmpty()) }
    var base by remember { mutableStateOf(provider?.base?.ifEmpty { "https://" } ?: "https://") }
    var key by remember { mutableStateOf(provider?.key.orEmpty()) }
    var modelId by remember { mutableStateOf(provider?.model.orEmpty()) }
    var supportsVision by remember { mutableStateOf(provider?.supportsVision ?: true) }
    var tried by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fetchingModels by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val keyFocus = remember { FocusRequester() }

    fun apply(preset: AIPreset) {
        // 旧地址的测试结果不能显示在新地址下。
        if (testing || fetchingModels) return
        if (!preset.keepsKey(base)) key = ""
        name = preset.name
        base = preset.base
        modelId = preset.model
        supportsVision = true
        fetchedModels = emptyList()
        testStatus = null
        error = null
        tried = false
        keyFocus.requestFocus()
    }

    fun draft() = AIProvider(
        id = provider?.id ?: UUID.randomUUID().toString().lowercase(),
        kind = AIProviderKind.CUSTOM,
        name = name.trim(),
        base = ServiceURL.clean(base),
        model = modelId.trim(),
        key = key.trim(),
        supportsVision = supportsVision,
        enabled = provider?.enabled ?: true
    )

    fun keyReusedError(): String? {
        val prev = provider ?: return null
        return if (prev.key.isNotEmpty() && ServiceURL.clean(prev.base) != ServiceURL.clean(base) && prev.key == key.trim()) {
            "更换地址后请改用对应服务的 Key"
        } else null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 20.dp),
            shape = MochiRoundedRectangle(28.dp),
            color = c.background
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    if (provider == null) "添加自定义模型" else "编辑模型",
                    Modifier.semantics { heading() },
                    style = Serif.copy(fontSize = 24.sp)
                )

                error?.let { Notice(it, error = true) }

                if (provider == null) {
                    val preset = AIPreset.DeepSeek
                    val chosen = preset.matches(base, modelId)
                    SettingGroup("推荐") {
                        SettingRow(
                            preset.name,
                            note = if (chosen) "地址和模型已填好，粘贴 Key 就能用" else "识图和对话都能用，只需填 Key",
                            value = if (chosen) "已选用" else "选用",
                            trailing = if (chosen) Icons.Check else null,
                            hint = "填入 DeepSeek 的地址和模型"
                        ) { apply(preset) }
                        SettingRow("去 DeepSeek 开放平台创建 Key", trailing = OutsideIcon, hint = "打开浏览器") {
                            try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preset.keyPage))) }
                            catch (e: ActivityNotFoundException) { error = "没有可用的浏览器" }
                        }
                    }
                    Text(
                        "费用由 DeepSeek 收取。识图和对话的内容会从手机直接发给 DeepSeek。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = c.onSurfaceVariant
                    )
                }

                Input(
                    label = "备注名称（选填，如主力视觉）",
                    value = name,
                    change = { name = it },
                    error = null,
                    enabled = true,
                    action = ImeAction.Next,
                    done = { focus.moveFocus(FocusDirection.Down) }
                )
                PlainInput(
                    label = "API 根地址",
                    value = base,
                    change = { base = it; error = null },
                    error = ServiceURL.baseError(base).takeIf { tried },
                    enabled = true,
                    keyboard = KeyboardType.Uri,
                    action = ImeAction.Next,
                    done = { focus.moveFocus(FocusDirection.Down) }
                )
                Text(
                    if (model.origoUser) "例如 https://api.openai.com/v1 或 https://platform.origo.xin/v1" else "例如 https://api.openai.com/v1",
                    fontSize = 12.sp,
                    color = c.onSurfaceVariant
                )
                Input(
                    label = "API Key",
                    value = key,
                    change = { key = it; error = null },
                    error = "请填写 Key".takeIf { tried && key.isBlank() },
                    enabled = true,
                    action = ImeAction.Next,
                    done = { focus.moveFocus(FocusDirection.Down) },
                    secret = true,
                    requester = keyFocus,
                    help = "仅通过 AndroidKeyStore 加密保存在本机，绝不上传给记元服务器"
                )
                PlainInput(
                    label = "模型 ID",
                    value = modelId,
                    change = { modelId = it; error = null },
                    error = "请填写模型名".takeIf { tried && modelId.isBlank() },
                    enabled = true,
                    keyboard = KeyboardType.Ascii,
                    action = ImeAction.Done,
                    done = { focus.clearFocus() }
                )
                Text(
                    "如 deepseek-flash / gemini-2.5-flash / gpt-4o-mini",
                    fontSize = 12.sp,
                    color = c.onSurfaceVariant
                )

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        SecondaryButton(
                            text = if (fetchingModels) "拉取中…" else "拉取模型列表",
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !fetchingModels
                        ) {
                            focus.clearFocus()
                            error = null
                            ServiceURL.baseError(base)?.let { error = it; return@SecondaryButton }
                            if (key.isBlank()) { error = "请先填写 API Key 再拉取模型列表"; return@SecondaryButton }
                            keyReusedError()?.let { error = it; return@SecondaryButton }
                            fetchingModels = true
                            scope.launch {
                                try {
                                    val list = ServiceURL.fetchModels(base, key)
                                    fetchedModels = list
                                    if (modelId.isBlank() && list.isNotEmpty()) modelId = list.first()
                                    modelMenuOpen = true
                                } catch (e: Exception) {
                                    error = (e as? ApiError)?.message ?: "拉取模型列表失败，请手动输入模型 ID"
                                } finally {
                                    fetchingModels = false
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = modelMenuOpen && fetchedModels.isNotEmpty(),
                            onDismissRequest = { modelMenuOpen = false },
                            shape = RoundedCornerShape(18.dp),
                            containerColor = c.surfaceContainerLow
                        ) {
                            fetchedModels.forEach { id ->
                                DropdownMenuItem(
                                    text = { Text(id, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = { modelId = id; modelMenuOpen = false }
                                )
                            }
                        }
                    }

                    SecondaryButton(
                        text = if (testing) "测试中…" else "测试连接",
                        modifier = Modifier.weight(1f),
                        enabled = !testing
                    ) {
                        tried = true
                        focus.clearFocus()
                        error = null
                        testStatus = null
                        val item = draft()
                        item.validationError?.let { error = it; return@SecondaryButton }
                        keyReusedError()?.let { error = it; return@SecondaryButton }
                        testing = true
                        scope.launch {
                            try {
                                val msg = model.testAIProvider(item)
                                testStatus = true to msg
                            } catch (e: Exception) {
                                testStatus = false to ((e as? ApiError)?.message ?: e.message ?: "连接失败")
                            } finally {
                                testing = false
                            }
                        }
                    }
                }

                testStatus?.let { (ok, msg) ->
                    Text(msg, fontSize = 13.sp, color = if (ok) t.clayText else c.error)
                }

                SettingGroup {
                    AiSwitchRow(
                        title = "支持识图（视觉输入）",
                        note = "关闭后仅用于文字对话，截屏识图时会自动跳过。",
                        checked = supportsVision
                    ) { supportsVision = it }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onDelete != null) {
                        ActionText({ confirmingDelete = true }) { Text("删除", color = c.error) }
                    } else {
                        Box(Modifier.size(1.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ActionText(onDismiss) { Text("取消", color = c.onSurfaceVariant) }
                        PrimaryButton("保存") {
                            tried = true
                            focus.clearFocus()
                            error = null
                            val item = draft()
                            item.validationError?.let { error = it; return@PrimaryButton }
                            keyReusedError()?.let { error = it; return@PrimaryButton }
                            onSave(item)
                        }
                    }
                }
            }
        }
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            confirmButton = {
                ActionText({ confirmingDelete = false; onDelete?.invoke() }) {
                    Text("删除", color = c.error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = { ActionText({ confirmingDelete = false }) { Text("取消", color = c.onSurfaceVariant) } },
            shape = CardShape,
            containerColor = c.surfaceContainerLow,
            title = { Text("删除“${draft().displayName}”？") },
            text = { Text("删除后将从优先级列表移除该自定义模型和 Key。") }
        )
    }
}
