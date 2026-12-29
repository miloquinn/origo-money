package xin.origo.money

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiHorizontalDivider
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.shape.MochiRoundedRectangle

sealed interface CaptureStage {
    data class Scanning(val modelName: String) : CaptureStage
    data class AutoRecorded(val entry: Entry?, val draft: ChatDraft, val result: VisionCaptureResult) : CaptureStage
    data class DuplicateFound(
        val duplicate: Duplicate,
        val draft: ChatDraft,
        val result: VisionCaptureResult,
        val savedRequestIds: Set<String> = emptySet(),
        val fromAutoRecord: Boolean = false
    ) : CaptureStage
    data class Ready(val result: VisionCaptureResult, val savedRequestIds: Set<String> = emptySet()) : CaptureStage
    data class Failed(val message: String) : CaptureStage
}

/**
 * 系统「分享截图 → 记元」纯视觉 AI 识图会话，持有在 MoneyModel 中避免转屏或深浅色切换重复识图/重复入账。
 * 单笔已付可自动入账并随时修改；待支付/退款永不自动入账。
 */
class QuickCaptureSession(val jpeg: ByteArray, val thumb: Bitmap) {
    var stage by mutableStateOf<CaptureStage>(CaptureStage.Scanning("视觉 AI"))
        private set
    var busy by mutableStateOf(false)
        private set
    var actionError by mutableStateOf<String?>(null)
        private set

    private var started = false
    private var job: Job? = null

    fun ensureStarted(model: MoneyModel, scope: CoroutineScope) {
        if (started) return
        started = true
        runCapture(model, scope)
    }

    fun retry(model: MoneyModel, scope: CoroutineScope) {
        if (busy) return
        runCapture(model, scope)
    }

    fun cancel() {
        job?.cancel()
        job = null
        busy = false
    }

    fun cancelDuplicate(onClose: () -> Unit) {
        val dup = stage as? CaptureStage.DuplicateFound ?: return
        if (dup.fromAutoRecord && dup.result.drafts.size == 1) {
            onClose()
        } else {
            stage = CaptureStage.Ready(dup.result, dup.savedRequestIds)
        }
    }

    private fun toFields(draft: ChatDraft): Fields? {
        val cents = Money.parse(draft.amount) ?: return null
        val receivable = draft.kind == "receivable"
        val kind = if (receivable) Kind.Transfer else Kind.of(draft.kind)
        val parsedTime = runCatching { Day.parse(draft.date.replace(' ', 'T')) }.getOrElse { Day.now() }
        val notePrefix = if (receivable) DUE_MARK else ""
        return Fields(
            time = Day.text(parsedTime),
            kind = kind,
            cents = cents,
            merchant = draft.merchant.trim(),
            category = draft.category.trim().ifEmpty { "其他" },
            note = (notePrefix + draft.note.trim()).take(500)
        )
    }

    private suspend fun findCreatedPersonalEntry(model: MoneyModel, fields: Fields): Entry? {
        val personalEntries = if (model.book.id == Book.Personal.id) {
            model.refresh()
            model.entries
        } else {
            runCatching { model.api.load(Book.Personal.id) }.getOrDefault(emptyList())
        }
        return personalEntries.firstOrNull {
            it.fields.time == fields.time &&
                it.fields.cents == fields.cents &&
                it.fields.merchant == fields.merchant &&
                it.fields.kind == fields.kind
        }
    }

