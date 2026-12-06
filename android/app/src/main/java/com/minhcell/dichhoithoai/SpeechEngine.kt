package com.minhcell.dichhoithoai

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Thu âm + ngắt câu bằng Silero VAD + nhận dạng giọng nói Whisper (offline, sherpa-onnx).
 * Chỉ chốt câu khi người nói đã im lặng đủ lâu -> dịch trọn câu, không thiếu từ.
 */
class SpeechEngine(private val assets: AssetManager) {
    companion object {
        const val SR = 16000
    }

    private var recognizer: OfflineRecognizer? = null
    private lateinit var recConfig: OfflineRecognizerConfig
    private var currentLang = ""
    private var vad: Vad? = null

    @Volatile var level = 0f
    @Volatile var running = false
    @Volatile var muted = false
    @Volatile var silenceSec = 0.8f

    // bộ đệm vòng để lấy thêm âm thanh trước/sau câu (tránh mất từ đầu/cuối)
    private val ringSize = SR * 40
    private val ring = FloatArray(ringSize)
    @Volatile private var total = 0L   // tổng số mẫu đã nạp vào VAD
    @Volatile private var speechStart = -1L
    @Volatile var uttId = 0
    private var zhRec: OfflineRecognizer? = null
    private val zhLock = Any()
    val hasZh: Boolean get() = zhRec != null
    private val spkEx = ArrayList<SpeakerEmbeddingExtractor>()
    private val spkLock = Any()
    val hasSpk: Boolean get() = spkEx.isNotEmpty()

    /** Nạp mô hình nhận diện giọng người nói (2 mô hình kết hợp). */
    fun loadSpk() {
        for (n in listOf("speaker/eres2net.onnx", "speaker/titanet.onnx")) {
            try {
                spkEx.add(SpeakerEmbeddingExtractor(assets, SpeakerEmbeddingExtractorConfig(model = n, numThreads = 2)))
            } catch (_: Throwable) {}
        }
    }

    /** 'Dấu vân giọng' của một đoạn âm thanh. */
    fun embed(samples: FloatArray): FloatArray? {
        if (spkEx.isEmpty()) return null
        synchronized(spkLock) {
            val parts = spkEx.map { ex ->
                val st = ex.createStream()
                st.acceptWaveform(samples, SR)
                st.inputFinished()
                val v = ex.compute(st)
                st.release()
                var n = 0f; for (x in v) n += x * x
                n = sqrt(n) + 1e-9f
                val k = sqrt(spkEx.size.toFloat())
                FloatArray(v.size) { v[it] / n / k }
            }
            val out = FloatArray(parts.sumOf { it.size })
            var o = 0
            for (p in parts) { p.copyInto(out, o); o += p.size }
            return out
        }
    }

    private var thread: Thread? = null

