package xin.origo.money

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiTextField

/** 带描边的输入框不填底色，否则浮动标题的缺口会露出一块页面底色。 */

/** 表单卡片里的一行：标题在左，内容在右，报错写在下方。 */
@Composable
internal fun FormRow(label: String, modifier: Modifier = Modifier, error: String? = null, content: @Composable RowScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(label, Modifier.padding(end = 16.dp), fontSize = 16.sp, lineHeight = 24.sp, color = c.onSurfaceVariant, maxLines = 1, softWrap = false)
            content()
        }
        if (error != null) Text(error, Modifier.fillMaxWidth().padding(top = 4.dp), color = c.error, fontSize = 13.sp, textAlign = TextAlign.End)
    }
}

/** 行内直接输入。单行靠右，换行后改为靠左。 */
@Composable
internal fun FormField(label: String, value: String, change: (String) -> Unit, error: String?, enabled: Boolean, hint: String = "", lines: Int = 1, next: (() -> Unit)? = null, blur: () -> Unit = {}) {
    val c = MaterialTheme.colorScheme; val request = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }; var wrapped by remember { mutableStateOf(false) }
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp, color = c.onSurface, textAlign = if (wrapped) TextAlign.Start else TextAlign.End)
    // 整行都能点进输入，标题不是死区。
    FormRow(label, Modifier.clickable(remember { MutableInteractionSource() }, null, enabled) { request.requestFocus() }, error) {
        BasicTextField(value, change, Modifier.weight(1f).focusRequester(request).onFocusChanged { if (focused && !it.isFocused) blur(); focused = it.isFocused }.semantics { contentDescription = label },
            enabled = enabled, singleLine = lines == 1, maxLines = lines, textStyle = style, cursorBrush = SolidColor(c.primary), onTextLayout = { wrapped = it.lineCount > 1 },
            keyboardOptions = KeyboardOptions(imeAction = if (next != null) ImeAction.Next else ImeAction.Default), keyboardActions = KeyboardActions(onNext = { next?.invoke() }),
            decorationBox = { field -> Box(Modifier.fillMaxWidth(), Alignment.TopEnd) { if (value.isEmpty()) Text(hint, style = style, color = c.onSurfaceVariant.copy(alpha = .7f)); field() } })
    }
}

/** 点开后再选的一行。 */
@Composable
internal fun FormPick(label: String, value: String, hint: String, error: String?, enabled: Boolean, icon: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    FormRow(label, Modifier.clickable(enabled, role = Role.Button, onClick = onClick), error) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            icon?.invoke()
            Text(value.ifEmpty { hint }, Modifier.weight(1f, false), fontSize = 16.sp, lineHeight = 24.sp, color = if (value.isEmpty()) c.onSurfaceVariant.copy(alpha = .7f) else c.onSurface, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Right, null, Modifier.padding(start = 6.dp, top = 3.dp).size(18.dp), tint = c.onSurfaceVariant)
    }
}

@Composable
internal fun SearchField(value: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier, action: ImeAction = ImeAction.Search, clearLabel: String = "清空", clear: (() -> Unit)?, submit: () -> Unit) {
    MochiTextField(value, change, modifier.fillMaxWidth(), placeholder = hint, clearButton = false,
        leading = { Icon(Icons.Search, null, Modifier.size(20.dp)) },
        trailing = if (clear == null) null else { { ActionIcon(clear) { Icon(Icons.Close, clearLabel, Modifier.size(20.dp)) } } },
        keyboardOptions = KeyboardOptions(imeAction = action), keyboardActions = KeyboardActions { submit() })
}

private val shapes = CategoryGroup.entries.associateWith { line(it.name, it.path) }

/** 当前账本里自选的分类图标：分类名 → 图标键。 */
internal val LocalCategoryIcons = compositionLocalOf<Map<String, String>> { emptyMap() }

