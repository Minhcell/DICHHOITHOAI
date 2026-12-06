package com.minhcell.dichhoithoai

object Langs {
    // mã Whisper -> tên tiếng Việt
    val LIST: List<Pair<String, String>> = listOf(
        "vi" to "Tiếng Việt",
        "en" to "Tiếng Anh",
        "zh" to "Tiếng Trung (Phổ thông – giản thể)",
        "zh-Hant" to "Tiếng Trung (Phổ thông – phồn thể, Đài Loan)",
        "yue" to "Tiếng Quảng Đông (Hồng Kông, Quảng Châu, Ma Cao)",
        "zh-sc" to "Tiếng Trung giọng Tứ Xuyên / Tây Nam",
        "zh-db" to "Tiếng Trung giọng Đông Bắc / Bắc Kinh",
        "nan" to "Tiếng Mân Nam / Phúc Kiến (gần đúng)",
        "zh-teo" to "Tiếng Triều Châu (gần đúng)",
        "hak" to "Tiếng Khách Gia / Hakka (gần đúng)",
        "wuu" to "Tiếng Thượng Hải / tiếng Ngô (gần đúng)",
        "ja" to "Tiếng Nhật",
        "ko" to "Tiếng Hàn",
        "fr" to "Tiếng Pháp",
        "de" to "Tiếng Đức",
        "ru" to "Tiếng Nga",
        "es" to "Tiếng Tây Ban Nha",
        "pt" to "Tiếng Bồ Đào Nha",
        "it" to "Tiếng Ý",
        "th" to "Tiếng Thái",
        "lo" to "Tiếng Lào",
        "km" to "Tiếng Khmer (Campuchia)",
        "my" to "Tiếng Myanmar",
        "id" to "Tiếng Indonesia",
        "ms" to "Tiếng Mã Lai",
        "tl" to "Tiếng Philippines",
        "hi" to "Tiếng Hindi (Ấn Độ)",
        "ar" to "Tiếng Ả Rập",
        "tr" to "Tiếng Thổ Nhĩ Kỳ",
        "nl" to "Tiếng Hà Lan",
        "pl" to "Tiếng Ba Lan",
        "uk" to "Tiếng Ukraina",
        "cs" to "Tiếng Séc",
        "sv" to "Tiếng Thụy Điển",
        "da" to "Tiếng Đan Mạch",
        "fi" to "Tiếng Phần Lan",
        "no" to "Tiếng Na Uy",
        "el" to "Tiếng Hy Lạp",
        "hu" to "Tiếng Hungary",
        "ro" to "Tiếng Romania",
        "he" to "Tiếng Do Thái",
        "fa" to "Tiếng Ba Tư",
        "bn" to "Tiếng Bengal",
        "ur" to "Tiếng Urdu",
        "ta" to "Tiếng Tamil",
    )
    val CODES = LIST.map { it.first }.toSet()
    private val NAMES = LIST.toMap()

    fun name(code: String?): String = NAMES[code] ?: (code ?: "?")

    private const val VI_CHARS =
        "ăâđêôơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ" +
        "ĂÂĐÊÔƠƯẠẢẤẦẨẪẬẮẰẲẴẶẸẺẼẾỀỂỄỆỈỊỌỎỐỒỔỖỘỚỜỞỠỢỤỦỨỪỬỮỰỲỴỶỸ"

    fun looksVietnamese(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.length < 6) return false
        val vi = letters.count { VI_CHARS.indexOf(it) >= 0 }
        return vi.toDouble() / letters.length >= 0.08
    }

    val CHINESE = setOf("zh", "zh-Hant", "yue", "zh-sc", "zh-db", "nan", "zh-teo", "hak", "wuu")
    val TRAD = setOf("zh-Hant", "yue", "nan", "zh-teo", "hak")

    fun isChinese(code: String?) = code != null && code in CHINESE

    /** Mã cho Whisper / ML Kit: nhóm tiếng Trung quy về "zh". */
    fun base(code: String): String = if (code in CHINESE) "zh" else code

    /** Mã Google Translate. */
    fun google(code: String): String = when (code) {
        "zh", "zh-sc", "zh-db", "wuu" -> "zh-CN"
        "zh-Hant", "nan", "zh-teo", "hak" -> "zh-TW"
        "he" -> "iw"
        else -> code
    }

    /** Gán nhãn biến thể tiếng Trung. detected = "zh" hoặc "yue" (từ SenseVoice). */
    fun zhLabel(detected: String, fixed: String?, known: String?): String {
        for (p in listOf(fixed, known)) if (p != null && p in CHINESE && p !in setOf("zh", "yue", "zh-Hant", "zh-sc", "zh-db")) return p
        if (detected == "yue") return "yue"
        for (p in listOf(fixed, known)) if (p != null && p in setOf("zh-Hant", "zh-sc", "zh-db")) return p
        return "zh"
    }

    private var s2tMap: Map<Char, Char> = emptyMap()

    fun loadS2T(assets: android.content.res.AssetManager) {
        try {
            val d = assets.open("s2t.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            val m = HashMap<Char, Char>(d.length)
            var i = 0
            while (i + 1 < d.length) { m[d[i]] = d[i + 1]; i += 2 }
            s2tMap = m
        } catch (_: Exception) {}
    }

    /** Giản thể -> phồn thể (bảng OpenCC). */
    fun s2t(text: String): String {
        if (s2tMap.isEmpty()) return text
        val sb = StringBuilder(text.length)
        for (c in text) sb.append(s2tMap[c] ?: c)
        return sb.toString()
    }

    fun hasHan(text: String) = text.any { it in '\u4e00'..'\u9fff' }

    fun noSpace(code: String) = code in CHINESE || code in setOf("ja", "th", "lo", "km", "my")

    private val SENT = Regex("(?<=[.!?…;])\\s+|(?<=[。！？；])")

    fun splitSentences(text: String, maxChars: Int = 220): List<String> {
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        for (raw in t.split(SENT)) {
            var s = raw.trim()
            if (s.isEmpty()) continue
            while (s.length > maxChars) {
                var cut = maxOf(s.lastIndexOf(',', maxChars), s.lastIndexOf('，', maxChars),
                    s.lastIndexOf('、', maxChars), s.lastIndexOf(' ', maxChars))
                if (cut < maxChars / 3) cut = maxChars
                out.add(s.substring(0, minOf(cut + 1, s.length)).trim())
                s = s.substring(minOf(cut + 1, s.length)).trim()
            }
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}
