package xin.origo.money

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ui.feice.mochi.basic.MochiProgressRing

/** 卡片上的操作。默认什么都不做，方便应用内预览只实现需要的几个。 */
internal interface VisionCardActions {
    fun pickCategory(name: String) {}
    fun selectDraft(index: Int) {}
    fun save() {}
    fun edit(draft: ChatDraft, entryId: Long?) {}
    fun keepBoth() {}
    fun skipDuplicate() {}
    fun retry() {}
    fun enterByHand() {}
    fun openApp() {}
    fun close() {}
}

private val SpendCategories = listOf("餐饮", "交通", "购物", "日用百货", "人情往来", "充电出行", "医疗", "娱乐", "其他")
private val TransferCategories = listOf("转账", "人情往来", "其他")

/** 识别出的分类排第一，其余按常用顺序补上。 */
internal fun cardCategories(kind: String, suggested: String): List<String> = when (kind) {
    Kind.Refund.key -> emptyList()
    Kind.Transfer.key, "receivable" -> (listOf(suggested) + TransferCategories).distinct()
    else -> (listOf(suggested) + SpendCategories).distinct()
}

/** 卡片副标题只留时间和来源，账本与模型名对确认没有帮助。 */
internal fun cardSubtitle(date: String, today: String, source: String): String {
    val day = date.take(10)
    val clock = date.drop(11).take(5)
    val label = when {
        clock.isEmpty() -> ""
        day == today -> "今天 $clock"
        else -> "${day.drop(5).take(2).trimStart('0')}月${day.drop(8).trimStart('0')}日 $clock"
    }
    return listOf(label, source).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
internal fun VisionOverlayCard(state: VisionOverlayState, on: VisionCardActions) {
    val c = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)
            .clickable(remember { MutableInteractionSource() }, null) {},
        shape = RoundedCornerShape(32.dp),
        color = c.surfaceContainerLow,
        shadowElevation = 6.dp,
        border = BorderStroke(0.8.dp, c.outlineVariant)
    ) {
        // 横屏或字号放大时内容可能比屏幕高。
        Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .86f).dp).verticalScroll(rememberScrollState()).animateContentSize()) {
            when (val m = state.mode) {
                is OverlayMode.Ready -> ConfirmCard(state, m.result, saving = false, on)
                is OverlayMode.Saving -> if (m.auto) Working("正在记账", null) else ConfirmCard(state, m.result, saving = true, on)
                is OverlayMode.Scanning -> Working("正在识别付款", on::close)
                is OverlayMode.Saved -> Message({ Done() }, m.message, null, null)
                is OverlayMode.AutoRecorded -> Message(
                    { Done() },
                    "已记账 ${Money.parse(m.draft.amount)?.let(Money::full) ?: m.draft.amount}",
                    listOf(m.draft.merchant, m.draft.category).filter { it.isNotBlank() }.joinToString(" · "),
                    on::close
                ) {
                    SecondaryButton("修改这笔", Modifier.weight(1f)) { on.edit(m.draft, m.savedEntryId) }
                    PrimaryButton("完成", Modifier.weight(1f), onClick = on::close)
                }
                is OverlayMode.DuplicateFound -> {
                    val old = m.existing.fields
                    Message(
                        { Mark(44.dp, CategoryTone.Ochre.softColor(), CategoryTone.Ochre.inkColor(), Icons.Copy) },
                        "和已记的一笔很像",
                        "${old.merchant} ${Money.full(old.cents)} · ${if (old.day == Day.today) "" else Day.name(old.day) + " "}${old.clock} 已记",
                        on::close
                    ) {
                        SecondaryButton("不记了", Modifier.weight(1f), onClick = on::skipDuplicate)
                        PrimaryButton("两笔都记", Modifier.weight(1f), onClick = on::keepBoth)
                    }
                }
                is OverlayMode.Failed -> {
                    val canRetry = state.retry != null || m.retryDraft != null
                    Message({ Mark(44.dp, c.errorContainer, c.onErrorContainer, Icons.Close) }, "这笔没有记上", m.message, on::close) {
                        when {
                            m.needsLogin -> PrimaryButton("打开记元", Modifier.weight(1f), onClick = on::openApp)
                            canRetry -> {
                                SecondaryButton("手动记", Modifier.weight(1f), onClick = on::enterByHand)
                                PrimaryButton("重试", Modifier.weight(1f), onClick = on::retry)
                            }
                            else -> PrimaryButton("手动记", Modifier.weight(1f), onClick = on::enterByHand)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Done() = Mark(44.dp, CategoryTone.Sage.softColor(), CategoryTone.Sage.inkColor(), Icons.Check)

@Composable
private fun Working(text: String, cancel: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp).heightIn(min = 68.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MochiProgressRing(null, Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(text, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        if (cancel != null) CloseButton(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant, "取消", onClick = cancel)
    }
}

/** 结果、重复、失败共用：图标、标题、一行说明，下面一排按钮。 */
@Composable
private fun ColumnScope.Message(
    mark: @Composable () -> Unit,
    title: String,
    text: String?,
    close: (() -> Unit)?,
    buttons: (@Composable RowScope.() -> Unit)? = null
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = if (buttons == null) 16.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        mark()
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
            if (!text.isNullOrBlank()) Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (close != null) CloseButton(c.surfaceContainerHighest, c.onSurfaceVariant, "关闭", onClick = close)
    }
    if (buttons != null) Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 14.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = buttons
    )
}

@Composable
private fun CloseButton(back: Color, ink: Color, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    ActionIcon(onClick, enabled = enabled) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(back), Alignment.Center) { Icon(Icons.Close, label, Modifier.size(18.dp), tint = ink) }
    }
}

@Composable
private fun ColumnScope.ConfirmCard(state: VisionOverlayState, result: VisionCaptureResult, saving: Boolean, on: VisionCardActions) {
    val c = MaterialTheme.colorScheme
    val draft = result.drafts.getOrNull(state.selectedDraftIndex)
    if (draft == null) {
        Message(
            { Mark(44.dp, c.surfaceContainerHighest, c.onSurfaceVariant, Icons.Close) },
            "没有找到可记的付款", result.summary, on::close
        ) { PrimaryButton("关闭", Modifier.weight(1f), onClick = on::close) }
        return
    }

    val tone = CategoryGroup.of(state.category, LocalCategoryIcons.current[state.category])?.tone ?: CategoryTone.Plain
    val ink by animateColorAsState(tone.inkColor(), label = "ink")
    val soft by animateColorAsState(tone.softColor(), label = "soft")
    val alreadySaved = draft.requestId in state.savedIds

    Column(Modifier.fillMaxWidth().background(soft).padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CategoryIcon(state.category, 44.dp, selected = true)
            Column(Modifier.weight(1f)) {
                Text(draft.merchant.ifBlank { "未识别到商家" }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = cardSubtitle(draft.date, Day.today, if (state.preview) "示例" else state.source)
                if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            CloseButton(c.surfaceContainerLow.copy(alpha = .7f), ink, "关闭", enabled = !saving, onClick = on::close)
        }
        val cents = Money.parse(draft.amount)
        val amount = cents?.let(Money::full)?.removePrefix("¥") ?: draft.amount
        Row(Modifier.padding(top = 14.dp).semantics(mergeDescendants = true) { contentDescription = "${kindLabel(draft)} $amount 元" }, verticalAlignment = Alignment.CenterVertically) {
            Text("¥", Modifier.padding(end = 6.dp).alignByBaseline(), style = Serif.copy(fontSize = 28.sp), color = ink)
            Text(amount, Modifier.weight(1f, fill = false).alignByBaseline(), style = Serif.copy(fontSize = if (amount.length > 9) 34.sp else 48.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // 绝大多数是支出，不写也不会误会，其他类型才注明。
            if (draft.kind != Kind.Expense.key) Text(
                kindLabel(draft),
                Modifier.padding(start = 12.dp).clip(CircleShape).background(c.surfaceContainerLow).padding(horizontal = 10.dp, vertical = 4.dp),
                fontSize = 13.sp, color = c.onSurface
            )
        }
    }

    Column(Modifier.padding(top = 10.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val hint = when (result.status) {
            VisionStatus.PENDING -> result.summary.ifBlank { "看起来还没付款，没有自动记账" }
            VisionStatus.REFUND -> result.summary.ifBlank { "这是一笔退款，确认后再记" }
            VisionStatus.INVALID -> result.summary.ifBlank { "当前画面不像付款页面" }
            VisionStatus.PAID, VisionStatus.REVIEW -> null
        }
        if (hint != null) Box(Modifier.padding(horizontal = 18.dp)) { Notice(hint) }

        if (result.drafts.size > 1) DraftTabs(state, result.drafts, !saving, on::selectDraft)

        val names = remember(draft.requestId) { cardCategories(draft.kind, draft.category.ifBlank { "其他" }) }
        if (names.isNotEmpty()) CategoryGrid(names, state.category, !saving && !alreadySaved, on::pickCategory)

        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!state.preview && !alreadySaved) Box(
                Modifier.size(52.dp).clip(CircleShape).background(c.surfaceContainerHighest)
                    .clickable(enabled = !saving, role = Role.Button) { on.edit(draft, null) },
                Alignment.Center
            ) { Icon(Icons.Edit, "编辑", Modifier.size(20.dp), tint = c.onSurface) }
            PrimaryButton(
                text = when {
                    state.preview -> "确认预览"
                    alreadySaved -> "已记入"
                    result.status == VisionStatus.PENDING -> "确认已付再记"
                    draft.kind == Kind.Refund.key -> "记退款"
                    else -> "记一笔"
                },
                modifier = Modifier.weight(1f), enabled = !alreadySaved, busy = saving, onClick = on::save
            )
        }
    }
}

private fun kindLabel(draft: ChatDraft) = if (draft.kind == "receivable") "待收款" else Kind.of(draft.kind).label

@Composable
private fun DraftTabs(state: VisionOverlayState, drafts: List<ChatDraft>, enabled: Boolean, pick: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        drafts.forEachIndexed { index, item ->
            val on = index == state.selectedDraftIndex
            Row(
                Modifier.clip(CircleShape).background(if (on) c.primaryContainer else c.surfaceContainerHighest)
                    .clickable(enabled = enabled, role = Role.Tab) { pick(index) }.semantics { selected = on }
                    .heightIn(min = 44.dp).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Text(Money.parse(item.amount)?.let(Money::full) ?: item.amount, fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) c.onPrimaryContainer else c.onSurfaceVariant)
                if (item.requestId in state.savedIds) Icon(Icons.Check, "已记入", Modifier.size(16.dp), tint = if (on) c.onPrimaryContainer else c.onSurfaceVariant)
            }
        }
    }
}

/** 先放一排，点“更多”在原处展开。选中的分类总在看得见的地方。字号放大时减少列数。 */
@Composable
private fun CategoryGrid(names: List<String>, current: String, enabled: Boolean, pick: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    var open by remember(names) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        val columns = (maxWidth / (60.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.6f))).toInt().coerceIn(3, 5)
        val short = names.size > columns && !open
        val shown = if (!short) names else names.take(columns - 1).let { if (current in it) it else it.dropLast(1) + current }
        Column {
            (if (short) shown + null else shown).chunked(columns).forEach { line ->
                Row(Modifier.fillMaxWidth()) {
                    line.forEach { name ->
                        Box(Modifier.weight(1f), Alignment.TopCenter) {
                            if (name == null) CategoryCell("更多", false, { if (enabled) open = true }) { Mark(44.dp, LocalTones.current.track, c.onSurfaceVariant, shapes[CategoryGroup.Other]) }
                            else CategoryCell(name, name == current, { if (enabled) pick(name) }) { CategoryIcon(name, 44.dp, name == current) }
                        }
                    }
                    repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
