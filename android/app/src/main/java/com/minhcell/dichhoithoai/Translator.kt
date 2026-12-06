package com.minhcell.dichhoithoai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Dịch online (Google, miễn phí) và offline (ML Kit trên máy, cần tải gói ngôn ngữ 1 lần). */
class Translator(private val ctx: Context) {

    private val clients = HashMap<String, com.google.mlkit.nl.translate.Translator>()
    private val modelManager = RemoteModelManager.getInstance()

    fun internetOk(): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun mlkitCode(code: String): String? = TranslateLanguage.fromLanguageTag(Langs.base(code))

    fun isDownloaded(code: String): Boolean {
        val c = mlkitCode(code) ?: return false
        return try {
            Tasks.await(modelManager.isModelDownloaded(TranslateRemoteModel.Builder(c).build()),
                20, TimeUnit.SECONDS)
        } catch (e: Exception) { false }
    }

    /** Tải gói offline (chạy ở luồng nền). */
    fun download(code: String): Boolean {
        val c = mlkitCode(code) ?: return false
        return try {
            Tasks.await(modelManager.download(TranslateRemoteModel.Builder(c).build(),
                DownloadConditions.Builder().build()), 10, TimeUnit.MINUTES)
            true
        } catch (e: Exception) { false }
    }

    fun delete(code: String) {
        val c = mlkitCode(code) ?: return
        try { Tasks.await(modelManager.deleteDownloadedModel(TranslateRemoteModel.Builder(c).build())) } catch (_: Exception) {}
    }

    /** Trả về (bản dịch, có dùng online không). Luôn gọi ở luồng nền. */
    fun translate(text: String, src: String, tgt: String, online: Boolean): Pair<String, Boolean> {
        if (text.isBlank() || src == tgt) return text to online
        if (online) {
            try { return googleSafe(text, src, tgt) to true } catch (_: Exception) {}
        }
        val off = offline(text, src, tgt)
        if (off != null) return off to false
        if (!online && internetOk()) {
            try { return googleSafe(text, src, tgt) to true } catch (_: Exception) {}
        }
        val missing = listOf(src, tgt).filter { mlkitCode(it) == null || !isDownloaded(it) }
        return if (missing.any { mlkitCode(it) == null })
            "(Ngôn ngữ ${Langs.name(missing.first())} chỉ dịch được khi có mạng)" to false
        else
            "(Chưa có gói dịch offline: ${missing.joinToString { Langs.name(it) }}. Vào ⋮ → Tải gói dịch offline)" to false
    }

    private fun offline(text: String, src: String, tgt: String): String? {
        val s = mlkitCode(src) ?: return null
        val t = mlkitCode(tgt) ?: return null
        if (!isDownloaded(src) || !isDownloaded(tgt)) return null
        // tiếng Quảng Đông: đổi khẩu ngữ sang Phổ thông + chữ giản thể trước khi dịch bằng gói "zh"
        val input = when {
            src == "yue" -> Langs.t2s(Langs.yueToZh(text))
            Langs.isChinese(src) -> Langs.t2s(text)
            else -> text
        }
        val key = "$s>$t"
        val client = clients.getOrPut(key) {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(s).setTargetLanguage(t).build())
        }
        return try {
            // dịch từng câu để không bị bỏ sót nội dung
            val parts = Langs.splitSentences(input).map { Tasks.await(client.translate(it), 60, TimeUnit.SECONDS) }
            val out = parts.joinToString(if (Langs.noSpace(tgt)) "" else " ").trim()
            if (tgt in Langs.TRAD) Langs.s2t(out) else out
        } catch (e: Exception) { null }
    }

    private fun googleSafe(text: String, src: String, tgt: String): String {
        val sl = Langs.google(src); val tl = Langs.google(tgt)
        val out = try { google(text, sl, tl) } catch (e: Exception) {
            if (sl == "yue" || tl == "yue")
                google(text, if (sl == "yue") "zh-TW" else sl, if (tl == "yue") "zh-TW" else tl)
            else throw e
        }
        return if (tl == "zh-TW" || tl == "yue") Langs.s2t(out) else out
    }

    private fun google(text: String, sl: String, tl: String): String {
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        for (s in Langs.splitSentences(text, 1500)) {
            if (sb.length + s.length > 3500) { chunks.add(sb.toString()); sb.setLength(0) }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(s)
        }
        if (sb.isNotEmpty()) chunks.add(sb.toString())
        val out = StringBuilder()
        for (c in chunks) {
            val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=" +
                sl + "&tl=" + tl + "&q=" + URLEncoder.encode(c, "UTF-8"))
            val con = url.openConnection() as HttpURLConnection
            con.connectTimeout = 6000
            con.readTimeout = 10000
            con.setRequestProperty("User-Agent", "Mozilla/5.0")
            val body = con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            con.disconnect()
            val arr = JSONArray(body).getJSONArray(0)
            for (i in 0 until arr.length()) {
                val seg = arr.optJSONArray(i) ?: continue
                if (!seg.isNull(0)) out.append(seg.optString(0))
            }
            out.append(' ')
        }
        return out.toString().trim()
    }
}
