package id.luwes.translator

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Model suara offline (Vosk). Diunduh sekali, lalu dipakai tanpa internet dan tanpa kunci. */
object VoskModels {
    class Info(val dir: String, val mb: Int, val label: String) {
        val url: String get() = "https://alphacephei.com/vosk/models/$dir.zip"
    }

    private val map = mapOf(
        "en" to Info("vosk-model-small-en-us-0.15", 40, "Inggris"),
        "ja" to Info("vosk-model-small-ja-0.22", 48, "Jepang"),
        "ko" to Info("vosk-model-small-ko-0.22", 82, "Korea"),
        "zh" to Info("vosk-model-small-cn-0.22", 42, "Mandarin"),
        "es" to Info("vosk-model-small-es-0.42", 39, "Spanyol"),
        "fr" to Info("vosk-model-small-fr-0.22", 41, "Prancis")
    )

    /** auto -> Inggris (Vosk tidak bisa mendeteksi bahasa). Null jika bahasa belum didukung. */
    fun info(lang: String): Info? = map[if (lang == "auto") "en" else lang]

    fun dir(ctx: Context, i: Info) = File(ctx.filesDir, "models/${i.dir}")

    fun isReady(ctx: Context, i: Info) = File(dir(ctx, i), "conf").isDirectory

    /** Blocking. Lempar exception jika gagal. */
    fun download(ctx: Context, i: Info, onProgress: (Int) -> Unit) {
        val base = File(ctx.filesDir, "models").apply { mkdirs() }
        val zip = File(ctx.cacheDir, "${i.dir}.zip")
        val client = OkHttpClient.Builder()
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        client.newCall(Request.Builder().url(i.url).build()).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}")
            val body = r.body ?: throw RuntimeException("respons kosong")
            val total = body.contentLength()
            body.byteStream().use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -5
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p - last >= 5) { last = p; onProgress(p) }
                        }
                    }
                }
            }
        }
        val baseCanon = base.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val f = File(base, e.name)
                if (!f.canonicalPath.startsWith(baseCanon)) continue
                if (e.isDirectory) {
                    f.mkdirs()
                } else {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { zin.copyTo(it) }
                }
            }
        }
        zip.delete()
        if (!isReady(ctx, i)) throw RuntimeException("isi model tidak lengkap")
    }
}
