package xin.origo.money

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.shape.MochiRoundedRectangle

private fun stroke(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
private val CameraIcon = stroke("camera", "M4 6.5h4l1.5-2h5l1.5 2h4a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2ZM16 13a4 4 0 1 1-8 0 4 4 0 0 1 8 0")
private val PhotoIcon = stroke("photo", "M5.5 4.75h13a1.75 1.75 0 0 1 1.75 1.75v11a1.75 1.75 0 0 1-1.75 1.75h-13a1.75 1.75 0 0 1-1.75-1.75v-11a1.75 1.75 0 0 1 1.75-1.75ZM4.25 17l4.5-4.75 3.75 3.75 2.25-2.25 5 4.25M15 9h.01")
private val SendIcon = stroke("send", "M12 19V5.5M6.25 11.25 12 5.5l5.75 5.75")
private val StopIcon = stroke("stop", "M8 8h8v8H8Z")
private val TrashIcon = stroke("trash", "M4.75 7h14.5M9.5 7V4.75h5V7M6.5 7l.75 11.5a1.75 1.75 0 0 0 1.75 1.65h6a1.75 1.75 0 0 0 1.75-1.65L17.5 7")

private const val Example = "买相机花了 3800，旧机卖了 1500 还没到账"

/** AI 记账对话页。纯视觉发图 + 对话均按用户配置的模型顺序自动回退，彻底去除本地文字提取。 */
@Composable
fun ChatScreen(model: MoneyModel, chat: ChatSession = model.chatSession) {
    var setting by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val input = remember { FocusRequester() }
    var editing by remember { mutableStateOf(false) }
    val openSettings = { focus.clearFocus(); setting = true }

    fun refreshConfig() { chat.settings = model.aiSettings() }
    fun checked(needsVision: Boolean, act: () -> Unit) {
        val current = model.aiSettings()
        chat.settings = current
        val slot = if (needsVision) AISlot.VISION else AISlot.CHAT
        if (current.unavailable || current.runnableProviders(slot, model.origoUser).isEmpty()) openSettings() else act()
    }
    fun start(text: String) { chat.text = TextFieldValue(text, TextRange(text.length)); input.requestFocus() }

    LaunchedEffect(chat, model.session, model.user?.id) { refreshConfig() }

    val topSlot = if (chat.photo != null) AISlot.VISION else AISlot.CHAT
    val headerLabel = chat.settings?.summaryLabel(topSlot, model.origoUser) ?: "AI 模型"
    val list = rememberLazyListState()
    val bottom = WindowInsets.navigationBars.add(WindowInsets(bottom = 88.dp))

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        FloatingBarViewport(
            offset = { if (list.canScrollForward) Int.MAX_VALUE else 0 },
            modifier = Modifier.weight(1f),
            header = {
                PageBar(Page.Chat.label, Modifier.widthIn(max = 720.dp).padding(start = 20.dp, end = 12.dp)) {
                    Row(Modifier.weight(2f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                        Row(
                            Modifier.weight(1f, fill = false).clip(CircleShape)
                                .clickable(onClickLabel = "AI 模型设置", role = Role.Button, onClick = openSettings)
                                .heightIn(min = 48.dp).padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                headerLabel,
                                Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(Icons.Down, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (chat.messages.isNotEmpty()) ActionIcon({ focus.clearFocus(); clearing = true }) {
                            Icon(TrashIcon, "清空对话", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        ) { inset ->
            Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                if (chat.messages.isEmpty()) Welcome(Modifier.fillMaxSize().padding(top = inset)) { start(Example) }
                else Conversation(model, chat, list, inset, Modifier.fillMaxSize()) { id ->
                    val target = chat.messages.firstOrNull { it.id == id }
                    checked(target?.jpeg != null) { chat.retry(model, id) }
                }
            }
        }
        Box(
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .windowInsetsPadding(if (editing) bottom.union(WindowInsets.ime) else bottom)
        ) {
            Composer(model, chat, input, { editing = it }) { checked(chat.photo != null) { chat.send(model) } }
        }
    }

    if (clearing) Confirm("清空这次对话？", "已保存的流水不受影响。", "清空", "取消", { clearing = false }) { chat.clear() }
    if (setting) AISettingsDialog(model, onDismiss = { setting = false }) { refreshConfig() }
}

@Composable
private fun Welcome(modifier: Modifier, fill: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)
    ) {
        Text("花了什么，说一句或发张截图", Modifier.semantics { heading() }, textAlign = TextAlign.Center, style = Serif.copy(fontSize = 24.sp, lineHeight = 32.sp))
        Text(
            Example,
            Modifier.clip(MochiRoundedRectangle(20.dp)).background(c.surfaceContainerHighest)
                .clickable(onClickLabel = "填入输入框", role = Role.Button, onClick = fill)
                .padding(horizontal = 18.dp, vertical = 13.dp),
            fontSize = 15.sp, lineHeight = 23.sp, textAlign = TextAlign.Center, color = c.onSurfaceVariant
        )
    }
}

@Composable
private fun Conversation(model: MoneyModel, chat: ChatSession, list: androidx.compose.foundation.lazy.LazyListState, topInset: androidx.compose.ui.unit.Dp, modifier: Modifier, retry: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current
    val focus = LocalFocusManager.current
    var linked by remember(chat) { mutableStateOf<Linked?>(null) }
    fun open(id: String, index: Int, draft: ChatDraft, old: Entry?) { if (model.reviewChat(draft, old)) chat.open(id, index) }
    LaunchedEffect(chat.revision) { list.scrollToItem(0) }
    LazyColumn(
        modifier.fillMaxWidth(), list, PaddingValues(start = 16.dp, end = 16.dp, top = topInset + 12.dp, bottom = 12.dp),
        reverseLayout = true, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.Top)
    ) {
        if (chat.sending) item("waiting") {
            Row(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                MochiProgressRing(null, Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("正在等待 AI 回复", fontSize = 14.sp, color = c.onSurfaceVariant)
            }
        }
        items(chat.messages.asReversed(), key = { it.id }) { message ->
            if (message.mine) Mine(message, !chat.sending, { chat.remove(message.id) }) { retry(message.id) }
            else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (message.text.isNotEmpty()) SelectionContainer {
                    Text(message.text, Modifier.padding(horizontal = 4.dp), fontSize = 16.sp, lineHeight = 25.sp)
                }
                if (message.drafts.isNotEmpty()) DraftList(message.drafts, message.opened) { index ->
                    focus.clearFocus()
                    val draft = message.drafts[index]
                    model.checkChat(draft, { linked = Linked(message.id, index, draft, it) }) { open(message.id, index, draft, null) }
                }
                if (!message.usedModel.isNullOrBlank() || !message.fallbackNote.isNullOrBlank()) {
                    Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        message.usedModel?.let { Text("模型：$it", fontSize = 12.sp, color = c.onSurfaceVariant) }
                        message.fallbackNote?.let { Text(it, fontSize = 12.sp, color = t.warnInk) }
                    }
                }
            }
        }
    }
    linked?.let { l ->
        LinkedDialog(l, { linked = null }) { old ->
            linked = null
            open(l.message, l.index, if (old == null) l.draft.copy(requestId = UUID.randomUUID().toString()) else l.draft, old)
        }
    }
}

private class Linked(val message: String, val index: Int, val draft: ChatDraft, val old: Entry)

@Composable
private fun LinkedDialog(l: Linked, close: () -> Unit, choose: (Entry?) -> Unit) {
    val c = MaterialTheme.colorScheme
    val old = l.old.fields
    AlertDialog(
        close,
        {
            ActionText({ choose(l.old) }) { Text("修改原笔", fontWeight = FontWeight.SemiBold) }
            ActionText({ choose(null) }) { Text("另记一笔", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { ActionText(close) { Text("取消", color = c.onSurfaceVariant) } },
        shape = CardShape, containerColor = c.surfaceContainerLow,
        title = { Text("是同一笔吗？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("账本里已有一笔相近的流水。同一笔就修改原笔，不是就另记一笔。")
                LinkedSide("已有", old.merchant, old.signed, old.time.take(16).replace('T', ' '), l.old.sourceDetail)
                MochiHorizontalDivider(color = c.outlineVariant)
                LinkedSide("草稿", l.draft.merchant.ifBlank { "对象待填" }, Money.parse(l.draft.amount)?.let(Money::full) ?: l.draft.amount, l.draft.date.ifBlank { "时间未识别" }, null)
            }
        }
    )
}

@Composable
private fun LinkedSide(label: String, merchant: String, amount: String, time: String, source: String?) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 13.sp, color = c.onSurfaceVariant)
        Text(merchant, fontSize = 16.sp, color = c.onSurface, fontWeight = FontWeight.SemiBold)
        Text(amount, fontSize = 16.sp, color = c.onSurface)
        Text(time, fontSize = 14.sp, color = c.onSurfaceVariant)
        if (source != null) Text(source, fontSize = 14.sp, color = c.onSurfaceVariant)
    }
}

@Composable
private fun Mine(message: ChatSession.Message, enabled: Boolean, remove: () -> Unit, retry: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(start = 44.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        message.thumb?.let {
            val shape = RoundedCornerShape(18.dp)
            Image(it, "已选的图片", Modifier.widthIn(max = 200.dp).heightIn(max = 220.dp).clip(shape).border(0.8.dp, c.outlineVariant, shape))
        }
        SelectionContainer {
            Text(message.text, Modifier.clip(MochiRoundedRectangle(20.dp)).background(c.surfaceContainerHighest).padding(horizontal = 16.dp, vertical = 11.dp), fontSize = 16.sp, lineHeight = 24.sp)
        }
        message.failure?.let { reason ->
            Text(reason, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = c.error, textAlign = TextAlign.End)
            Row {
                ActionText(remove) { Text("删除", color = c.onSurfaceVariant) }
                ActionText(retry, enabled = enabled) { Text("重试", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun DraftList(drafts: List<ChatDraft>, opened: Set<Int>, review: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Panel(padding = PaddingValues(0.dp)) {
            drafts.forEachIndexed { index, draft ->
                if (index > 0) MochiHorizontalDivider(Modifier.padding(horizontal = 18.dp), color = c.outlineVariant)
                DraftRow(draft, index in opened) { review(index) }
            }
        }
        Text("核对并保存后才生效", Modifier.padding(horizontal = 18.dp), fontSize = 13.sp, color = c.onSurfaceVariant)
    }
}

@Composable
private fun DraftRow(draft: ChatDraft, opened: Boolean, review: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current
    val receivable = draft.kind == "receivable"
    val kind = Kind.entries.firstOrNull { it.key == draft.kind }
    val label = if (receivable) "待收款" else if (kind == Kind.Expense) "已付" else kind?.label ?: "类型待选"
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "打开编辑页核对", role = Role.Button, onClick = review)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    Modifier.clip(CircleShape).background(if (receivable) t.warnSoft else c.surfaceContainerHighest).padding(horizontal = 9.dp, vertical = 2.dp),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, color = if (receivable) t.warnInk else c.onSurface
                )
                if (receivable) Text("不计入收入", fontSize = 13.sp, color = c.onSurfaceVariant)
            }
            val amount = Money.parse(draft.amount)?.let(Money::full) ?: "金额待填"
            Text(amount, style = Serif.copy(fontSize = when { amount.length > 15 -> 19.sp; amount.length > 12 -> 22.sp; else -> 26.sp }))
            Text(
                listOf(draft.merchant.ifEmpty { "对象待填" }, draft.category.ifEmpty { "分类待填" }, if (draft.date.startsWith(Day.today)) draft.date.takeLast(5) else draft.date)
                    .filter { it.isNotEmpty() }.joinToString(" · "),
                fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (draft.existingID != null) Text("已有相近流水，打开时选择", fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = t.clayText)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val tint = if (opened) c.onSurfaceVariant else t.clayText
            Text(if (opened) "已打开" else "核对", fontSize = 14.sp, maxLines = 1, softWrap = false, color = tint, fontWeight = if (opened) FontWeight.Normal else FontWeight.SemiBold)
            Icon(Icons.Right, null, Modifier.size(16.dp), tint = tint)
        }
    }
}

@Composable
private fun AttachmentMenu(model: MoneyModel, chat: ChatSession) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    var captureName by rememberSaveable { mutableStateOf<String?>(null) }
    val directory = remember(context) { File(context.cacheDir, "chat-camera") }
    fun cameraUri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.chat.camera", file)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = captureName?.let { File(directory, it) }
        captureName = null
        if (ok && file != null && file.isFile) chat.load(model, resolver, cameraUri(file), file)
        else {
            file?.delete()
            if (ok) model.toast = "没有读出照片，请重新拍摄。"
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) chat.load(model, resolver, uri)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (resolver.getType(uri)?.startsWith("image/") == true) chat.load(model, resolver, uri)
            else model.openBill(uri)
        }
    }
    Box {
        ActionIcon({ expanded = true }, Modifier.background(colors.surfaceContainerLow, CircleShape)) {
            Icon(Icons.Plus, "添加附件", tint = colors.onSurface)
        }
        DropdownMenu(
            expanded, { expanded = false }, modifier = Modifier.widthIn(min = 196.dp),
            shape = RoundedCornerShape(24.dp), containerColor = colors.surfaceContainerLow
        ) {
            DropdownMenuItem(text = { Text("相机") }, leadingIcon = { Icon(CameraIcon, null) }, onClick = {
                expanded = false
                try {
                    directory.mkdirs()
                    directory.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000L }?.forEach { it.delete() }
                    val file = File.createTempFile("photo-", ".jpg", directory)
                    captureName = file.name
                    camera.launch(cameraUri(file))
                } catch (_: Exception) {
                    captureName?.let { File(directory, it).delete() }
                    captureName = null
                    model.toast = "无法打开相机，请从照片中选择。"
                }
            })
            DropdownMenuItem(text = { Text("照片") }, leadingIcon = { Icon(PhotoIcon, null) }, onClick = {
                expanded = false
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            })
            DropdownMenuItem(text = { Text("文件") }, leadingIcon = { Icon(Icons.File, null) }, onClick = {
                expanded = false
                files.launch(arrayOf(
                    "image/*", "text/csv", "text/comma-separated-values", "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                ))
            })
        }
    }
}

@Composable
private fun Composer(model: MoneyModel, chat: ChatSession, input: FocusRequester, editing: (Boolean) -> Unit, send: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val photo = chat.photo
    val on = chat.sending || chat.ready
    val sendColor by animateColorAsState(if (on) c.primary else c.surfaceContainerHighest, label = "send")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom
    ) {
        AttachmentMenu(model, chat)
        MochiSurface(Modifier.weight(1f), shape = RoundedCornerShape(24.dp), color = c.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth()) {
                chat.photoError?.let {
                    Text(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = c.error)
                }
                if (chat.loadingPhoto || photo != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)).background(c.surfaceContainerHighest), Alignment.Center) {
                            if (photo != null) Image(photo.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else MochiProgressRing(null, Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                        Text(
                            if (photo == null) "正在压缩图片…" else "图片将直传当前视觉 AI 模型识别",
                            Modifier.weight(1f), fontSize = 13.sp, color = c.onSurfaceVariant
                        )
                        ActionIcon({ chat.dropPhoto() }) { Icon(Icons.Close, "移除图片", Modifier.size(20.dp), tint = c.onSurfaceVariant) }
                    }
                }
                Row(Modifier.padding(start = 17.dp), verticalAlignment = Alignment.Bottom) {
                    BasicTextField(
                        chat.text, { chat.text = it },
                        Modifier.weight(1f).focusRequester(input).onFocusChanged { editing(it.isFocused) }
                            .semantics { contentDescription = "记一笔…" }.padding(vertical = 12.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface),
                        cursorBrush = SolidColor(c.primary), maxLines = 5,
                        decorationBox = { field ->
                            Box {
                                if (chat.text.text.isEmpty()) Text("记一笔…", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                                field()
                            }
                        }
                    )
                    ActionIcon({ if (chat.sending) chat.stop() else send() }, enabled = on) {
                        Box(Modifier.size(36.dp).clip(CircleShape).background(sendColor), Alignment.Center) {
                            Icon(if (chat.sending) StopIcon else SendIcon, if (chat.sending) "停止等待" else "发送", Modifier.size(20.dp), tint = if (on) c.onPrimary else c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/* 会话 */

/** 一次对话，只在内存里。换账号或换账本时由外层换新。 */
class ChatSession {
    data class Message(
        val mine: Boolean,
        val text: String,
        val thumb: ImageBitmap? = null,
        val jpeg: ByteArray? = null,
        val drafts: List<ChatDraft> = emptyList(),
        val opened: Set<Int> = emptySet(),
        val waiting: Boolean = false,
        val failure: String? = null,
        val usedModel: String? = null,
        val fallbackNote: String? = null,
        val id: String = UUID.randomUUID().toString()
    ) {
        val turn: ChatTurn get() = ChatTurn(if (mine) "user" else "assistant", if (drafts.isEmpty()) text else structured())
        private fun structured(): String {
            var out = text
            for (limit in listOf(480, 120, 40, 0)) {
                val rows = JSONArray()
                for (d in drafts) {
                    rows.put(
                        JSONObject().put("kind", d.kind).put("amount", d.amount).put("date", d.date)
                            .put("merchant", d.merchant).put("category", d.category).put("note", d.note.take(limit))
                    )
                }
                out = JSONObject().put("text", text.take(600)).put("drafts", rows).toString()
                if (out.length <= 4000) break
            }
            return out
        }
    }
    class Photo(val jpeg: ByteArray, val thumb: ImageBitmap)

    var settings by mutableStateOf<AIModelSettings?>(null)
    var text by mutableStateOf(TextFieldValue())
    var messages by mutableStateOf<List<Message>>(emptyList()); private set
    var sending by mutableStateOf(false); private set
    var photo by mutableStateOf<Photo?>(null); private set
    var loadingPhoto by mutableStateOf(false); private set
    var photoError by mutableStateOf<String?>(null); private set
    var revision by mutableIntStateOf(0); private set
    private var ticket = 0
    private var photoTicket = 0
    private var job: Job? = null

    val ready get() = !sending && !loadingPhoto && (text.text.isNotBlank() || photo != null)

    fun attachPrepared(jpeg: ByteArray, thumbBitmap: Bitmap) {
        dropPhoto()
        photo = Photo(jpeg, thumbBitmap.asImageBitmap())
    }

    fun send(model: MoneyModel) {
        if (!ready) return
        val message = Message(true, text.text.trim().ifEmpty { "请识别这张付款截图" }, photo?.thumb, photo?.jpeg)
        text = TextFieldValue()
        dropPhoto()
        messages = messages + message
        run(model, message)
    }
    fun retry(model: MoneyModel, id: String) {
        val message = messages.firstOrNull { it.id == id } ?: return
        if (sending) return
        messages = messages.filter { it.id != id } + message
        run(model, message)
    }
    fun remove(id: String) { messages = messages.filter { it.id != id } }
    fun open(id: String, draft: Int) = change(id) { it.copy(opened = it.opened + draft) }
    fun stop() {
        if (!sending) return
        finish()
        messages = messages.map { if (it.waiting) it.copy(waiting = false, failure = "已停止等待，内容可能已经发出。") else it }
    }
    fun clear() { finish(); messages = emptyList() }

    private fun finish() { ticket++; job?.cancel(); job = null; sending = false }
    private fun change(id: String, edit: (Message) -> Message) { messages = messages.map { if (it.id == id) edit(it) else it } }

    private fun run(model: MoneyModel, message: Message) {
        val history = messages.filter { it.id != message.id && !it.waiting && it.failure == null }.takeLast(20).map { it.turn }
        change(message.id) { it.copy(waiting = true, failure = null) }
        val mine = ++ticket
        sending = true
        revision++
        job = model.viewModelScope.launch {
            try {
                val reply = model.chatWithAI(history, message.text, message.jpeg)
                if (mine != ticket) return@launch
                val words = reply.text.trim()
                if (words.isEmpty() && reply.drafts.isEmpty()) {
                    change(message.id) { it.copy(waiting = false, failure = "没有收到内容，请重试。") }
                } else {
                    change(message.id) { it.copy(waiting = false, jpeg = null) }
                    messages = messages + Message(
                        mine = false,
                        text = words,
                        drafts = reply.drafts,
                        usedModel = reply.usedModel,
                        fallbackNote = reply.fallbackNote
                    )
                }
            } catch (e: Exception) {
                if (mine != ticket) {
                    if (e is CancellationException) throw e
                    return@launch
                }
                change(message.id) {
                    it.copy(waiting = false, failure = if (e is CancellationException) "没有收到回复，请重试。" else e.message ?: "没有收到回复，请重试。")
                }
            }
            sending = false
            job = null
            revision++
        }
    }

    fun dropPhoto() { photoTicket++; photo = null; loadingPhoto = false; photoError = null }
    fun load(model: MoneyModel, resolver: ContentResolver, uri: Uri, temporary: File? = null) {
        dropPhoto()
        loadingPhoto = true
        val mine = photoTicket
        model.viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) {
                try {
                    VisionImageCoder.prepareJPEG(resolver, uri)?.let { (bytes, bmp) -> Photo(bytes, bmp.asImageBitmap()) }
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                } finally {
                    temporary?.delete()
                }
            }
            if (mine != photoTicket) return@launch
            loadingPhoto = false
            if (picked != null) photo = picked else photoError = "没有读出这张图片，请换一张。"
        }
    }
}
