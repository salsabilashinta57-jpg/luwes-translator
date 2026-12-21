package id.luwes.translator

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

val C_BG1 = 0xFF0B1B4D.toInt()
val C_BG2 = 0xFF1E3A8A.toInt()
val C_CARD = 0x24FFFFFF
val C_ACCENT = 0xFFFFC83D.toInt()
val C_TEXT = 0xFFFFFFFF.toInt()
val C_MUTED = 0xFFB8C7F0.toInt()
val C_DARK = 0xFF1A1A1A.toInt()
val C_SOFT = 0x33FFFFFF

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun roundBg(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
}

fun gradientBg(radius: Float = 0f) =
    GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(C_BG1, C_BG2)).apply {
        cornerRadius = radius
    }

fun tv(ctx: Context, text: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
    this.text = text
    textSize = size
    setTextColor(color)
    if (bold) setTypeface(typeface, Typeface.BOLD)
}

fun card(ctx: Context) = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(16))
    background = roundBg(C_CARD, ctx.dp(20).toFloat())
}

fun pill(ctx: Context, label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(ctx).apply {
    text = label
    textSize = 14f
    setTextColor(fg)
    setTypeface(typeface, Typeface.BOLD)
    gravity = Gravity.CENTER
    setPadding(ctx.dp(14), ctx.dp(11), ctx.dp(14), ctx.dp(11))
    background = roundBg(bg, ctx.dp(24).toFloat())
    setOnClickListener { onClick() }
}

fun LinearLayout.add(
    v: View,
    w: Int = ViewGroup.LayoutParams.MATCH_PARENT,
    h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
    weight: Float = 0f,
    top: Int = 0,
    side: Int = 0
) {
    val p = LinearLayout.LayoutParams(w, h, weight)
    p.topMargin = context.dp(top)
    p.leftMargin = context.dp(side)
    p.rightMargin = context.dp(side)
    addView(v, p)
}

/** Baris pilihan mode (Teks, Chat, Novel, Komik, Manga, Manhwa, Manhua). */
fun modeChips(ctx: Context, onPick: (Mode) -> Unit): HorizontalScrollView {
    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val chips = mutableMapOf<Mode, TextView>()
    fun refresh() {
        chips.forEach { (m, t) ->
            val on = m == Config.mode
            t.background = roundBg(if (on) C_ACCENT else C_SOFT, ctx.dp(16).toFloat())
            t.setTextColor(if (on) C_DARK else C_TEXT)
        }
    }
    Mode.values().forEach { m ->
        val t = TextView(ctx).apply {
            text = m.label
            textSize = 13f
            setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            setOnClickListener { Config.mode = m; refresh(); onPick(m) }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.rightMargin = ctx.dp(6)
        row.addView(t, lp)
        chips[m] = t
    }
    refresh()
    return HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
}

val LANGS = listOf(
    "Auto" to "auto", "Inggris" to "en", "Jepang" to "ja", "Korea" to "ko",
    "Mandarin" to "zh", "Spanyol" to "es", "Thailand" to "th", "Prancis" to "fr"
)

/** Pilihan bahasa ucapan di video (membantu Whisper lebih akurat). */
fun langChips(ctx: Context, onPick: () -> Unit = {}): HorizontalScrollView {
    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val chips = mutableMapOf<String, TextView>()
    fun refresh() {
        chips.forEach { (code, t) ->
            val on = code == Config.sttLang
            t.background = roundBg(if (on) C_ACCENT else C_SOFT, ctx.dp(16).toFloat())
            t.setTextColor(if (on) C_DARK else C_TEXT)
        }
    }
    LANGS.forEach { (label, code) ->
        val t = TextView(ctx).apply {
            text = label
            textSize = 13f
            setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            setOnClickListener { Config.sttLang = code; refresh(); onPick() }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.rightMargin = ctx.dp(6)
        row.addView(t, lp)
        chips[code] = t
    }
    refresh()
    return HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
}


class OptionRow(val view: HorizontalScrollView, val refresh: () -> Unit)

/** Baris pilihan umum (satu pilihan aktif). items = pasangan (label, kode). */
fun optionRow(
    ctx: Context,
    items: List<Pair<String, String>>,
    get: () -> String,
    set: (String) -> Unit,
    onChange: () -> Unit = {}
): OptionRow {
    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val chips = mutableMapOf<String, TextView>()
    fun refresh() {
        chips.forEach { (code, t) ->
            val on = code == get()
            t.background = roundBg(if (on) C_ACCENT else C_SOFT, ctx.dp(16).toFloat())
            t.setTextColor(if (on) C_DARK else C_TEXT)
        }
    }
    items.forEach { (label, code) ->
        val t = TextView(ctx).apply {
            text = label
            textSize = 13f
            setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            setOnClickListener { set(code); refresh(); onChange() }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.rightMargin = ctx.dp(6)
        row.addView(t, lp)
        chips[code] = t
    }
    refresh()
    val sv = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
    return OptionRow(sv) { refresh() }
}

/** Online gratis (Google) hanya bisa mendengar lewat mikrofon. */
fun normalizeStt(sourceChanged: Boolean) {
    if (Config.sttEngine == "google" && Config.audioSrc == "app") {
        if (sourceChanged) Config.sttEngine = "offline" else Config.audioSrc = "mic"
    }
}
