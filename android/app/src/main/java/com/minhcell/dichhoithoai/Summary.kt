package com.minhcell.dichhoithoai

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.sqrt

data class Turn(
    val speaker: String,      // "A" | "B"
    val lang: String,
    val text: String,
    val vi: String,
    val other: String,
    val otherLang: String,
    val time: Long,
    val online: Boolean,
    val audio: FloatArray? = null,   // giọng nói gốc đã ghi (để nghe lại); null nếu nhập bằng chữ
    val emb: FloatArray? = null,     // dấu vân giọng (để xác định lại người nói)
    val dur: Float = 0f,
)

object Summary {
    private val STOP = ("và là của có không được cho với các những một này đó thì mà để khi đã đang sẽ rất " +
        "cũng như vậy nên ra vào lại về theo từ trong ngoài trên dưới bị bởi hay hoặc nhưng " +
        "tôi bạn anh chị em ông bà chúng ta mình họ nó ấy kia đây đấy nào gì sao thế à ạ ừ ờ nhé nha " +
        "nhỉ vâng dạ rồi còn chỉ đi làm biết muốn nói thể cái con người việc lúc nữa thôi luôn " +
        "rằng vì nếu tại đâu bao nhiêu mấy hơn nhất quá lắm đều cả tất mỗi từng chưa hết " +
        "ok okay xin cảm ơn chào").split(" ").toSet()

    private val WORD = Regex("[0-9A-Za-zÀ-ỹ]+")
    private fun words(s: String) = WORD.findAll(s.lowercase()).map { it.value }.toList()

    private val HM = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val HMS = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun hms(t: Long): String = HMS.format(Date(t))

    private fun keywords(texts: List<String>, k: Int = 8): List<String> {
        val cnt = HashMap<String, Int>()
        for (t in texts) {
            val ws = words(t)
            for (i in 0 until ws.size - 1) {
                val a = ws[i]; val b = ws[i + 1]
                if (a !in STOP && b !in STOP && a.length > 1 && b.length > 1) cnt["$a $b"] = (cnt["$a $b"] ?: 0) + 2
            }
            for (w in ws) if (w !in STOP && w.length > 2) cnt[w] = (cnt[w] ?: 0) + 1
        }
        val out = ArrayList<String>()
        for ((w, _) in cnt.entries.sortedByDescending { it.value }.take(40)) {
            if (out.any { w.contains(it) || it.contains(w) }) continue
            out.add(w)
            if (out.size >= k) break
        }
        return out
    }

    fun extractive(turns: List<Turn>): String {
        if (turns.isEmpty()) return "Chưa có nội dung hội thoại để tóm tắt."
        val viAll = turns.map { it.vi }.filter { it.isNotBlank() }
        val freq = HashMap<String, Int>()
        for (s in viAll) for (w in words(s)) if (w !in STOP) freq[w] = (freq[w] ?: 0) + 1
        val sb = StringBuilder("TÓM TẮT NỘI DUNG HỘI THOẠI\n\n")
        val t0 = turns.first().time; val t1 = turns.last().time
        val mins = maxOf(1L, (t1 - t0) / 60000)
        sb.append("• Thời gian: ${HM.format(Date(t0))} – ${HM.format(Date(t1))} (khoảng $mins phút), ${turns.size} lượt nói.\n")
        for (sp in turns.map { it.speaker }.distinct().sorted()) {
            val ts = turns.filter { it.speaker == sp }
            if (ts.isEmpty()) continue
            val lg = ts.groupingBy { it.lang }.eachCount().maxByOrNull { it.value }!!.key
            sb.append("• Người $sp: ${ts.size} lượt, nói ${Langs.name(lg)}.\n")
        }
        val kw = keywords(viAll)
        if (kw.isNotEmpty()) sb.append("• Từ khóa chính: ${kw.joinToString(", ")}.\n")
        sb.append("\n")
        for (sp in turns.map { it.speaker }.distinct().sorted()) {
            val ts = turns.filter { it.speaker == sp }
            if (ts.isEmpty()) continue
            val sents = ts.flatMap { Langs.splitSentences(it.vi) }
            val k = maxOf(1, minOf(6, ceil(sents.size * 0.4).toInt()))
            val scored = sents.mapIndexedNotNull { i, s ->
                val ws = words(s).filter { it !in STOP }
                if (ws.isEmpty()) null else Triple(ws.sumOf { freq[it] ?: 0 } / sqrt(ws.size + 2.0), i, s)
            }
            val picked = scored.sortedByDescending { it.first }.take(k).sortedBy { it.second }
            sb.append("▶ NGƯỜI $sp trình bày:\n")
            for (p in picked) sb.append("   - ${p.third}\n")
            sb.append("\n")
        }
        sb.append("(Tóm tắt offline: tự trích các câu mang ý chính của từng người.)")
        return sb.toString()
    }

    fun transcript(turns: List<Turn>): String {
        val sb = StringBuilder()
        turns.forEachIndexed { i, t ->
            if (t.lang == "vi") {
                sb.append("${i + 1}. [${hms(t.time)}] Người ${t.speaker} (Tiếng Việt): ${t.text}\n")
                if (t.other.isNotBlank()) sb.append("      → ${Langs.name(t.otherLang)}: ${t.other}\n")
            } else {
                sb.append("${i + 1}. [${hms(t.time)}] Người ${t.speaker} (${Langs.name(t.lang)}): ${t.text}\n")
                sb.append("      → Tiếng Việt: ${t.vi}\n")
            }
        }
        return sb.toString()
    }

    fun gemini(turns: List<Turn>, key: String, model: String): String {
        val prompt = "Dưới đây là đoạn hội thoại giữa nhiều người (Người A, B, C…, đã có bản dịch tiếng Việt). " +
            "Hãy viết bằng tiếng Việt: 1) Tóm tắt chung 3-5 câu; 2) Ý chính của từng người (gạch đầu dòng); " +
            "3) Các thỏa thuận/việc cần làm (nếu có). " +
            "Không bịa thêm thông tin.\n\n" + transcript(turns)
        val body = JSONObject().put("contents", JSONArray().put(
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        val con = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key")
            .openConnection() as HttpURLConnection
        con.requestMethod = "POST"
        con.doOutput = true
        con.connectTimeout = 10000
        con.readTimeout = 60000
        con.setRequestProperty("Content-Type", "application/json")
        con.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val txt = con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        con.disconnect()
        val parts = JSONObject(txt).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder("TÓM TẮT NỘI DUNG HỘI THOẠI (AI online)\n\n")
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        return sb.toString().trim()
    }
}
