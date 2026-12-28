package xin.origo.money

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val AUTO_DISMISS_MS = 20_000L
private const val ACTION_DISMISS_MS = 45_000L
private const val SAVED_TOAST_MS = 1_100L
private const val DISMISS_COOLDOWN_MS = 120_000L
private const val SAVED_COOLDOWN_MS = 300_000L

/** 为无障碍悬浮窗提供最小 Lifecycle 与 SavedState 容器，闲置时不驻留内存。 */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val viewModelStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    fun start() {
        savedState.performAttach()
        savedState.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
    }
}

internal sealed interface OverlayStatus {
    data object Idle : OverlayStatus
    data object Saving : OverlayStatus
    data class Saved(val message: String) : OverlayStatus
    data class Failed(
        val message: String,
        val needsLogin: Boolean = false,
        val pending: List<PendingEntry> = emptyList(),
        val index: Int = 0
    ) : OverlayStatus
    data class DuplicateFound(
        val existing: Entry,
        val pending: List<PendingEntry>,
        val confirmation: String,
        val index: Int
    ) : OverlayStatus
}

internal data class PendingEntry(
    val fields: Fields,
    val requestId: String
)

internal class OverlayState(
    val payment: ParsedPayment,
    val preview: Boolean,
    val sessionEpoch: Long = AutoBookkeeping.sessionEpoch
) {
    var category by mutableStateOf(
        when (payment) {
            is ParsedPayment.Expense -> payment.category
            is ParsedPayment.Transfer -> payment.category
            is ParsedPayment.Refund -> "退款"
            is ParsedPayment.RefundDetail -> payment.paidCategory
        }
    )
    var status by mutableStateOf<OverlayStatus>(OverlayStatus.Idle)
    var visible by mutableStateOf(false)
    var partialSaved by mutableStateOf(false)
    val primaryRequestId: String = UUID.randomUUID().toString()
    val refundRequestId: String = UUID.randomUUID().toString()
}