    private fun runCapture(model: MoneyModel, scope: CoroutineScope) {
        val ticket = model.session
        actionError = null
        stage = CaptureStage.Scanning("视觉 AI")
        job?.cancel()
        job = scope.launch {
            try {
                val settings = model.aiSettings()
                val result = model.recognizeScreenshotWithAI(jpeg, bookKindCompany = false) { name ->
                    stage = CaptureStage.Scanning(name)
                }
                if (ticket != model.session) return@launch
                if (result.status == VisionStatus.PAID && result.drafts.size == 1 && settings.autoRecordQuickCapture) {
                    val draft = result.drafts.first()
                    val fields = toFields(draft)
                    if (fields != null) {
                        busy = true
                        try {
                            val dup = model.api.create(Book.Personal.id, fields, draft.requestId, null)
                            if (ticket != model.session) return@launch
                            if (dup != null) {
                                stage = CaptureStage.DuplicateFound(dup, draft, result, fromAutoRecord = true)
                                return@launch
                            }
                            val created = findCreatedPersonalEntry(model, fields)
                            if (ticket != model.session) return@launch
                            stage = CaptureStage.AutoRecorded(created, draft, result)
                            return@launch
                        } finally {
                            busy = false
                        }
                    }
                }
                stage = CaptureStage.Ready(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (model.expired(e)) return@launch
                stage = CaptureStage.Failed(e.message)
            } catch (e: Exception) {
                stage = CaptureStage.Failed(e.message ?: "识别失败，请重试")
            }
        }
    }

    fun saveOne(
        model: MoneyModel,
        scope: CoroutineScope,
        draft: ChatDraft,
        result: VisionCaptureResult,
        savedSoFar: Set<String>,
        confirmation: String? = null
    ) {
        if (busy) return
        val fields = toFields(draft) ?: run { actionError = "草稿金额或字段不完整，请点编辑核对"; return }
        val ticket = model.session
        busy = true
        actionError = null
        job?.cancel()
        job = scope.launch {
            try {
                val dup = model.api.create(Book.Personal.id, fields, draft.requestId, confirmation)
                if (ticket != model.session) return@launch
                if (dup != null) {
                    stage = CaptureStage.DuplicateFound(dup, draft, result, savedRequestIds = savedSoFar, fromAutoRecord = false)
                } else {
                    val created = findCreatedPersonalEntry(model, fields)
                    if (ticket != model.session) return@launch
                    val nextSaved = savedSoFar + draft.requestId
                    if (result.drafts.size > 1) {
                        stage = CaptureStage.Ready(result, nextSaved)
                    } else {
                        stage = CaptureStage.AutoRecorded(created, draft, result)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                if (model.expired(e)) return@launch
                actionError = e.message
            } catch (e: Exception) {
                actionError = e.message ?: "保存失败"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
fun QuickCaptureDialog(model: MoneyModel, session: QuickCaptureSession, onClose: () -> Unit) {
    val c = MaterialTheme.colorScheme
    LaunchedEffect(session) { model.startQuickCapture(session) }

    Dialog(
        onDismissRequest = { if (!session.busy) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 24.dp),
            shape = MochiRoundedRectangle(28.dp),
            color = c.surfaceContainerLow
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(
                        bitmap = session.thumb.asImageBitmap(),
                        contentDescription = "待识别截图",
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(0.8.dp, c.outlineVariant, RoundedCornerShape(14.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("AI 识图记账", style = Serif.copy(fontSize = 22.sp), color = c.onSurface)
                        Text("个人账本 · 纯视觉识别", fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                    ActionIcon({ if (!session.busy) onClose() }) { Icon(Icons.Close, "关闭", tint = c.onSurfaceVariant) }
                }

                session.actionError?.let { Notice(it, error = true) }

                when (val s = session.stage) {
                    is CaptureStage.Scanning -> {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MochiProgressRing(null, Modifier.size(22.dp), strokeWidth = 2.2.dp)
                            Text("正在用 ${s.modelName} 识图…", fontSize = 15.sp, color = c.onSurfaceVariant)
                        }
                    }

                    is CaptureStage.AutoRecorded -> {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(c.primaryContainer)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Check, null, Modifier.size(18.dp), tint = c.onPrimaryContainer)
                            Text("已记入个人账本", fontWeight = FontWeight.SemiBold, color = c.onPrimaryContainer)
                        }
                        QuickDraftSummary(s.draft)
                        ModelFooter(s.result)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("修改这笔", Modifier.weight(1f)) {
                                onClose()
                                when {
                                    s.entry != null && model.book.id == Book.Personal.id -> model.edit(s.entry)
                                    model.book.id != Book.Personal.id -> model.toast = "已记入个人账本，请切换到个人账本后查看修改"
                                    else -> model.toast = "已记入个人账本，请在明细列表中打开修改"
                                }
                            }
                            PrimaryButton("完成", Modifier.weight(1.2f), onClick = onClose)
                        }
                    }

                    is CaptureStage.DuplicateFound -> {
                        val old = s.duplicate.existing.fields
                        Notice("账本里已有一笔相近流水：${old.merchant} ${old.signed}（${old.day} ${old.clock}）。确认不是重复后再记。")
                        QuickDraftSummary(s.draft)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("保留原笔", Modifier.weight(1f), enabled = !session.busy) {
                                session.cancelDuplicate(onClose)
                            }
                            PrimaryButton("两笔都记", Modifier.weight(1.2f), busy = session.busy) {
                                model.saveQuickCaptureDraft(session, s.draft, s.result, s.savedRequestIds, s.duplicate.confirmation)
                            }
                        }
                    }

                    is CaptureStage.Ready -> {
                        val statusBanner = when (s.result.status) {
                            VisionStatus.PENDING -> "待支付页面，未自动记账" to true
                            VisionStatus.REFUND -> "识别到退款记录，请确认后入账" to true
                            VisionStatus.REVIEW -> "请核对识别结果后记账" to false
                            VisionStatus.INVALID -> "未识别到可入账交易" to true
                            VisionStatus.PAID -> "识别到已完成付款，确认后入账" to false
                        }
                        if (statusBanner.second) {
                            Notice(s.result.summary.ifBlank { statusBanner.first })
                        } else if (s.result.summary.isNotBlank()) {
                            Text(s.result.summary, fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurfaceVariant)
                        }

                        if (s.result.drafts.isNotEmpty()) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(c.background)
                                    .border(0.8.dp, c.outlineVariant, RoundedCornerShape(18.dp))
                            ) {
                                s.result.drafts.forEachIndexed { idx, draft ->
                                    if (idx > 0) MochiHorizontalDivider(Modifier.padding(horizontal = 14.dp), color = c.outlineVariant)
                                    val saved = draft.requestId in s.savedRequestIds
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        QuickDraftSummary(draft)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            SecondaryButton("编辑", Modifier.weight(1f), enabled = !session.busy) {
                                                onClose()
                                                if (model.book.id != Book.Personal.id) {
                                                    model.toast = "当前为${model.book.name}，保存前请确认账本"
                                                }
                                                model.reviewChat(draft, null)
                                            }
                                            PrimaryButton(
                                                text = if (saved) "已记入" else if (s.result.status == VisionStatus.PENDING) "确认已付再记" else "记一笔",
                                                modifier = Modifier.weight(1.2f),
                                                enabled = !saved && !session.busy,
                                                busy = session.busy
                                            ) { model.saveQuickCaptureDraft(session, draft, s.result, s.savedRequestIds) }
                                        }
                                    }
                                }
                            }
                        }

                        ModelFooter(s.result)

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("转对话继续问", Modifier.weight(1f), enabled = !session.busy) {
                                onClose()
                                model.openVisionInChat(session.jpeg, session.thumb)
                            }
                            PrimaryButton("关闭", Modifier.weight(1f), enabled = !session.busy, onClick = onClose)
                        }
                    }

                    is CaptureStage.Failed -> {
                        Notice(s.message, error = true)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("关闭", Modifier.weight(1f), onClick = onClose)
                            PrimaryButton("重试", Modifier.weight(1.2f)) { model.retryQuickCapture(session) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickDraftSummary(draft: ChatDraft) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current
    val receivable = draft.kind == "receivable"
    val kindLabel = if (receivable) "待收款" else Kind.entries.firstOrNull { it.key == draft.kind }?.label ?: "支出"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Money.parse(draft.amount)?.let(Money::full) ?: draft.amount,
                style = Serif.copy(fontSize = 26.sp),
                color = c.onSurface
            )
            Text(
                kindLabel,
                Modifier.clip(CircleShape).background(if (receivable) t.warnSoft else c.surfaceContainerHighest).padding(horizontal = 8.dp, vertical = 2.dp),
                fontSize = 12.sp,
                color = if (receivable) t.warnInk else c.onSurfaceVariant
            )
        }
        Text(
            listOf(draft.merchant, draft.category, draft.date).filter { it.isNotBlank() }.joinToString(" · "),
            fontSize = 14.sp,
            color = c.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (draft.note.isNotBlank()) {
            Text(draft.note, fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ModelFooter(result: VisionCaptureResult) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("识别模型：${result.usedModel}", fontSize = 12.sp, color = c.onSurfaceVariant)
        result.fallbackNote?.let { Text(it, fontSize = 12.sp, color = t.warnInk) }
    }
}
