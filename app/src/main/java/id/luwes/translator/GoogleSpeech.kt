package id.luwes.translator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Online gratis: pengenal suara Google bawaan HP (tanpa kunci). Hanya bisa mendengar lewat mikrofon.
 * Harus dibuat dan dihentikan dari thread utama.
 */
class GoogleSpeech(
    private val ctx: Context,
    private val handler: Handler,
    private val lang: String,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val report: (String) -> Unit,
    private val onLevel: (Double) -> Unit
) : AudioStopper {
    @Volatile private var running = false
    private var sr: SpeechRecognizer? = null
    private var lastFinal = ""
    private val relisten = Runnable { listen() }

    private val tag: String
        get() = when (lang) {
            "ja" -> "ja-JP"
            "ko" -> "ko-KR"
            "zh" -> "zh-CN"
            "es" -> "es-ES"
            "th" -> "th-TH"
            "fr" -> "fr-FR"
            else -> "en-US"
        }

    fun start(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            report("Layanan suara Google tidak tersedia di HP ini. Aktifkan aplikasi Google, atau pilih mesin Offline.")
            return false
        }
        running = true
        create()
        listen()
        return true
    }

    private fun create() {
        runCatching { sr?.destroy() }
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        r.setRecognitionListener(listener)
        sr = r
    }

    private fun retry(ms: Long) {
        if (!running) return
        handler.removeCallbacks(relisten)
        handler.postDelayed(relisten, ms)
    }

    private fun listen() {
        if (!running) return
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        }
        try {
            sr?.startListening(i)
        } catch (e: Exception) {
            report("Pengenal suara gagal: ${e.message}")
            retry(1500)
        }
    }

    override fun stop() {
        running = false
        handler.removeCallbacks(relisten)
        runCatching { sr?.cancel() }
        runCatching { sr?.destroy() }
        sr = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onRmsChanged(rmsdB: Float) {
            onLevel(maxOf(0f, rmsdB + 2f) * 250.0)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) onPartial(t)
        }

        override fun onResults(results: Bundle?) {
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank() && t != lastFinal) {
                lastFinal = t
                onFinal(t)
            }
            retry(120)
        }

        override fun onError(error: Int) {
            if (!running) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    running = false
                    report("Izin mikrofon belum diberikan")
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    create()
                    retry(600)
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> {
                    report("Jaringan bermasalah, mencoba lagi…")
                    retry(1500)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retry(100)
                else -> retry(800)
            }
        }
    }
}
