package id.luwes.translator

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Penerima potongan audio 16 kHz mono 16-bit (tiap 100 ms). */
interface FrameSink {
    fun frame(buf: ShortArray, n: Int)
    fun close()
}

/** Merekam audio yang diputar aplikasi lain (AudioPlaybackCapture, Android 10+). */
class AudioCapture(
    private val projection: MediaProjection,
    private val sink: FrameSink,
    private val onError: (String) -> Unit,
    private val onLevel: (Double) -> Unit = {}
) {
    private val OUT = 16000
    private var srcRate = 16000
    private var srcCh = 1
    @Volatile private var running = false
    private var rec: AudioRecord? = null

    @SuppressLint("NewApi", "MissingPermission")
    private fun build(rate: Int, ch: Int, cfg: AudioPlaybackCaptureConfiguration): AudioRecord? = try {
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate)
            .setChannelMask(if (ch == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val r = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setAudioPlaybackCaptureConfig(cfg)
            .setBufferSizeInBytes(rate * ch * 2)
            .build()
        if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
    } catch (e: Exception) {
        null
    }

    @SuppressLint("NewApi", "MissingPermission")
    fun start(): Boolean {
        if (Build.VERSION.SDK_INT < 29 || running) return false
        return try {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            // Coba 16 kHz mono dulu; jika perangkat menolak, pakai 48 kHz stereo lalu diturunkan sendiri
            var made = build(16000, 1, cfg)
            if (made != null) {
                srcRate = 16000; srcCh = 1
            } else {
                made = build(48000, 2, cfg)
                srcRate = 48000; srcCh = 2
            }
            val r: AudioRecord = made ?: run {
                onError("Perekam audio tidak bisa dibuat. Cek izin mikrofon, atau ROM belum mendukung.")
                return false
            }
            rec = r
            running = true
            r.startRecording()
            Thread { loop(r) }.start()
            true
        } catch (e: Exception) {
            onError("Audio gagal: ${e.message}")
            false
        }
    }

    fun stop() {
        running = false
        rec?.let { runCatching { it.stop() } }
        rec = null
    }

    private fun loop(r: AudioRecord) {
        val direct = srcRate == OUT && srcCh == 1
        val inBuf = ShortArray(srcRate / 10 * srcCh)
        val out = ShortArray(OUT / 10)
        val ratio = srcRate / OUT
        try {
            while (running) {
                val n = r.read(inBuf, 0, inBuf.size)
                if (n < 0) break
                if (n == 0) continue
                val use: ShortArray
                val m: Int
                if (direct) {
                    use = inBuf
                    m = n
                } else {
                    val frames = n / srcCh
                    m = minOf(frames / ratio, out.size)
                    for (i in 0 until m) {
                        var acc = 0
                        for (k in 0 until ratio) {
                            for (c in 0 until srcCh) acc += inBuf[(i * ratio + k) * srcCh + c].toInt()
                        }
                        out[i] = (acc / (ratio * srcCh)).toShort()
                    }
                    use = out
                }
                if (m <= 0) continue
                var sum = 0.0
                for (i in 0 until m) { val v = use[i].toDouble(); sum += v * v }
                onLevel(sqrt(sum / m))
                sink.frame(use, m)
            }
        } catch (e: Throwable) {
            onError("Audio: ${e.message}")
        } finally {
            runCatching { r.release() }
            runCatching { sink.close() }
        }
    }
}

/** Whisper: potong per kalimat berdasarkan jeda, kirim tiap potongan ke onChunk (thread pekerja). */
class WhisperSink(
    private val onChunk: (ByteArray) -> Unit,
    private val onError: (String) -> Unit
) : FrameSink {
    private val SR = 16000
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>())
    private val lead = java.util.ArrayDeque<ByteArray>()
    private val chunk = ByteArrayOutputStream()
    private var inSpeech = false
    private var speechMs = 0
    private var silenceMs = 0
    private var floor = 200.0

    private fun toBytes(buf: ShortArray, n: Int): ByteArray {
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            out[i * 2] = (buf[i].toInt() and 0xFF).toByte()
            out[i * 2 + 1] = ((buf[i].toInt() shr 8) and 0xFF).toByte()
        }
        return out
    }

    override fun frame(buf: ShortArray, n: Int) {
        var sum = 0.0
        for (i in 0 until n) { val s = buf[i].toDouble(); sum += s * s }
        val rms = sqrt(sum / n)
        floor = (if (rms < floor) rms else floor + (rms - floor) * 0.01).coerceIn(60.0, 1500.0)
        val speech = rms > floor * 2.2 + 120
        val bytes = toBytes(buf, n)
        if (speech) {
            if (!inSpeech) {
                inSpeech = true
                chunk.reset()
                for (b in lead) chunk.write(b)
                lead.clear()
                speechMs = 0
            }
            chunk.write(bytes)
            speechMs += 100
            silenceMs = 0
        } else if (inSpeech) {
            chunk.write(bytes)
            silenceMs += 100
        } else {
            lead.addLast(bytes)
            if (lead.size > 3) lead.removeFirst()
        }
        // Jeda 350 ms atau 5 detik = kirim
        if (inSpeech && (silenceMs >= 350 || chunk.size() >= 5 * SR * 2)) {
            val pcm = chunk.toByteArray()
            val ms = speechMs
            chunk.reset(); inSpeech = false; silenceMs = 0; speechMs = 0
            if (ms >= 500 && worker.queue.size < 1) {
                try {
                    val t0 = SystemClock.uptimeMillis()
                    worker.execute {
                        // Buang potongan yang sudah basi supaya subtitle tidak makin tertinggal
                        if (SystemClock.uptimeMillis() - t0 <= 8000) {
                            try { onChunk(pcm) } catch (e: Exception) { onError(e.message ?: "error") }
                        }
                    }
                } catch (_: Exception) { }
            }
        }
    }

    override fun close() {
        worker.shutdownNow()
    }
}

/** Pengenal suara offline (Vosk): hasil sebagian (partial) tampil cepat, hasil akhir saat ucapan selesai. */
class VoskSink(
    model: Model,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit
) : FrameSink {
    private val rec = Recognizer(model, 16000.0f)
    private var cnt = 0
    private var lastPartial = ""

    override fun frame(buf: ShortArray, n: Int) {
        if (rec.acceptWaveForm(buf, n)) {
            lastPartial = ""
            val t = JSONObject(rec.result).optString("text")
            if (t.isNotBlank()) onFinal(t)
        } else {
            cnt++
            if (cnt % 3 == 0) {
                val p = JSONObject(rec.partialResult).optString("partial")
                if (p.isNotBlank() && p != lastPartial) {
                    lastPartial = p
                    onPartial(p)
                }
            }
        }
    }

    override fun close() {
        runCatching { rec.close() }
    }
}
