package com.minhcell.dichhoithoai

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Giọng đọc tiếng Việt chuẩn (Piper vi_VN, chạy offline) – tải về 1 lần từ GitHub. */
class ViTts(private val ctx: Context) {
    companion object {
        const val URL_ZIP = "https://github.com/Minhcell/DICHHOITHOAI/releases/latest/download/GiongDocTiengViet.zip"
    }

    private var tts: OfflineTts? = null
    private val dir get() = File(ctx.filesDir, "vits-vi")

    fun installed(): Boolean = File(dir, "model.onnx").exists() && File(dir, "tokens.txt").exists() &&
        File(dir, "espeak-ng-data").isDirectory

    val sampleRate: Int get() = tts?.sampleRate() ?: 22050

    /** Tải + giải nén giọng đọc. progress(phần trăm). Chạy ở luồng nền. */
    fun download(progress: (Int) -> Unit): Boolean {
        val tmp = File(ctx.cacheDir, "vi_voice.zip")
        try {
            var url = URL(URL_ZIP)
            var con: HttpURLConnection
            var hops = 0
            while (true) {
                con = url.openConnection() as HttpURLConnection
                con.instanceFollowRedirects = false
                con.connectTimeout = 15000
                con.readTimeout = 30000
                val code = con.responseCode
                if (code in 300..399 && hops < 6) {
                    url = URL(url, con.getHeaderField("Location")); con.disconnect(); hops++; continue
                }
                if (code != 200) throw Exception("HTTP $code")
                break
            }
            val total = con.contentLengthLong
            con.inputStream.use { i ->
                tmp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != last) { last = p; progress(p) }
                        }
                    }
                }
            }
            con.disconnect()
            val out = File(ctx.filesDir, "vits-vi.tmp")
            out.deleteRecursively(); out.mkdirs()
            ZipInputStream(tmp.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val f = File(out, e.name)
                    if (!f.canonicalPath.startsWith(out.canonicalPath)) continue
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { z.copyTo(it) }
                    }
                }
            }
            synchronized(this) {
                tts?.release(); tts = null
                dir.deleteRecursively()
                out.renameTo(dir)
            }
            return installed()
        } catch (e: Exception) {
            return false
        } finally {
            tmp.delete()
        }
    }

    fun delete() {
        synchronized(this) { tts?.release(); tts = null; dir.deleteRecursively() }
    }

    @Synchronized
    private fun ensure(): Boolean {
        if (tts != null) return true
        if (!installed()) return false
        return try {
            val threads = minOf(4, maxOf(1, Runtime.getRuntime().availableProcessors() - 1))
            val cfg = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(dir, "model.onnx").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        dataDir = File(dir, "espeak-ng-data").absolutePath,
                    ),
                    numThreads = threads,
                    debug = false,
                ),
            )
            tts = OfflineTts(null, cfg)
            true
        } catch (e: Throwable) { false }
    }

    /** Tạo âm thanh tiếng Việt (PCM float, tần số = sampleRate). null nếu chưa tải giọng. */
    fun generate(text: String, speed: Float = 1.0f): FloatArray? {
        if (!ensure()) return null
        return try { synchronized(this) { tts!!.generate(text, 0, speed).samples } } catch (e: Throwable) { null }
    }
}
