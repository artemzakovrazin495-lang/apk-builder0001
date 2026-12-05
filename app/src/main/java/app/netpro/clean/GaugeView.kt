package app.netpro.clean

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

class GaugeView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var fixedMax = 0f
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0x33888888
    }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF2F80ED.toInt()
    }
    var arcColor: Int = 0xFF2F80ED.toInt()
        set(v) { field = v; fg.color = v; invalidate() }
    var value = 0f
        set(v) { field = v; invalidate() }

    override fun onMeasure(w: Int, h: Int) {
        val s = resolveSize(600, w)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(c: Canvas) {
        val st = width * 0.07f
        bg.strokeWidth = st
        fg.strokeWidth = st
        val r = RectF(st, st, width - st, height - st)
        c.drawArc(r, 135f, 270f, false, bg)
        val mx = if (fixedMax > 0f) fixedMax
        else listOf(50f, 100f, 200f, 500f, 1000f, 2000f).firstOrNull { it >= value } ?: 2000f
        c.drawArc(r, 135f, 270f * (value / mx).coerceIn(0f, 1f), false, fg)
    }
}
