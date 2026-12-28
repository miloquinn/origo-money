package xin.origo.money

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.onFocusChanged
import androidx.core.content.FileProvider
import java.io.File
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlin.math.max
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

/** 记账助手。对话只在内存里，草稿交给编辑页，保存后才入账。需要跨标签页或转屏保留时由外层传入 chat。 */
@Composable
fun ChatScreen(model: MoneyModel, chat: ChatSession = model.chatSession) {
    var setting by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val input = remember { FocusRequester() }
    var editing by remember { mutableStateOf(false) }
    val openSettings = { focus.clearFocus(); setting = true }
    // 发送目标没填完就先去填，不发出任何内容。
    fun checked(shared: Boolean, act: () -> Unit) { chat.config?.let { if (!shared && problem(it) != null) openSettings() else act() } }
    fun start(text: String) { chat.text = TextFieldValue(text, TextRange(text.length)); input.requestFocus() }

    LaunchedEffect(chat) { chat.config = model.chatConfig() }

    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageBar(Page.Chat.label, Modifier.widthIn(max = 720.dp).padding(start = 20.dp, end = 12.dp)) {
            Row(Modifier.weight(2f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                Row(Modifier.weight(1f, fill = false).clip(CircleShape)
                    .clickable(onClickLabel = "模型设置", role = Role.Button, onClick = openSettings)
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (chat.sharedPhoto) "手机识图" else chat.config?.let(::targetName) ?: "记账助手", Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Down, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (chat.messages.isNotEmpty()) ActionIcon({ focus.clearFocus(); clearing = true }) {
                    Icon(TrashIcon, "清空对话", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // 未聚焦时不沿用登录页或搜索页关闭中的键盘高度。
        val bottom = WindowInsets.navigationBars.add(WindowInsets(bottom = 88.dp))
        Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()
            .windowInsetsPadding(if (editing) bottom.union(WindowInsets.ime) else bottom)) {
            if (chat.messages.isEmpty()) Welcome(Modifier.weight(1f)) { start(Example) }
            else Conversation(model, chat, Modifier.weight(1f), { id -> checked(chat.messages.any { it.id == id && it.shared }) { chat.retry(model, id) } })
            Composer(model, chat, input, { editing = it }) { checked(chat.sharedPhoto) { chat.send(model) } }
        }
    }

    if (clearing) Confirm("清空这次对话？", "已保存的流水不受影响。", "清空", "取消", { clearing = false }) { chat.clear() }
    if (setting) ChatSettings(model, chat.messages.isNotEmpty() || chat.photo != null || chat.loadingPhoto, { setting = false }) { chat.config = model.chatConfig(); setting = false }
}

@Composable
private fun Welcome(modifier: Modifier, fill: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
        Text("花了什么，说一句就好", Modifier.semantics { heading() }, textAlign = TextAlign.Center, style = Serif.copy(fontSize = 24.sp, lineHeight = 32.sp))
        Text(Example, Modifier.clip(MochiRoundedRectangle(20.dp)).background(c.surfaceContainerHighest).clickable(onClickLabel = "填入输入框", role = Role.Button, onClick = fill).padding(horizontal = 18.dp, vertical = 13.dp),
            fontSize = 15.sp, lineHeight = 23.sp, textAlign = TextAlign.Center, color = c.onSurfaceVariant)
    }
}

@Composable
private fun Conversation(model: MoneyModel, chat: ChatSession, modifier: Modifier, retry: (String) -> Unit) {
    val c = MaterialTheme.colorScheme; val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var linked by remember(chat) { mutableStateOf<Linked?>(null) }
    fun open(id: String, index: Int, draft: ChatDraft, old: Entry?) { if (model.reviewChat(draft, old)) chat.open(id, index) }
    LaunchedEffect(chat.revision) { list.scrollToItem(0) }
    // 从底部排起，键盘弹出时最近的内容始终贴着输入框。
    LazyColumn(modifier.fillMaxWidth(), list, PaddingValues(horizontal = 16.dp, vertical = 12.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.Top)) {
        if (chat.sending) item("waiting") {
            Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                MochiProgressRing(null, Modifier.size(18.dp), strokeWidth = 2.dp); Text("正在等待回复", fontSize = 14.sp, color = c.onSurfaceVariant)
            }
        }
        items(chat.messages.asReversed(), key = { it.id }) { message ->
            if (message.mine) Mine(message, !chat.sending, { chat.remove(message.id) }) { retry(message.id) }
            else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (message.text.isNotEmpty()) SelectionContainer { Text(message.text, Modifier.padding(horizontal = 4.dp), fontSize = 16.sp, lineHeight = 25.sp) }
                if (message.drafts.isNotEmpty()) DraftList(message.drafts, message.opened) { index ->
                    focus.clearFocus()
                    val draft = message.drafts[index]
                    model.checkChat(draft, { linked = Linked(message.id, index, draft, it) }) { open(message.id, index, draft, null) }
                }
            }
        }
    }
    linked?.let { l -> LinkedDialog(l, { linked = null }) { old -> linked = null; open(l.message, l.index, if (old == null) l.draft.copy(requestId = java.util.UUID.randomUUID().toString()) else l.draft, old) } }
}

/** 等用户选择的草稿，和账本里与它相近的一笔。 */
private class Linked(val message: String, val index: Int, val draft: ChatDraft, val old: Entry)

/** 相近不等于同一笔，由用户决定改原笔还是另记。choose 传空表示另记。 */
@Composable
private fun LinkedDialog(l: Linked, close: () -> Unit, choose: (Entry?) -> Unit) {
    val c = MaterialTheme.colorScheme
    val old = l.old.fields
    AlertDialog(close, {
        ActionText({ choose(l.old) }) { Text("修改原笔", fontWeight = FontWeight.SemiBold) }
        ActionText({ choose(null) }) { Text("另记一笔", fontWeight = FontWeight.SemiBold) }
    }, dismissButton = { ActionText(close) { Text("取消", color = c.onSurfaceVariant) } }, shape = CardShape, containerColor = c.surfaceContainerLow,
        title = { Text("是同一笔吗？") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("账本里已有一笔相近的流水。同一笔就修改原笔，不是就另记一笔。")
                LinkedSide("已有", old.merchant, old.signed, old.time.take(16).replace('T', ' '), l.old.sourceDetail)
                MochiHorizontalDivider(color = c.outlineVariant)
                LinkedSide("草稿", l.draft.merchant.ifBlank { "对象待填" }, Money.parse(l.draft.amount)?.let(Money::full) ?: l.draft.amount, l.draft.date.ifBlank { "时间未识别" }, null)
            }
        })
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

/** 一次回复里的草稿合成一张卡，每笔一行。只负责打开编辑页，本身不写账本。 */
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
    val c = MaterialTheme.colorScheme; val t = LocalTones.current
    val receivable = draft.kind == "receivable"
    val kind = Kind.entries.firstOrNull { it.key == draft.kind }
    val label = if (receivable) "待收款" else if (kind == Kind.Expense) "已付" else kind?.label ?: "类型待选"
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "打开编辑页核对", role = Role.Button, onClick = review).padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.clip(CircleShape).background(if (receivable) t.warnSoft else c.surfaceContainerHighest).padding(horizontal = 9.dp, vertical = 2.dp),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, color = if (receivable) t.warnInk else c.onSurface)
                if (receivable) Text("不计入收入", fontSize = 13.sp, color = c.onSurfaceVariant)
            }
            val amount = Money.parse(draft.amount)?.let(Money::full) ?: "金额待填"
            // 大金额先缩小，仍放不下就换行，不截断数字。
            Text(amount, style = Serif.copy(fontSize = when { amount.length > 15 -> 19.sp; amount.length > 12 -> 22.sp; else -> 26.sp }))
            Text(listOf(draft.merchant.ifEmpty { "对象待填" }, draft.category.ifEmpty { "分类待填" }, if(draft.date.startsWith(Day.today)) draft.date.takeLast(5) else draft.date).filter { it.isNotEmpty() }.joinToString(" · "),
                fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.widthIn(min = 196.dp),
            shape = RoundedCornerShape(24.dp), containerColor = colors.surfaceContainerLow) {
            DropdownMenuItem(text = { Text("相机") }, leadingIcon = { Icon(CameraIcon, null) }, onClick = {
                expanded = false
                try {
                    directory.mkdirs()
                    // 回收上次被系统终止时遗留的临时照片。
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
                files.launch(arrayOf("image/*", "text/csv", "text/comma-separated-values", "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        AttachmentMenu(model, chat)
        MochiSurface(Modifier.weight(1f), shape = RoundedCornerShape(24.dp), color = c.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth()) {
                chat.photoError?.let { Text(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = c.error) }
                if (chat.loadingPhoto || photo != null) Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)).background(c.surfaceContainerHighest), Alignment.Center) {
                        if (photo != null) Image(photo.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else MochiProgressRing(null, Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    Text(if (photo == null) "正在处理图片" else if (chat.sharedPhoto) "本机识图 · 仅发送文字到账本" else if (chat.config?.custom == true) "图片会一并发送" else "只发送识别出的文字", Modifier.weight(1f), fontSize = 13.sp, color = c.onSurfaceVariant)
                    ActionIcon({ chat.dropPhoto() }) { Icon(Icons.Close, "移除图片", Modifier.size(20.dp), tint = c.onSurfaceVariant) }
                }
                Row(Modifier.padding(start = 17.dp), verticalAlignment = Alignment.Bottom) {
                    BasicTextField(chat.text, { chat.text = it }, Modifier.weight(1f).focusRequester(input).onFocusChanged { editing(it.isFocused) }.semantics { contentDescription = "记一笔…" }.padding(vertical = 12.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary), maxLines = 5,
                        decorationBox = { field -> Box { if (chat.text.text.isEmpty()) Text("记一笔…", style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant); field() } })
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

/* 模型设置 */

private fun clean(text: String) = text.trim().trimEnd('/')
private fun address(base: String): URI? = runCatching { URI(clean(base)) }.getOrNull()
private fun hostName(base: String): String? = address(base)?.let { u -> u.host?.takeIf { it.isNotEmpty() }?.let { if (u.port >= 0) "$it:${u.port}" else it } }
private fun baseError(base: String): String? {
    if (clean(base).isEmpty()) return "请填写 API 根地址"
    val url = address(base)
    if (url == null || !url.scheme.equals("https", ignoreCase = true) || hostName(base) == null) return "请填写以 https:// 开头的完整地址"
    if (url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null) return "地址里不能带账号、参数或 #"
    val path = url.path.orEmpty()
    if (path.endsWith("/chat/completions")) return "只填根地址，去掉末尾的 /chat/completions"
    return null
}
private fun problem(config: ChatConfig): String? = when {
    config.unavailable -> "无法读取模型设置，请解锁后重试或重新配置。"
    !config.custom -> null
    baseError(config.base) != null -> baseError(config.base)
    config.model.isBlank() -> "请填写模型名"
    config.key.isBlank() -> "请填写 Key"
    else -> null
}
private fun targetName(config: ChatConfig) = when {
    config.unavailable -> "检查模型设置"
    !config.custom -> if (config.yuan) "元知 AI" else "手机识图"
    problem(config) != null -> "配置模型"
    else -> "${hostName(config.base)} · ${config.model}"
}

/** 用独立窗口，避免被悬浮导航盖住。内容不进系统恢复，Key 不会写进保存的状态。 */
@Composable
private fun ChatSettings(model: MoneyModel, talking: Boolean, close: () -> Unit, saved: () -> Unit) {
    val old = remember { model.chatConfig() }
    var mode by remember { mutableIntStateOf(if(old.custom) 2 else if(old.yuan) 1 else 0) }
    val custom=mode==2
    var base by remember { mutableStateOf(old.base) }
    var name by remember { mutableStateOf(old.model) }
    var key by remember { mutableStateOf(old.key) }
    var tried by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val c = MaterialTheme.colorScheme
    val moved = old.unavailable || (mode==1)!=old.yuan || custom != old.custom ||
        (custom && (clean(base) != clean(old.base) || name.trim() != old.model || key.trim() != old.key))
    fun save() {
        if (talking && moved) { error = "请先清空对话并移除图片，再更换模型。"; return }
        tried = true; error = null
        val next = ChatConfig(custom, clean(base), name.trim(), key.trim(),mode==1)
        if (problem(next) != null) return
        try { model.saveChatConfig(next) } catch (e: Exception) { error = e.message ?: "没有保存，请重试。"; return }
        saved()
    }
    Dialog(close, DialogProperties(dismissOnClickOutside = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
        val focus = LocalFocusManager.current
        Surface(shape = MochiRoundedRectangle(28.dp), color = c.background) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("模型设置", Modifier.semantics { heading() }, style = Serif.copy(fontSize = 24.sp))
                error?.let { Notice(it, error = true) }
                if (old.unavailable) Notice("无法读取原配置，请解锁后重试。保存会替换原配置。", error = true)
                if (model.origoUser) {
                    TapChoices(listOf("手机识图", "元知 AI", "自定义"), mode) { mode = it }
                } else {
                    TapChoices(listOf("手机识图", "自定义"), if (custom) 1 else 0) { mode = if (it == 1) 2 else 0 }
                }
                if (custom) {
                    Input("API 根地址", base, { base = it }, baseError(base).takeIf { tried }, true, ImeAction.Next, { focus.moveFocus(FocusDirection.Down) }, help = "填写服务商提供的 HTTPS 根地址")
                    Input("模型名", name, { name = it }, "请填写模型名".takeIf { tried && name.isBlank() }, true, ImeAction.Next, { focus.moveFocus(FocusDirection.Down) })
                    Input("Key", key, { key = it }, "请填写 Key".takeIf { tried && key.isBlank() }, true, ImeAction.Done, { focus.clearFocus() }, secret = true, help = "加密保存在本机")
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("发送到 ${if (custom) hostName(base) ?: "待填写" else if(mode==1) "元知 AI" else model.serverAddress}", fontWeight = FontWeight.Medium)
                    Text(if (custom) "图片、问题和近期对话会发到这里。" else if (mode == 1) "截图仅发送文字。元知 AI 会计入用量并保存对话。" else "截图在手机上识别，只发送识别文字和近期对话。", fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant)
                    if (talking && moved)
                        Text("请先清空对话并移除图片，再更换模型。", fontSize = 13.sp, lineHeight = 19.sp, color = LocalTones.current.warnInk)
                }
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionText(close) { Text("取消", color = c.onSurfaceVariant) }
                    PrimaryButton("保存") { focus.clearFocus(); save() }
                }
            }
        }
    }
}

/* 会话 */

/** 一次对话，只在内存里。换账号或换账本时由外层换新。 */
class ChatSession {
    data class Message(val mine: Boolean, val text: String, val thumb: ImageBitmap? = null, /** 收到回复后就释放，只留缩略图。 */ val jpeg: ByteArray? = null,
        val shared: Boolean = false, val drafts: List<ChatDraft> = emptyList(), val opened: Set<Int> = emptySet(), val waiting: Boolean = false, val failure: String? = null, val id: String = UUID.randomUUID().toString()) {
        /** 带进下一轮的文字。有草稿时沿用回复的 JSON 结构，方便接着说“金额改一下”。 */
        val turn: ChatTurn get() = ChatTurn(if (mine) "user" else "assistant", if (drafts.isEmpty()) text else structured())
        private fun structured(): String {
            var out = text
            // 每轮最多带 4000 字，放不下就先缩短备注，保证结构完整。
            for (limit in listOf(480, 120, 40, 0)) {
                val rows = JSONArray()
                for (d in drafts) rows.put(JSONObject().put("kind", d.kind).put("amount", d.amount).put("date", d.date).put("merchant", d.merchant)
                    .put("category", d.category).put("note", d.note.take(limit)))
                out = JSONObject().put("text", text.take(600)).put("drafts", rows).toString()
                if (out.length <= 4000) break
            }
            return out
        }
    }
    class Photo(val jpeg: ByteArray, val thumb: ImageBitmap)

    var config by mutableStateOf<ChatConfig?>(null)
    var text by mutableStateOf(TextFieldValue())
    var messages by mutableStateOf<List<Message>>(emptyList()); private set
    var sending by mutableStateOf(false); private set
    var photo by mutableStateOf<Photo?>(null); private set
    var sharedPhoto by mutableStateOf(false); private set
    var loadingPhoto by mutableStateOf(false); private set
    var photoError by mutableStateOf<String?>(null); private set
    /** 有新内容时递增，界面据此滚到末尾。 */
    var revision by mutableIntStateOf(0); private set
    private var ticket = 0
    private var photoTicket = 0
    private var job: Job? = null

    val ready get() = config != null && !sending && !loadingPhoto && (text.text.isNotBlank() || photo != null)

    fun send(model: MoneyModel) {
        if (!ready) return
        val message = Message(true, text.text.trim().ifEmpty { "识别这张图片里的账目" }, photo?.thumb, photo?.jpeg, shared = sharedPhoto)
        text = TextFieldValue(); dropPhoto()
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
        val target = if (message.shared) ChatConfig(false, "", "", "") else config ?: return
        // 没成功的消息不算上下文，剩下的总是一问一答，按双数截取。
        val history = if (message.shared) emptyList() else messages.filter { !it.shared && it.id != message.id && !it.waiting && it.failure == null }.takeLast(20).map { it.turn }
        change(message.id) { it.copy(waiting = true, failure = null) }
        val mine = ++ticket
        sending = true; revision++
        job = model.viewModelScope.launch {
            try {
                val reply = model.chat(target, history, message.text, message.jpeg)
                if (mine != ticket) return@launch
                val words = reply.text.trim()
                if (words.isEmpty() && reply.drafts.isEmpty()) change(message.id) { it.copy(waiting = false, failure = "没有收到内容，请重试。") }
                else {
                    change(message.id) { it.copy(waiting = false, jpeg = null) }
                    messages = messages + Message(false, words, shared = message.shared, drafts = reply.drafts)
                }
            } catch (e: Exception) {
                if (mine != ticket) { if (e is CancellationException) throw e; return@launch }
                change(message.id) { it.copy(waiting = false, failure = if (e is CancellationException) "没有收到回复，请重试。" else e.message ?: "没有收到回复，请重试。") }
            }
            sending = false; job = null; revision++
        }
    }

    fun dropPhoto() { photoTicket++; photo = null; sharedPhoto = false; loadingPhoto = false; photoError = null }
    fun load(model: MoneyModel, resolver: ContentResolver, uri: Uri, temporary: File? = null, shared: Boolean = false) {
        dropPhoto()
        sharedPhoto = shared
        loadingPhoto = true
        val mine = photoTicket
        model.viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) { try { readPhoto(resolver, uri) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null } finally { temporary?.delete() } }
            if (mine != photoTicket) return@launch
            loadingPhoto = false
            if (picked != null) photo = picked else {
                sharedPhoto = false
                photoError = "没有读出这张图片，请换一张。"
            }
        }
    }
}

/** 先读尺寸再降采样，不把原图整张解码进内存。重新编码后不带拍摄地点等信息。 */
private fun readPhoto(resolver: ContentResolver, uri: Uri): ChatSession.Photo {
    fun <T : Any> stream(read: (java.io.InputStream) -> T): T = resolver.openInputStream(uri)?.use(read) ?: throw IOException()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    // 只取尺寸时返回值总是 null，不能拿来判断成败。
    stream { BitmapFactory.decodeStream(it, null, bounds); Unit }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException()
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
    val orientation = try { stream { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }
    val source = stream { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException() }
    try {
        for (side in listOf(1600, 1280, 1024, 768)) {
            val flat = render(source, orientation, side)
            try {
                for (quality in listOf(82, 68, 50)) {
                    val out = ByteArrayOutputStream()
                    if (flat.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= 1_500_000)
                        return ChatSession.Photo(out.toByteArray(), render(flat, ExifInterface.ORIENTATION_NORMAL, 600).asImageBitmap())
                }
            } finally { flat.recycle() }
        }
    } finally { source.recycle() }
    throw IOException()
}

/** 转正、缩小并铺白底，JPEG 没有透明。总是返回新图。 */
private fun render(source: Bitmap, orientation: Int, side: Int): Bitmap {
    val flip = orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL || orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL ||
        orientation == ExifInterface.ORIENTATION_TRANSPOSE || orientation == ExifInterface.ORIENTATION_TRANSVERSE
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270
        else -> 0
    }
    val scale = minOf(1f, side.toFloat() / max(source.width, source.height))
    val w = max(1, (source.width * scale).toInt()); val h = max(1, (source.height * scale).toInt())
    val turned = degrees % 180 != 0
    val out = Bitmap.createBitmap(if (turned) h else w, if (turned) w else h, Bitmap.Config.ARGB_8888)
    val matrix = Matrix().apply {
        postTranslate(-source.width / 2f, -source.height / 2f)
        postScale(if (flip) -scale else scale, scale)
        postRotate(degrees.toFloat())
        postTranslate(out.width / 2f, out.height / 2f)
    }
    Canvas(out).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)) }
    return out
}
