package xin.origo.money

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser

/** 实时动态上的图标：沿用应用内的分类图标和深色配色（系统的展开底板总是深色）。 */
internal object IslandIcon {
    const val ACCENT = 0xFFD97757.toInt()
    private const val LARGE = 144
    private const val SMALL = 72

    private fun group(content: IslandContent): CategoryGroup? {
        val name = content.category?.takeIf { it.isNotEmpty() } ?: return null
        return CategoryGroup.of(name, AutoBookkeeping.categoryIconsProvider?.invoke()?.get(name))
    }

    /** 胶囊里的图标。认不出的分类用记元的小铜钱。 */
    fun small(context: Context, content: IslandContent): Icon {
        val group = group(content) ?: return Icon.createWithResource(context, R.drawable.ic_coin)
        val bitmap = Bitmap.createBitmap(SMALL, SMALL, Bitmap.Config.ARGB_8888)
        glyph(Canvas(bitmap), group.path, SMALL.toFloat(), 0f, 0xFFFFFFFF.toInt(), 2.2f)
        return Icon.createWithBitmap(bitmap)
    }

    /** 展开后右侧的彩色圆标。 */
    fun large(context: Context, content: IslandContent): Icon {
        val group = group(content)
        val tone = group?.tone ?: CategoryTone.Clay
        val bitmap = Bitmap.createBitmap(LARGE, LARGE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val half = LARGE / 2f
        canvas.drawCircle(half, half, half, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone.darkSoft.toInt() })
        if (group != null) {
            val size = LARGE * .54f
            glyph(canvas, group.path, size, (LARGE - size) / 2, tone.darkInk.toInt(), 1.7f)
        } else {
            // ic_coin 四周留白很多，放大画才和分类图标一样大。
            context.getDrawable(R.drawable.ic_coin)?.mutate()?.run {
                val pad = (LARGE * .16f).toInt()
                setTint(tone.darkInk.toInt())
                setBounds(-pad, -pad, LARGE + pad, LARGE + pad)
                draw(canvas)
            }
        }
        return Icon.createWithBitmap(bitmap)
    }

    private fun glyph(canvas: Canvas, data: String, size: Float, offset: Float, color: Int, stroke: Float) {
        val path = PathParser().parsePathString(data).toPath().asAndroidPath()
        val scale = size / 24f
        path.transform(Matrix().apply { setScale(scale, scale); postTranslate(offset, offset) })
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        })
    }
}
