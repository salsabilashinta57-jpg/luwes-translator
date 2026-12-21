package id.luwes.translator

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val bgThread = HandlerThread("luwes-cap").also { it.start() }
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var held: Image? = null
    private var started = false
    @Volatile private var alive = true

    private var bubble: View? = null
    private var panel: View? = null
    private var overlay: View? = null
    private var status: View? = null
    private var lastText = ""

    // ---- Mode otomatis ----
    private var autoOn = false
    private var autoBase: IntArray? = null
    private var autoStable = 0L
    private var autoFirstChange = 0L
    private var autoPending = false
    private var autoBusy = false
    private var autoRebaseAt = 0L
    private var autoLastRun = 0L

    // ---- Terjemah suara ----
    private var seg: AudioStopper? = null
    private var voskModel: Model? = null
    private var voskLang = ""
    private var voskBusy = false
    private val history = ArrayList<String>()
    private val speechEpoch = AtomicInteger(0)
    private var lastPartialTr = 0L
    private var lastPartialSrc = ""
    @Volatile private var pendingP: Pair<Int, String>? = null
    @Volatile private var lastTrMs = 0L
    @Volatile private var lastRecMs = 0L
    @Volatile private var speechStartAt = 0L
    private var firstPartialEp = -1
    private var lastPartialShown = ""
    // Terjemahan sebagian dan akhir dipisah agar hasil akhir tidak mengantre di belakang yang sebagian
    private val trPartial = Executors.newSingleThreadExecutor()
    private val trFinal = Executors.newSingleThreadExecutor()
    private val partialBusy = AtomicBoolean(false)
    @Volatile private var finalStartedEp = -1
    private var capEpoch = -1
    private var capView: View? = null
    private var capOrig: TextView? = null
    private var capIdn: TextView? = null
    private var capInfo: TextView? = null
    @Volatile private var lastLoudAt = 0L
    private var audioStartAt = 0L
    private var lastInfoUpdate = 0L
    private var audioLabel = ""
    private val capHide = Runnable { if (seg != null) clearCaptionText() else hideCaption() }

    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    override fun onBind(intent: Intent?): IBinder? = null

    // Toast sering disembunyikan MIUI untuk aplikasi di latar belakang, jadi pesan pakai pil status
    private fun toast(m: String) = showStatus(m, 3000)

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        if (started) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra("data", Intent::class.java)
        else intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        started = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        setupCapture(code, data)
        showBubble()
        showStatus("Ketuk beruang = terjemahkan • tahan = menu", 3500)
        // Panaskan OCR dan koneksi terjemahan agar terjemahan pertama langsung cepat
        Thread {
            Translator.warmUp()
            Ocr.warmUp(Config.mode)
        }.start()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("luwes", "Penerjemah", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "luwes")
            .setContentTitle("Penerjemah Luwes aktif")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (Build.VERSION.SDK_INT >= 30 &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            try {
                startForeground(1, n, type)
            } catch (e: Exception) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            }
        } else startForeground(1, n)
    }

    private fun realSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun setupCapture(code: Int, data: Intent) {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, main)
        val (w, h) = realSize()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        reader = r
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
            synchronized(lock) { held?.close(); held = img }
        }, Handler(bgThread.looper))
        vd = mp.createVirtualDisplay(
            "luwes", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
    }

    private fun grab(): Bitmap? = synchronized(lock) { held?.let { toBitmap(it) } }

    private fun toBitmap(img: Image): Bitmap {
        val p = img.planes[0]
        val bw = p.rowStride / p.pixelStride
        val bmp = Bitmap.createBitmap(bw, img.height, Bitmap.Config.ARGB_8888)
        p.buffer.rewind()
        bmp.copyPixelsFromBuffer(p.buffer)
        return if (bw != img.width) Bitmap.createBitmap(bmp, 0, 0, img.width, img.height) else bmp
    }

    /** Tanda tangan layar kecil (abu-abu 36x72) untuk mendeteksi perubahan tanpa membuat bitmap penuh. */
    private fun grabSignature(): IntArray? = synchronized(lock) {
        val img = held ?: return null
        val p = img.planes[0]
        val buf = p.buffer
        val gw = 36
        val gh = 72
        val sig = IntArray(gw * gh)
        for (j in 0 until gh) {
            for (i in 0 until gw) {
                val x = ((i + 0.5f) * img.width / gw).toInt()
                val y = ((j + 0.5f) * img.height / gh).toInt()
                val off = y * p.rowStride + x * p.pixelStride
                val r = buf.get(off).toInt() and 0xFF
                val g = buf.get(off + 1).toInt() and 0xFF
                val b = buf.get(off + 2).toInt() and 0xFF
                sig[j * gw + i] = (r + g + b) / 3
            }
        }
        sig
    }

    private fun sigDiff(a: IntArray, b: IntArray): Double {
        var c = 0
        for (i in a.indices) if (abs(a[i] - b[i]) > 28) c++
        return c.toDouble() / a.size
    }

    // ---------- Gelembung ----------
    private fun showBubble() {
        val size = dp(52)
        val lp = WindowManager.LayoutParams(
            size, size, TYPE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = dp(220) }

        val v = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher_round)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            alpha = 0.92f
        }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        var moved = false; var longFired = false
        val longRun = Runnable { if (!moved) { longFired = true; showPanel() } }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y
                    moved = false; longFired = false
                    main.postDelayed(longRun, 450)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) { moved = true; main.removeCallbacks(longRun) }
                    if (moved) { lp.x = ox + dx; lp.y = oy + dy; wm.updateViewLayout(v, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longRun)
                    if (moved) {
                        val w = realSize().first
                        lp.x = if (lp.x + size / 2 < w / 2) 0 else w - size
                        wm.updateViewLayout(v, lp)
                    } else if (!longFired) {
                        if (autoOn) autoForce() else translateScreen(false)
                    }
                }
                MotionEvent.ACTION_CANCEL -> main.removeCallbacks(longRun)
            }
            true
        }
        wm.addView(v, lp)
        bubble = v
    }

    /** Cincin warna di sekitar beruang: kuning = otomatis, hijau = suara. */
    private fun updateRing() {
        val v = bubble ?: return
        v.background = if (autoOn || seg != null) GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x00000000)
            setStroke(dp(3), if (autoOn) C_ACCENT else 0xFF4CAF50.toInt())
        } else null
    }

    // ---------- Menu (tahan gelembung) ----------
    private fun toggle(label: String, isOn: () -> Boolean, flip: () -> Unit): TextView {
        lateinit var t: TextView
        fun paint() {
            t.text = label + if (isOn()) ": ON" else ": OFF"
            t.background = roundBg(if (isOn()) C_ACCENT else C_SOFT, dp(24).toFloat())
            t.setTextColor(if (isOn()) C_DARK else C_TEXT)
        }
        t = pill(this, label, 0, C_TEXT) { flip(); paint() }
        paint()
        return t
    }

    private fun showPanel() {
        if (panel != null) return
        clearOverlay(); hideStatus()
        bubble?.visibility = View.GONE

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = gradientBg(dp(22).toFloat())
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.add(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher_round) }, dp(30), dp(30))
        val engine = if (Config.useClaude) "Claude" else "Gratis"
        val title = tv(this, "Penerjemah Luwes  ·  $engine", 15f, C_TEXT, true)
        title.setPadding(dp(10), 0, 0, 0)
        head.addView(title)
        box.add(head)

        box.add(modeChips(this) {}, top = 10)

        val tg = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tg.add(toggle("Otomatis", { autoOn }, { toggleAuto(); closePanel(true) }), 0, WRAP, 1f, side = 3)
        tg.add(toggle("Suara", { seg != null }, { toggleAudio(); closePanel(true) }), 0, WRAP, 1f, side = 3)
        box.add(tg, top = 10)

        box.add(tv(this, "Bahasa ucapan video", 12f, C_MUTED), top = 10)
        box.add(langChips(this), top = 4)

        lateinit var rowSrc: OptionRow
        lateinit var rowEng: OptionRow
        rowSrc = optionRow(
            this, listOf("Audio aplikasi" to "app", "Mikrofon" to "mic"),
            { Config.audioSrc }, { Config.audioSrc = it }
        ) { normalizeStt(true); rowSrc.refresh(); rowEng.refresh() }
        rowEng = optionRow(
            this, listOf("Offline" to "offline", "Online gratis" to "google", "Whisper" to "whisper"),
            { Config.sttEngine }, { Config.sttEngine = it }
        ) { normalizeStt(false); rowSrc.refresh(); rowEng.refresh() }
        box.add(tv(this, "Sumber audio", 12f, C_MUTED), top = 8)
        box.add(rowSrc.view, top = 4)
        box.add(tv(this, "Mesin suara", 12f, C_MUTED), top = 8)
        box.add(rowEng.view, top = 4)
        val rowDelay = optionRow(
            this,
            listOf("Langsung" to "0", "0,2 dtk" to "200", "0,4 dtk" to "400", "0,7 dtk" to "700", "1 dtk" to "1000"),
            { Config.subDelayMs.toString() }, { Config.subDelayMs = it.toInt() }
        )
        box.add(tv(this, "Tunda subtitle (cocokkan dengan headset Bluetooth)", 12f, C_MUTED), top = 8)
        box.add(rowDelay.view, top = 4)

        val act = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        act.add(pill(this, "✨  Terjemahkan", C_ACCENT, C_DARK) {
            closePanel(true)
            if (autoOn) autoForce() else translateScreen(true)
        }, 0, WRAP, 2f, side = 3)
        act.add(pill(this, "Tes subtitle", C_SOFT, C_TEXT) {
            closePanel(true)
            testCaption()
        }, 0, WRAP, 1.2f, side = 3)
        box.add(act, top = 12)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.add(pill(this, "Salin hasil", C_SOFT, C_TEXT) {
            if (lastText.isBlank()) {
                toast("Belum ada hasil")
            } else {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("terjemahan", lastText))
                toast("Tersalin")
            }
        }, 0, WRAP, 1.3f, side = 3)
        row.add(pill(this, "Tutup", C_SOFT, C_TEXT) { closePanel(true) }, 0, WRAP, 1f, side = 3)
        row.add(pill(this, "Keluar", C_SOFT, C_TEXT) { stopSelf() }, 0, WRAP, 1f, side = 3)
        box.add(row, top = 8)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WRAP, TYPE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM; horizontalMargin = 0.03f; y = dp(20) }
        wm.addView(box, lp)
        panel = box
    }

    private fun closePanel(restoreBubble: Boolean) {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        if (restoreBubble) bubble?.visibility = View.VISIBLE
    }

    // ---------- Pil status ----------
    private fun showStatus(msg: String, autoHideMs: Long = 0) {
        hideStatus()
        val t = tv(this, msg, 13f, C_DARK, true)
        t.setPadding(dp(16), dp(8), dp(16), dp(8))
        t.maxWidth = (realSize().first * 0.88f).toInt()
        t.gravity = Gravity.CENTER
        t.background = roundBg(C_ACCENT, dp(20).toFloat())
        val lp = WindowManager.LayoutParams(
            WRAP, WRAP, TYPE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(48) }
        wm.addView(t, lp)
        status = t
        if (autoHideMs > 0) main.postDelayed({ if (status === t) hideStatus() }, autoHideMs)
    }

    private fun hideStatus() {
        status?.let { runCatching { wm.removeView(it) } }
        status = null
    }

    // ---------- Terjemahan menimpa layar ----------
    private fun showOverlay(blocks: List<Block>, touchable: Boolean) {
        clearOverlay()
        val (w, h) = realSize()
        val v = ResultOverlay(this, blocks) {
            clearOverlay()
            hideStatus()
            bubble?.visibility = View.VISIBLE
        }
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(w, h, TYPE, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            // Android 12+: sentuhan hanya diteruskan ke aplikasi di bawah jika alpha jendela <= 0.8
            if (!touchable) alpha = 0.8f
            if (Build.VERSION.SDK_INT >= 28)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(v, lp)
        overlay = v
    }

    private fun clearOverlay() {
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    /** OCR + terjemahan; onDone dipanggil di thread utama. */
    private fun runPipeline(bmp: Bitmap, mode: Mode, onDone: (List<Block>?, String?) -> Unit) {
        Thread {
            val blocks = try {
                Ocr.recognize(bmp, mode).take(40)
            } catch (e: Exception) {
                main.post { if (alive) onDone(null, "OCR gagal: ${e.message}") }
                return@Thread
            }
            if (blocks.isEmpty()) {
                main.post { if (alive) onDone(null, "Tidak ada teks terdeteksi") }
                return@Thread
            }
            Translator.lastError = null
            Translator.note = null
            val outs = Translator.translateBlocks(mode, blocks.map { it.text })
            blocks.forEachIndexed { i, b -> b.out = outs.getOrElse(i) { "" } }
            val shown = blocks.filter { it.out.isNotBlank() }
            main.post {
                if (!alive) return@post
                if (shown.isEmpty()) onDone(null, "Terjemahan gagal: ${Translator.lastError ?: "cek internet"}")
                else onDone(shown, null)
            }
        }.start()
    }

    private fun listText(shown: List<Block>) =
        shown.mapIndexed { i, b -> "${i + 1}. ${b.out}" }.joinToString("\n")

    /** Terjemahan satu kali. Tidak lagi menunggu 500 ms: layar langsung diambil. */
    private fun translateScreen(fromPanel: Boolean) {
        val had = overlay != null
        clearOverlay()
        hideStatus()
        main.postDelayed({
            if (!alive) return@postDelayed
            val bmp = grab()
            if (bmp == null) {
                showStatus("Gagal mengambil layar, coba lagi", 2500)
                return@postDelayed
            }
            showStatus("Menerjemahkan…")
            runPipeline(bmp, Config.mode) { shown, err ->
                hideStatus()
                if (shown == null) {
                    showStatus(err ?: "Gagal", 3000)
                } else {
                    lastText = listText(shown)
                    bubble?.visibility = View.GONE
                    showOverlay(shown, true)
                    showStatus(Translator.note ?: "Ketuk layar untuk menutup", 2000)
                }
            }
        }, if (had || fromPanel) 150L else 0L)
    }

    // ================= MODE OTOMATIS =================
    private val autoTick = object : Runnable {
        override fun run() {
            if (!alive || !autoOn) return
            try { autoStep() } catch (_: Exception) { }
            main.postDelayed(this, 250)
        }
    }

    private fun toggleAuto() {
        if (autoOn) stopAuto() else startAuto()
    }

    private fun startAuto() {
        autoOn = true
        autoBase = null; autoPending = true; autoStable = 0L; autoFirstChange = SystemClock.uptimeMillis()
        autoBusy = false; autoRebaseAt = 0L; autoLastRun = 0L
        updateRing()
        Toast.makeText(this, "Otomatis aktif: terjemahan muncul saat konten berubah", Toast.LENGTH_SHORT).show()
        main.post(autoTick)
    }

    private fun stopAuto() {
        autoOn = false
        main.removeCallbacks(autoTick)
        clearOverlay()
        updateRing()
    }

    private fun autoForce() {
        clearOverlay()
        autoPending = true
        autoStable = 0L
        autoFirstChange = 0L
        autoLastRun = 0L
    }

    private fun autoStep() {
        if (autoBusy) return
        val sig = grabSignature() ?: return
        val now = SystemClock.uptimeMillis()
        if (autoRebaseAt != 0L) {
            if (now >= autoRebaseAt) { autoBase = sig; autoRebaseAt = 0L }
            return
        }
        val base = autoBase
        if (base == null) { autoBase = sig; autoPending = true; autoStable = now; return }
        if (sigDiff(sig, base) > 0.012) {
            autoBase = sig
            autoStable = now
            if (!autoPending) autoFirstChange = now
            autoPending = true
            if (overlay != null) clearOverlay()
            return
        }
        // Konten berhenti berubah 450 ms, atau terus berubah >2,5 detik (misal video): terjemahkan
        val ready = now - autoStable >= 450 || now - autoFirstChange >= 2500
        if (autoPending && panel == null && ready && now - autoLastRun >= 700) {
            autoPending = false
            autoLastRun = now
            autoTranslate(sig)
        }
    }

    private fun autoTranslate(sigStart: IntArray) {
        autoBusy = true
        val had = overlay != null
        if (had) clearOverlay()
        main.postDelayed({
            if (!alive || !autoOn) { autoBusy = false; return@postDelayed }
            val bmp = grab()
            if (bmp == null) { autoBusy = false; return@postDelayed }
            runPipeline(bmp, Config.mode) { shown, _ ->
                autoBusy = false
                if (!autoOn) return@runPipeline
                val cur = grabSignature()
                if (shown != null && cur != null && sigDiff(cur, sigStart) <= 0.012) {
                    lastText = listText(shown)
                    showOverlay(shown, false)
                    autoRebaseAt = SystemClock.uptimeMillis() + 400
                } else if (shown != null && cur != null) {
                    // konten berubah saat menerjemahkan: ulangi segera (hasil lama ada di cache)
                    autoBase = cur
                    autoPending = true
                    autoStable = SystemClock.uptimeMillis()
                    autoFirstChange = autoStable
                    autoLastRun = 0L
                }
            }
        }, if (had) 150L else 0L)
    }

    // ================= TERJEMAH SUARA =================
    private fun micSource() = Config.audioSrc == "mic"

    private fun toggleAudio() {
        if (seg != null) { stopAudio(); return }
        if (voskBusy) { toast("Sedang menyiapkan model suara…"); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showStatus("Izin mikrofon belum diberikan. Buka Pengaturan > Aplikasi > Penerjemah Luwes > Izin > Mikrofon.", 7000)
            return
        }
        val engine = Config.sttEngine
        if (engine == "google") Config.audioSrc = "mic"   // pengenal Google hanya bisa lewat mikrofon
        if (!micSource() && Build.VERSION.SDK_INT < 29) {
            showStatus("Audio aplikasi butuh Android 10 atau lebih baru. Pilih sumber Mikrofon.", 6000)
            return
        }
        // Agar mikrofon tidak dibisukan Android 14+, jenis layanan latar diperbarui memuat 'mikrofon'
        if (micSource()) startForegroundCompat()
        when (engine) {
            "google" -> startGoogle()
            "whisper" -> {
                if (Config.sttKey.isBlank()) { toast("Isi kunci Whisper di aplikasi, atau pilih mesin lain"); return }
                startWhisper()
            }
            else -> startOffline()
        }
    }

    private fun stopAudio() {
        seg?.stop()
        seg = null
        hideCaption()
        updateRing()
    }

    /** Tampilkan di thread utama, setelah jeda penyesuaian (mengimbangi headset Bluetooth). */
    private fun postCap(block: () -> Unit) {
        val d = Config.subDelayMs.toLong()
        val r = Runnable { if (alive && seg != null) block() }
        if (d <= 0L) main.post(r) else main.postDelayed(r, d)
    }

    // ---- Whisper ----
    private fun startWhisper() {
        val mp = projection ?: return
        val sink = WhisperSink(
            { pcm -> handleChunk(pcm) },
            { msg -> main.post { if (alive) showStatus(msg, 3000) } }
        )
        val cap = AudioCapture(mp, sink, { msg -> main.post { if (alive) showStatus(msg, 6000) } }, { rms -> onAudioLevel(rms) }, micSource())
        if (cap.start()) {
            seg = cap
            toast("Suara aktif (Whisper). Putar videonya.")
            beginAudioUi("Whisper")
        } else {
            sink.close()
        }
        updateRing()
    }

    /** Thread pekerja: Whisper -> teks asli langsung tampil -> terjemahan menyusul. */
    private fun handleChunk(pcm: ByteArray) {
        Stt.lastError = null
        val orig = Stt.transcribe(pcm, Config.sttLang)
        if (orig == null) {
            val e = Stt.lastError
            if (e != null) main.post { if (alive) showStatus(e, 3000) }
            return
        }
        if (orig.isBlank()) return
        val prev = synchronized(history) { history.takeLast(2).toList() }
        if (prev.isNotEmpty() && prev.last() == orig) return
        val ep = speechEpoch.incrementAndGet()
        postCap { setCaption(ep, orig, null) }
        Translator.lastError = null
        val t0 = SystemClock.uptimeMillis()
        val idn = Translator.translateSpeech(orig, prev)
        lastTrMs = SystemClock.uptimeMillis() - t0
        synchronized(history) {
            history.add(orig)
            if (history.size > 6) history.removeAt(0)
        }
        if (idn.isNotBlank()) {
            postCap { setCaption(ep, null, idn) }
        } else {
            val e = Translator.lastError
            if (e != null) main.post { if (alive) showStatus("Terjemahan gagal: $e", 2500) }
        }
    }

    // ---- Online gratis (Google, mikrofon) ----
    private fun startGoogle() {
        val lang = if (Config.sttLang == "auto") "en" else Config.sttLang
        if (Config.sttLang == "auto") toast("Online tidak mendeteksi bahasa otomatis, memakai Inggris. Pilih bahasa ucapan di menu.")
        val g = GoogleSpeech(
            this, main, lang,
            { t -> onPartialSpeech(t, lang) },
            { t -> onFinalSpeech(t, lang) },
            { msg -> showStatus(msg, 4500) },
            { lv -> onAudioLevel(lv) }
        )
        if (g.start()) {
            seg = g
            beginAudioUi("Online")
            showStatus("Suara aktif (online, mikrofon). Putar videonya lewat speaker.", 3500)
        }
        updateRing()
    }

    // ---- Offline (Vosk) ----
    private fun startOffline() {
        val info = VoskModels.info(Config.sttLang)
        if (info == null) {
            showStatus("Bahasa ini belum didukung mode offline. Pilih Inggris, Jepang, Korea, Mandarin, Spanyol, atau Prancis.", 6000)
            return
        }
        if (Config.sttLang == "auto") toast("Mode offline tidak bisa mendeteksi bahasa, memakai Inggris. Pilih bahasa di menu.")
        val lang = if (Config.sttLang == "auto") "en" else Config.sttLang
        if (!VoskModels.isReady(this, info)) {
            voskBusy = true
            showStatus("Mengunduh model suara ${info.label} (${info.mb} MB)…")
            Thread {
                var err: String? = null
                try {
                    VoskModels.download(this, info) { p ->
                        main.post { if (alive) showStatus("Mengunduh model ${info.label}… $p%") }
                    }
                } catch (e: Exception) {
                    err = e.message ?: "gagal"
                }
                main.post {
                    voskBusy = false
                    if (!alive) return@post
                    hideStatus()
                    if (err != null) showStatus("Unduh model gagal: $err", 4000)
                    else loadAndStartVosk(info, lang)
                }
            }.start()
            return
        }
        loadAndStartVosk(info, lang)
    }

    private fun loadAndStartVosk(info: VoskModels.Info, lang: String) {
        if (voskModel != null && voskLang == lang) {
            startVoskCapture(voskModel!!, lang)
            return
        }
        voskBusy = true
        showStatus("Memuat model suara…")
        Thread {
            var model: Model? = null
            var err: String? = null
            try {
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                model = Model(VoskModels.dir(this, info).absolutePath)
            } catch (t: Throwable) {
                err = t.message ?: "gagal memuat"
            }
            main.post {
                voskBusy = false
                if (!alive) { runCatching { model?.close() }; return@post }
                hideStatus()
                if (model == null) {
                    showStatus("Model gagal dimuat: $err", 4000)
                } else {
                    val old = voskModel
                    voskModel = model
                    voskLang = lang
                    if (old != null) main.postDelayed({ runCatching { old.close() } }, 2000)
                    startVoskCapture(model, lang)
                }
            }
        }.start()
    }

    private fun startVoskCapture(model: Model, lang: String) {
        val mp = projection ?: return
        val sink = try {
            VoskSink(model, { t -> onPartialSpeech(t, lang) }, { t -> onFinalSpeech(t, lang) })
        } catch (t: Throwable) {
            showStatus("Mesin suara offline gagal: ${t.message}", 4000)
            return
        }
        val cap = AudioCapture(mp, sink, { msg -> main.post { if (alive) showStatus(msg, 6000) } }, { rms -> onAudioLevel(rms) }, micSource())
        if (cap.start()) {
            seg = cap
            toast("Suara aktif (offline). Putar videonya.")
            beginAudioUi("Offline")
        } else {
            sink.close()
        }
        updateRing()
    }

    private val cjkGap = Regex("(?<=[\\u3040-\\u30FF\\u3400-\\u9FFF]) +(?=[\\u3040-\\u30FF\\u3400-\\u9FFF])")

    private fun cleanSpeech(t: String, lang: String): String {
        val x = t.trim()
        return if (lang == "ja" || lang == "zh") cjkGap.replace(x, "") else x
    }

    private fun longEnough(t: String, lang: String) =
        if (lang == "ja" || lang == "zh") t.length >= 4 else t.split(" ").size >= 2

    /**
     * Teks asli sebagian tampil begitu pengenal mengeluarkannya (tiap ~100 ms). Terjemahannya memakai pola
     * "terbaru menang": begitu satu terjemahan selesai, langsung mengerjakan teks paling baru, tanpa menunggu
     * pewaktu. Jadi keterlambatan terjemahan sebatas waktu satu permintaan jaringan.
     */
    private fun onPartialSpeech(raw: String, lang: String) {
        val t = cleanSpeech(raw, lang)
        if (t.isBlank()) return
        val now = SystemClock.uptimeMillis()
        val ep = speechEpoch.get()
        if (firstPartialEp != ep) {
            firstPartialEp = ep
            val d = now - speechStartAt
            if (d in 0..6000) lastRecMs = d
        }
        postCap { setCaption(ep, t, null) }
        if (longEnough(t, lang) && t != lastPartialShown) {
            pendingP = ep to t
            kickPartial()
        }
    }

    private fun kickPartial() {
        if (!partialBusy.compareAndSet(false, true)) return
        trPartial.execute {
            try {
                while (true) {
                    val p = pendingP ?: break
                    pendingP = null
                    val ep = p.first
                    val t = p.second
                    if (ep <= finalStartedEp) continue
                    val prev = synchronized(history) { history.takeLast(2).toList() }
                    val t0 = SystemClock.uptimeMillis()
                    val idn = Translator.translateSpeech(t, prev)
                    lastTrMs = SystemClock.uptimeMillis() - t0
                    lastPartialShown = t
                    if (idn.isNotBlank() && ep > finalStartedEp)
                        postCap { if (ep > finalStartedEp) setCaption(ep, null, idn) }
                }
            } finally {
                partialBusy.set(false)
                if (pendingP != null) kickPartial()
            }
        }
    }

    private fun onFinalSpeech(raw: String, lang: String) {
        val t = cleanSpeech(raw, lang)
        if (t.isBlank()) return
        val ep = speechEpoch.getAndIncrement()
        finalStartedEp = ep
        pendingP = null
        postCap { setCaption(ep, t, null) }
        trFinal.execute {
            val prev = synchronized(history) { history.takeLast(2).toList() }
            Translator.lastError = null
            val t0 = SystemClock.uptimeMillis()
            val idn = Translator.translateSpeech(t, prev)
            lastTrMs = SystemClock.uptimeMillis() - t0
            synchronized(history) {
                history.add(t)
                if (history.size > 6) history.removeAt(0)
            }
            if (idn.isNotBlank()) {
                postCap { setCaption(ep, null, idn) }
            } else {
                val e = Translator.lastError
                if (e != null) main.post { if (alive) showStatus("Terjemahan gagal: $e", 2500) }
            }
        }
    }

    // ---- Subtitle ----
    private fun ensureCaption() {
        if (capView != null) return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(10))
            background = roundBg(0xE6000000.toInt(), dp(14).toFloat())
        }
        val inf = tv(this, "", 11f, C_ACCENT)
        inf.gravity = Gravity.CENTER
        inf.visibility = View.GONE
        box.addView(inf)
        val o = tv(this, "", 12f, C_MUTED)
        o.gravity = Gravity.CENTER
        val t = tv(this, "", 17f, C_TEXT, true)
        t.gravity = Gravity.CENTER
        t.visibility = View.GONE
        box.addView(o)
        box.addView(t)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WRAP, TYPE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
            horizontalMargin = 0.04f
            y = dp(96)
            alpha = 0.8f
        }
        wm.addView(box, lp)
        capView = box
        capOrig = o
        capIdn = t
        capInfo = inf
    }

    /** ep = nomor kalimat. orig/idn null = biarkan; "" = kosongkan. Hasil kalimat lama diabaikan. */
    private fun setCaption(ep: Int, orig: String?, idn: String?) {
        if (ep < capEpoch) return
        ensureCaption()
        if (ep > capEpoch) {
            capEpoch = ep
            capOrig?.text = ""
            capOrig?.visibility = View.GONE
            capIdn?.text = ""
            capIdn?.visibility = View.GONE
        }
        if (orig != null) {
            capOrig?.text = orig
            capOrig?.visibility = if (Config.showOrig && orig.isNotBlank()) View.VISIBLE else View.GONE
        }
        if (idn != null) {
            capIdn?.text = idn
            capIdn?.visibility = if (idn.isBlank()) View.GONE else View.VISIBLE
        }
        // Lama tampil mengikuti panjang kalimat, jadi tidak menumpuk ke ucapan berikutnya
        val n = maxOf(capOrig?.text?.length ?: 0, capIdn?.text?.length ?: 0)
        main.removeCallbacks(capHide)
        main.postDelayed(capHide, (2800L + 45L * n).coerceIn(3500L, 9000L))
    }

    private fun testCaption() {
        val ep = speechEpoch.incrementAndGet()
        setCaption(ep, "This is a subtitle test", "Ini tes subtitle. Kalau kamu melihat ini, tampilan sudah benar.")
    }

    private fun clearCaptionText() {
        capOrig?.text = ""; capOrig?.visibility = View.GONE
        capIdn?.text = ""; capIdn?.visibility = View.GONE
    }

    private fun langLabel(): String {
        val code = if ((Config.sttEngine != "whisper") && Config.sttLang == "auto") "en" else Config.sttLang
        val name = LANGS.firstOrNull { it.second == code }?.first ?: code
        return if (Config.sttLang == "auto" && (Config.sttEngine != "whisper")) "$name (pilih bahasa di menu)" else name
    }

    /** Kotak subtitle langsung tampil dengan indikator, jadi jelas apakah audio sampai atau tidak. */
    private fun beginAudioUi(engine: String) {
        audioStartAt = SystemClock.uptimeMillis()
        lastLoudAt = 0L
        speechEpoch.set(0)
        finalStartedEp = -1
        capEpoch = -1
        partialBusy.set(false)
        lastPartialTr = 0L
        lastPartialSrc = ""
        pendingP = null
        lastPartialShown = ""
        firstPartialEp = -1
        lastRecMs = 0L
        lastTrMs = 0L
        speechStartAt = 0L
        synchronized(history) { history.clear() }
        Thread { Translator.warmUp() }.start()
        audioLabel = "$engine · ${if (micSource()) "Mikrofon" else "Audio aplikasi"} · ${langLabel()}"
        ensureCaption()
        capInfo?.visibility = View.VISIBLE
        capInfo?.text = "🎧 Mendengarkan… $audioLabel. Putar videonya."
    }

    /** Dipanggil dari thread audio tiap 100 ms. */
    private fun onAudioLevel(rms: Double) {
        val now = SystemClock.uptimeMillis()
        if (rms > 150) {
            if (now - lastLoudAt > 700) speechStartAt = now
            lastLoudAt = now
        }
        if (now - lastInfoUpdate < 300) return
        lastInfoUpdate = now
        main.post { if (alive && seg != null) updateInfo(rms) }
    }

    private fun updateInfo(rms: Double) {
        val info = capInfo ?: return
        val bars = ((Math.log(1.0 + rms) / Math.log(6000.0)) * 5).toInt().coerceIn(0, 5)
        val meter = "[" + "#".repeat(bars) + "-".repeat(5 - bars) + "]"
        val since = SystemClock.uptimeMillis() - maxOf(lastLoudAt, audioStartAt)
        info.text = if (since > 6000)
            if (micSource())
                "⚠ Mikrofon tidak mendengar suara. Putar video lewat speaker dengan volume cukup keras (bukan headset)."
            else
                "⚠ Tidak ada suara dari aplikasi lain. Putar video dengan volume media menyala. " +
                    "Netflix dan sebagian aplikasi memblokir perekaman; coba sumber Mikrofon."
        else
            "🎧 $meter  $audioLabel" + latencyText()
    }

    /** Angka keterlambatan yang benar-benar terukur, supaya bisa dicek sendiri. */
    private fun latencyText(): String {
        val a = lastRecMs
        val b = lastTrMs
        if (a <= 0L && b <= 0L) return ""
        return "\n⏱ teks asli +${a}ms · terjemahan +${b}ms"
    }

    private fun hideCaption() {
        main.removeCallbacks(capHide)
        capView?.let { runCatching { wm.removeView(it) } }
        capView = null; capOrig = null; capIdn = null; capInfo = null
        capEpoch = -1
    }

    override fun onDestroy() {
        alive = false
        main.removeCallbacks(autoTick)
        seg?.stop(); seg = null
        trPartial.shutdownNow()
        trFinal.shutdownNow()
        if (started) {
            clearOverlay()
            hideStatus()
            hideCaption()
            panel?.let { runCatching { wm.removeView(it) } }
            bubble?.let { runCatching { wm.removeView(it) } }
        }
        val vm = voskModel
        voskModel = null
        if (vm != null) Thread { Thread.sleep(1500); runCatching { vm.close() } }.start()
        Ocr.release()
        synchronized(lock) { held?.close(); held = null }
        vd?.release(); reader?.close()
        runCatching { projection?.stop() }
        bgThread.quitSafely()
        super.onDestroy()
    }
}