    fun load() {
        val threads = min(4, max(1, Runtime.getRuntime().availableProcessors() - 1))
        recConfig = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = "whisper/encoder.onnx",
                    decoder = "whisper/decoder.onnx",
                    language = "",
                    task = "transcribe",
                    tailPaddings = 1000,
                ),
                tokens = "whisper/tokens.txt",
                numThreads = threads,
                debug = false,
                modelType = "whisper",
            ),
            decodingMethod = "greedy_search",
        )
        recognizer = OfflineRecognizer(assets, recConfig)
        currentLang = ""
    }

    /** Nạp SenseVoice: nhận dạng nhanh tiếng Trung Phổ thông + Quảng Đông (tự phân biệt). */
    fun loadZh() {
        val threads = min(4, max(1, Runtime.getRuntime().availableProcessors() - 1))
        val cfg = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = "sensevoice/model.onnx",
                    language = "",
                    useInverseTextNormalization = true,
                ),
                tokens = "sensevoice/tokens.txt",
                numThreads = threads,
                debug = false,
            ),
            decodingMethod = "greedy_search",
        )
        zhRec = OfflineRecognizer(assets, cfg)
    }

    /** Trả về (văn bản, "zh" | "yue" | "en" | "ja" | "ko"). */
    fun recognizeZh(samples: FloatArray): Pair<String, String> {
        val rec = zhRec ?: return "" to "zh"
        synchronized(zhLock) {
            val st = rec.createStream()
            st.acceptWaveform(samples, SR)
            rec.decode(st)
            val r = rec.getResult(st)
            st.release()
            val code = r.lang.replace("<|", "").replace("|>", "").trim().ifEmpty { "zh" }
            return r.text.trim() to code
        }
    }

    /** Âm thanh câu đang nói (để nhận biết ngôn ngữ sớm). */
    fun partialAudio(): FloatArray? {
        val st = speechStart
        val end = total
        if (st < 0 || end - st < SR / 2) return null
        val s0 = max(st, end - ringSize + 1)
        return FloatArray((end - s0).toInt()) { ring[((s0 + it) % ringSize).toInt()] }
    }

    private fun newVad(): Vad {
        val cfg = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx",
                threshold = 0.5f,
                minSilenceDuration = silenceSec,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 8.0f,   // nói liền mạch dài: chốt ở chỗ ngắt hơi để dịch liên tục
            ),
            sampleRate = SR,
            numThreads = 1,
        )
        return Vad(assets, cfg)
    }

    fun speechDetected(): Boolean = try { vad?.isSpeechDetected() ?: false } catch (e: Throwable) { false }

    /** Nhận dạng một đoạn âm thanh. lang = "" là tự nhận biết. Trả về (văn bản, mã ngôn ngữ). */
    @Synchronized
    fun recognize(samples: FloatArray, lang: String): Pair<String, String> {
        val rec = recognizer ?: return "" to lang
        if (lang != currentLang) {
            try {
                recConfig.modelConfig.whisper.language = lang
                rec.setConfig(recConfig)
                currentLang = lang
            } catch (e: Throwable) { /* giữ cấu hình cũ */ }
        }
        // Whisper (sherpa) giới hạn ~6 token/giây âm thanh -> câu nói nhanh bị cắt cụt chữ cuối.
        // Thêm khoảng lặng phía sau để nới giới hạn, tránh dịch thiếu từ.
        val padLen = minOf((samples.size * 0.6).toInt(), SR * 29 - samples.size).coerceAtLeast(0)
        val input = if (padLen > 0) samples.copyOf(samples.size + padLen) else samples
        val st = rec.createStream()
        st.acceptWaveform(input, SR)
        rec.decode(st)
        val r = rec.getResult(st)
        st.release()
        var code = r.lang.replace("<|", "").replace("|>", "").trim()
        if (code.isEmpty()) code = if (lang.isNotEmpty()) lang else "en"
        return cleanRepeats(r.text.trim()) to code
    }

    /** Bỏ đoạn lặp vô nghĩa (vd "12/12/12/12…") mà Whisper đôi khi sinh ra ở cuối câu. */
    private fun cleanRepeats(t: String): String =
        t.replace(Regex("(.{1,15}?)\\1{3,}"), "$1").trim()

    @SuppressLint("MissingPermission")
    fun start(onSegment: (FloatArray, Long, Int) -> Unit, onError: (String) -> Unit) {
        if (running) return
        running = true
        thread = Thread {
            var recorder: AudioRecord? = null
            try {
                val v = newVad()
                vad = v
                total = 0L
                val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT)
                recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SR,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, SR))
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    onError("Không mở được micro"); running = false; return@Thread
                }
                recorder.startRecording()
                val buf = ShortArray(1600)
                var lastSilence = silenceSec
                while (running) {
                    val n = recorder.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    val f = FloatArray(n)
                    var sum = 0.0
                    for (i in 0 until n) {
                        val x = buf[i] / 32768f
                        f[i] = if (muted) 0f else x
                        sum += x * x
                    }
                    level = sqrt(sum / n).toFloat()
                    if (lastSilence != silenceSec) {    // đổi thời gian chốt câu
                        lastSilence = silenceSec
                        v.flush(); drain(v, onSegment)
                        v.release()
                        vad = newVad(); total = 0L
                        continue
                    }
                    val cur = vad ?: break
                    for (i in 0 until n) ring[((total + i) % ringSize).toInt()] = f[i]
                    total += n
                    cur.acceptWaveform(f)
                    val det = cur.isSpeechDetected()
                    if (det && speechStart < 0) { speechStart = max(0L, total - (0.6f * SR).toLong()); uttId++ }
                    else if (!det && speechStart >= 0) speechStart = -1L
                    drain(cur, onSegment)
                }
                vad?.flush()
                vad?.let { drain(it, onSegment) }
            } catch (e: Throwable) {
                onError(e.message ?: e.toString())
            } finally {
                try { recorder?.stop(); recorder?.release() } catch (_: Throwable) {}
                try { vad?.release() } catch (_: Throwable) {}
                vad = null
                speechStart = -1L
                running = false
            }
        }.also { it.start() }
    }

    private fun drain(v: Vad, onSegment: (FloatArray, Long, Int) -> Unit) {
        while (!v.empty()) {
            val seg = v.front()
            v.pop()
            val segStart = seg.start.toLong()
            val pre = (0.35f * SR).toLong()
            val post = (0.25f * SR).toLong()
            val s0 = max(0L, max(total - ringSize + 1, segStart - pre))
            val s1 = min(total, segStart + seg.samples.size + post)
            val audio = if (s1 > s0 && s0 <= segStart) {
                FloatArray((s1 - s0).toInt()) { ring[((s0 + it) % ringSize).toInt()] }
            } else seg.samples
            val id = uttId
            // nếu người nói vẫn đang nói tiếp (câu dài bị chốt giữa chừng) -> bắt đầu đoạn mới
            if (v.isSpeechDetected()) { speechStart = segStart + seg.samples.size; uttId++ } else speechStart = -1L
            if (audio.size >= SR * 0.3) onSegment(audio, System.currentTimeMillis(), id)
        }
    }

    fun stop() {
        running = false
        thread?.join(1500)
        thread = null
    }
}
