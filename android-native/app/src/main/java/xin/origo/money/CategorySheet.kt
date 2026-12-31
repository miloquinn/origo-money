package xin.origo.money

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiTextField

/** 正在新建或换图标的分类。name 为空表示新建，icon 为空表示按名称自动配。 */
private class Shaping(val name: String?, text: String, val initial: String?) {
    var text by mutableStateOf(text)
    var icon by mutableStateOf(initial)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

/**
 * 选分类，点一下就选好并收起。搜索、管理、新建都在同一块面板里切换。
 * 键盘只盖住列表末尾，面板不动。
 */
@Composable
internal fun CategorySheet(e: Editor, close: () -> Unit) {
    val c = MaterialTheme.colorScheme; val scope = rememberCoroutineScope(); val icons = LocalCategoryIcons.current
    /** 搜索词，没在搜索时为空。 */
    var query by remember { mutableStateOf<String?>(null) }
    var managing by remember { mutableStateOf(false) }
    var shaping by remember { mutableStateOf<Shaping?>(null) }
    var picked by remember { mutableStateOf<String?>(null) }
    val state = rememberFixedSheetState(); val focus = LocalFocusManager.current
    val list = rememberLazyGridState(); val manageList = rememberLazyListState()
    fun hide() { focus.clearFocus(); state.close(close) }
    /** 面板里先标出选中的，收完再改编辑页，两边的动画不重叠。 */
    fun choose(name: String) {
        if (state.leaving) return
        picked = name; focus.clearFocus()
        state.close { e.category = name; close() }
    }
    fun shape(name: String?, text: String = "") { shaping = Shaping(name, name ?: text.trim(), icons[name]?.takeIf { key -> CategoryGroup.entries.any { it.key == key } }) }
    fun save(s: Shaping, reset: Boolean = false) {
        val name = s.name ?: s.text.trim()
        s.error = when {
            name.isEmpty() -> "请填写分类名称"
            name.codePointCount(0, name.length) > 32 -> "分类最多 32 个字"
            s.name == null && e.categories.any { it.equals(name, ignoreCase = true) } -> "已有同名分类"
            else -> null
        }
        if (s.busy || s.error != null) return
        // 别的类型里已经有这个分类，直接拿来用，不动它的图标。
        if (s.name == null) e.allCategories.firstOrNull { it.first.equals(name, ignoreCase = true) }?.let { return choose(it.first) }
        if (s.name != null && !reset && s.icon == s.initial) { shaping = null; return }
        val remove = reset && name in e.unused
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
                else -> { if (remove) e.forget(name); shaping = null }
            }
        }
    }
    // 逐层退回，最后收起。
    BackHandler { when { shaping != null -> if (shaping?.busy != true) shaping = null; managing -> managing = false; query != null -> query = null; else -> hide() } }
    // 保存途中不能收起，免得结果和报错都看不到。
    FixedSheet(state, "选分类", ::hide, locked = shaping?.busy == true) {
        val s = shaping
        when {
            s != null -> Shape(e, s, { shaping = null }) { reset -> save(s, reset) }
            managing -> {
                Header("管理分类", { managing = false })
                Manage(e.allCategories, manageList, { shape(null) }) { shape(it) }
            }
            else -> Browse(e, picked ?: e.category.trim(), query, { query = it }, list, { managing = true }, ::choose) { shape(null, it) }
        }
    }
}

@Composable
private fun Header(title: String, back: (() -> Unit)?, enabled: Boolean = true, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (back == null) 20.dp else 6.dp, end = 16.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (back != null) ActionIcon(back, enabled = enabled) { Icon(Icons.Left, "返回") }
        Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        actions()
    }
}

/** 列表末尾给键盘和导航条留的空位，只影响滚动范围。 */
@Composable
private fun Foot() = Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.ime.union(WindowInsets.navigationBars)))

private fun LazyGridScope.line(key: String, content: @Composable () -> Unit) = item(key, { GridItemSpan(maxLineSpan) }, key.substringBefore(':')) { content() }

