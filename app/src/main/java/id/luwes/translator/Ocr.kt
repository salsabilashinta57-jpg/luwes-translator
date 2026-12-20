package id.luwes.translator

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class Block(
    var text: String,
    var rect: Rect,
    var out: String = "",
    var lineH: Int = 0,
    var bg: Int = 0xF2FFFFFF.toInt(),
    var fg: Int = 0xFF111111.toInt()
)

/** OCR di dalam HP (ML Kit), tanpa internet dan tanpa API key. */
object Ocr {
    private val clients = HashMap<Int, TextRecognizer>()

    private fun create(kind: Int): TextRecognizer = when (kind) {
        1 -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        2 -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        3 -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /** Pengenal dipakai ulang (memuat model tiap kali itu lambat). */
    private fun client(kind: Int): TextRecognizer = synchronized(clients) { clients.getOrPut(kind) { create(kind) } }

    fun release() {
        synchronized(clients) {
            clients.values.forEach { runCatching { it.close() } }
            clients.clear()
        }
    }

    /** Panaskan model di latar belakang agar terjemahan pertama tidak lambat. */
    fun warmUp(mode: Mode) {
        try {
            val kind = when (mode) {
                Mode.MANGA_JP -> 1
                Mode.MANHWA_KR -> 2
                Mode.MANHUA -> 3
                else -> 0
            }
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            Tasks.await(client(kind).process(InputImage.fromBitmap(bmp, 0)))
        } catch (_: Exception) { }
    }

    private fun latinRatio(s: String): Float {
        val ns = s.filter { !it.isWhitespace() }
        if (ns.isEmpty()) return 0f
        return ns.count { (it.isLetterOrDigit() && it.code < 0x250) }.toFloat() / ns.length
    }

    private fun read(bmp: Bitmap, kind: Int): List<Block> {
        val rec = client(kind)
        val vt = Tasks.await(rec.process(InputImage.fromBitmap(bmp, 0)))
        return vt.textBlocks.mapNotNull { tb ->
            val rect = tb.boundingBox ?: return@mapNotNull null
            val cjk = latinRatio(tb.text) < 0.5f
            val txt = tb.lines.joinToString(if (cjk) "" else " ") { it.text }.trim()
            if (txt.count { it.isLetterOrDigit() } < 2) return@mapNotNull null
            val avg = tb.lines.mapNotNull { it.boundingBox?.height() }.average()
            val lh = if (avg.isNaN()) rect.height() else avg.toInt()
            Block(txt, rect, lineH = lh)
        }
    }

    /** Dipanggil dari thread latar. Hasil: blok teks berurutan lengkap dengan warna latar. */
    fun recognize(bmp: Bitmap, mode: Mode): List<Block> {
        val order = when (mode) {
            Mode.MANGA_JP -> listOf(1)
            Mode.MANHWA_KR -> listOf(2)
            Mode.MANHUA -> listOf(3)
            Mode.MANGA_EN, Mode.MANHWA_EN -> listOf(0)
            else -> listOf(0, 1, 2, 3)
        }
        var fallback: List<Block> = emptyList()
        for (k in order) {
            val bl = read(bmp, k)
            val chars = bl.sumOf { it.text.length }
            if (k == 0 && order.size > 1) {
                if (chars >= 3 && latinRatio(bl.joinToString("") { it.text }) >= 0.5f) return finish(bmp, bl, mode)
                fallback = bl
            } else if (chars >= 3) {
                return finish(bmp, bl, mode)
            }
        }
        return finish(bmp, fallback, mode)
    }

    private fun finish(bmp: Bitmap, list: List<Block>, mode: Mode): List<Block> {
        val sorted = sort(merge(list), mode)
        colorize(bmp, sorted)
        return sorted
    }

    private fun shouldMerge(a: Block, b: Block): Boolean {
        val ov = minOf(a.rect.right, b.rect.right) - maxOf(a.rect.left, b.rect.left)
        val minW = minOf(a.rect.width(), b.rect.width())
        val gap = maxOf(a.rect.top, b.rect.top) - minOf(a.rect.bottom, b.rect.bottom)
        val lh = maxOf(a.lineH, b.lineH).coerceAtLeast(12)
        return ov > minW * 0.4f && gap < lh * 0.9f && gap > -lh
    }

    /** Gabungkan potongan teks yang bertumpuk dalam satu balon agar terjemahan nyambung. */
    private fun merge(list: List<Block>): List<Block> {
        val bl = list.sortedBy { it.rect.top }.toMutableList()
        var merged = true
        while (merged) {
            merged = false
            loop@ for (i in 0 until bl.size) {
                for (j in i + 1 until bl.size) {
                    if (shouldMerge(bl[i], bl[j])) {
                        val top = if (bl[i].rect.top <= bl[j].rect.top) bl[i] else bl[j]
                        val bot = if (top === bl[i]) bl[j] else bl[i]
                        val sep = if (latinRatio(top.text + bot.text) < 0.5f) "" else " "
                        val r = Rect(top.rect)
                        r.union(bot.rect)
                        val nb = Block(top.text + sep + bot.text, r, lineH = maxOf(top.lineH, bot.lineH))
                        bl.removeAt(j)
                        bl[i] = nb
                        merged = true
                        break@loop
                    }
                }
            }
        }
        return bl
    }

    private fun sort(b: List<Block>, m: Mode): List<Block> {
        val rtl = m == Mode.MANGA_JP || m == Mode.MANGA_EN
        return b.sortedWith(compareBy<Block>({ it.rect.top / 160 }, { if (rtl) -it.rect.left else it.rect.left }))
    }

    /** Ambil warna latar di sekeliling teks supaya kotak terjemahan menyatu (terang/gelap). */
    private fun colorize(bmp: Bitmap, bl: List<Block>) {
        val off = 6
        for (b in bl) {
            val r = b.rect
            val cx = (r.left + r.right) / 2
            val cy = (r.top + r.bottom) / 2
            val xs = intArrayOf(r.left - off, cx, r.right + off)
            val ys = intArrayOf(r.top - off, cy, r.bottom + off)
            var sr = 0; var sg = 0; var sb = 0; var n = 0
            for (xi in 0..2) for (yi in 0..2) {
                if (xi == 1 && yi == 1) continue
                val x = xs[xi].coerceIn(0, bmp.width - 1)
                val y = ys[yi].coerceIn(0, bmp.height - 1)
                val p = bmp.getPixel(x, y)
                sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); n++
            }
            if (n == 0) continue
            val rr = sr / n; val gg = sg / n; val bb = sb / n
            val lum = (0.299 * rr + 0.587 * gg + 0.114 * bb) / 255.0
            b.bg = Color.argb(0xF2, rr, gg, bb)
            b.fg = if (lum > 0.55) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
        }
    }
}
