package xin.origo.money

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.toPersistentList
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.shape.MochiRoundedRectangle

@Composable
fun ReceivableStrip(model: MoneyModel) {
    val items = model.entries.filter { it.fields.receivable }
    if (items.isEmpty()) return
    val c = MaterialTheme.colorScheme
    var show by remember { mutableStateOf(false) }
    val label = items.singleOrNull()?.fields?.merchant ?: "共 ${items.size} 笔"
    val total = Money.full(items.sumOf { it.fields.cents })
    val summary: @Composable RowScope.() -> Unit = {
        Text("待收款", fontSize = 14.sp, color = LocalTones.current.warnInk)
        Text(label, Modifier.weight(1f).padding(horizontal = 9.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = c.onSurfaceVariant)
        Text(total, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
    if (items.size == 1) {
        MochiSurface(Modifier.fillMaxWidth(), shape = MochiRoundedRectangle(16.dp), color = c.surfaceContainerLow,
            onClick = { model.edit(items.single()) }) {
            Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, content = summary)
        }
    } else {
        val menu = items.map { MochiItem(it.fields.merchant + "  " + Money.full(it.fields.cents)) }.toPersistentList()
        MochiDropdown(show, { show = it }, menu, { i -> items.getOrNull(i)?.let { model.edit(it) } },
            Modifier.fillMaxWidth(), buttonMinHeight = 50.dp, buttonCornerRadius = 16.dp, buttonContent = summary)
    }
}
