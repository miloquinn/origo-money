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
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiProgressRing

private const val AUTO_DISMISS_MS = 22_000L
private const val ACTION_DISMISS_MS = 45_000L
private const val AUTO_RECORDED_DISMISS_MS = 6_500L
private const val ISLAND_RECORDED_DISMISS_MS = 8_000L
private const val SAVED_TOAST_MS = 1_200L
private const val DISMISS_COOLDOWN_MS = 120_000L
private const val SAVED_COOLDOWN_MS = 300_000L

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

internal sealed interface OverlayMode {
    data class Scanning(val modelName: String) : OverlayMode
    data class Ready(val result: VisionCaptureResult) : OverlayMode
    data class Saving(val result: VisionCaptureResult) : OverlayMode
    data class AutoRecorded(val result: VisionCaptureResult, val draft: ChatDraft, val savedEntryId: Long?) : OverlayMode
    data class Saved(val message: String) : OverlayMode
    data class DuplicateFound(
        val result: VisionCaptureResult,
        val draft: ChatDraft,
        val fields: Fields,
        val existing: Entry,
        val confirmation: String
    ) : OverlayMode
    data class Failed(
        val message: String,
        val needsLogin: Boolean = false,
        val retryResult: VisionCaptureResult? = null,
        val retryDraft: ChatDraft? = null
    ) : OverlayMode
}

internal class VisionOverlayState(
    initialMode: OverlayMode,
    val preview: Boolean = false,
    var fingerprint: String? = null,
    var sessionEpoch: Long = AutoBookkeeping.sessionEpoch
) {
    var mode by mutableStateOf(initialMode)
    var visible by mutableStateOf(false)
    var selectedDraftIndex by mutableIntStateOf(0)
    var category by mutableStateOf(
        (initialMode as? OverlayMode.Ready)?.result?.drafts?.firstOrNull()?.category?.ifBlank { "其他" } ?: "其他"
    )
    var savedIds by mutableStateOf<Set<String>>(emptySet())
}

/**
 * 识别与记账过程的显示：不需要用户操作的状态优先放到系统实时动态（流体云），
 * 需要选择或确认、或系统不支持时用底部悬浮卡片（TYPE_ACCESSIBILITY_OVERLAY，无需额外悬浮窗权限）。
 */
