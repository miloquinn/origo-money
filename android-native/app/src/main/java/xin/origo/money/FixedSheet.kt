package xin.origo.money

import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 弹层的位置：0 完全打开，1 完全收起。 */
@Stable
internal class FixedSheetState(private val scope: CoroutineScope) {
    var shift by mutableFloatStateOf(1f); private set
    var height by mutableFloatStateOf(0f)
    /** 已经决定收起，之后的拖动和点击都不再改变结果。 */
    var leaving = false; private set
    private var job: Job? = null

    private fun move(to: Float): Job {
        job?.cancel()
        return scope.launch {
            // 先让内容排好一帧再动，动画开头不丢帧。
            if (shift == 1f) withFrameNanos {}
            animate(shift, to, animationSpec = if (to == 0f) tween(280, easing = FastOutSlowInEasing) else tween(200, easing = FastOutLinearInEasing)) { value, _ -> shift = value }
        }.also { job = it }
    }
    fun open() { if (!leaving) move(0f) }
    /** 收起。done 只执行一次，页面中途被销毁也会执行。 */
    fun close(done: () -> Unit) { if (leaving) return; leaving = true; move(1f).invokeOnCompletion { done() } }
    fun drag(delta: Float): Float {
        if (leaving || height <= 0f) return 0f
        job?.cancel()
        val before = shift; shift = (shift + delta / height).coerceIn(0f, 1f)
        return (shift - before) * height
    }
}

@Composable
internal fun rememberFixedSheetState(): FixedSheetState { val scope = rememberCoroutineScope(); return remember { FixedSheetState(scope) } }

/**
 * 高度固定的底部弹层，与页面在同一窗口。键盘出现时弹层不动也不变形，由内容自己在末尾留出空位。
 * 动画只移动图层，不重新排版。放在铺满屏幕的容器里使用，返回键由调用方处理。
 */
@Composable
internal fun FixedSheet(state: FixedSheetState, title: String, dismiss: () -> Unit, locked: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme; val leave by rememberUpdatedState(dismiss); val still by rememberUpdatedState(locked)
    fun settle(speed: Float) { if (!still && (speed > 1200f || state.shift > .3f && speed > -1200f)) leave() else state.open() }
    val nested = remember(state) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource) =
                if (available.y < 0 && state.shift > 0f && source == NestedScrollSource.UserInput) Offset(0f, state.drag(available.y)) else Offset.Zero
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                if (available.y > 0 && !still && source == NestedScrollSource.UserInput) Offset(0f, state.drag(available.y)) else Offset.Zero
            override suspend fun onPreFling(available: Velocity) = if (state.shift > 0f && !state.leaving) { settle(available.y); available } else Velocity.Zero
        }
    }
    LaunchedEffect(state) { state.open() }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = .36f * (1f - state.shift)) }.pointerInput(state) { detectTapGestures { if (!still) leave() } })
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(.9f).onSizeChanged { state.height = it.height.toFloat() }
            .graphicsLayer { translationY = state.shift * size.height; shape = SheetShape; clip = true }.background(c.background)
            .nestedScroll(nested)
            .draggable(rememberDraggableState { if (!still) state.drag(it) }, Orientation.Vertical, onDragStopped = { settle(it) })
            .semantics { paneTitle = title }) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 8.dp).size(36.dp, 4.dp).background(c.outline, CircleShape))
            content()
        }
    }
}

private val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
