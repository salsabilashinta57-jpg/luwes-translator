package id.luwes.translator

import android.content.Context
import android.content.SharedPreferences

object Config {
    private lateinit var p: SharedPreferences

    fun init(c: Context) {
        p = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    }

    var apiKey: String
        get() = p.getString("key", "") ?: ""
        set(v) { p.edit().putString("key", v).apply() }

    var model: String
        get() = p.getString("model", "claude-sonnet-5-5") ?: "claude-sonnet-5-5"
        set(v) { p.edit().putString("model", v).apply() }

    var premium: Boolean
        get() = p.getBoolean("premium", false)
        set(v) { p.edit().putBoolean("premium", v).apply() }

    var mode: Mode
        get() = runCatching { Mode.valueOf(p.getString("mode", "TEKS")!!) }.getOrDefault(Mode.TEKS)
        set(v) { p.edit().putString("mode", v.name).apply() }


    var sttKey: String
        get() = p.getString("sttkey", "") ?: ""
        set(v) { p.edit().putString("sttkey", v).apply() }

    var sttModel: String
        get() = p.getString("sttmodel", "") ?: ""
        set(v) { p.edit().putString("sttmodel", v).apply() }

    var sttLang: String
        get() = p.getString("sttlang", "auto") ?: "auto"
        set(v) { p.edit().putString("sttlang", v).apply() }

    /** true = pengenal suara offline (tanpa kunci), false = Whisper (butuh kunci). */
    var sttOffline: Boolean
        get() = p.getBoolean("sttoffline", true)
        set(v) { p.edit().putBoolean("sttoffline", v).apply() }

    var showOrig: Boolean
        get() = p.getBoolean("showorig", true)
        set(v) { p.edit().putBoolean("showorig", v).apply() }

    /** Claude dipakai hanya jika Premium dipilih DAN API key terisi. Selain itu: mesin gratis. */
    val useClaude: Boolean get() = premium && apiKey.isNotBlank()
}
