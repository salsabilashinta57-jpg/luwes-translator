package id.luwes.translator

/** Pelunak gaya bahasa untuk mesin gratis: mengubah kata baku yang kaku jadi lebih santai. */
object Casual {
    private val common = listOf(
        "anda" to "kamu", "saya" to "aku", "bagaimana" to "gimana", "mengapa" to "kenapa",
        "apakah" to "apa", "hanya" to "cuma", "sangat" to "banget", "tetapi" to "tapi",
        "saja" to "aja", "dapat" to "bisa"
    )
    private val chat = listOf(
        "tidak" to "nggak", "sudah" to "udah", "sedang" to "lagi", "kemudian" to "terus",
        "benar" to "bener", "tahu" to "tau"
    )

    fun apply(mode: Mode, s: String): String {
        val rules = when (mode) {
            Mode.TEKS, Mode.NOVEL -> return s
            Mode.CHAT -> common + chat
            else -> common
        }
        var out = s
        for ((formal, casual) in rules) {
            out = Regex("\\b$formal\\b", RegexOption.IGNORE_CASE).replace(out) { m ->
                if (m.value[0].isUpperCase()) casual.replaceFirstChar { it.uppercase() } else casual
            }
        }
        return out
    }
}
