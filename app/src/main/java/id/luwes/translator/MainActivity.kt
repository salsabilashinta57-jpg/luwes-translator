package id.luwes.translator

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var key: EditText
    private lateinit var model: EditText
    private lateinit var sttKey: EditText
    private lateinit var sttModel: EditText
    private lateinit var premiumBox: LinearLayout
    private lateinit var tabFree: TextView
    private lateinit var tabPro: TextView
    private lateinit var desc: TextView
    private lateinit var srcRow: OptionRow
    private lateinit var engRow: OptionRow
    private lateinit var whBox: LinearLayout
    private lateinit var sttDesc: TextView

    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private var askedMic = false

    private fun field(hint: String, value: String, secret: Boolean) = EditText(this).apply {
        this.hint = hint
        setText(value)
        setSingleLine()
        setTextColor(C_TEXT)
        setHintTextColor(C_MUTED)
        textSize = 14f
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = roundBg(0x22FFFFFF, dp(12).toFloat())
        if (secret) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun select(pro: Boolean) {
        Config.premium = pro
        tabFree.background = roundBg(if (!pro) C_ACCENT else C_SOFT, dp(22).toFloat())
        tabFree.setTextColor(if (!pro) C_DARK else C_TEXT)
        tabPro.background = roundBg(if (pro) C_ACCENT else C_SOFT, dp(22).toFloat())
        tabPro.setTextColor(if (pro) C_DARK else C_TEXT)
        premiumBox.visibility = if (pro) View.VISIBLE else View.GONE
        desc.text = if (pro)
            "Hasil paling luwes: Claude paham konteks, gaya tiap karakter, dan nuansa manga/novel. Butuh API key dan saldo."
        else
            "Tanpa API key. Teks dibaca di HP, diterjemahkan gratis, lalu ditempel di atas balon. Cocok untuk harian."
    }

    private fun refreshStt() {
        srcRow.refresh()
        engRow.refresh()
        val e = Config.sttEngine
        whBox.visibility = if (e == "whisper") View.VISIBLE else View.GONE
        val mic = Config.audioSrc == "mic" || e == "google"
        val srcNote = if (mic) " Sumber mikrofon: putar video lewat speaker, bukan headset."
        else " Sumber audio aplikasi: suara video diambil langsung (Android 10+)."
        sttDesc.text = when (e) {
            "google" ->
                "Online gratis: memakai pengenal suara Google bawaan HP (tanpa kunci, butuh internet). Hanya bisa " +
                    "mendengar lewat mikrofon. Akurasi baik; kadang terdengar bunyi \"bip\" dari sistem."
            "whisper" ->
                "Whisper: paling akurat. Daftar gratis di console.groq.com, buat API Key (gsk_...), lalu tempel di " +
                    "bawah. Kunci OpenAI (sk-...) juga bisa." + srcNote
            else ->
                "Offline: pengenalan suara berjalan di HP. Model (sekitar 40 sampai 80 MB) diunduh sekali saat " +
                    "pertama dipakai. Pilih bahasa ucapan di bawah (tidak bisa auto)." + srcNote
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = C_BG1
        window.navigationBarColor = C_BG2

        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 2)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(40), dp(18), dp(28))
        }

        // Header
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.add(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher_round) }, dp(72), dp(72))
        val ht = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
        ht.add(tv(this, "Penerjemah Luwes", 24f, C_TEXT, true))
        ht.add(tv(this, "Si beruang astronot yang siap bantu baca manga, komik, novel, chat & video ✨", 13f, C_MUTED), top = 2)
        head.add(ht, 0, WRAP, 1f)
        root.add(head)

        // Kartu mesin terjemahan
        val eng = card(this)
        eng.add(tv(this, "Mesin terjemahan", 16f, C_TEXT, true))
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabFree = pill(this, "Gratis", 0, 0) { select(false) }
        tabPro = pill(this, "Premium (Claude)", 0, 0) { select(true) }
        tabs.add(tabFree, 0, WRAP, 1f, side = 3)
        tabs.add(tabPro, 0, WRAP, 1f, side = 3)
        eng.add(tabs, top = 10)
        desc = tv(this, "", 12.5f, C_MUTED)
        eng.add(desc, top = 8)
        premiumBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        key = field("API key Anthropic (sk-ant-...)", Config.apiKey, true)
        model = field("Model", Config.model, false)
        premiumBox.add(key, top = 8)
        premiumBox.add(model, top = 8)
        premiumBox.add(tv(this, "Hemat: claude-haiku-5-5. Terbaik: claude-sonnet-5-5.", 12f, C_MUTED), top = 6)
        eng.add(premiumBox)
        root.add(eng, top = 16)
        select(Config.premium)

        // Kartu terjemah suara
        val vid = card(this)
        vid.add(tv(this, "Terjemah suara video", 16f, C_TEXT, true))
        vid.add(tv(this, "Sumber audio", 13f, C_TEXT, true), top = 10)
        srcRow = optionRow(
            this, listOf("Audio aplikasi" to "app", "Mikrofon" to "mic"),
            { Config.audioSrc }, { Config.audioSrc = it }
        ) { normalizeStt(true); refreshStt() }
        vid.add(srcRow.view, top = 6)
        vid.add(tv(this, "Mesin pengenal suara", 13f, C_TEXT, true), top = 12)
        engRow = optionRow(
            this, listOf("Offline" to "offline", "Online gratis" to "google", "Whisper (kunci)" to "whisper"),
            { Config.sttEngine }, { Config.sttEngine = it }
        ) { normalizeStt(false); refreshStt() }
        vid.add(engRow.view, top = 6)
        sttDesc = tv(this, "", 12.5f, C_MUTED)
        vid.add(sttDesc, top = 8)
        whBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sttKey = field("Kunci Whisper (Groq gsk_... / OpenAI sk-...)", Config.sttKey, true)
        sttModel = field("Model (kosongkan = otomatis)", Config.sttModel, false)
        whBox.add(sttKey, top = 8)
        whBox.add(sttModel, top = 8)
        vid.add(whBox)
        refreshStt()
        vid.add(tv(this, "Bahasa ucapan di video", 13f, C_TEXT, true), top = 12)
        vid.add(langChips(this), top = 6)
        vid.add(tv(this, "Tunda subtitle", 13f, C_TEXT, true), top = 12)
        vid.add(
            optionRow(
                this,
                listOf("Langsung" to "0", "0,2 dtk" to "200", "0,4 dtk" to "400", "0,7 dtk" to "700", "1 dtk" to "1000"),
                { Config.subDelayMs.toString() }, { Config.subDelayMs = it.toInt() }
            ).view, top = 6
        )
        vid.add(
            tv(this, "Pakai 0,2 sampai 0,4 dtk bila suara headset Bluetooth terdengar lebih lambat dari subtitle.", 12f, C_MUTED),
            top = 6
        )
        vid.add(
            tv(this, "Mode offline mendukung Inggris, Jepang, Korea, Mandarin, Spanyol, dan Prancis.", 12f, C_MUTED),
            top = 6
        )
        val origPill = pill(this, "", 0, 0) {}
        fun paintOrig() {
            origPill.text = "Tampilkan teks asli di subtitle: " + if (Config.showOrig) "Ya" else "Tidak"
            origPill.background = roundBg(if (Config.showOrig) C_ACCENT else C_SOFT, dp(22).toFloat())
            origPill.setTextColor(if (Config.showOrig) C_DARK else C_TEXT)
        }
        origPill.setOnClickListener { Config.showOrig = !Config.showOrig; paintOrig() }
        paintOrig()
        vid.add(origPill, top = 12)
        vid.add(
            tv(
                this,
                "Hanya merekam audio dari aplikasi yang mengizinkan (YouTube, browser, dll). Netflix dan sebagian " +
                    "aplikasi memblokirnya. Butuh Android 10+.", 12f, C_MUTED
            ), top = 8
        )
        root.add(vid, top = 12)

        // Kartu mode
        val md = card(this)
        md.add(tv(this, "Mode bawaan", 16f, C_TEXT, true))
        md.add(modeChips(this) {}, top = 10)
        md.add(tv(this, "Mode bisa diganti lagi kapan saja dari menu gelembung.", 12f, C_MUTED), top = 8)
        root.add(md, top = 12)

        // Tombol
        root.add(pill(this, "🚀  Luncurkan Gelembung", C_ACCENT, C_DARK) { begin() }, top = 18)
        root.add(pill(this, "Hentikan Gelembung", C_SOFT, C_TEXT) {
            stopService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "Gelembung dihentikan", Toast.LENGTH_SHORT).show()
        }, top = 10)

        // Cara pakai
        val how = card(this)
        how.add(tv(this, "Cara pakai", 16f, C_TEXT, true))
        how.add(
            tv(
                this,
                "1. Luncurkan gelembung, beri izin tampil di atas aplikasi, rekam layar, dan mikrofon.\n" +
                    "2. Ketuk beruang = terjemahkan layar. Hasil menimpa teks asli; ketuk layar untuk menutup.\n" +
                    "3. Tahan beruang = menu: ganti mode, nyalakan Otomatis atau Suara.\n" +
                    "4. Otomatis: layar diterjemahkan sendiri setiap konten berhenti berubah (cocok untuk scroll webtoon/chat).\n" +
                    "5. Suara: putar video, subtitle Indonesia muncul di bawah layar. Offline tanpa kunci, atau Whisper untuk hasil paling akurat.\n" +
                    "6. Untuk teks: seleksi teks di aplikasi mana pun lalu pilih \"Terjemah Luwes\".",
                13f, C_MUTED
            ), top = 8
        )
        root.add(how, top = 18)

        setContentView(ScrollView(this).apply {
            background = gradientBg()
            isFillViewport = true
            addView(root)
        })
    }

    private fun begin() {
        Config.apiKey = key.text.toString().trim()
        Config.model = model.text.toString().trim().ifEmpty { "claude-sonnet-5-5" }
        Config.sttKey = sttKey.text.toString().trim()
        Config.sttModel = sttModel.text.toString().trim()
        if (!askedMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askedMic = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
            Toast.makeText(this, "Izinkan mikrofon (untuk merekam audio video), lalu tekan Luncurkan lagi.", Toast.LENGTH_LONG).show()
            return
        }
        if (Config.premium && Config.apiKey.isBlank())
            Toast.makeText(this, "API key Claude kosong, memakai mesin gratis.", Toast.LENGTH_LONG).show()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Izinkan \"Tampil di atas aplikasi lain\", lalu tekan tombol lagi.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), 1)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 1 && res == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java).putExtra("code", res).putExtra("data", data)
            startForegroundService(i)
            moveTaskToBack(true)
        }
    }
}
