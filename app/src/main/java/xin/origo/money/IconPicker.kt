package xin.origo.money

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageManager.ComponentEnabledSetting
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.glow.mochiPressIndication
import ui.feice.mochi.shape.mochiFocusRing

/** 可选的 App 图标，各对应清单里的一个桌面入口。素材由 design/icons.py 生成，方孔钱是默认图标。 */
enum class AppIcon(val label: String, private val entry: String, @param:DrawableRes val mark: Int) {
    Coin("方孔钱", "MainActivity", R.drawable.ic_coin),
    Hanzi("元字", "IconHanzi", R.drawable.ic_hanzi);

    private fun component(context: Context) = ComponentName(context.packageName, "xin.origo.money.$entry")

    companion object {
        /** 等重新打开后再换的图标。 */
        private var pending: AppIcon? = null

        /** 从桌面图标打开的页面，会在那个入口停用时被系统关掉。 */
        fun needsReopen(activity: Activity) = activity.intent.component?.className != RootActivity::class.java.name

        /** 改用固定入口重新打开，之后停用哪个桌面图标都不影响正在用的页面。 */
        fun reopen(activity: Activity, icon: AppIcon) {
            pending = icon
            // 先结束旧任务再开新的。沿用旧任务时，系统仍按原来的入口关掉整个任务。
            activity.finishAndRemoveTask()
            activity.applicationContext.startActivity(Intent(activity, RootActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** 重新打开后换上图标，回到设置页。 */
        fun finish(activity: Activity, model: MoneyModel) {
            val icon = pending ?: return
            if (needsReopen(activity)) return
            pending = null
            model.page = Page.Settings
            model.toast = switch(activity, icon)
        }

        /** 换图标并返回给用户的提示。 */
        fun switch(context: Context, icon: AppIcon) = if (runCatching { choose(context, icon) }.isSuccess) "已更换，桌面稍后更新" else "图标没有换成，请重试"

        /** 以系统记录的入口状态为准，不另存一份。 */
        fun current(context: Context) = entries.firstOrNull {
            it != Coin && context.packageManager.getComponentEnabledSetting(it.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: Coin

        private fun choose(context: Context, icon: AppIcon) {
            val pm = context.packageManager
            fun state(it: AppIcon) = if (it == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (Build.VERSION.SDK_INT >= 33) {
                pm.setComponentEnabledSettings(entries.map { ComponentEnabledSetting(it.component(context), state(it), PackageManager.DONT_KILL_APP) })
            } else {
                // 先开后关，桌面上始终留有一个入口。
                for (it in entries.sortedByDescending { it == icon }) pm.setComponentEnabledSetting(it.component(context), state(it), PackageManager.DONT_KILL_APP)
            }
        }
    }
}

@Composable
fun IconPanel(model: MoneyModel) {
    val activity = LocalActivity.current ?: return
    val c = MaterialTheme.colorScheme
    var current by remember { mutableStateOf(AppIcon.current(activity)) }
    var asking by rememberSaveable { mutableStateOf<AppIcon?>(null) }
    Panel(title = "App 图标") {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (icon in AppIcon.entries) {
                val on = icon == current
                val shape = RoundedCornerShape(18.dp)
                val width by animateDpAsState(if (on) 2.dp else 0.8.dp, label = "icon-width")
                val edge by animateColorAsState(if (on) c.primary else c.outlineVariant, label = "icon-edge")
                Column(Modifier.weight(1f).mochiPressDeform().mochiFocusRing(shape).clip(shape).border(width, edge, shape)
                    .selectable(on, null, mochiPressIndication(shape), role = Role.RadioButton) {
                        if (!on) {
                            if (AppIcon.needsReopen(activity)) asking = icon
                            else { model.toast = AppIcon.switch(activity, icon); current = AppIcon.current(activity) }
                        }
                    }.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 自适应图标画布 108，可见部分 72。
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)), Alignment.Center) {
                        for (layer in listOf(R.drawable.ic_clay, icon.mark)) Image(painterResource(layer), null, Modifier.requiredSize(84.dp))
                    }
                    Text(icon.label, fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) c.onSurface else c.onSurfaceVariant)
                }
            }
        }
    }
    asking?.let { icon -> Confirm("换成${icon.label}？", "记元会重新打开，没保存的内容会清除。", "更换", "取消", { asking = null }) { asking = null; AppIcon.reopen(activity, icon) } }
}
