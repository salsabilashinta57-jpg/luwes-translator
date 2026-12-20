package id.luwes.translator

import android.graphics.Bitmap
import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Translator {
    @Volatile var lastError: String? = null
    @Volatile var note: String? = null

    private val client = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .callTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val pool = Executors.newFixedThreadPool(8)

    // Cache hasil terjemahan: teks yang sama tidak diterjemahkan dua kali (sangat membantu mode Otomatis)
    private val cache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 600
    }

    private fun cget(k: String): String? = synchronized(cache) { cache[k] }
    private fun cput(k: String, v: String) { synchronized(cache) { cache[k] = v } }
    private fun ckey(mode: Mode, t: String) =
        (if (Config.useClaude) "c|${Config.model}|" else "g|") + mode.name + "|" + t

    /** Buka koneksi lebih dulu supaya terjemahan pertama tidak menunggu TLS. */
    fun warmUp() {
        try { freeChunk("hello") } catch (_: Exception) { }
    }

    /** Teks biasa. Dipanggil dari thread latar. */
    fun translate(mode: Mode, text: String?, image: Bitmap?): String {
        if (image == null && text != null && !Config.useClaude) {
            return try {
                Casual.apply(mode, freeText(text))
            } catch (e: Exception) {
                "Gagal: ${e.message}. Cek koneksi internet."
            }
        }
        return claude(mode, text, image, false)
    }

    /** Banyak potongan teks sekaligus. Yang sudah pernah diterjemahkan diambil dari cache. */
    fun translateBlocks(mode: Mode, texts: List<String>): List<String> {
        val res = arrayOfNulls<String>(texts.size)
        val todo = ArrayList<Int>()
        for ((i, t) in texts.withIndex()) {
            val c = cget(ckey(mode, t))
            if (c != null) res[i] = c else todo.add(i)
        }
        if (todo.isNotEmpty()) {
            val out = translateUncached(mode, todo.map { texts[it] })
            todo.forEachIndexed { k, idx ->
                res[idx] = out[k]
                if (out[k].isNotBlank()) cput(ckey(mode, texts[idx]), out[k])
            }
        }
        return res.map { it ?: "" }
    }

    private fun translateUncached(mode: Mode, texts: List<String>): List<String> {
        if (Config.useClaude) {
            val prompt = texts.mapIndexed { i, t -> "${i + 1}. ${t.replace("\n", " ")}" }.joinToString("\n")
            val raw = claude(mode, prompt, null, true)
            val failed = raw.startsWith("Error") || raw.startsWith("Gagal") || raw.startsWith("API key")
            if (!failed) {
                val parsed = parseNumbered(raw, texts.size)
                if (parsed.count { it.isNotBlank() } >= (texts.size + 1) / 2) {
                    return parsed.mapIndexed { i, s -> if (s.isBlank()) free(mode, texts[i]) else s }
                }
            }
            note = "Claude gagal, memakai mesin gratis"
        }
        val jobs = texts.map { t -> pool.submit(Callable<String> { free(mode, t) }) }
        return jobs.map { runCatching { it.get() }.getOrDefault("") }
    }

    private fun free(mode: Mode, t: String): String = try {
        Casual.apply(mode, freeRaw(t))
    } catch (e: Exception) {
        lastError = e.message
        ""
    }

    private fun freeRaw(t: String): String {
        val k = "r|$t"
        cget(k)?.let { return it }
        val r = freeText(t)
        if (r.isNotBlank()) cput(k, r)
        return r
    }

    private fun parseNumbered(raw: String, n: Int): List<String> {
        val out = Array(n) { StringBuilder() }
        var cur = -1
        val re = Regex("^\\s*(\\d+)[.)]\\s*(.*)$")
        for (line in raw.lines()) {
            val m = re.find(line)
            if (m != null) {
                val idx = m.groupValues[1].toInt() - 1
                if (idx in 0 until n) {
                    cur = idx
                    out[idx].append(m.groupValues[2].trim())
                    continue
                }
            }
            if (cur >= 0 && line.isNotBlank()) {
                if (out[cur].isNotEmpty()) out[cur].append(" ")
                out[cur].append(line.trim())
            }
        }
        return out.map { it.toString().trim() }
    }

    private const val SPEECH_SYS =
        "Kamu penerjemah subtitle video ke bahasa Indonesia. Terjemahkan ucapan lisan menjadi kalimat yang natural, " +
            "santai, ringkas, dan mudah dibaca cepat seperti subtitle profesional. Jangan menambahkan penjelasan, " +
            "tanda kutip, atau awalan. Jika ucapan hanya berisi bunyi non-kata (musik, tepuk tangan), balas kosong."

    /** Terjemahan ucapan video. prev = ucapan sebelumnya sebagai konteks. */
    fun translateSpeech(text: String, prev: List<String>): String {
        if (Config.useClaude) {
            val ctx = if (prev.isEmpty()) "" else
                "Ucapan sebelumnya (hanya konteks, jangan diterjemahkan):\n" + prev.joinToString("\n") + "\n\n"
            val r = claude(Mode.CHAT, ctx + "Terjemahkan ucapan ini:\n" + text, null, false, SPEECH_SYS)
            val failed = r.startsWith("Error") || r.startsWith("Gagal") || r.startsWith("API key")
            if (!failed) return r
        }
        return free(Mode.CHAT, text)
    }

    // ---------- Mesin gratis (tanpa API key) ----------
    private fun freeText(text: String): String {
        val chunks = mutableListOf<String>()
        var cur = StringBuilder()
        for (line in text.split("\n")) {
            if (cur.isNotEmpty() && cur.length + line.length + 1 > 1200) {
                chunks.add(cur.toString()); cur = StringBuilder()
            }
            if (cur.isNotEmpty()) cur.append("\n")
            cur.append(line)
        }
        if (cur.isNotEmpty()) chunks.add(cur.toString())
        return chunks.joinToString("\n") { freeChunk(it) }
    }

    private fun freeChunk(t: String): String {
        if (t.isBlank()) return t
        val url = "https://translate.googleapis.com/translate_a/single".toHttpUrl().newBuilder()
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", "auto")
            .addQueryParameter("tl", "id")
            .addQueryParameter("dt", "t")
            .addQueryParameter("q", t)
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val s = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}")
            val arr = JSONArray(s).getJSONArray(0)
            val sb = StringBuilder()
            for (i in 0 until arr.length()) {
                val el = arr.getJSONArray(i)
                if (!el.isNull(0)) sb.append(el.getString(0))
            }
            return sb.toString()
        }
    }

    // ---------- Premium: Claude ----------
    private fun claude(mode: Mode, text: String?, image: Bitmap?, numbered: Boolean, sys: String? = null): String {
        val key = Config.apiKey
        if (key.isBlank()) return "API key belum diisi."
        return try {
            val content = JSONArray()
            if (image != null) {
                content.put(
                    JSONObject().put("type", "image").put(
                        "source", JSONObject()
                            .put("type", "base64")
                            .put("media_type", "image/jpeg")
                            .put("data", b64(image))
                    )
                )
            }
            val ask = if (text != null) "Terjemahkan teks berikut:\n\n$text"
            else "Terjemahkan semua teks pada gambar ini."
            content.put(JSONObject().put("type", "text").put("text", ask))

            var system = sys ?: Prompts.system(mode)
            if (numbered) system += " Input berupa daftar bernomor berisi potongan teks dari satu halaman. " +
                "Terjemahkan tiap nomor dan balas dengan daftar bernomor yang sama (\"1. ...\"), tanpa menambah atau " +
                "menghapus nomor. Gunakan konteks seluruh halaman agar konsisten."

            val body = JSONObject()
                .put("model", Config.model)
                .put("max_tokens", 3000)
                .put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))

            val req = Request.Builder()
                .url("https://api.anthropic.com/v1/messages")
                .header("x-api-key", key)
                .header("anthropic-version", "2023-06-01")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { r ->
                val s = r.body?.string().orEmpty()
                if (!r.isSuccessful) return "Error ${r.code}: $s"
                val arr = JSONObject(s).getJSONArray("content")
                val sb = StringBuilder()
                for (i in 0 until arr.length()) {
                    val b = arr.getJSONObject(i)
                    if (b.optString("type") == "text") sb.append(b.getString("text"))
                }
                sb.toString().trim()
            }
        } catch (e: Exception) {
            "Gagal: ${e.message}"
        }
    }

    private fun b64(bmp: Bitmap): String {
        val max = 2000f
        val scale = minOf(1f, max / maxOf(bmp.width, bmp.height))
        val b = if (scale < 1f)
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        else bmp
        val o = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 85, o)
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }
}