/** 分类图标。没有对应图标的自定义分类显示首字，selected 时换成实色。 */
@Composable
internal fun CategoryIcon(name: String, size: Dp, selected: Boolean = false, chosen: String? = LocalCategoryIcons.current[name]) {
    val dark = LocalTones.current.dark; val group = remember(name, chosen) { CategoryGroup.of(name, chosen) }; val tone = group?.tone ?: CategoryTone.Plain
    val ink = Color(if (dark) tone.darkInk else tone.ink); val soft = Color(if (dark) tone.darkSoft else tone.soft)
    Mark(size, if (selected) ink else soft, if (selected) soft else ink, shapes[group], name)
}

@Composable
private fun Mark(size: Dp, back: Color, ink: Color, icon: ImageVector?, name: String = "") {
    Box(Modifier.size(size).clip(CircleShape).background(back).clearAndSetSemantics {}, Alignment.Center) {
        if (icon != null) Icon(icon, null, Modifier.size(size * .54f), tint = ink)
        // 图标大小固定，首字不随系统字号变化。
        else Text(name.take(name.offsetByCodePoints(0, minOf(1, name.length))), fontSize = with(LocalDensity.current) { (size * .4f).toSp() }, lineHeight = with(LocalDensity.current) { (size * .5f).toSp() }, fontWeight = FontWeight.Medium, color = ink)
    }
}

