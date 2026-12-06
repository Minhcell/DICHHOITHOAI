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
        // Tiếng các dân tộc thiểu số ở Trung Quốc
        "bo" to "Tiếng Tây Tạng",
        "ug" to "Tiếng Duy Ngô Nhĩ (Uyghur – Tân Cương)",
        "mn" to "Tiếng Mông Cổ",
        "kk" to "Tiếng Kazakh",
        "hmn" to "Tiếng H'Mông / Miêu",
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
    /** Ngôn ngữ Whisper không nhận dạng được giọng nói (chỉ dịch văn bản gõ vào). */
    val NO_VOICE = setOf("ug", "hmn")

    fun base(code: String): String = when (code) {
        in CHINESE -> "zh"
        in NO_VOICE -> ""
        else -> code
    }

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

    private var t2sMap: Map<Char, Char> = emptyMap()

    /** Phồn thể -> giản thể. */
    fun t2s(text: String): String {
        if (t2sMap.isEmpty() && s2tMap.isNotEmpty()) t2sMap = s2tMap.entries.associate { (k, v) -> v to k }
        val sb = StringBuilder(text.length)
        for (c in text) sb.append(t2sMap[c] ?: c)
        return sb.toString()
    }

    // Từ/cụm từ khẩu ngữ Quảng Đông -> tiếng Phổ thông (để dịch offline chính xác hơn)
    private val YUE = listOf(
        "唔该" to "谢谢", "唔該" to "谢谢", "多谢" to "谢谢", "早晨" to "早上好",
        "乜嘢" to "什么", "乜野" to "什么", "咩嘢" to "什么", "点样" to "怎样", "點樣" to "怎样",
        "点解" to "为什么", "點解" to "为什么", "边个" to "谁", "邊個" to "谁", "边度" to "哪里", "邊度" to "哪里",
        "几多" to "多少", "幾多" to "多少", "几时" to "什么时候", "幾時" to "什么时候",
        "呢个" to "这个", "呢個" to "这个", "嗰个" to "那个", "嗰個" to "那个", "呢度" to "这里", "嗰度" to "那里",
        "呢啲" to "这些", "嗰啲" to "那些", "佢哋" to "他们", "我哋" to "我们", "你哋" to "你们",
        "冇问题" to "没问题", "冇問題" to "没问题", "唔使" to "不用", "唔駛" to "不用", "唔系" to "不是", "唔係" to "不是",
        "唔知" to "不知道", "唔好" to "不要", "唔得" to "不行", "得闲" to "有空", "得閒" to "有空",
        "倾偈" to "聊天", "傾偈" to "聊天", "钟意" to "喜欢", "鍾意" to "喜欢", "中意" to "喜欢",
        "而家" to "现在", "宜家" to "现在", "琴日" to "昨天", "听日" to "明天", "聽日" to "明天", "今日" to "今天",
        "揾" to "找", "搵" to "找", "睇" to "看", "俾" to "给", "畀" to "给", "攞" to "拿", "嚟" to "来", "咗" to "了",
        "喺" to "在", "系" to "是", "係" to "是", "嘅" to "的", "唔" to "不", "冇" to "没有", "佢" to "他",
        "哋" to "们", "嘢" to "东西", "啲" to "些", "咁" to "这么", "嗰" to "那", "乜" to "什么", "咩" to "什么",
        "靓" to "漂亮", "靚" to "漂亮", "食饭" to "吃饭", "食飯" to "吃饭", "饮" to "喝", "飲" to "喝",
        "返工" to "上班", "放工" to "下班", "返屋企" to "回家", "屋企" to "家", "识" to "会", "識" to "会",
        "噉" to "这样", "啱" to "对", "嘞" to "了", "喇" to "了", "啩" to "吧", "嘛" to "吗",
    )

    fun yueToZh(text: String): String {
        var t = text
        for ((a, b) in YUE) t = t.replace(a, b)
        return t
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
