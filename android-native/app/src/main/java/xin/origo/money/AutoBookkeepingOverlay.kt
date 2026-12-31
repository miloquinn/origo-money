package xin.origo.money

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val AUTO_DISMISS_MS = 22_000L
private const val ACTION_DISMISS_MS = 45_000L
private const val NOTE_DISMISS_MS = 10_000L
private const val CARD_RECORDED_DISMISS_MS = 6_500L
private const val ISLAND_RECORDED_DISMISS_MS = 8_000L
/** 后面还有别的结果在等时，已记账的那条少停一会儿。 */
private const val QUEUED_DISMISS_MS = 3_000L
/** 结果显示过这么久就算看到了，解锁后不再重复显示。 */
private const val SEEN_MS = 2_500L
private const val SAVED_TOAST_MS = 1_200L
private const val DISMISS_COOLDOWN_MS = 120_000L
private const val SAVED_COOLDOWN_MS = 300_000L
private const val EXIT_MS = 220L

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
    /** [auto] 为 true 时由后台队列保存，界面只显示进度。 */
    data class Saving(val result: VisionCaptureResult, val auto: Boolean = false) : OverlayMode
    data class AutoRecorded(val draft: ChatDraft, val savedEntryId: Long?) : OverlayMode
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

/** 只表示后台正在处理，随时可以被别的内容替换。 */
internal val OverlayMode.isProgress get() = this is OverlayMode.Scanning || (this is OverlayMode.Saving && auto)
/** 要等用户处理完才能换成别的内容。 */
internal val OverlayMode.needsUser get() = !isProgress && this !is OverlayMode.AutoRecorded && this !is OverlayMode.Saved

/** 显示的一项内容。[retry] 用于重新识别，[key] 用来和别的来源对上是不是同一笔。 */
internal class VisionOverlayState(
    initialMode: OverlayMode,
    val preview: Boolean = false,
    val manual: Boolean = false,
    val source: String = "",
    val fingerprint: String? = null,
    val sessionEpoch: Long = AutoBookkeeping.sessionEpoch,
    val key: PayKey? = null,
    val onCancel: (() -> Unit)? = null,
    val retry: (() -> Unit)? = null
) {
    var mode by mutableStateOf(initialMode)
    var selectedDraftIndex by mutableIntStateOf(0)
    var category by mutableStateOf(
        when (initialMode) {
            is OverlayMode.Ready -> initialMode.result.drafts.firstOrNull()?.category
            is OverlayMode.DuplicateFound -> initialMode.draft.category
            is OverlayMode.Failed -> initialMode.retryDraft?.category
            else -> null
        }?.ifBlank { null } ?: "其他"
    )
    var savedIds by mutableStateOf<Set<String>>(emptySet())
    var closed = false
    var shownAt = 0L
}

/** 暂时不能显示的原因，全部解除后再接着显示。 */
internal enum class OverlayHold { Lock, Shot, Paying }

/**
 * 只负责显示，识别和自动入账由服务里的队列完成，窗口收起不影响它们。
 * 不需要用户操作的状态优先放到系统实时动态（流体云），需要选择或确认、或系统不支持时
 * 用底部悬浮卡片（TYPE_ACCESSIBILITY_OVERLAY，无需额外悬浮窗权限）。
 */
