package id.luwes.translator

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Speech-to-text memakai Whisper (Groq gratis, atau OpenAI). */
object Stt {
    @Volatile var lastError: String? = null

    private val client = OkHttpClient.Builder()
        .callTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    // Kalimat "halusinasi" khas Whisper saat audio hening/musik
    private val junk = listOf(
        "thanks for watching", "thank you for watching", "please subscribe", "subtitles by", "amara.org",
        "like and subscribe", "terima kasih telah menonton", "ご視聴ありがとうございました", "ご視聴",
        "구독과 좋아요", "시청해 주셔서 감사합니다", "请不吝点赞", "字幕志愿者"
    )

    private fun wav(pcm: ByteArray): ByteArray {
        val sr = 16000
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
        b.putInt(sr); b.putInt(sr * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size); b.put(pcm)
        return b.array()
    }

    /** Mengembalikan teks ucapan (bisa kosong), atau null jika gagal (lihat lastError). */
    fun transcribe(pcm: ByteArray, lang: String): String? {
        val key = Config.sttKey
        if (key.isBlank()) { lastError = "Kunci Whisper belum diisi"; return null }
        val openai = key.startsWith("sk-")
        val url = if (openai) "https://api.openai.com/v1/audio/transcriptions"
        else "https://api.groq.com/openai/v1/audio/transcriptions"
        val model = Config.sttModel.ifBlank { if (openai) "whisper-1" else "whisper-large-v3-turbo" }
        val mb = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav(pcm).toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
        if (lang != "auto") mb.addFormDataPart("language", lang)
        val req = Request.Builder().url(url).header("Authorization", "Bearer $key").post(mb.build()).build()
        return try {
            client.newCall(req).execute().use { r ->
                val s = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    lastError = when (r.code) {
                        401 -> "Kunci Whisper salah"
                        429 -> "Batas pemakaian Whisper tercapai, tunggu sebentar"
                        else -> "Whisper error ${r.code}"
                    }
                    return null
                }
                parse(s)
            }
        } catch (e: Exception) {
            lastError = "Gagal menghubungi Whisper: ${e.message}"
            null
        }
    }

    private fun parse(s: String): String {
        val j = JSONObject(s)
        val segs = j.optJSONArray("segments")
        val text: String
        if (segs != null && segs.length() > 0) {
            val sb = StringBuilder()
            for (i in 0 until segs.length()) {
                val g = segs.getJSONObject(i)
                if (g.optDouble("no_speech_prob", 0.0) > 0.55) continue
                if (g.optDouble("avg_logprob", 0.0) < -1.1) continue
                if (g.optDouble("compression_ratio", 0.0) > 2.4) continue
                sb.append(g.optString("text").trim()).append(' ')
            }
            text = sb.toString().trim()
        } else {
            text = j.optString("text").trim()
        }
        val low = text.lowercase()
        if (text.length < 80 && junk.any { low.contains(it) }) return ""
        if (text.count { it.isLetterOrDigit() } < 2) return ""
        return text
    }
}