@Composable
private fun ColumnScope.Browse(e: Editor, current: String, query: String?, search: (String?) -> Unit, state: LazyGridState, manage: () -> Unit, choose: (String) -> Unit, create: (String) -> Unit) {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current; val names = e.categories; val icons = LocalCategoryIcons.current
    val sections = remember(names, icons) { categorySections(names, icons) }
    val choice = remember(names, query) { CategoryChoice(names, query.orEmpty()) }
    if (query == null) Header("选分类", null) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(t.track).clickable(onClickLabel = "搜索分类", role = Role.Button) { search("") }, Alignment.Center) { Icon(Icons.Search, "搜索分类", Modifier.size(22.dp), tint = c.onSurface) }
        Box(Modifier.clip(CircleShape).background(t.track).clickable(role = Role.Button, onClick = manage).heightIn(min = 48.dp).padding(horizontal = 18.dp), Alignment.Center) { Text("管理", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.onSurface) }
    } else {
        val field = remember { FocusRequester() }
        SearchField(query, { search(it) }, "搜索分类", Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 16.dp, bottom = 4.dp).focusRequester(field), ImeAction.Done, "关闭搜索", { search(null) }) {
            val hit = choice.exact; if (hit != null) choose(hit) else choice.fresh?.let(create)
        }
        LaunchedEffect(Unit) { field.requestFocus() }
    }
    // 字号放大时自动减少列数。
    // 搜索结果另用一个滚动位置，退出搜索后回到原处。
    val searching = !query.isNullOrBlank(); val hits = rememberLazyGridState()
    key(searching) { LazyVerticalGrid(GridCells.Adaptive(64.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)), Modifier.weight(1f).fillMaxWidth(), if (searching) hits else state, PaddingValues(horizontal = 10.dp)) {
        fun cells(list: List<String>) = items(list, { "c:$it" }, contentType = { "c" }) { name -> val on = name == current; CategoryCell(name, on, { choose(name) }) { CategoryIcon(name, 48.dp, on) } }
        if (!searching) for ((section, list) in sections) {
            // 只有一组时标题没有意义。
            if (sections.size > 1) line("h:${section.name}") { Text(section.title, Modifier.padding(start = 10.dp, top = 12.dp, bottom = 2.dp).semantics { heading() }, fontSize = 13.sp, color = c.onSurfaceVariant) }
            cells(list)
        } else {
            cells(choice.matches)
            if (choice.exact == null) line("new") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                    if (choice.tooLong) Text("分类最多 32 个字", fontSize = 14.sp, color = c.onSurfaceVariant)
                    else SecondaryButton("新建“${query.orEmpty().trim()}”") { create(query.orEmpty()) }
                }
            }
        }
        line("foot") { Foot() }
    } }
}

@Composable
private fun ColumnScope.Manage(rows: List<Pair<String, Int>>, state: LazyListState, create: () -> Unit, open: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state, PaddingValues(horizontal = 16.dp)) {
        item("new") {
            Row(Modifier.padding(bottom = 14.dp).fillMaxWidth().clip(CircleShape).background(c.primaryContainer).clickable(role = Role.Button, onClick = create).heightIn(min = 52.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                Icon(Icons.Plus, null, Modifier.size(22.dp), tint = LocalTones.current.clayText); Text("新建分类", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = LocalTones.current.clayText)
            }
        }
        itemsIndexed(rows, { _, row -> "c:${row.first}" }, { _, _ -> "c" }) { i, (name, count) ->
            val top = if (i == 0) 26.dp else 0.dp; val bottom = if (i == rows.lastIndex) 26.dp else 0.dp
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(c.surfaceContainerLow).clickable(onClickLabel = "换图标", role = Role.Button) { open(name) }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    CategoryIcon(name, 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(name, fontSize = 16.sp, color = c.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(if (count > 0) "用过 $count 次" else "还没用过", fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                    Icon(Icons.Right, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
                }
                if (i < rows.lastIndex) SettingRule()
            }
        }
        item("hint") { Text("点一行可换图标。自己新建、还没用过的可以删除。", Modifier.padding(horizontal = 6.dp, vertical = 14.dp), fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant) }
        item("foot") { Foot() }
    }
}

@Composable
private fun ColumnScope.Shape(e: Editor, s: Shaping, back: () -> Unit, save: (reset: Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme; val t = LocalTones.current; val icons = LocalCategoryIcons.current; val group = CategoryGroup.of(s.text, s.icon); val field = remember { FocusRequester() }
    Header(if (s.name == null) "新建分类" else "换图标", back, !s.busy) { PrimaryButton("完成", busy = s.busy, compact = true) { save(false) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (s.text.isBlank() && s.icon == null) Mark(48.dp, t.track, t.clayText, Icons.Plus) else CategoryIcon(s.text.trim(), 48.dp, chosen = s.icon)
        if (s.name != null) Text(s.name, Modifier.weight(1f), fontSize = 17.sp, color = c.onSurface)
        else MochiTextField(s.text, { s.text = it; s.error = null }, Modifier.weight(1f).focusRequester(field), enabled = !s.busy, singleLine = true, placeholder = "分类名称",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { save(false) })
    }
    if (s.name == null) LaunchedEffect(s) { if (s.text.isEmpty()) field.requestFocus() }
    s.error?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = c.error, fontSize = 13.sp) }
    LazyVerticalGrid(GridCells.Adaptive(60.dp), Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
        items(CategoryGroup.entries, { it.key }, contentType = { "c" }) { g ->
            val on = g == group
            // 选中的再点一次就回到自动配。
            Box(Modifier.clip(RoundedCornerShape(16.dp)).selectable(on, enabled = !s.busy, role = Role.RadioButton) { s.icon = if (s.icon == g.key) null else g.key }.semantics { contentDescription = g.words.first() }.padding(vertical = 6.dp), Alignment.Center) { CategoryIcon("", 48.dp, on, g.key) }
        }
        if (s.name != null && s.name in icons) line("reset") {
            val remove = s.name in e.unused
            ActionText({ save(true) }, enabled = !s.busy) { Text(if (remove) "删除这个分类" else "恢复默认图标", color = if (remove) c.error else c.onSurfaceVariant) }
        }
        line("foot") { Foot() }
    }
}