internal class AutoBookkeepingOverlay(
    private val service: AccessibilityService,
    private val onFinished: (fingerprint: String?, cooldownMs: Long) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var owner: OverlayOwner? = null
    private var view: ComposeView? = null
    private var state by mutableStateOf<VisionOverlayState?>(null)
    private var visible by mutableStateOf(false)
    private var dismissing = false
    private var onIsland = false
    private val holds = mutableSetOf<OverlayHold>()
    private val waiting = ArrayDeque<VisionOverlayState>()
    /** 每次开始新的岛内会话递增，旧通知上晚到的点击据此作废。 */
    private var islandToken = 0L
    private var promotionCheck: Runnable? = null

    private val dismissTask = Runnable {
        val current = state ?: return@Runnable
        dismiss(if (current.savedIds.isNotEmpty() || current.mode is OverlayMode.AutoRecorded) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS)
    }
    private val removeTask = Runnable { drop(); pump() }

    /** 正在显示且没在收起的内容。 */
    private val live get() = state?.takeIf { !dismissing }

    val isShowing: Boolean get() = live != null

    /** 更新后台处理进度。正在显示结果或卡片，或暂时不能显示时不打扰，结果照样会送到。 */
    fun progress(mode: OverlayMode, onCancel: (() -> Unit)? = null) {
        if (holds.isNotEmpty() || waiting.isNotEmpty() || live?.mode?.isProgress == false) return
        show(VisionOverlayState(mode, onCancel = onCancel))
    }

    fun updateScanningModel(modelName: String) {
        val current = live ?: return
        if (current.mode is OverlayMode.Scanning) current.mode = OverlayMode.Scanning(modelName)
    }

    fun endProgress() {
        if (live?.mode?.isProgress == true) dismiss()
    }

    /** 送来一个结果。能显示就显示，否则排队，不会丢。 */
    fun deliver(next: VisionOverlayState) {
        waiting.addLast(next)
        val current = live
        if (current?.mode is OverlayMode.AutoRecorded) scheduleDismiss(QUEUED_DISMISS_MS) else pump()
    }

    private fun pump() {
        if (holds.isNotEmpty() || waiting.isEmpty()) return
        val current = live
        if (current != null && !current.mode.isProgress) return
        show(waiting.removeFirst())
    }

    /** 收起正在显示的内容，没处理完的留着，[resume] 后接着显示。返回岛上是否正显示着。 */
    fun suspend(hold: OverlayHold): Boolean {
        val first = holds.isEmpty()
        holds += hold
        if (!first) return false
        val hadIsland = onIsland
        val current = live
        drop()
        if (current == null || current.preview) return hadIsland
        val mode = current.mode
        val seen = SystemClock.elapsedRealtime() - current.shownAt >= SEEN_MS
        val keep = when {
            mode is OverlayMode.AutoRecorded -> !seen
            // 不能重试的提示看过一次就够了。
            mode is OverlayMode.Failed && current.retry == null && mode.retryDraft == null -> !seen
            mode.needsUser -> true
            else -> false
        }
        if (keep) waiting.addFirst(current)
        return hadIsland
    }

    fun resume(hold: OverlayHold) {
        if (holds.remove(hold)) pump()
    }

    /** 找到还没处理的同一笔。[take] 为 true 时撤掉它，由新来的结果接手。 */
    fun findPending(key: PayKey, take: Boolean): PayKey? {
        fun match(s: VisionOverlayState) = !s.preview && s.key?.near(key) == true && s.key.source != key.source &&
            (s.mode is OverlayMode.Ready || s.mode is OverlayMode.Failed)
        val shown = live?.takeIf(::match)
        val hit = shown ?: waiting.firstOrNull(::match) ?: return null
        if (take) {
            hit.closed = true
            if (hit === shown) drop() else waiting.remove(hit)
        }
        return hit.key
    }

    private fun show(next: VisionOverlayState) {
        stopTimers()
        if (dismissing) drop()
        val fresh = state !== next
        state = next
        next.shownAt = SystemClock.elapsedRealtime()
        render(next, fresh)
        schedule(next)
    }

    /** 能上岛就上岛，否则开卡片。已经开着卡片时在原处换内容。 */
    private fun render(next: VisionOverlayState, fresh: Boolean) {
        val content = if (next.preview) null else islandContent(next.mode)
        if (view == null && content != null && LiveIsland.available(service)) {
            val opening = !onIsland
            onIsland = true
            if (fresh) islandToken++
            val mode = next.mode
            AutoBookkeeping.handoffIslandDraft(
                if (mode is OverlayMode.AutoRecorded) AutoBookkeeping.draftToAutoDraft(mode.draft, existingEntryId = mode.savedEntryId) else null
            )
            if (LiveIsland.show(service, content, islandToken)) {
                if (opening) promotionCheck = LiveIsland.checkPromotion(service) {
                    val current = live
                    if (onIsland && current != null) {
                        AutoBookkeeping.recordDiagnostic("实时动态", "系统未放行，改用卡片")
                        leaveIsland()
                        openWindow()
                        schedule(current)
                    }
                }
                return
            }
        }
        leaveIsland()
        if (view == null) openWindow()
    }

    private fun schedule(current: VisionOverlayState) {
        when (val mode = current.mode) {
            is OverlayMode.Scanning, is OverlayMode.Saving -> stopTimers()
            is OverlayMode.Ready -> scheduleDismiss(if (current.manual || current.savedIds.isNotEmpty()) ACTION_DISMISS_MS else AUTO_DISMISS_MS)
            is OverlayMode.AutoRecorded -> scheduleDismiss(
                if (waiting.isNotEmpty()) QUEUED_DISMISS_MS else if (onIsland) ISLAND_RECORDED_DISMISS_MS else CARD_RECORDED_DISMISS_MS
            )
            is OverlayMode.DuplicateFound -> scheduleDismiss(ACTION_DISMISS_MS)
            is OverlayMode.Failed -> scheduleDismiss(if (current.retry != null || mode.retryDraft != null) ACTION_DISMISS_MS else NOTE_DISMISS_MS)
            is OverlayMode.Saved -> scheduleDismiss(SAVED_TOAST_MS)
        }
    }

    private fun scheduleDismiss(delayMs: Long) {
        main.removeCallbacks(dismissTask)
        main.postDelayed(dismissTask, delayMs)
    }

    private fun stopTimers() {
        main.removeCallbacks(dismissTask)
        main.removeCallbacks(removeTask)
    }

    /** 状态变化。此刻没在显示时只更新内容，等轮到它再显示。 */
    private fun changeMode(current: VisionOverlayState, mode: OverlayMode) {
        if (current.closed) return
        current.mode = mode
        if (live !== current) return
        render(current, fresh = false)
        schedule(current)
    }

    private fun leaveIsland() {
        promotionCheck?.let(LiveIsland::stopCheck)
        promotionCheck = null
        if (!onIsland) return
        onIsland = false
        AutoBookkeeping.handoffIslandDraft(null)
        LiveIsland.cancel(service)
    }

    fun onIslandAction(action: String, token: Long) {
        val current = live ?: return
        if (!onIsland || token != islandToken) return
        when (action) {
            LiveIsland.ACTION_CANCEL -> if (current.mode is OverlayMode.Scanning) {
                current.onCancel?.invoke()
                endProgress()
            }
            LiveIsland.ACTION_DONE -> if (current.mode is OverlayMode.AutoRecorded) dismiss(SAVED_COOLDOWN_MS)
        }
    }

    /** 已从岛上打开编辑页，收起结果。 */
    fun onIslandOpened() {
        if (onIsland && live?.mode is OverlayMode.AutoRecorded) dismiss(SAVED_COOLDOWN_MS)
    }

    private fun openWindow() {
        val ownerInstance = OverlayOwner().also { it.start() }
        owner = ownerInstance
        val localized = service.createConfigurationContext(
            Configuration(service.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        )
        val appearance = AutoBookkeeping.appearance(service)
        val icons = AutoBookkeeping.categoryIconsProvider?.invoke().orEmpty()
        visible = false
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
                            visible = visible,
                            enter = slideInVertically { it / 2 } + fadeIn(),
                            exit = slideOutVertically { it / 2 } + fadeOut()
                        ) {
                            state?.let { shown -> VisionOverlayCard(shown, actions(shown)) }
                        }
                    }
                }
            }
        }
        view = compose
        if (runCatching { windowManager.addView(compose, layoutParams()) }.isFailure) {
            drop()
            return
        }
        main.post { if (view === compose && !dismissing) visible = true }
    }

    private fun actions(current: VisionOverlayState) = object : VisionCardActions {
        /** 收起动画里的误触和已经换掉的内容都不再响应。 */
        private fun act(block: () -> Unit) { if (live === current) block() }

        override fun pickCategory(name: String) = act {
            current.category = name
            schedule(current)
        }

        override fun selectDraft(index: Int) = act {
            val result = (current.mode as? OverlayMode.Ready)?.result ?: return@act
            val draft = result.drafts.getOrNull(index) ?: return@act
            current.selectedDraftIndex = index
            current.category = draft.category.ifBlank { "其他" }
            schedule(current)
        }

        override fun save() = act {
            val result = (current.mode as? OverlayMode.Ready)?.result ?: return@act
            result.drafts.getOrNull(current.selectedDraftIndex)?.let { submit(current, result, it) }
        }

        override fun edit(draft: ChatDraft, entryId: Long?) = act { openEditor(current, draft, entryId) }

        override fun keepBoth() = act {
            val dup = current.mode as? OverlayMode.DuplicateFound ?: return@act
            submit(current, dup.result, dup.draft, dup.confirmation)
        }

        override fun skipDuplicate() = act {
            val dup = current.mode as? OverlayMode.DuplicateFound ?: return@act
            // 一次识别出多笔时回到列表继续核对其余的。
            if (dup.result.drafts.size > 1) changeMode(current, OverlayMode.Ready(dup.result)) else dismiss(DISMISS_COOLDOWN_MS)
        }

        override fun retry() = act {
            val failed = current.mode as? OverlayMode.Failed ?: return@act
            val again = current.retry
            if (failed.retryResult != null && failed.retryDraft != null) submit(current, failed.retryResult, failed.retryDraft)
            else if (again != null) {
                dismiss()
                again()
            }
        }

        override fun enterByHand() = act {
            val draft = (current.mode as? OverlayMode.Failed)?.retryDraft
            openEditor(current, draft ?: ChatDraft(Kind.Expense.key, "", Day.text(Day.now()).take(16).replace('T', ' '), "", "", ""), null)
        }

        override fun openApp() = act {
            dismiss(DISMISS_COOLDOWN_MS)
            service.startActivity(appIntent())
        }

        override fun close() = act {
            if (current.mode is OverlayMode.Scanning) {
                current.onCancel?.invoke()
                endProgress()
            } else dismiss(if (current.savedIds.isNotEmpty() || current.mode is OverlayMode.AutoRecorded) SAVED_COOLDOWN_MS else DISMISS_COOLDOWN_MS)
        }
    }

    /** 用户在卡片上确认的保存。锁屏后继续，解锁时显示结果。 */
    private fun submit(current: VisionOverlayState, result: VisionCaptureResult, draft: ChatDraft, confirmation: String? = null) {
        if (current.preview) {
            changeMode(current, OverlayMode.Saved("预览已确认，未写入账本"))
            return
        }
        if (current.sessionEpoch != AutoBookkeeping.sessionEpoch) {
            dismiss()
            return
        }
        val category = current.category
        changeMode(current, OverlayMode.Saving(result))
        scope.launch {
            val outcome = try {
                saveDraft(service, draft, category, current.sessionEpoch, confirmation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SaveOutcome.Failed(e.message ?: "保存失败，请重试")
            }
            if (current.sessionEpoch != AutoBookkeeping.sessionEpoch) return@launch
            changeMode(current, when (outcome) {
                is SaveOutcome.Duplicate -> OverlayMode.DuplicateFound(result, draft, outcome.fields, outcome.existing, outcome.confirmation)
                is SaveOutcome.Failed -> OverlayMode.Failed(outcome.message, outcome.expired, result, draft)
                is SaveOutcome.Saved -> {
                    AutoBookkeeping.onEntrySaved?.invoke()
                    current.savedIds += draft.requestId
                    onFinished(current.fingerprint, SAVED_COOLDOWN_MS)
                    if (current.savedIds.size < result.drafts.size) OverlayMode.Ready(result) else OverlayMode.Saved("已记入个人账本")
                }
            })
        }
    }

    private fun appIntent() = Intent(service, RootActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun openEditor(current: VisionOverlayState, draft: ChatDraft, existingEntryId: Long?) {
        if (current.sessionEpoch != AutoBookkeeping.sessionEpoch && !current.preview) {
            dismiss()
            return
        }
        AutoBookkeeping.handoffDraft(
            AutoBookkeeping.draftToAutoDraft(
                draft = draft,
                overrideCategory = if (existingEntryId == null) current.category else null,
                existingEntryId = existingEntryId
            )
        )
        dismiss(if (current.preview) 0L else DISMISS_COOLDOWN_MS)
        service.startActivity(appIntent().putExtra(AutoBookkeeping.EXTRA_AUTO_DRAFT, true))
    }

    private fun dismiss(cooldownMs: Long = 0L) {
        val current = live ?: return
        stopTimers()
        dismissing = true
        current.closed = true
        if (cooldownMs > 0L && !current.preview) onFinished(current.fingerprint, cooldownMs) else onFinished(null, 0L)
        visible = false
        leaveIsland()
        main.postDelayed(removeTask, EXIT_MS)
    }

    /** 立刻撤掉窗口和通知，不动排队的内容和正在进行的保存。 */
    private fun drop() {
        stopTimers()
        leaveIsland()
        view?.let {
            it.disposeComposition()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        view = null
        owner?.destroy()
        owner = null
        visible = false
        dismissing = false
        state = null
    }

    /** 关闭自动记账或切换账号：全部清掉，还没提交的不再保存。 */
    fun clear() {
        scope.coroutineContext[Job]?.children?.forEach { it.cancel() }
        waiting.forEach { it.closed = true }
        waiting.clear()
        state?.closed = true
        drop()
    }

    fun destroy() {
        clear()
        scope.cancel()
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
