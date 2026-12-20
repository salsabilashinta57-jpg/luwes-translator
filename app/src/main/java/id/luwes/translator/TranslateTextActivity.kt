package id.luwes.translator

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class TranslateTextActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val src = (intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT))?.toString().orEmpty()

        val out = tv(this, "", 16f, C_TEXT)
        fun run() {
            out.text = "Menerjemahkan…"
            val m = Config.mode
            Thread {
                val r = Translator.translate(m, src, null)
                runOnUiThread { out.text = r }
            }.start()
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = gradientBg(dp(20).toFloat())
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.add(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher_round) }, dp(32), dp(32))
        head.add(tv(this, "Terjemah Luwes", 16f, C_TEXT, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, side = 8)
        head.add(tv(this, if (Config.useClaude) "Claude ✦" else "Gratis", 12f, C_ACCENT, true))
        box.add(head)
        box.add(modeChips(this) { run() }, top = 10)
        box.add(out, top = 12)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.add(pill(this, "Salin", C_ACCENT, C_DARK) {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("terjemahan", out.text))
            Toast.makeText(this, "Tersalin", Toast.LENGTH_SHORT).show()
        }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, side = 3)
        row.add(pill(this, "Tutup", C_SOFT, C_TEXT) { finish() }, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, side = 3)
        box.add(row, top = 12)
        setContentView(ScrollView(this).apply { addView(box) })
        run()
    }
}