/** 使用 TYPE_ACCESSIBILITY_OVERLAY 展示悬浮记账卡片，无需额外申请悬浮窗权限。 */
internal class AutoBookkeepingOverlay(
    private val service: AccessibilityService,
    private val onFinished: (fingerprint: String?, cooldownMs: Long) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var scope: CoroutineScope? = null
    private var saveJob: Job? = null
    private var owner: OverlayOwner? = null
    private var view: ComposeView? = null
    private var state: OverlayState? = null
    private var dismissing = false
    private val dismissTask = Runnable {
        val cooldown = if (state?.partialSaved == true) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS
        dismiss(cooldownMs = cooldown)
    }
    private val savedDismissTask = Runnable { dismiss() }
    private val removeTask = Runnable { removeViewNow() }

    val isShowing: Boolean get() = view != null && !dismissing

    /** 正在保存、存在部分入账或待核对重复时，不被外部新通知打断销毁。 */
    val isCriticalActive: Boolean
        get() = view != null && !dismissing && (
            state?.status is OverlayStatus.Saving ||
                state?.status is OverlayStatus.DuplicateFound ||
                state?.partialSaved == true
            )

    fun show(payment: ParsedPayment, preview: Boolean) {
        if (!preview && state?.payment?.fingerprint == payment.fingerprint && view != null && !dismissing) return
        removeViewNow()

        val current = OverlayState(payment, preview, AutoBookkeeping.sessionEpoch)
        state = current
        dismissing = false
        val ownerInstance = OverlayOwner().also { it.start() }
        owner = ownerInstance
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val localized = service.createConfigurationContext(
            Configuration(service.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        )
        val appearance = AutoBookkeeping.appearance(service)
        val icons = AutoBookkeeping.categoryIconsProvider?.invoke().orEmpty()
        val compose = ComposeView(localized).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(ownerInstance)
            setViewTreeSavedStateRegistryOwner(ownerInstance)
            setViewTreeViewModelStoreOwner(ownerInstance)
            setContent {
                val dark = when (appearance) {
                    1 -> false
                    2 -> true
                    else -> isSystemInDarkTheme()
                }
                MoneyTheme(dark) {
                    CompositionLocalProvider(LocalCategoryIcons provides icons) {
                        AnimatedVisibility(
                            visible = current.visible,
                            enter = slideInVertically { it / 2 } + fadeIn(),
                            exit = slideOutVertically { it / 2 } + fadeOut()
                        ) {
                            AutoBookkeepingCard(
                                state = current,
                                onCategoryPick = { picked ->
                                    if (!dismissing && current.status is OverlayStatus.Idle) {
                                        current.category = picked
                                        scheduleAutoDismiss(AUTO_DISMISS_MS)
                                    }
                                },
                                onSaveSingle = { if (!dismissing) saveSingle(current) },
                                onSaveRefundOnly = { if (!dismissing) saveRefundDetail(current, includeExpense = false) },
                                onSaveRefundBoth = { if (!dismissing) saveRefundDetail(current, includeExpense = true) },
                                onKeepDuplicate = { if (!dismissing) keepDuplicate(current) },
                                onRetry = { if (!dismissing) retryFailed(current) },
                                onCancelDuplicate = {
                                    if (!dismissing) {
                                        if (current.partialSaved) {
                                            dismiss(cooldownMs = SAVED_COOLDOWN_MS)
                                        } else {
                                            current.status = OverlayStatus.Idle
                                            scheduleAutoDismiss(AUTO_DISMISS_MS)
                                        }
                                    }
                                },
                                onEdit = { if (!dismissing) openEditor(current) },
                                onOpenApp = { if (!dismissing) openAppAndDismiss() },
                                onDismiss = {
                                    if (!dismissing) {
                                        val cooldown = if (current.partialSaved) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS
                                        dismiss(cooldownMs = cooldown)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
        view = compose

        val params = layoutParams()
        val attached = runCatching { windowManager.addView(compose, params) }.isSuccess
        if (!attached) {
            removeViewNow()
            return
        }
        main.post { if (state === current && !dismissing) current.visible = true }
        scheduleAutoDismiss(AUTO_DISMISS_MS)
    }

    fun dismiss(cooldownMs: Long = 0L) {
        if (dismissing) return
        main.removeCallbacks(dismissTask)
        main.removeCallbacks(savedDismissTask)
        saveJob?.cancel()
        saveJob = null
        val current = state ?: run {
            removeViewNow()
            return
        }
        dismissing = true
        if (cooldownMs > 0L && !current.preview) {
            onFinished(current.payment.fingerprint, cooldownMs)
        }
        current.visible = false
        main.removeCallbacks(removeTask)
        main.postDelayed(removeTask, 220L)
    }

    fun dismissImmediate() {
        removeViewNow()
    }

    fun destroy() {
        removeViewNow()
    }

    private fun removeViewNow() {
        dismissing = false
        main.removeCallbacks(dismissTask)
        main.removeCallbacks(savedDismissTask)
        main.removeCallbacks(removeTask)
        saveJob?.cancel()
        saveJob = null
        view?.let {
            it.disposeComposition()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        view = null
        owner?.destroy()
        owner = null
        scope?.cancel()
        scope = null
        state = null
    }

    private fun scheduleAutoDismiss(delayMs: Long) {
        main.removeCallbacks(dismissTask)
        main.postDelayed(dismissTask, delayMs)
    }

    private fun layoutParams(): WindowManager.LayoutParams {
        val density = service.resources.displayMetrics.density
        val maxWidthPx = (440 * density).toInt()
        val screenWidthPx = if (Build.VERSION.SDK_INT >= 30) {
            windowManager.currentWindowMetrics.bounds.width()
        } else {
            service.resources.displayMetrics.widthPixels
        }
        val navBarPx = if (Build.VERSION.SDK_INT >= 30) {
            windowManager.currentWindowMetrics.windowInsets
                .getInsets(WindowInsets.Type.navigationBars()).bottom
        } else {
            val resId = service.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resId > 0) service.resources.getDimensionPixelSize(resId) else 0
        }
        return WindowManager.LayoutParams(
            minOf(screenWidthPx, maxWidthPx),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = navBarPx + (4 * density).toInt()
        }
    }

    private fun saveSingle(current: OverlayState) {
        val entry = when (val p = current.payment) {
            is ParsedPayment.Expense -> PendingEntry(
                Fields(p.time, Kind.Expense, p.cents, p.merchant, current.category, p.note),
                current.primaryRequestId
            )
            is ParsedPayment.Transfer -> PendingEntry(
                Fields(p.time, Kind.Transfer, p.cents, p.merchant, current.category, p.note),
                current.primaryRequestId
            )
            is ParsedPayment.Refund -> PendingEntry(
                Fields(p.time, Kind.Refund, p.cents, p.merchant, "退款", p.note),
                current.primaryRequestId
            )
            is ParsedPayment.RefundDetail -> return
        }
        submitEntries(current, listOf(entry), startIndex = 0, confirmation = null)
    }

    private fun saveRefundDetail(current: OverlayState, includeExpense: Boolean) {
        val detail = current.payment as? ParsedPayment.RefundDetail ?: return
        val note = listOf("退款详情", detail.channel).filter { it.isNotBlank() }.joinToString(" · ")
        val list = buildList {
            if (includeExpense) {
                add(
                    PendingEntry(
                        Fields(detail.paidTime, Kind.Expense, detail.paidCents, detail.merchant, current.category, note),
                        current.primaryRequestId
                    )
                )
            }
            add(
                PendingEntry(
                    Fields(detail.refundTime, Kind.Refund, detail.refundedCents, detail.merchant, "退款", note),
                    current.refundRequestId
                )
            )
        }
        submitEntries(current, list, startIndex = 0, confirmation = null)
    }

    private fun keepDuplicate(current: OverlayState) {
        val dup = current.status as? OverlayStatus.DuplicateFound ?: return
        submitEntries(current, dup.pending, startIndex = dup.index, confirmation = dup.confirmation)
    }

    private fun retryFailed(current: OverlayState) {
        val failed = current.status as? OverlayStatus.Failed ?: return
        if (failed.pending.isEmpty()) return
        submitEntries(current, failed.pending, startIndex = failed.index, confirmation = null)
    }

    private fun submitEntries(
        current: OverlayState,
        items: List<PendingEntry>,
        startIndex: Int,
        confirmation: String?
    ) {
        if (current.status is OverlayStatus.Saving || dismissing) return
        main.removeCallbacks(dismissTask)
        main.removeCallbacks(savedDismissTask)
        if (current.preview) {
            current.status = OverlayStatus.Saved("预览已确认，未写入账本")
            main.postDelayed(savedDismissTask, SAVED_TOAST_MS)
            return
        }
        if (current.sessionEpoch != AutoBookkeeping.sessionEpoch) {
            dismissImmediate()
            return
        }
        current.status = OverlayStatus.Saving
        saveJob?.cancel()
        saveJob = scope?.launch {
            val session = withContext(Dispatchers.IO) { AutoBookkeeping.sessionApi(service) }
            if (state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
            if (session == null) {
                current.status = OverlayStatus.Failed("请先登录记元", needsLogin = true)
                scheduleAutoDismiss(ACTION_DISMISS_MS)
                return@launch
            }
            val api = session.second
            var index = startIndex
            var confirm = confirmation
            while (index < items.size) {
                if (state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
                val entry = items[index]
                try {
                    val duplicate = api.create(Book.Personal.id, entry.fields, entry.requestId, confirm)
                    if (state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
                    if (duplicate != null) {
                        current.status = OverlayStatus.DuplicateFound(
                            existing = duplicate.existing,
                            pending = items,
                            confirmation = duplicate.confirmation,
                            index = index
                        )
                        scheduleAutoDismiss(ACTION_DISMISS_MS)
                        return@launch
                    }
                    if (index == 0 && items.size > 1) {
                        current.partialSaved = true
                        onFinished(current.payment.fingerprint, SAVED_COOLDOWN_MS)
                        AutoBookkeeping.onEntrySaved?.invoke()
                    }
                    confirm = null
                    index++
                } catch (e: ApiError) {
                    if (state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
                    val expired = e.status == 401
                    val prefix = if (current.partialSaved || index > 0) "原付款已记，退款未记。" else ""
                    current.status = OverlayStatus.Failed(
                        message = if (expired) prefix + "登录已失效，请打开记元重新登录" else prefix + e.message,
                        needsLogin = expired,
                        pending = items,
                        index = index
                    )
                    scheduleAutoDismiss(ACTION_DISMISS_MS)
                    return@launch
                }
            }
            if (state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
            AutoBookkeeping.onEntrySaved?.invoke()
            onFinished(current.payment.fingerprint, SAVED_COOLDOWN_MS)
            current.status = OverlayStatus.Saved(
                if (items.size == 2) "已记入原付款和退款" else "已记入个人账本"
            )
            main.postDelayed(savedDismissTask, SAVED_TOAST_MS)
        }
    }

    private fun openEditor(current: OverlayState) {
        if (current.sessionEpoch != AutoBookkeeping.sessionEpoch && !current.preview) {
            dismissImmediate()
            return
        }
        val reqId = if (current.payment is ParsedPayment.RefundDetail) current.refundRequestId else current.primaryRequestId
        val draft = AutoBookkeeping.toDraft(current.payment, current.category, reqId)
        AutoBookkeeping.handoffDraft(draft)
        dismiss(cooldownMs = if (current.preview) 0L else DISMISS_COOLDOWN_MS)
        service.startActivity(
            Intent(service, RootActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(AutoBookkeeping.EXTRA_AUTO_DRAFT, true)
        )
    }

    private fun openAppAndDismiss() {
        val cooldown = if (state?.partialSaved == true) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS
        dismiss(cooldownMs = cooldown)
        service.startActivity(
            Intent(service, RootActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }
}

private val QuickCategories = listOf("餐饮", "交通", "购物", "居家", "人情往来", "充电出行", "医疗", "娱乐", "其他")
private val TransferCategories = listOf("转账", "人情往来", "其他")

@Composable
internal fun AutoBookkeepingCard(
    state: OverlayState,
    onCategoryPick: (String) -> Unit,
    onSaveSingle: () -> Unit,
    onSaveRefundOnly: () -> Unit,
    onSaveRefundBoth: () -> Unit,
    onKeepDuplicate: () -> Unit,
    onRetry: () -> Unit,
    onCancelDuplicate: () -> Unit,
    onEdit: () -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current
    val saving = state.status is OverlayStatus.Saving
    val saved = state.status as? OverlayStatus.Saved
    val failed = state.status as? OverlayStatus.Failed
    val duplicate = state.status as? OverlayStatus.DuplicateFound
    val chipsEnabled = state.status is OverlayStatus.Idle

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)
            .clickable(remember { MutableInteractionSource() }, null) {},
        shape = RoundedCornerShape(28.dp),
        color = c.surfaceContainerLow,
        shadowElevation = 6.dp,
        border = BorderStroke(0.8.dp, c.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (saved != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(c.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Check, null, Modifier.size(18.dp), tint = c.onPrimaryContainer)
                    }
                    Text(saved.message, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
                }
                return@Column
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val iconName = when (state.payment) {
                    is ParsedPayment.Refund, is ParsedPayment.RefundDetail -> "退款"
                    else -> state.category
                }
                CategoryIcon(iconName, 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        state.payment.merchant,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = buildList {
                        if (state.preview) add("预览")
                        add("个人账本")
                        if (state.payment.channel.isNotBlank()) add(state.payment.channel)
                    }.joinToString(" · ")
                    Text(
                        subtitle,
                        fontSize = 12.sp,
                        color = c.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                ActionIcon(onDismiss, enabled = !saving) {
                    Icon(Icons.Close, "关闭", Modifier.size(20.dp), tint = c.onSurfaceVariant)
                }
            }

            if (duplicate != null) {
                Box(Modifier.padding(horizontal = 18.dp)) {
                    DuplicateSection(duplicate, state.partialSaved, onCancelDuplicate, onKeepDuplicate)
                }
                return@Column
            }

            when (val p = state.payment) {
                is ParsedPayment.Expense -> {
                    AmountRow(p.cents, "支出", p.time, p.hasExplicitTime)
                    CategoryChipsRow(rememberChips(state.category, QuickCategories), state.category, chipsEnabled, onCategoryPick)
                }

                is ParsedPayment.Transfer -> {
                    AmountRow(p.cents, "转账", p.time, p.hasExplicitTime)
                    CategoryChipsRow(rememberChips(state.category, TransferCategories), state.category, chipsEnabled, onCategoryPick)
                }

                is ParsedPayment.Refund -> {
                    AmountRow(p.cents, "退款", p.time, p.hasExplicitTime)
                }

                is ParsedPayment.RefundDetail -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(t.warnSoft)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        RefundMetric("原付款", Money.full(p.paidCents), t.warnInk)
                        RefundMetric("已退款", Money.full(p.refundedCents), t.warnInk)
                        RefundMetric("净支出", Money.full(p.netCents), t.warnInk)
                    }
                    Text(
                        "原付款已记入时，只记退款。",
                        Modifier.padding(horizontal = 18.dp),
                        fontSize = 12.sp,
                        color = c.onSurfaceVariant
                    )
                }
            }

            if (failed != null) {
                Box(Modifier.padding(horizontal = 18.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Notice(failed.message, error = true)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    failed?.needsLogin == true -> {
                        SecondaryButton("关闭", Modifier.weight(1f), enabled = !saving, onClick = onDismiss)
                        PrimaryButton("打开记元", Modifier.weight(1.4f), busy = saving, onClick = onOpenApp)
                    }
                    failed != null -> {
                        SecondaryButton("关闭", Modifier.weight(1f), enabled = !saving, onClick = onDismiss)
                        PrimaryButton("重试", Modifier.weight(1.4f), busy = saving, onClick = onRetry)
                    }
                    state.payment is ParsedPayment.RefundDetail -> {
                        SecondaryButton("两笔都记", Modifier.weight(1f), enabled = !saving, onClick = onSaveRefundBoth)
                        PrimaryButton("只记退款", Modifier.weight(1.2f), busy = saving, onClick = onSaveRefundOnly)
                    }
                    else -> {
                        if (!state.preview) {
                            SecondaryButton("编辑", Modifier.weight(1f), enabled = !saving, onClick = onEdit)
                        }
                        val label = when {
                            state.preview -> "确认预览"
                            state.payment is ParsedPayment.Refund -> "记退款"
                            else -> "记一笔"
                        }
                        PrimaryButton(
                            text = label,
                            modifier = Modifier.weight(1.4f),
                            busy = saving,
                            onClick = onSaveSingle
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AmountRow(cents: Long, tag: String, time: String, hasExplicitTime: Boolean) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(Money.full(cents), style = Serif.copy(fontSize = 30.sp), color = c.onSurface)
        Text(
            tag,
            Modifier
                .clip(CircleShape)
                .background(c.surfaceContainerHighest)
                .padding(horizontal = 9.dp, vertical = 2.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = c.onSurfaceVariant
        )
        if (hasExplicitTime) {
            val day = time.take(10)
            val label = if (day == Day.today) time.drop(11).take(5) else "${day.substring(5, 7)}月${day.substring(8, 10)}日 ${time.drop(11).take(5)}"
            Text(label, fontSize = 12.sp, color = c.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun CategoryChipsRow(
    chips: List<String>,
    current: String,
    enabled: Boolean,
    onCategoryPick: (String) -> Unit
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup()
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chips.forEach { name ->
            val selected = name == current
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = selected,
                        enabled = enabled,
                        role = Role.RadioButton
                    ) { onCategoryPick(name) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(if (selected) c.primaryContainer else c.surfaceContainerHighest)
                        .border(
                            0.8.dp,
                            if (selected) c.primary.copy(alpha = 0.45f) else c.outlineVariant,
                            CircleShape
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        name,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) c.onPrimaryContainer else c.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun RefundMetric(label: String, value: String, ink: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 11.sp, color = ink.copy(alpha = 0.78f))
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ink)
    }
}

@Composable
private fun DuplicateSection(
    duplicate: OverlayStatus.DuplicateFound,
    partialSaved: Boolean,
    onCancel: () -> Unit,
    onKeepBoth: () -> Unit
) {
    val old = duplicate.existing.fields
    val whenLabel = if (old.day == Day.today) old.clock else "${old.day.substring(5, 7)}月${old.day.substring(8, 10)}日 ${old.clock}"
    val title = if (partialSaved || duplicate.index > 0) "原付款已记，退款可能重复" else "可能重复记账"
    val confirmLabel = if (partialSaved || duplicate.pending.size > 1 || duplicate.index > 0) "仍然记入" else "两笔都记"
    val cancelLabel = if (partialSaved) "关闭" else "取消"
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Notice("$title：${old.merchant} ${old.signed}（$whenLabel）")
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SecondaryButton(cancelLabel, Modifier.weight(1f), onClick = onCancel)
            PrimaryButton(confirmLabel, Modifier.weight(1.2f), onClick = onKeepBoth)
        }
    }
}

private fun rememberChips(current: String, defaults: List<String>): List<String> =
    (listOf(current) + defaults).distinct()
