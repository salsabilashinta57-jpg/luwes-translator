package id.luwes.translator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View

/** Menggambar terjemahan tepat di atas teks asli. Ketuk layar untuk menutup. */
class ResultOverlay(
    ctx: Context,
    private val blocks: List<Block>,
    private val onTap: () -> Unit
) : View(ctx) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }

    private fun build(t: String, w: Int, size: Float): StaticLayout {
        tp.textSize = size
        return StaticLayout.Builder.obtain(t, 0, t.length, tp, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
    }

    override fun onDraw(c: Canvas) {
        val vw = width.toFloat()
        val vh = height.toFloat()
        val pad = context.dp(4).toFloat()
        val rad = context.dp(8).toFloat()
        val minW = context.dp(110).toFloat()
        val minSize = context.dp(9).toFloat()
        for (b in blocks) {
            if (b.out.isBlank()) continue
            var l = b.rect.left - pad
            var t = b.rect.top - pad
            var r = b.rect.right + pad
            var bt = b.rect.bottom + pad
            if (r - l < minW) { val cx = (l + r) / 2f; l = cx - minW / 2f; r = cx + minW / 2f }
            l = l.coerceAtLeast(0f)
            r = r.coerceAtMost(vw)
            val w = (r - l - context.dp(8)).toInt().coerceAtLeast(20)
            tp.color = b.fg
            var size = minOf(context.dp(22).toFloat(), (bt - t) * 0.8f).coerceAtLeast(minSize)
            var layout = build(b.out, w, size)
            while (layout.height > (bt - t) - context.dp(4) && size > minSize) {
                size -= 1.5f
                layout = build(b.out, w, size)
            }
            val need = layout.height + context.dp(8)
            if (need > bt - t) {
                val cy = (t + bt) / 2f
                t = cy - need / 2f
                bt = cy + need / 2f
            }
            if (t < 0f) { bt -= t; t = 0f }
            if (bt > vh) { t -= (bt - vh); bt = vh }
            bgPaint.color = b.bg
            c.drawRoundRect(l, t, r, bt, rad, rad, bgPaint)
            c.save()
            c.translate(l + (r - l - w) / 2f, t + maxOf(0f, (bt - t - layout.height) / 2f))
            layout.draw(c)
            c.restore()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) onTap()
        return true
    }
}