internal class AutoBookkeepingOverlay(
    private val service: AccessibilityService,
    private val onFinished: (fingerprint: String?, cooldownMs: Long) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var scope: CoroutineScope? = null
    private var saveJob: Job? = null
    private var saveSeq: Long = 0L
    private var owner: OverlayOwner? = null
    private var view: ComposeView? = null
    private var state: VisionOverlayState? = null
    private var onCancelScan: (() -> Unit)? = null
    private var dismissing = false
    private var onIsland = false
    /** 当前这笔来自支付通知，随后出现的结果页多半是同一笔。 */
    private var external = false
    /** 每次开始新的岛内会话递增，旧通知上晚到的点击据此作废。 */
    private var islandToken = 0L
    private var promotionCheck: Runnable? = null

    private val dismissTask = Runnable {
        val cooldown = if (state?.savedIds?.isNotEmpty() == true) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS
        dismiss(cooldownMs = cooldown)
    }
    private val savedDismissTask = Runnable { dismiss() }
    private val removeTask = Runnable { removeViewNow() }

    val isShowing: Boolean get() = state != null && !dismissing

    val isCriticalActive: Boolean
        get() = state != null && !dismissing && (
            state?.mode is OverlayMode.Saving ||
                state?.mode is OverlayMode.DuplicateFound ||
                // 岛上的结果不挡屏幕，允许下一笔直接接上；通知记的除外，避免结果页再记一次。
                (state?.mode is OverlayMode.AutoRecorded && (!onIsland || external))
            )

    fun showScanning(modelName: String, onCancel: () -> Unit) {
        onCancelScan = onCancel
        present(VisionOverlayState(OverlayMode.Scanning(modelName), preview = false))
    }

    fun updateScanningModel(modelName: String) {
        val s = state ?: return
        if (s.mode is OverlayMode.Scanning) s.mode = OverlayMode.Scanning(modelName)
    }

    fun showFailure(message: String, needsLogin: Boolean) {
        onCancelScan = null
        attachWindow(VisionOverlayState(OverlayMode.Failed(message, needsLogin = needsLogin)))
        scheduleAutoDismiss(10_000L)
    }

    fun showResult(
        result: VisionCaptureResult,
        autoRecord: Boolean,
        preview: Boolean,
        manual: Boolean,
        fingerprint: String? = null,
        external: Boolean = false
    ) {
        onCancelScan = null
        val next = VisionOverlayState(
            initialMode = OverlayMode.Ready(result),
            preview = preview,
            fingerprint = fingerprint,
            sessionEpoch = AutoBookkeeping.sessionEpoch
        )
        if (!preview && autoRecord && result.status == VisionStatus.PAID && result.drafts.size == 1) {
            next.mode = OverlayMode.Saving(result)
            val active = present(next)
            this.external = external
            submitDraft(active, result, result.drafts.first(), autoMode = true, confirmation = null)
        } else {
            attachWindow(next)
            scheduleAutoDismiss(if (manual) ACTION_DISMISS_MS else AUTO_DISMISS_MS)
        }
    }

    /** 能上岛就上岛，否则开卡片。 */
    private fun present(next: VisionOverlayState): VisionOverlayState {
        val content = islandContent(next.mode)
        if (view != null || content == null || !LiveIsland.available(service)) return attachWindow(next)
        if (onIsland) {
            // 从「识别中」接着变成「记账中」，沿用同一条通知，不先撤再发。
            saveSeq++
            saveJob?.cancel()
            saveJob = null
            main.removeCallbacks(dismissTask)
            main.removeCallbacks(savedDismissTask)
            main.removeCallbacks(removeTask)
            stopPromotionCheck()
        } else {
            removeViewNow()
        }
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        state = next
        dismissing = false
        onIsland = true
        islandToken++
        if (!LiveIsland.show(service, content, islandToken)) {
            moveToCard(next)
            return next
        }
        promotionCheck = LiveIsland.checkPromotion(service) {
            if (state === next && onIsland && !dismissing) {
                AutoBookkeeping.recordDiagnostic("实时动态", "系统未放行，改用卡片")
                moveToCard(next)
            }
        }
        return next
    }

    /** 同一笔的状态变化都走这里：岛上放得下就更新岛，放不下就换成卡片继续。 */
    private fun changeMode(current: VisionOverlayState, mode: OverlayMode) {
        current.mode = mode
        if (!onIsland || state !== current) return
        val content = islandContent(mode)
        if (content == null) {
            moveToCard(current)
            return
        }
        if (mode is OverlayMode.AutoRecorded) {
            AutoBookkeeping.handoffIslandDraft(
                AutoBookkeeping.draftToAutoDraft(mode.draft, existingEntryId = mode.savedEntryId)
            )
        }
        if (!LiveIsland.show(service, content, islandToken)) moveToCard(current)
    }

    /** 只换显示位置，不动正在进行的保存。 */
    private fun moveToCard(current: VisionOverlayState) {
        leaveIsland()
        openWindow(current)
    }

    private fun stopPromotionCheck() {
        promotionCheck?.let(LiveIsland::stopCheck)
        promotionCheck = null
    }

    private fun leaveIsland() {
        stopPromotionCheck()
        if (!onIsland) return
        onIsland = false
        AutoBookkeeping.handoffIslandDraft(null)
        LiveIsland.cancel(service)
    }

    /** 截屏前收起岛上的上一笔，免得旧金额进到新画面里。返回是否真的收了。 */
    fun clearIslandResult(): Boolean {
        if (!onIsland || state?.mode !is OverlayMode.AutoRecorded) return false
        dismiss(SAVED_COOLDOWN_MS)
        return true
    }

    /** 识别被系统打断时收起「识别中」；正在保存的不动。 */
    fun dropScanning() {
        if (state?.mode is OverlayMode.Scanning) dismissImmediate()
    }

    fun onIslandAction(action: String, token: Long) {
        val current = state ?: return
        if (!onIsland || dismissing || token != islandToken) return
        when (action) {
            LiveIsland.ACTION_CANCEL -> if (current.mode is OverlayMode.Scanning) {
                onCancelScan?.invoke()
                dismissImmediate()
            }
            LiveIsland.ACTION_DONE -> if (current.mode is OverlayMode.AutoRecorded) dismiss(SAVED_COOLDOWN_MS)
        }
    }

    /** 已从岛上打开编辑页，收起结果。 */
    fun onIslandOpened() {
        clearIslandResult()
    }

    private fun attachWindow(next: VisionOverlayState): VisionOverlayState {
        val existing = state
        if (view != null && !dismissing && existing != null && existing.preview == next.preview) {
            // 原地平滑切换状态，不闪屏重建窗口；先取消任何在途保存任务防止状态回写覆盖。
            saveSeq++
            saveJob?.cancel()
            saveJob = null
            main.removeCallbacks(dismissTask)
            main.removeCallbacks(savedDismissTask)
            existing.mode = next.mode
            existing.selectedDraftIndex = 0
            existing.category = next.category
            existing.savedIds = next.savedIds
            existing.fingerprint = next.fingerprint
            existing.sessionEpoch = next.sessionEpoch
            state = existing
            return existing
        }
        removeViewNow()
        state = next
        dismissing = false
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        openWindow(next)
        return next
    }

    private fun openWindow(next: VisionOverlayState) {
        val ownerInstance = OverlayOwner().also { it.start() }
        owner = ownerInstance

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
                            visible = next.visible,
                            enter = slideInVertically { it / 2 } + fadeIn(),
                            exit = slideOutVertically { it / 2 } + fadeOut()
                        ) {
                            VisionOverlayCard(
                                state = next,
                                onCategoryPick = { picked ->
                                    if (!dismissing) {
                                        next.category = picked
                                        scheduleAutoDismiss(AUTO_DISMISS_MS)
                                    }
                                },
                                onSelectDraft = { idx ->
                                    val r = (next.mode as? OverlayMode.Ready)?.result ?: return@VisionOverlayCard
                                    if (idx in r.drafts.indices) {
                                        next.selectedDraftIndex = idx
                                        next.category = r.drafts[idx].category.ifBlank { "其他" }
                                        scheduleAutoDismiss(AUTO_DISMISS_MS)
                                    }
                                },
                                onSaveCurrent = {
                                    val r = (next.mode as? OverlayMode.Ready)?.result ?: return@VisionOverlayCard
                                    val d = r.drafts.getOrNull(next.selectedDraftIndex) ?: return@VisionOverlayCard
                                    submitDraft(next, r, d, autoMode = false, confirmation = null)
                                },
                                onEditDraft = { draft, entryId ->
                                    openEditor(next, draft, entryId)
                                },
                                onKeepDuplicate = {
                                    val dup = next.mode as? OverlayMode.DuplicateFound ?: return@VisionOverlayCard
                                    submitDraft(next, dup.result, dup.draft, autoMode = false, confirmation = dup.confirmation)
                                },
                                onCancelDuplicate = {
                                    val dup = next.mode as? OverlayMode.DuplicateFound ?: return@VisionOverlayCard
                                    next.mode = OverlayMode.Ready(dup.result)
                                    scheduleAutoDismiss(AUTO_DISMISS_MS)
                                },
                                onRetry = {
                                    val f = next.mode as? OverlayMode.Failed ?: return@VisionOverlayCard
                                    if (f.retryResult != null && f.retryDraft != null) {
                                        submitDraft(next, f.retryResult, f.retryDraft, autoMode = false, confirmation = null)
                                    }
                                },
                                onOpenApp = { openAppAndDismiss() },
                                onDismiss = {
                                    if (next.mode is OverlayMode.Scanning) {
                                        onCancelScan?.invoke()
                                        dismissImmediate()
                                    } else {
                                        val cd = if (next.savedIds.isNotEmpty() || next.mode is OverlayMode.AutoRecorded) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS
                                        dismiss(cooldownMs = cd)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
        view = compose

        val attached = runCatching { windowManager.addView(compose, layoutParams()) }.isSuccess
        if (!attached) {
            removeViewNow()
            return
        }
        main.post { if (state === next && !dismissing) next.visible = true }
    }

    private fun submitDraft(
        current: VisionOverlayState,
        result: VisionCaptureResult,
        draft: ChatDraft,
        autoMode: Boolean,
        confirmation: String?
    ) {
        if (dismissing) return
        main.removeCallbacks(dismissTask)
        main.removeCallbacks(savedDismissTask)
        if (current.preview) {
            changeMode(current, OverlayMode.Saved("预览已确认，未写入账本"))
            main.postDelayed(savedDismissTask, SAVED_TOAST_MS)
            return
        }
        if (current.sessionEpoch != AutoBookkeeping.sessionEpoch) {
            dismissImmediate()
            return
        }
        val cents = Money.parse(draft.amount)
        if (cents == null) {
            changeMode(current, OverlayMode.Failed("金额格式无效，请点编辑核对", retryResult = result, retryDraft = draft))
            scheduleAutoDismiss(ACTION_DISMISS_MS)
            return
        }
        val receivable = draft.kind == "receivable"
        val kind = if (receivable) Kind.Transfer else Kind.of(draft.kind)
        val parsedTime = runCatching { Day.parse(draft.date.replace(' ', 'T')) }.getOrElse { Day.now() }
        val category = if (!autoMode) current.category else draft.category.ifBlank { "其他" }
        val fields = Fields(
            time = Day.text(parsedTime),
            kind = kind,
            cents = cents,
            merchant = draft.merchant.trim(),
            category = category,
            note = ((if (receivable) DUE_MARK else "") + draft.note.trim()).take(500)
        )

        changeMode(current, OverlayMode.Saving(result))
        val mySeq = ++saveSeq
        saveJob?.cancel()
        saveJob = scope?.launch {
            val session = withContext(Dispatchers.IO) { AutoBookkeeping.sessionApi(service) }
            if (mySeq != saveSeq || state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
            if (session == null) {
                changeMode(current, OverlayMode.Failed("请先登录记元", needsLogin = true))
                scheduleAutoDismiss(ACTION_DISMISS_MS)
                return@launch
            }
            val api = session.second
            try {
                val dup = api.create(Book.Personal.id, fields, draft.requestId, confirmation)
                if (mySeq != saveSeq || state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
                if (dup != null) {
                    changeMode(current, OverlayMode.DuplicateFound(result, draft, fields, dup.existing, dup.confirmation))
                    scheduleAutoDismiss(ACTION_DISMISS_MS)
                    return@launch
                }
                AutoBookkeeping.onEntrySaved?.invoke()
                current.savedIds = current.savedIds + draft.requestId
                onFinished(current.fingerprint, SAVED_COOLDOWN_MS)
                if (autoMode) {
                    val savedEntryId = runCatching {
                        api.load(Book.Personal.id).firstOrNull {
                            it.fields.time == fields.time &&
                                it.fields.cents == fields.cents &&
                                it.fields.merchant == fields.merchant &&
                                it.fields.kind == fields.kind
                        }?.id
                    }.getOrNull()
                    if (mySeq != saveSeq || state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
                    changeMode(current, OverlayMode.AutoRecorded(result, draft.copy(category = category), savedEntryId))
                    scheduleAutoDismiss(if (onIsland) ISLAND_RECORDED_DISMISS_MS else AUTO_RECORDED_DISMISS_MS)
                } else if (result.drafts.size > 1 && current.savedIds.size < result.drafts.size) {
                    changeMode(current, OverlayMode.Ready(result))
                    scheduleAutoDismiss(ACTION_DISMISS_MS)
                } else {
                    changeMode(current, OverlayMode.Saved("已记入个人账本"))
                    main.postDelayed(savedDismissTask, SAVED_TOAST_MS)
                }
            } catch (e: ApiError) {
                if (mySeq != saveSeq || state !== current || dismissing || current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
                val expired = e.status == 401
                changeMode(current, OverlayMode.Failed(
                    message = if (expired) "登录已失效，请打开记元重新登录" else e.message,
                    needsLogin = expired,
                    retryResult = result,
                    retryDraft = draft
                ))
                scheduleAutoDismiss(ACTION_DISMISS_MS)
            }
        }
    }

    private fun openEditor(current: VisionOverlayState, draft: ChatDraft, existingEntryId: Long?) {
        if (current.sessionEpoch != AutoBookkeeping.sessionEpoch && !current.preview) {
            dismissImmediate()
            return
        }
        val autoDraft = AutoBookkeeping.draftToAutoDraft(
            draft = draft,
            overrideCategory = if (existingEntryId == null) current.category else null,
            existingEntryId = existingEntryId
        )
        AutoBookkeeping.handoffDraft(autoDraft)
        dismiss(cooldownMs = if (current.preview) 0L else DISMISS_COOLDOWN_MS)
        service.startActivity(
            Intent(service, RootActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(AutoBookkeeping.EXTRA_AUTO_DRAFT, true)
        )
    }

    private fun openAppAndDismiss() {
        dismiss(cooldownMs = DISMISS_COOLDOWN_MS)
        service.startActivity(
            Intent(service, RootActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    fun dismiss(cooldownMs: Long = 0L) {
        if (dismissing) return
        main.removeCallbacks(dismissTask)
        main.removeCallbacks(savedDismissTask)
        saveJob?.cancel()
        saveJob = null
        val current = state ?: run { removeViewNow(); return }
        dismissing = true
        if (cooldownMs > 0L && !current.preview) {
            onFinished(current.fingerprint, cooldownMs)
        } else {
            onFinished(null, 0L)
        }
        current.visible = false
        leaveIsland()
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
        leaveIsland()
        external = false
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
            windowManager.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
        } else 0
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
}

private val QuickCategories = listOf("餐饮", "交通", "购物", "日用百货", "人情往来", "充电出行", "医疗", "娱乐", "其他")
private val TransferCategories = listOf("转账", "人情往来", "其他")

@Composable
internal fun VisionOverlayCard(
    state: VisionOverlayState,
    onCategoryPick: (String) -> Unit,
    onSelectDraft: (Int) -> Unit,
    onSaveCurrent: () -> Unit,
    onEditDraft: (ChatDraft, Long?) -> Unit,
    onKeepDuplicate: () -> Unit,
    onCancelDuplicate: () -> Unit,
    onRetry: () -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = MaterialTheme.colorScheme
    val t = LocalTones.current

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
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (val m = state.mode) {
                is OverlayMode.Scanning -> {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MochiProgressRing(null, Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(
                            "正在用 ${m.modelName} 识图…",
                            Modifier.weight(1f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = c.onSurface
                        )
                        ActionIcon(onDismiss) { Icon(Icons.Close, "取消", Modifier.size(18.dp), tint = c.onSurfaceVariant) }
                    }
                }

                is OverlayMode.Saved -> {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp).heightIn(min = 44.dp)
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(c.primaryContainer), Alignment.Center) {
                            Icon(Icons.Check, null, Modifier.size(18.dp), tint = c.onPrimaryContainer)
                        }
                        Text(m.message, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
                    }
                }

                is OverlayMode.AutoRecorded -> {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(32.dp).clip(CircleShape).background(c.primaryContainer), Alignment.Center) {
                            Icon(Icons.Check, null, Modifier.size(18.dp), tint = c.onPrimaryContainer)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("已自动记入个人账本", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
                            Text(
                                "${m.draft.merchant} · ${Money.parse(m.draft.amount)?.let(Money::full) ?: m.draft.amount} · ${m.draft.category}",
                                fontSize = 13.sp,
                                color = c.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ActionIcon(onDismiss) { Icon(Icons.Close, "关闭", Modifier.size(18.dp), tint = c.onSurfaceVariant) }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SecondaryButton("修改这笔", Modifier.weight(1f)) { onEditDraft(m.draft, m.savedEntryId) }
                        PrimaryButton("完成", Modifier.weight(1f), onClick = onDismiss)
                    }
                }

                is OverlayMode.DuplicateFound -> {
                    val old = m.existing.fields
                    val whenLabel = if (old.day == Day.today) old.clock else "${old.day.substring(5, 7)}月${old.day.substring(8, 10)}日 ${old.clock}"
                    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Notice("可能重复记账：${old.merchant} ${old.signed}（$whenLabel）")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("保留原笔", Modifier.weight(1f), onClick = onCancelDuplicate)
                            PrimaryButton("两笔都记", Modifier.weight(1.2f), onClick = onKeepDuplicate)
                        }
                    }
                }

                is OverlayMode.Failed -> {
                    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Notice(m.message, error = true)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("关闭", Modifier.weight(1f), onClick = onDismiss)
                            if (m.needsLogin) {
                                PrimaryButton("打开记元", Modifier.weight(1.2f), onClick = onOpenApp)
                            } else if (m.retryResult != null && m.retryDraft != null) {
                                PrimaryButton("重试", Modifier.weight(1.2f), onClick = onRetry)
                            }
                        }
                    }
                }

                is OverlayMode.Ready, is OverlayMode.Saving -> {
                    val saving = m is OverlayMode.Saving
                    val result = if (m is OverlayMode.Ready) m.result else (m as OverlayMode.Saving).result
                    val draft = result.drafts.getOrNull(state.selectedDraftIndex)

                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CategoryIcon(draft?.let { state.category } ?: "其他", 36.dp)
                        Column(Modifier.weight(1f)) {
                            Text(
                                draft?.merchant?.ifBlank { "AI 识图结果" } ?: "未识别到交易",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sub = buildList {
                                if (state.preview) add("预览")
                                add("个人账本")
                                add(result.usedModel)
                            }.joinToString(" · ")
                            Text(sub, fontSize = 12.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        ActionIcon(onDismiss, enabled = !saving) {
                            Icon(Icons.Close, "关闭", Modifier.size(18.dp), tint = c.onSurfaceVariant)
                        }
                    }

                    if (result.status == VisionStatus.PENDING || result.status == VisionStatus.REFUND || result.status == VisionStatus.INVALID) {
                        val hint = when (result.status) {
                            VisionStatus.PENDING -> result.summary.ifBlank { "待支付订单，未自动记账" }
                            VisionStatus.REFUND -> result.summary.ifBlank { "识别到退款，请确认后入账" }
                            else -> result.summary.ifBlank { "当前画面未发现可记账交易" }
                        }
                        Box(Modifier.padding(horizontal = 18.dp)) { Notice(hint) }
                    }

                    if (result.drafts.size > 1) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            result.drafts.forEachIndexed { idx, item ->
                                val selected = idx == state.selectedDraftIndex
                                val saved = item.requestId in state.savedIds
                                Box(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(if (selected) c.primaryContainer else c.surfaceContainerHighest)
                                        .clickable(enabled = !saving) { onSelectDraft(idx) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        "${idx + 1}. ${Money.parse(item.amount)?.let(Money::full) ?: item.amount}" + if (saved) " ✓" else "",
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) c.onPrimaryContainer else c.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (draft != null) {
                        val cents = Money.parse(draft.amount)
                        val kindLabel = if (draft.kind == "receivable") "待收款" else Kind.entries.firstOrNull { it.key == draft.kind }?.label ?: "支出"
                        Row(
                            Modifier.padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(cents?.let(Money::full) ?: draft.amount, style = Serif.copy(fontSize = 30.sp), color = c.onSurface)
                            Text(
                                kindLabel,
                                Modifier.clip(CircleShape).background(c.surfaceContainerHighest).padding(horizontal = 9.dp, vertical = 2.dp),
                                fontSize = 12.sp,
                                color = c.onSurfaceVariant
                            )
                            Text(
                                draft.date.drop(11).take(5).ifBlank { draft.date.takeLast(5) },
                                fontSize = 12.sp,
                                color = c.onSurfaceVariant
                            )
                        }

                        if (draft.kind != Kind.Refund.key) {
                            val baseChips = if (draft.kind == Kind.Transfer.key) TransferCategories else QuickCategories
                            val chips = (listOf(state.category) + baseChips).distinct()
                            OverlayCategoryChips(chips, state.category, !saving, onCategoryPick)
                        }
                    }

                    result.fallbackNote?.let {
                        Text(it, Modifier.padding(horizontal = 18.dp), fontSize = 12.sp, color = t.warnInk)
                    }

                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (draft == null) {
                            PrimaryButton("关闭", Modifier.fillMaxWidth(), onClick = onDismiss)
                        } else {
                            val alreadySaved = draft.requestId in state.savedIds
                            if (!state.preview) {
                                SecondaryButton("编辑", Modifier.weight(1f), enabled = !saving) {
                                    onEditDraft(draft, null)
                                }
                            }
                            val btnText = when {
                                state.preview -> "确认预览"
                                alreadySaved -> "已记入"
                                result.status == VisionStatus.PENDING -> "确认已付再记"
                                draft.kind == Kind.Refund.key -> "记退款"
                                else -> "记一笔"
                            }
                            PrimaryButton(
                                text = btnText,
                                modifier = Modifier.weight(1.4f),
                                enabled = !alreadySaved,
                                busy = saving,
                                onClick = onSaveCurrent
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayCategoryChips(
    chips: List<String>,
    current: String,
    enabled: Boolean,
    onPick: (String) -> Unit
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chips.forEach { name ->
            val selected = name == current
            Box(
                Modifier.heightIn(min = 44.dp).selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { onPick(name) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(if (selected) c.primaryContainer else c.surfaceContainerHighest)
                        .border(0.8.dp, if (selected) c.primary.copy(alpha = 0.45f) else c.outlineVariant, CircleShape)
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
