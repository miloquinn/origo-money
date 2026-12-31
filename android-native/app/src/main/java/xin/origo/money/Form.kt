package xin.origo.money

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ui.feice.mochi.basic.MochiTextField

/** 图标在左，小标题在上、内容在下。整行都能点进输入，长内容自动换行。 */
@Composable
internal fun StackField(icon: ImageVector, label: String, value: String, change: (String) -> Unit, error: String?, enabled: Boolean, hint: String, lines: Int, single: Boolean = false, blur: () -> Unit = {}) {
    val c = MaterialTheme.colorScheme; val request = remember { FocusRequester() }; val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp, color = c.onSurface)
    Row(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, enabled) { request.requestFocus() }.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = c.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, Modifier.clearAndSetSemantics {}, fontSize = 13.sp, lineHeight = 18.sp, color = c.onSurfaceVariant)
            // single 只换行显示，不接受换行符。
            BasicTextField(value, { change(if (single) it.replace(Regex("[\\r\\n]+"), " ") else it) }, Modifier.fillMaxWidth().focusRequester(request).onFocusChanged { if (focused && !it.isFocused) blur(); focused = it.isFocused }.semantics { contentDescription = label },
                enabled = enabled, maxLines = lines, textStyle = style, cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = if (single) ImeAction.Done else ImeAction.Default), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                decorationBox = { field -> Box(Modifier.fillMaxWidth()) { if (value.isEmpty()) Text(hint, style = style, color = c.onSurfaceVariant.copy(alpha = .7f)); field() } })
            if (error != null) Text(error, color = c.error, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun SearchField(value: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier, action: ImeAction = ImeAction.Search, clearLabel: String = "清空", clear: (() -> Unit)?, submit: () -> Unit) {
    MochiTextField(value, change, modifier.fillMaxWidth(), placeholder = hint, clearButton = false,
        leading = { Icon(Icons.Search, null, Modifier.size(20.dp)) },
        trailing = if (clear == null) null else { { ActionIcon(clear) { Icon(Icons.Close, clearLabel, Modifier.size(20.dp)) } } },
        keyboardOptions = KeyboardOptions(imeAction = action), keyboardActions = KeyboardActions { submit() })
}

internal val shapes = CategoryGroup.entries.associateWith { line(it.name, it.path) }

private val strokes = CategoryGroup.entries.associateWith { addPathNodes(it.path).toPath() }
private val CategoryStroke = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** 当前账本里自选的分类图标：分类名 → 图标键。 */
internal val LocalCategoryIcons = compositionLocalOf<Map<String, String>> { emptyMap() }

/** 分类图标。没有对应图标的自定义分类显示首字，selected 时换成实色。 */
@Composable
internal fun CategoryIcon(name: String, size: Dp, selected: Boolean = false, chosen: String? = LocalCategoryIcons.current[name]) {
    val dark = LocalTones.current.dark; val group = remember(name, chosen) { CategoryGroup.of(name, chosen) }; val tone = group?.tone ?: CategoryTone.Plain
    val ink = Color(if (dark) tone.darkInk else tone.ink); val soft = Color(if (dark) tone.darkSoft else tone.soft)
    val back = if (selected) ink else soft; val front = if (selected) soft else ink; val path = strokes[group]
    if (path == null) Mark(size, back, front, null, name)
    // 分类面板一次要画几十个，直接画线条比逐个建矢量图轻得多。
    else Box(Modifier.size(size).clearAndSetSemantics {}.drawBehind {
        drawCircle(back)
        val unit = this.size.minDimension * .54f / 24f; val edge = (this.size.minDimension - 24f * unit) / 2f
        withTransform({ translate(edge, edge); scale(unit, unit, Offset.Zero) }) { drawPath(path, front, style = CategoryStroke) }
    })
}

@Composable
internal fun Mark(size: Dp, back: Color, ink: Color, icon: ImageVector?, name: String = "") {
    Box(Modifier.size(size).clip(CircleShape).background(back).clearAndSetSemantics {}, Alignment.Center) {
        if (icon != null) Icon(icon, null, Modifier.size(size * .54f), tint = ink)
        // 图标大小固定，首字不随系统字号变化。
        else Text(name.take(name.offsetByCodePoints(0, minOf(1, name.length))), fontSize = with(LocalDensity.current) { (size * .4f).toSp() }, lineHeight = with(LocalDensity.current) { (size * .5f).toSp() }, fontWeight = FontWeight.Medium, color = ink)
    }
}

/** 图标在上、名称在下的一格，编辑页和分类面板共用。 */
@Composable
internal fun CategoryCell(name: String, on: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.padding(horizontal = 2.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        icon()
        Text(name, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
    }
}