/** 正在新建或换图标的分类。name 为空表示新建，icon 为空表示按名称自动配。 */
private class Shaping(val name: String?, text: String, icon: String?) {
    var text by mutableStateOf(text)
    var icon by mutableStateOf(icon)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

/** 选择分类，点一下就生效并收起。最后一格新建，长按换图标。常用的在前，手机一行五到六个。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CategorySheet(e: Editor, close: () -> Unit, pick: (String) -> Unit) {
    val c = MaterialTheme.colorScheme; val scope = rememberCoroutineScope(); val names = e.categories; val icons = LocalCategoryIcons.current
    var query by rememberSaveable { mutableStateOf("") }
    var shaping by remember { mutableStateOf<Shaping?>(null) }
    // 保存途中不能收起，免得结果和报错都看不到。
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || shaping?.busy != true })
    val choice = remember(names, query) { CategoryChoice(names, query) }
    fun choose(name: String) { pick(name); scope.launch { state.hide() }.invokeOnCompletion { close() } }
    fun shape(name: String?) { shaping = Shaping(name, name ?: query.trim(), icons[name]?.takeIf { key -> CategoryGroup.entries.any { it.key == key } }) }
    fun save(s: Shaping, reset: Boolean = false) {
        val name = s.name ?: s.text.trim()
        s.error = when {
            name.isEmpty() -> "请填写分类名称"
            name.codePointCount(0, name.length) > 32 -> "分类最多 32 个字"
            s.name == null && names.any { it.equals(name, ignoreCase = true) } -> "已有同名分类"
            else -> null
        }
        if (s.busy || s.error != null) return
        s.busy = true
        scope.launch {
            // auto 表示保留这个分类，图标仍按名称自动配。
            val failure = e.saveCategory(name, if (reset) "" else s.icon ?: "auto")
            s.busy = false
            if (shaping !== s) return@launch
            // 旧版服务端不能存图标，分类名仍可照常使用。
            val old = failure?.status == 404 || failure?.status == 405
            when {
                failure != null && !(old && s.name == null) -> s.error = if (old) "当前服务器版本较旧，还不能换图标" else failure.message
                s.name == null -> { if (old) e.notify("当前服务器版本较旧，图标没有保存"); choose(name) }
                else -> shaping = null
            }
        }
    }
    ModalBottomSheet({ close() }, sheetState = state, containerColor = c.surfaceContainerLow, properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false)) {
        // 组件只在打开时读一次返回设置，所以返回全部在这里处理：先退回列表，再收起。
        BackHandler { if (shaping == null) scope.launch { state.hide() }.invokeOnCompletion { close() } else if (shaping?.busy != true) shaping = null }
        val cells = GridCells.Adaptive(64.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.6f))
        val inset = PaddingValues(start = 10.dp, end = 10.dp, bottom = 12.dp)
        Column(Modifier.fillMaxWidth().imePadding().semantics { paneTitle = "选择分类" }) {
            val s = shaping
            if (s == null) {
                SearchField(query, { query = it }, "搜索分类", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), ImeAction.Done, clear = if (query.isEmpty()) null else { { query = "" } }) { val hit = choice.exact; if (hit != null) choose(hit) else if (query.isNotBlank()) shape(null) }
                // 字号放大时自动减少列数。
                LazyVerticalGrid(cells, Modifier.weight(1f, false).fillMaxWidth().heightIn(min = 180.dp), contentPadding = inset) {
                    items(choice.matches, key = { "c:$it" }) { name -> val on = name == e.category.trim(); CategoryCell(name, on, { choose(name) }, { shape(name) }) { CategoryIcon(name, 44.dp, on) } }
                    item(key = "new") { CategoryCell("新建", false, { shape(null) }) { Mark(44.dp, LocalTones.current.track, LocalTones.current.clayText, Icons.Plus) } }
                    item(key = "hint", span = { GridItemSpan(maxLineSpan) }) { Text("长按分类可换图标", Modifier.padding(start = 10.dp, top = 6.dp), fontSize = 12.sp, color = c.onSurfaceVariant) }
                }
            } else {
                val group = CategoryGroup.of(s.text, s.icon); val field = remember { FocusRequester() }
                Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon({ shaping = null }, enabled = !s.busy) { Icon(Icons.Left, "返回") }
                    Text(if (s.name == null) "新建分类" else "换图标", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    PrimaryButton("完成", busy = s.busy, compact = true) { save(s) }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (s.text.isBlank() && s.icon == null) Mark(44.dp, LocalTones.current.track, LocalTones.current.clayText, Icons.Plus) else CategoryIcon(s.text.trim(), 44.dp, chosen = s.icon)
                    if (s.name != null) Text(s.name, Modifier.weight(1f), fontSize = 16.sp)
                    else MochiTextField(s.text, { s.text = it; s.error = null }, Modifier.weight(1f).focusRequester(field), enabled = !s.busy, singleLine = true, placeholder = "分类名称",
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { save(s) })
                }
                if (s.name == null) LaunchedEffect(s) { if (s.text.isEmpty()) field.requestFocus() }
                s.error?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = c.error, fontSize = 13.sp) }
                LazyVerticalGrid(GridCells.Adaptive(56.dp), Modifier.weight(1f, false).fillMaxWidth().padding(top = 8.dp), contentPadding = inset) {
                    items(CategoryGroup.entries, key = { it.key }) { g ->
                        val on = g == group
                        // 选中的再点一次就回到自动配。
                        Box(Modifier.clip(RoundedCornerShape(16.dp)).selectable(on, enabled = !s.busy, role = Role.RadioButton) { s.icon = if (s.icon == g.key) null else g.key }.semantics { contentDescription = g.words.first() }.padding(vertical = 6.dp), Alignment.Center) { CategoryIcon("", 44.dp, on, g.key) }
                    }
                    if (s.name != null && s.name in icons) item(key = "reset", span = { GridItemSpan(maxLineSpan) }) {
                        ActionText({ save(s, reset = true) }, enabled = !s.busy) { Text(if (s.name in e.unused) "删除这个分类" else "恢复默认图标", color = if (s.name in e.unused) c.error else c.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryCell(name: String, on: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, icon: @Composable () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(role = Role.Button, onLongClickLabel = if (onLongClick != null) "换图标" else null, onLongClick = onLongClick, onClick = onClick).semantics { selected = on }.padding(horizontal = 2.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        icon()
        Text(name, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
    }
}
