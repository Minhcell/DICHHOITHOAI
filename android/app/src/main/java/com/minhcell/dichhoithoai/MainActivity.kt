package com.minhcell.dichhoithoai

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    private lateinit var engine: SpeechEngine
    private lateinit var tr: Translator
    private lateinit var viTts: ViTts
    private lateinit var prefs: SharedPreferences
    private val exec = Executors.newSingleThreadExecutor()
    private val bg = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val turns = ArrayList<Turn>()
    private val pending = AtomicInteger(0)

    @Volatile private var ready = false
    @Volatile private var knownA: String? = null
    @Volatile private var lastSpeaker = "B"
    @Volatile private var manualSpeaker = "A"
    @Volatile private var busyText: String? = null
    private var lastSummary = ""

    private var tts: TextToSpeech? = null
    private var ttsReady = false

    // view
    private lateinit var spMode: Spinner
    private lateinit var spLang: Spinner
    private lateinit var spSpeaker: Spinner
    private lateinit var rowManual: LinearLayout
    private lateinit var btnA: Button
    private lateinit var btnB: Button
    private lateinit var seek: SeekBar
    private lateinit var lblSeek: TextView
    private lateinit var lblStatus: TextView
    private lateinit var meter: ProgressBar
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var btnMic: Button
    private lateinit var edInput: EditText
    private lateinit var liveBox: TextView
    private lateinit var btnPlay: Button
    private lateinit var spOut: Spinner
    private val outNames = listOf(
        "Tắt – chỉ hiện chữ",
        "Loa ngoài – mọi người cùng nghe",
        "Tai nghe chia đôi – mỗi người đeo 1 bên tai",
        "Người Việt đeo tai nghe – người nước ngoài nghe loa",
        "Người nước ngoài đeo tai nghe – người Việt nghe loa",
    )

    private val modeKeys = listOf("auto", "online", "offline")
    private val modeNames = listOf("Tự động (có mạng → online)", "Online", "Offline")
    private val langCodes = listOf("") + Langs.LIST.map { it.first }.filter { it != "vi" }
    private val langNames = listOf("🔎 Tự động nhận biết") + Langs.LIST.filter { it.first != "vi" }.map { it.second }
    private val spkKeys = listOf("voice", "lang", "alternate", "manual")
    private val spkNames = listOf("Theo giọng nói – tự nhận A, B, C… (nhiều người)", "Tự nhận theo ngôn ngữ (Việt = B)",
        "Luân phiên A ↔ B", "Chọn tay (bấm A / B)")
    private val diar = Diarizer(0.45f)
    @Volatile private var lastQuestion = false
    @Volatile private var asker = -1
    @Volatile private var lastIdx = -1
    private fun isQuestion(t: String): Boolean {
        val x = t.trim().trimEnd('"', '\'', '”', '」', '』', ')')
        return x.endsWith("?") || x.endsWith("？") || x.endsWith("吗") || x.endsWith("嗎")
    }

    /** Chế độ theo giọng: tách câu ở khoảng nghỉ ngắn để bắt được lúc đổi người nói. */
    private fun effSilence(v: Float = prefs.getFloat("silence", 0.8f)): Float =
        if ((prefs.getString("spk", "voice") ?: "voice") == "voice") minOf(v, 0.45f) else v

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (prefs.getInt("cfg_ver", 0) < 2) {   // bản cũ: chuyển sang phân người theo giọng
            prefs.edit().putString("spk", "voice").putInt("spk_thr", 45).putInt("cfg_ver", 2).apply()
        }
        engine = SpeechEngine(assets)
        engine.silenceSec = effSilence()
        tr = Translator(this)
        viTts = ViTts(this)
        Langs.loadS2T(assets)
        title = "Dịch Hội Thoại AI"
        setContentView(buildUi())
        knownA = prefs.getString("lang_a", "")?.ifEmpty { null }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        lblStatus.text = "Đang nạp mô hình nhận dạng giọng nói… (lần đầu mất vài giây)"
        exec.execute {
            try {
                engine.load()
                ui.post { lblStatus.text = "Đang nạp mô hình tiếng Trung / Quảng Đông…" }
                ui.post { lblStatus.text = "Đang nạp mô hình nhận diện giọng người nói…" }
                try { engine.loadSpk() } catch (_: Throwable) {}
                try { engine.loadZh() } catch (e: Throwable) {
                    ui.post { toast("Không nạp được mô hình tiếng Trung: ${e.message}") }
                }
                ready = true
                ui.post {
                    btnMic.isEnabled = true
                    lblStatus.text = "✅ Sẵn sàng. Bấm nút micro để bắt đầu nghe."
                }
            } catch (e: Throwable) {
                ui.post { lblStatus.text = "⚠ Lỗi nạp mô hình: ${e.message}" }
            }
        }
        ui.post(ticker)
    }

    // ------------------------------------------------------------------ giao diện
    private fun spinner(items: List<String>, sel: Int, onSel: (Int) -> Unit): Spinner {
        val s = Spinner(this)
        val ad = ArrayAdapter(this, android.R.layout.simple_spinner_item, items)
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        s.adapter = ad
        s.setSelection(sel.coerceIn(0, items.size - 1))
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onSel(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        return s
    }

    private fun label(t: String, bold: Boolean = false, size: Float = 13f): TextView =
        TextView(this).apply {
            text = t; textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#37474f"))
        }

    private fun row(vararg views: View, weights: FloatArray? = null): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        views.forEachIndexed { i, v ->
            val w = weights?.getOrNull(i) ?: 0f
            l.addView(v, LinearLayout.LayoutParams(if (w > 0) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, w))
        }
        return l
    }

    private fun roundBg(color: String, radius: Int = 10, stroke: String? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(color)); cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(2), Color.parseColor(stroke))
        }

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(8), dp(6), dp(8), dp(4))
        root.setBackgroundColor(Color.parseColor("#fafafa"))
        root.addView(label("copyright@ by Minh Hotboy", true, 13f).apply {
            gravity = Gravity.CENTER; setTextColor(Color.parseColor("#1565c0")); setPadding(0, 0, 0, dp(4))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        spMode = spinner(modeNames, modeKeys.indexOf(prefs.getString("mode", "auto") ?: "auto")) {
            prefs.edit().putString("mode", modeKeys[it]).apply()
        }
        spLang = spinner(langNames, langCodes.indexOf(prefs.getString("lang_a", "") ?: "")) {
            prefs.edit().putString("lang_a", langCodes[it]).apply()
            if (langCodes[it].isNotEmpty()) knownA = langCodes[it]
        }
        root.addView(row(label("Chế độ: "), spMode, weights = floatArrayOf(0f, 1f)))
        root.addView(row(label("Người A nói: "), spLang, label("  B: Tiếng Việt", true), weights = floatArrayOf(0f, 1f, 0f)))

        spSpeaker = spinner(spkNames, spkKeys.indexOf(prefs.getString("spk", "voice") ?: "voice")) {
            prefs.edit().putString("spk", spkKeys[it]).apply()
            engine.silenceSec = effSilence()
            rowManual.visibility = if (spkKeys[it] == "manual") View.VISIBLE else View.GONE
        }
        root.addView(row(label("Phân người nói: "), spSpeaker, weights = floatArrayOf(0f, 1f)))

        btnA = Button(this).apply { text = "NGƯỜI A ĐANG NÓI"; setOnClickListener { setManual("A") } }
        btnB = Button(this).apply { text = "NGƯỜI B ĐANG NÓI"; setOnClickListener { setManual("B") } }
        rowManual = row(btnA, btnB, weights = floatArrayOf(1f, 1f))
        rowManual.visibility = if (prefs.getString("spk", "voice") == "manual") View.VISIBLE else View.GONE
        root.addView(rowManual)
        setManual("A")

        seek = SeekBar(this).apply {
            max = 21
            progress = ((prefs.getFloat("silence", 0.8f) * 10).toInt() - 4).coerceIn(0, 21)
        }
        lblSeek = label("")
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                val v = (p + 4) / 10f
                prefs.edit().putFloat("silence", v).apply()
                engine.silenceSec = effSilence(v)
                lblSeek.text = String.format(Locale.US, "%.1f giây", v)
                prefs.edit().putFloat("silence", v).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        lblSeek.text = String.format(Locale.US, "%.1f giây", prefs.getFloat("silence", 0.8f))
        root.addView(row(label("Chốt câu khi im lặng: "), seek, lblSeek, weights = floatArrayOf(0f, 1f, 0f)))

        lblStatus = label("", true, 13f)
        meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(lblStatus)
        root.addView(meter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)))

        scroll = ScrollView(this)
        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        scroll.addView(chat)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        liveBox = TextView(this).apply {
            textSize = prefs.getInt("font", 16).toFloat()
            setTextColor(Color.parseColor("#3e2723"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundBg("#fff8e1", 10, "#ffb300")
            visibility = View.GONE
        }
        root.addView(liveBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cbLive = CheckBox(this).apply {
            text = "⚡ Dịch liên tục khi đang nói"
            isChecked = prefs.getBoolean("live", true)
            setOnCheckedChangeListener { _, c ->
                prefs.edit().putBoolean("live", c).apply()
                if (!c) liveBox.visibility = View.GONE
            }
        }
        root.addView(cbLive)

        // ---- phát bản dịch qua tai nghe Bluetooth / loa
        spOut = spinner(outNames, prefs.getInt("out_mode", 0)) {
            prefs.edit().putInt("out_mode", it).apply()
            if (it >= 2 && headsetDevice() == null) toast("Chưa thấy tai nghe – bấm 🎧 để kết nối tai nghe Bluetooth")
        }
        val bBt = Button(this).apply {
            text = "🎧"
            setOnClickListener {
                try { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                catch (_: Exception) { toast("Không mở được cài đặt Bluetooth") }
            }
        }
        root.addView(row(label("Phát bản dịch: "), spOut, bBt, weights = floatArrayOf(0f, 1f, 0f)))

        edInput = EditText(this).apply {
            hint = "Gõ câu cần dịch…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> sendText(); true }
        }
        val bSend = Button(this).apply { text = "Dịch"; setOnClickListener { sendText() } }
        root.addView(row(edInput, bSend, weights = floatArrayOf(1f, 0f)))

        btnMic = Button(this).apply {
            text = "🎙  BẮT ĐẦU NGHE"
            textSize = 16f
            setTextColor(Color.WHITE)
            background = roundBg("#1e88e5", 24)
            isEnabled = false
            setOnClickListener { toggleListen() }
        }
        val bSum = Button(this).apply {
            text = "📝 TÓM TẮT"
            setTextColor(Color.WHITE)
            background = roundBg("#43a047", 24)
            setOnClickListener { doSummary() }
        }
        btnPlay = Button(this).apply {
            text = "🔊 NGHE LẠI"
            setTextColor(Color.WHITE)
            background = roundBg("#6a1b9a", 24)
            setOnClickListener { if (playing) stopPlay() else playTurns(0, false) }
        }
        val r = row(btnMic, View(this), btnPlay, View(this), bSum, weights = floatArrayOf(1.6f, 0f, 1.2f, 0f, 1.2f))
        (r.getChildAt(1).layoutParams as LinearLayout.LayoutParams).width = dp(6)
        (r.getChildAt(3).layoutParams as LinearLayout.LayoutParams).width = dp(6)
        root.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        return root
    }

    private fun setManual(sp: String) {
        manualSpeaker = sp
        btnA.background = roundBg(if (sp == "A") "#bbdefb" else "#eeeeee", 8, if (sp == "A") "#1e88e5" else null)
        btnB.background = roundBg(if (sp == "B") "#c8e6c9" else "#eeeeee", 8, if (sp == "B") "#43a047" else null)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (engine.running) {
                meter.progress = (engine.level * 600).toInt().coerceIn(0, 100)
                val b = busyText
                val speaking = engine.speechDetected()
                val et = earlyText[engine.uttId]
                lblStatus.text = when {
                    b != null -> b
                    speaking && et != null -> "🔴 Đang nghe: $et … (dứt câu mới dịch)"
                    speaking -> "🔴 Đang nghe người nói… (chờ dứt câu mới dịch)"
                    else -> "🎙 Sẵn sàng – mời nói"
                }
                if (speaking) earlyCheck()
            } else {
                meter.progress = 0
                busyText?.let { lblStatus.text = it }
            }
            ui.postDelayed(this, 150)
        }
    }

    // ---- nhận biết ngôn ngữ SỚM khi người nói vừa bắt đầu (≈1 giây và 2,2 giây đầu)
    private val earlyExec = Executors.newSingleThreadExecutor()
    private val earlyText = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val earlyStage = HashMap<Int, Int>()
    @Volatile private var earlyRunning = false

    private val earlyLang = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val earlyLast = HashMap<Int, Float>()
    private val finalUids = java.util.Collections.synchronizedSet(HashSet<Int>())
    private var liveUid = -1

    /** Nhận biết ngôn ngữ sớm (1 giây, 2,2 giây đầu) + DỊCH LIÊN TỤC khi đang nói (~1,5 giây/lần).
     *  Khi người nói dứt câu, bản dịch đầy đủ sẽ được chốt vào hội thoại. */
    private fun earlyCheck() {
        if (earlyRunning || !ready) return
        val uid = engine.uttId
        var part = engine.partialAudio() ?: return
        val dur = part.size / SpeechEngine.SR.toFloat()
        val stage = earlyStage[uid] ?: 0
        val live = prefs.getBoolean("live", true)
        val detect = when {
            stage == 0 && dur >= 1.0f -> true
            stage == 1 && dur >= 2.2f -> true
            stage >= 2 && live && dur >= (earlyLast[uid] ?: 0f) + 1.5f -> false
            else -> return
        }
        earlyStage[uid] = stage + 1
        earlyLast[uid] = dur
        val cut = part.size > SpeechEngine.SR * 12
        if (cut) part = part.copyOfRange(part.size - SpeechEngine.SR * 12, part.size)
        earlyRunning = true
        val audio = part
        earlyExec.execute {
            try {
                var text = ""
                val lang: String
                if (detect) {
                    val r = recognize(audio, !live)
                    lang = r.first; text = r.second
                    earlyLang[uid] = lang
                    earlyText[uid] = "Người ${guessSpeaker(lang, audio)} · ${Langs.name(lang)}"
                    if (earlyText.size > 50) earlyText.clear()
                } else {
                    lang = earlyLang[uid] ?: "en"
                }
                if (live) {
                    if (text.isBlank()) text = decodeAs(audio, lang)
                    text = text.trim()
                    if (text.isNotEmpty() && uid !in finalUids) {
                        val online = useOnline()
                        val sp = guessSpeaker(lang, audio)
                        val pre = if (cut) "… " else ""
                        val body = if (lang != "vi") {
                            val vi = tr.translate(text, lang, "vi", online).first
                            "$pre$text\n🇻🇳 $pre$vi"
                        } else {
                            val tg = fixedA().ifEmpty { knownA ?: "en" }
                            val o = tr.translate(text, "vi", tg, online).first
                            "$pre$text\n→ ${Langs.name(tg)}: $pre$o"
                        }
                        ui.post {
                            if (uid !in finalUids && prefs.getBoolean("live", true)) {
                                liveUid = uid
                                liveBox.text = "🔴 Đang dịch liên tục – Người $sp (${Langs.name(lang)})\n$body"
                                liveBox.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally { earlyRunning = false }
        }
    }

    /** Nhận dạng nhanh với ngôn ngữ đã biết. */
    private fun decodeAs(samples: FloatArray, lang: String): String {
        val t = if (Langs.isChinese(lang) && engine.hasZh) engine.recognizeZh(samples).first
                else engine.recognize(samples, Langs.base(lang)).first
        return if (lang in Langs.TRAD) Langs.s2t(t) else t
    }

    private fun guessSpeaker(lang: String, audio: FloatArray? = null): String = when (spkMode()) {
        "voice" -> {
            val e = if (audio != null && audio.size > SpeechEngine.SR * 0.8) engine.embed(audio) else null
            if (e != null) Diarizer.name(diar.peek(e)) else if (engine.hasSpk) "?" else if (lang == "vi") "B" else "A"
        }
        "manual" -> manualSpeaker
        "alternate" -> if (lastSpeaker == "B") "A" else "B"
        else -> if (lang == "vi") "B" else "A"
    }

    /** Nhận biết ngôn ngữ + nhận dạng. Trả về (mã ngôn ngữ, văn bản). */
    private fun recognize(samples: FloatArray, early: Boolean): Pair<String, String> {
        val dur = samples.size / SpeechEngine.SR.toFloat()
        val fixed = fixedA()
        val ka = knownA
        var (text, lang) = engine.recognize(samples, "")
        if (lang == "yue") lang = "zh"
        val detected = lang
        if (fixed.isNotEmpty() && Langs.base(fixed).isNotEmpty()) {
            val fb = Langs.base(fixed)
            if (lang != fb && lang != "vi" && !Langs.looksVietnamese(text)) lang = fb
        } else {
            val kb = ka?.let { Langs.base(it) }?.ifEmpty { null }
            if (lang !in Langs.CODES) lang = kb ?: "en"
            else if (kb != null && lang != "vi" && lang != kb && dur < 2.0f && !Langs.looksVietnamese(text)) lang = kb
        }
        if (lang == "zh") {
            if (engine.hasZh) {
                val (t2, d) = engine.recognizeZh(samples)
                if (d in setOf("en", "ja", "ko") && !early) { text = t2; lang = d }
                else { text = t2; lang = Langs.zhLabel(if (d == "yue") "yue" else "zh", fixed.ifEmpty { null }, ka) }
            } else {
                if (!early) text = engine.recognize(samples, "zh").first
                lang = Langs.zhLabel("zh", fixed.ifEmpty { null }, ka)
            }
        } else if (!early && lang != detected) {
            text = engine.recognize(samples, lang).first
        }
        if (lang in Langs.TRAD) text = Langs.s2t(text)
        if (lang != "vi" && Langs.looksVietnamese(text)) lang = "vi"
        return lang to text
    }

    private fun setBusy(t: String?) {
        busyText = t
        if (t == null && !engine.running) ui.post { if (ready) lblStatus.text = "✅ Đã xong – sẵn sàng." }
    }

    private fun toggleListen() {
        if (!ready) return
        if (engine.running) {
            engine.stop()
            btnMic.text = "🎙  BẮT ĐẦU NGHE"
            btnMic.background = roundBg("#1e88e5", 24)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            lblStatus.text = "Đã dừng nghe."
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        engine.start({ samples, t, id -> onSegment(samples, t, id) }, { err ->
            ui.post { toast("Lỗi micro: $err"); btnMic.text = "🎙  BẮT ĐẦU NGHE"; btnMic.background = roundBg("#1e88e5", 24) }
        })
        btnMic.text = "⏹  DỪNG NGHE"
        btnMic.background = roundBg("#e53935", 24)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ------------------------------------------------------------------ xử lý
    private fun mode() = modeKeys[spMode.selectedItemPosition.coerceAtLeast(0)]
    private fun fixedA() = langCodes[spLang.selectedItemPosition.coerceAtLeast(0)]
    private fun spkMode() = spkKeys[spSpeaker.selectedItemPosition.coerceAtLeast(0)]

    private fun useOnline(): Boolean = when (mode()) {
        "online" -> true
        "offline" -> false
        else -> tr.internetOk()
    }

    private val hallu = listOf("subtitles by", "amara.org", "thanks for watching", "cảm ơn các bạn đã theo dõi",
        "hãy subscribe", "đăng ký kênh", "ghiền mì gõ", "字幕")

    private fun onSegment(samples: FloatArray, t: Long, uid: Int) {
        pending.incrementAndGet()
        exec.execute {
            try { handleAudio(samples, t, uid) } catch (e: Throwable) {
                ui.post { toast("Lỗi xử lý: ${e.message}") }
            } finally {
                if (pending.decrementAndGet() == 0) setBusy(null)
            }
        }
    }

    private fun handleAudio(samples: FloatArray, tEnd: Long, uid: Int = -1) {
        val dur = samples.size / SpeechEngine.SR.toFloat()
        setBusy(String.format(Locale.US, "Đang nhận dạng câu nói (%.1f giây)…", dur))
        val (lang, text) = recognize(samples, false)
        if (text.trim(' ', '.', ',', '!', '?', '…', '。', '，', '！', '？').isEmpty()) return
        val low = text.lowercase()
        if (low.length < 80 && hallu.any { low.contains(it) }) return
        val emb = if (spkMode() == "voice") try { engine.embed(samples) } catch (_: Throwable) { null } else null
        lastIdx = -1
        val sp = pickSpeaker(lang, emb, dur)
        val q = isQuestion(text)
        lastQuestion = q
        if (q && lastIdx >= 0) asker = lastIdx
        finishTurn(sp, lang, text, tEnd - (dur * 1000).toLong(), useOnline(), uid, samples, emb, dur)
    }

    private fun pickSpeaker(lang: String, emb: FloatArray? = null, dur: Float = 0f): String {
        val sp = when {
            spkMode() == "voice" && emb != null -> {
                diar.threshold = prefs.getInt("spk_thr", 45) / 100f
                val idx = diar.assign(emb, dur, lastQuestion, asker >= 0)
                if (asker >= 0 && idx == asker) asker = -1
                lastIdx = idx
                Diarizer.name(idx)
            }
            else -> pickSpeakerBasic(lang)
        }
        lastSpeaker = sp
        return sp
    }

    private fun pickSpeakerBasic(lang: String): String {
        val sp = when (spkMode()) {
            "manual" -> manualSpeaker
            "alternate" -> if (lastSpeaker == "B") "A" else "B"
            else -> if (lang == "vi") "B" else "A"
        }
        lastSpeaker = sp
        return sp
    }

    private fun finishTurn(sp: String, lang: String, text: String, t: Long, online: Boolean, uid: Int = -1,
                           audio: FloatArray? = null, emb: FloatArray? = null, dur: Float = 0f) {
        val fixed = fixedA()
        setBusy("Người $sp (${Langs.name(lang)}) – đang dịch…")
        val turn = if (lang != "vi") {
            knownA = lang
            val (vi, on) = tr.translate(text, lang, "vi", online)
            Turn(sp, lang, text, vi, "", "", t, on, audio, emb, dur)
        } else {
            val target = fixed.ifEmpty { knownA ?: "en" }
            val (o, on) = tr.translate(text, "vi", target, online)
            Turn(sp, lang, text, text, o, target, t, on, audio, emb, dur)
        }
        ui.post {
            if (uid >= 0) {
                finalUids.add(uid)
                if (liveUid == uid || !engine.speechDetected()) { liveBox.visibility = View.GONE; liveUid = -1 }
            }
            turns.add(turn)
            addBubble(turn, turns.size)
            autosave()
            if (prefs.getInt("out_mode", 0) != 0) speakTranslation(turn)
            else if (prefs.getBoolean("tts", false)) speak(turn)
        }
    }

    private fun sendText() {
        val t = edInput.text.toString().trim()
        if (t.isEmpty()) return
        edInput.setText("")
        val sp = if (spkMode() == "manual") manualSpeaker else if (Langs.looksVietnamese(t)) "B" else "A"
        pending.incrementAndGet()
        exec.execute {
            try {
                val fixed = fixedA()
                val ka = knownA
                val lang = when {
                    Langs.looksVietnamese(t) -> "vi"
                    Langs.hasHan(t) -> if (Langs.isChinese(fixed)) fixed else if (Langs.isChinese(ka)) ka!! else "zh"
                    else -> fixed.ifEmpty { ka ?: "en" }
                }
                lastSpeaker = sp
                finishTurn(sp, lang, t, System.currentTimeMillis(), useOnline())
            } catch (e: Throwable) {
                ui.post { toast("Lỗi: ${e.message}") }
            } finally {
                if (pending.decrementAndGet() == 0) setBusy(null)
            }
        }
    }

    // ------------------------------------------------------------------ hiển thị
    private fun addBubble(t: Turn, idx: Int) {
        val pal = mapOf("A" to Triple("#e3f2fd", "#90caf9", "#1565c0"), "B" to Triple("#e8f5e9", "#a5d6a7", "#2e7d32"),
            "C" to Triple("#fff3e0", "#ffcc80", "#e65100"), "D" to Triple("#f3e5f5", "#ce93d8", "#6a1b9a"),
            "E" to Triple("#e0f7fa", "#80deea", "#00838f"), "F" to Triple("#fce4ec", "#f48fb1", "#ad1457"))
        val (cBg, cBorder, cText) = pal[t.speaker] ?: Triple("#eceff1", "#b0bec5", "#455a64")
        val isA = t.lang != "vi"
        val fs = prefs.getInt("font", 16).toFloat()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundBg(cBg, 12, cBorder)
        }
        val head = TextView(this).apply {
            text = "Người ${t.speaker} · ${Langs.name(t.lang)} · ${Summary.hms(t.time)} · ${if (t.online) "online" else "offline"} · ${if (t.audio != null) "giọng nói" else "nhập văn bản"} · câu $idx"
            textSize = fs - 4
            setTextColor(Color.parseColor(cText))
            setTypeface(typeface, Typeface.BOLD)
        }
        box.addView(head)
        if (t.lang != "vi") {
            box.addView(TextView(this).apply { text = t.text; textSize = fs; setTextColor(Color.parseColor("#455a64")); setTextIsSelectable(true) })
            box.addView(TextView(this).apply {
                text = "🇻🇳 ${t.vi}"; textSize = fs + 1; setTextColor(Color.BLACK)
                setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(4), 0, 0); setTextIsSelectable(true)
            })
        } else {
            box.addView(TextView(this).apply {
                text = t.text; textSize = fs + 1; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD); setTextIsSelectable(true)
            })
            box.addView(TextView(this).apply {
                text = "→ ${Langs.name(t.otherLang)}: ${t.other}"; textSize = fs; setTextColor(Color.parseColor("#455a64"))
                setPadding(0, dp(4), 0, 0); setTextIsSelectable(true)
            })
        }
        val lp = LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.86).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = if (isA) Gravity.START else Gravity.END
        lp.topMargin = dp(6)
        box.addView(TextView(this).apply {
            text = "🔊 Nghe lại câu này"
            textSize = fs - 3
            setTextColor(Color.parseColor("#6a1b9a"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), dp(8), 0)
            setOnClickListener { playTurns(idx - 1, true) }
        })
        chat.addView(box, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun rerender() {
        chat.removeAllViews()
        turns.forEachIndexed { i, t -> addBubble(t, i + 1) }
    }

    // ------------------------------------------------------------------ nghe lại hội thoại
    private val playExec = Executors.newSingleThreadExecutor()
    @Volatile private var playing = false
    @Volatile private var stopReq = false
    private var playTts: TextToSpeech? = null
    @Volatile private var playTtsReady = false
    private val ttsLatches = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>()
    @Volatile private var track: android.media.AudioTrack? = null

    private fun ensurePlayTts() {
        if (playTts != null) return
        val ready = java.util.concurrent.CountDownLatch(1)
        ui.post {
            playTts = TextToSpeech(this) { st ->
                playTtsReady = st == TextToSpeech.SUCCESS
                playTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { id?.let { ttsLatches.remove(it)?.countDown() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { id?.let { ttsLatches.remove(it)?.countDown() } }
                    override fun onStop(id: String?, interrupted: Boolean) { id?.let { ttsLatches.remove(it)?.countDown() } }
                })
                ready.countDown()
            }
        }
        ready.await(8, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun ttsLocale(lang: String): Locale = when (lang) {
        "zh", "zh-sc", "zh-db", "wuu" -> Locale.SIMPLIFIED_CHINESE
        "zh-Hant", "nan", "zh-teo", "hak" -> Locale.TRADITIONAL_CHINESE
        "yue" -> Locale.forLanguageTag("yue-HK")
        "tl" -> Locale.forLanguageTag("fil-PH")
        "vi" -> Locale.forLanguageTag("vi-VN")
        else -> Locale.forLanguageTag(lang)
    }

    /** Đọc 1 câu bằng giọng máy và chờ đọc xong. */
    private fun sayBlocking(text: String, lang: String) {
        if (text.isBlank() || stopReq) return
        if (lang == "vi") {   // giọng đọc tiếng Việt chuẩn đã tải về
            val pcm = viTts.generate(text)
            if (pcm != null) { playPcm(pcm, viTts.sampleRate); return }
        }
        ensurePlayTts()
        val e = playTts ?: return
        if (!playTtsReady) return
        var loc = ttsLocale(lang)
        if (e.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE && lang == "yue") loc = Locale.TRADITIONAL_CHINESE
        if (e.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) {
            setBusy("⚠ Máy chưa có giọng đọc ${Langs.name(lang)} (Cài đặt > Chuyển văn bản thành giọng nói)")
            Thread.sleep(1200)
            return
        }
        e.language = loc
        val id = "p" + System.nanoTime()
        val latch = java.util.concurrent.CountDownLatch(1)
        ttsLatches[id] = latch
        e.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** Phát giọng nói gốc đã ghi (PCM float 16 kHz). */
    private fun playPcm(a: FloatArray, sr: Int = SpeechEngine.SR) {
        if (stopReq || a.isEmpty()) return
        val pcm = ShortArray(a.size) { (a[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() }
        val minBuf = android.media.AudioTrack.getMinBufferSize(sr, android.media.AudioFormat.CHANNEL_OUT_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT)
        @Suppress("DEPRECATION")
        val t = android.media.AudioTrack(android.media.AudioManager.STREAM_MUSIC, sr,
            android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, 8192), android.media.AudioTrack.MODE_STREAM)
        track = t
        try {
            t.play()
            var off = 0
            while (off < pcm.size && !stopReq) {
                val n = t.write(pcm, off, minOf(4096, pcm.size - off))
                if (n <= 0) break
                off += n
            }
            if (!stopReq) Thread.sleep(250)
        } finally {
            try { t.stop(); t.release() } catch (_: Throwable) {}
            track = null
        }
    }

    /** Nghe lại: câu gốc (giọng đã ghi, hoặc đọc chữ nếu nhập văn bản) rồi đến bản dịch. */
    private fun playTurns(start: Int, onlyOne: Boolean) {
        if (turns.isEmpty()) { toast("Chưa có hội thoại để nghe lại."); return }
        if (!viTts.installed() && !prefs.getBoolean("vi_voice_asked", false)) {
            prefs.edit().putBoolean("vi_voice_asked", true).apply()
            AlertDialog.Builder(this).setTitle("Giọng đọc tiếng Việt chuẩn")
                .setMessage("Tải giọng đọc tiếng Việt chuẩn (khoảng 60 MB, tải 1 lần, sau đó đọc offline) để nghe lại phát âm chuẩn hơn giọng của điện thoại?")
                .setPositiveButton("Tải ngay") { _, _ -> downloadViVoice { playTurns(start, onlyOne) } }
                .setNegativeButton("Dùng giọng điện thoại") { _, _ -> playTurns(start, onlyOne) }
                .show()
            return
        }
        stopPlay()
        val list = ArrayList(turns)
        playExec.execute {
            stopReq = false
            playing = true
            engine.muted = true
            ui.post { btnPlay.text = "⏹ DỪNG PHÁT"; btnPlay.background = roundBg("#e53935", 24) }
            try {
                val end = if (onlyOne) minOf(start + 1, list.size) else list.size
                for (i in start until end) {
                    if (stopReq) break
                    val t = list[i]
                    setBusy("🔊 Câu ${i + 1}/${list.size} – Người ${t.speaker} (${Langs.name(t.lang)}): câu gốc")
                    if (t.audio != null) playPcm(t.audio) else sayBlocking(t.text, t.lang)
                    if (stopReq) break
                    val (txt, lg) = if (t.lang != "vi") t.vi to "vi" else t.other to t.otherLang
                    if (txt.isNotBlank() && !txt.startsWith("(")) {
                        setBusy("🔊 Câu ${i + 1}/${list.size} – bản dịch ${Langs.name(lg)}")
                        sayBlocking(txt, lg)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                playing = false
                ui.postDelayed({ engine.muted = false }, 300)
                setBusy(null)
                ui.post {
                    btnPlay.text = "🔊 NGHE LẠI"; btnPlay.background = roundBg("#6a1b9a", 24)
                    if (!engine.running) lblStatus.text = if (stopReq) "⏹ Đã dừng phát." else "🔊 Đã phát xong."
                }
            }
        }
    }

    private fun stopPlay() {
        stopReq = true
        try { playTts?.stop() } catch (_: Throwable) {}
        for (l in ttsLatches.values) l.countDown()
        ttsLatches.clear()
    }

    /** Gom nhóm lại giọng nói toàn bộ hội thoại để xác định chính xác ai nói câu nào. */
    private fun recluster() {
        val idx = turns.indices.filter { turns[it].emb != null }
        if (idx.size < 2) { toast("Cần ít nhất 2 câu nói bằng giọng (chế độ 'Theo giọng nói')"); return }
        diar.threshold = prefs.getInt("spk_thr", 45) / 100f
        val labs = diar.recluster(idx.map { turns[it].emb!! }, idx.map { maxOf(turns[it].dur, 0.3f) },
            idx.map { isQuestion(turns[it].text) })
        var changed = 0
        idx.forEachIndexed { k, i ->
            val sp = Diarizer.name(labs[k])
            if (turns[i].speaker != sp) { turns[i] = turns[i].copy(speaker = sp); changed++ }
        }
        rerender(); autosave()
        toast("Đã xác định lại: ${labs.toSet().size} người nói, sửa $changed câu")
    }

    private fun downloadViVoice(after: (() -> Unit)? = null) {
        if (!tr.internetOk()) { toast("Cần kết nối mạng để tải giọng đọc tiếng Việt"); return }
        toast("Đang tải giọng đọc tiếng Việt…")
        bg.execute {
            setBusy("⬇ Đang tải giọng đọc tiếng Việt… 0%")
            val ok = viTts.download { p -> setBusy("⬇ Đang tải giọng đọc tiếng Việt… $p%") }
            setBusy(null)
            ui.post {
                toast(if (ok) "Đã tải xong giọng đọc tiếng Việt chuẩn" else "Tải giọng đọc thất bại, thử lại sau")
                if (ok) after?.invoke()
            }
        }
    }

    // ------------------------------------------------------------------ phát bản dịch qua tai nghe / loa
    private val am by lazy { getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager }

    private fun headsetDevice(): android.media.AudioDeviceInfo? {
        val types = mutableListOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET)
        if (Build.VERSION.SDK_INT >= 31) types.add(0, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
        val devs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        for (t in types) devs.firstOrNull { it.type == t }?.let { return it }
        return null
    }

    private fun speakerDevice(): android.media.AudioDeviceInfo? =
        am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    /** Đọc WAV PCM 16-bit -> (mẫu float mono, tần số). */
    private fun readWav(f: File): Pair<FloatArray, Int>? {
        return try {
            val b = f.readBytes()
            val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var pos = 12; var sr = 22050; var ch = 1; var dataOff = -1; var dataLen = 0
            while (pos + 8 <= b.size) {
                val id = String(b, pos, 4, Charsets.US_ASCII); val len = bb.getInt(pos + 4)
                if (id == "fmt ") { ch = bb.getShort(pos + 10).toInt(); sr = bb.getInt(pos + 12) }
                if (id == "data") { dataOff = pos + 8; dataLen = minOf(len, b.size - dataOff); break }
                pos += 8 + len + (len and 1)
            }
            if (dataOff < 0) return null
            val n = dataLen / 2 / ch
            val out = FloatArray(n) { i -> var s = 0f; for (c in 0 until ch) s += bb.getShort(dataOff + (i * ch + c) * 2) / 32768f; s / ch }
            out to sr
        } catch (e: Exception) { null }
    }

    /** Tạo âm thanh cho 1 câu: tiếng Việt dùng giọng chuẩn (nếu đã tải), ngôn ngữ khác dùng giọng của điện thoại. */
    private fun ttsPcm(text: String, lang: String): Pair<FloatArray, Int>? {
        if (lang == "vi") viTts.generate(text)?.let { return it to viTts.sampleRate }
        ensurePlayTts()
        val e = playTts ?: return null
        if (!playTtsReady) return null
        var loc = ttsLocale(lang)
        if (e.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE && lang == "yue") loc = Locale.TRADITIONAL_CHINESE
        if (e.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) return null
        val f = File(cacheDir, "tts_${System.nanoTime()}.wav")
        val id = "f" + System.nanoTime()
        val latch = java.util.concurrent.CountDownLatch(1)
        ttsLatches[id] = latch
        synchronized(e) {
            e.language = loc
            e.synthesizeToFile(text, Bundle(), f, id)
        }
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        val r = readWav(f)
        f.delete()
        return r
    }

    /** Phát PCM tới thiết bị chỉ định. pan: 0 = cả 2 tai, -1 = chỉ tai trái, 1 = chỉ tai phải. */
    private fun playRouted(a: FloatArray, sr: Int, pan: Int, device: android.media.AudioDeviceInfo?) {
        if (a.isEmpty()) return
        val stereo = pan != 0
        val chMask = if (stereo) android.media.AudioFormat.CHANNEL_OUT_STEREO else android.media.AudioFormat.CHANNEL_OUT_MONO
        val pcm = if (!stereo) ShortArray(a.size) { (a[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() }
        else ShortArray(a.size * 2) { j ->
            val v = (a[j / 2].coerceIn(-1f, 1f) * 32767).toInt().toShort()
            val left = j % 2 == 0
            if ((pan < 0 && left) || (pan > 0 && !left)) v else 0.toShort()
        }
        val minBuf = android.media.AudioTrack.getMinBufferSize(sr, chMask, android.media.AudioFormat.ENCODING_PCM_16BIT)
        val t = android.media.AudioTrack.Builder()
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(android.media.AudioFormat.Builder()
                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(chMask).build())
            .setBufferSizeInBytes(maxOf(minBuf, 16384))
            .setTransferMode(android.media.AudioTrack.MODE_STREAM)
            .build()
        try {
            if (device != null) t.setPreferredDevice(device)
            t.play()
            var off = 0
            while (off < pcm.size) {
                val n = t.write(pcm, off, minOf(4096, pcm.size - off))
                if (n <= 0) break
                off += n
            }
            Thread.sleep(300)
        } finally {
            try { t.stop(); t.release() } catch (_: Throwable) {}
        }
    }

    /** Đọc bản dịch của 1 câu tới đúng người nghe theo chế độ đã chọn. */
    private fun speakTranslation(turn: Turn) {
        val mode = prefs.getInt("out_mode", 0)
        val (text, lang) = if (turn.lang != "vi") turn.vi to "vi" else turn.other to turn.otherLang
        if (text.isBlank() || text.startsWith("(")) return
        val forVietnamese = lang == "vi"     // người nghe là người Việt?
        playExec.execute {
            try {
                val pcm = ttsPcm(text, lang)
                if (pcm == null) {
                    setBusy("⚠ Máy chưa có giọng đọc ${Langs.name(lang)}"); Thread.sleep(1200); setBusy(null); return@execute
                }
                val hs = headsetDevice()
                val spk = speakerDevice()
                val swap = prefs.getBoolean("swap_lr", false)
                var pan = 0
                val dev: android.media.AudioDeviceInfo? = when (mode) {
                    1 -> spk
                    2 -> { pan = if (forVietnamese != swap) -1 else 1; hs }
                    3 -> if (forVietnamese) hs else spk
                    4 -> if (forVietnamese) spk else hs
                    else -> null
                }
                val toSpeaker = dev == null || dev.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                if (toSpeaker) engine.muted = true          // loa ngoài: tạm tắt micro để không dịch lại tiếng loa
                val who = if (forVietnamese) "người Việt" else "người nói ${Langs.name(lang)}"
                val where = when {
                    pan < 0 -> "tai trái"; pan > 0 -> "tai phải"
                    toSpeaker -> "loa"; else -> "tai nghe"
                }
                setBusy("🔈 Đọc bản dịch cho $who ($where)…")
                playRouted(pcm.first, pcm.second, pan, dev)
                if (toSpeaker) ui.postDelayed({ engine.muted = false }, 250)
            } catch (_: Throwable) {
            } finally { if (pending.get() == 0) setBusy(null) }
        }
    }

    private fun speak(t: Turn) {
        val text = if (t.lang != "vi") t.vi else t.other
        val lang = if (t.lang != "vi") "vi" else t.otherLang
        if (lang == "vi" && viTts.installed()) {
            playExec.execute {
                engine.muted = true
                stopReq = false
                try { viTts.generate(text)?.let { playPcm(it, viTts.sampleRate) } } catch (_: Throwable) {}
                ui.postDelayed({ engine.muted = false }, 300)
            }
            return
        }
        val go = {
            tts?.let { e ->
                e.language = Locale.forLanguageTag(lang)
                engine.muted = true
                e.speak(text, TextToSpeech.QUEUE_ADD, null, "u" + System.currentTimeMillis())
            }
        }
        if (tts == null) {
            tts = TextToSpeech(this) { st ->
                ttsReady = st == TextToSpeech.SUCCESS
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { ui.postDelayed({ engine.muted = false }, 300) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { engine.muted = false }
                })
                if (ttsReady) ui.post { go() }
            }
        } else if (ttsReady) go()
    }

    // ------------------------------------------------------------------ tóm tắt, lưu
    private fun doSummary() {
        if (turns.isEmpty()) { toast("Chưa có nội dung hội thoại."); return }
        val list = ArrayList(turns)
        val key = prefs.getString("gemini_key", "") ?: ""
        val model = prefs.getString("gemini_model", "gemini-flash-latest") ?: "gemini-flash-latest"
        toast("Đang tóm tắt…")
        bg.execute {
            var s: String? = null
            if (key.isNotBlank() && mode() != "offline" && tr.internetOk()) {
                try { s = Summary.gemini(list, key, model) } catch (_: Exception) {}
            }
            val text = s ?: Summary.extractive(list)
            ui.post {
                lastSummary = text
                showSummary(text)
                autosave()
            }
        }
    }

    private fun showSummary(text: String) {
        val tv = TextView(this).apply {
            this.text = text; textSize = 15f; setTextIsSelectable(true); setPadding(dp(16), dp(8), dp(16), dp(8))
            setTextColor(Color.BLACK)
        }
        val sv = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this).setTitle("Tóm tắt hội thoại").setView(sv)
            .setPositiveButton("Đóng", null)
            .setNeutralButton("Sao chép") { _, _ -> copy(text) }
            .setNegativeButton("Chia sẻ") { _, _ -> share(fullText()) }
            .show()
    }

    private fun fullText(): String {
        val df = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        val sb = StringBuilder("DỊCH HỘI THOẠI AI – Biên bản hội thoại ${df.format(Date())}\n\n")
        sb.append(Summary.transcript(turns))
        if (lastSummary.isNotBlank()) sb.append("\n").append(lastSummary)
        return sb.toString()
    }

    private var sessionName: String? = null

    private fun autosave() {
        try {
            val d = File(getExternalFilesDir(null), "LichSu"); d.mkdirs()
            if (sessionName == null) sessionName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            File(d, "HoiThoai_$sessionName.txt").writeText(fullText())
        } catch (_: Exception) {}
    }

    private fun saveToDownloads() {
        if (turns.isEmpty()) { toast("Chưa có nội dung."); return }
        val name = "HoiThoai_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".txt"
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DichHoiThoai")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
                contentResolver.openOutputStream(uri)!!.use { it.write(fullText().toByteArray(Charsets.UTF_8)) }
                toast("Đã lưu: Download/DichHoiThoai/$name")
            } else {
                val d = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), ""); d.mkdirs()
                File(d, name).writeText(fullText())
                toast("Đã lưu: ${File(d, name).absolutePath}")
            }
        } catch (e: Exception) { toast("Lỗi lưu: ${e.message}") }
    }

    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("tomtat", text))
        toast("Đã sao chép")
    }

    private fun share(text: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }, "Chia sẻ hội thoại"))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ menu
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Tải gói dịch offline")
        menu.add(0, 2, 1, "Lưu hội thoại vào Download")
        menu.add(0, 3, 2, "Chia sẻ hội thoại")
        menu.add(0, 4, 3, "Cài đặt")
        menu.add(0, 5, 4, "Xóa hội thoại")
        menu.add(0, 6, 5, "Hướng dẫn")
        menu.add(0, 7, 3, "Tải giọng đọc tiếng Việt chuẩn")
        menu.add(0, 8, 0, "👥 Xác định lại người nói")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> offlinePacks()
            2 -> saveToDownloads()
            3 -> if (turns.isNotEmpty()) share(fullText())
            4 -> settings()
            5 -> AlertDialog.Builder(this).setMessage("Xóa toàn bộ hội thoại hiện tại?")
                .setPositiveButton("Xóa") { _, _ ->
                    stopPlay(); turns.clear(); chat.removeAllViews(); lastSummary = ""; sessionName = null; diar.reset(); asker = -1; lastQuestion = false
                    knownA = fixedA().ifEmpty { null }
                }.setNegativeButton("Hủy", null).show()
            6 -> AlertDialog.Builder(this).setTitle("Hướng dẫn").setMessage(HELP).setPositiveButton("OK", null).show()
            8 -> recluster()
            7 -> if (viTts.installed()) {
                AlertDialog.Builder(this).setTitle("Giọng đọc tiếng Việt")
                    .setMessage("Đã có giọng đọc tiếng Việt chuẩn trên máy (đọc offline).")
                    .setPositiveButton("Tải lại") { _, _ -> downloadViVoice() }
                    .setNeutralButton("Xóa") { _, _ -> viTts.delete(); toast("Đã xóa giọng đọc") }
                    .setNegativeButton("Đóng", null).show()
            } else downloadViVoice()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun offlinePacks() {
        val items = Langs.LIST.filter { tr.mlkitCode(it.first) != null && (!Langs.isChinese(it.first) || it.first == "zh") }
        toast("Đang kiểm tra các gói đã tải…")
        bg.execute {
            val have = items.map { tr.isDownloaded(it.first) }.toBooleanArray()
            ui.post {
                val checked = have.copyOf()
                AlertDialog.Builder(this).setTitle("Gói dịch offline (mỗi gói ~30MB, cần mạng khi tải)")
                    .setMultiChoiceItems(items.map { (if (have[items.indexOf(it)]) "✅ " else "") +
                        (if (it.first == "zh") "Tiếng Trung – gồm Phổ thông, phồn thể, Quảng Đông, giọng địa phương" else it.second) }.toTypedArray(), checked) { _, w, c -> checked[w] = c }
                    .setPositiveButton("Tải các gói đã chọn") { _, _ ->
                        if (!tr.internetOk()) { toast("Cần kết nối mạng để tải gói offline"); return@setPositiveButton }
                        val need = items.indices.filter { checked[it] && !have[it] }.map { items[it].first }.toMutableList()
                        if (!have[items.indexOfFirst { it.first == "vi" }] && "vi" !in need) need.add(0, "vi")
                        val del = items.indices.filter { !checked[it] && have[it] && items[it].first != "vi" }.map { items[it].first }
                        bg.execute {
                            del.forEach { tr.delete(it) }
                            var ok = 0
                            need.forEachIndexed { i, c ->
                                setBusy("Đang tải gói ${Langs.name(c)} (${i + 1}/${need.size})…")
                                if (tr.download(c)) ok++
                            }
                            setBusy(null)
                            ui.post { toast("Đã tải xong $ok/${need.size} gói ngôn ngữ") }
                        }
                    }
                    .setNegativeButton("Đóng", null).show()
            }
        }
    }

    private fun settings() {
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val key = EditText(this).apply {
            hint = "Khóa Gemini (không bắt buộc, để tóm tắt AI online)"
            setText(prefs.getString("gemini_key", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val model = EditText(this).apply { setText(prefs.getString("gemini_model", "gemini-flash-latest")) }
        val cbTts = CheckBox(this).apply { text = "Đọc to bản dịch (tự tắt micro khi đọc)"; isChecked = prefs.getBoolean("tts", false) }
        val font = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getInt("font", 16).toString()) }
        l.addView(label("Khóa Gemini:")); l.addView(key)
        l.addView(label("Mô hình Gemini:")); l.addView(model)
        l.addView(label("Cỡ chữ hội thoại (12–28):")); l.addView(font)
        val thr = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getInt("spk_thr", 45).toString()) }
        l.addView(label("Độ nhạy tách giọng người nói (30–75, mặc định 45; thấp = dễ gộp, cao = dễ tách):")); l.addView(thr)
        val cbSwap = CheckBox(this).apply { text = "Tai nghe chia đôi: đổi bên (người Việt tai PHẢI, người nước ngoài tai TRÁI)"; isChecked = prefs.getBoolean("swap_lr", false) }
        l.addView(cbTts)
        l.addView(cbSwap)
        AlertDialog.Builder(this).setTitle("Cài đặt").setView(l)
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit().putString("gemini_key", key.text.toString().trim())
                    .putString("gemini_model", model.text.toString().trim().ifEmpty { "gemini-flash-latest" })
                    .putBoolean("tts", cbTts.isChecked)
                    .putBoolean("swap_lr", cbSwap.isChecked)
                    .putInt("font", (font.text.toString().toIntOrNull() ?: 16).coerceIn(12, 28))
                    .putInt("spk_thr", (thr.text.toString().toIntOrNull() ?: 50).coerceIn(30, 75)).apply()
                rerender()
            }.setNegativeButton("Hủy", null).show()
    }

    override fun onDestroy() {
        engine.stop()
        tts?.shutdown()
        stopPlay()
        playTts?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val HELP = "1. Bấm 🎙 BẮT ĐẦU NGHE, đặt điện thoại giữa hai người.\n" +
            "2. Đang nói đã dịch liên tục (khung vàng, cập nhật ~1,5 giây/lần). Khi người nói dừng (mặc định 0,8 giây) hoặc ngắt hơi sau câu dài, bản dịch đầy đủ được chốt vào hội thoại – không thiếu từ.\n" +
            "3. 'Theo giọng nói' (mặc định): app nhận diện giọng từng người, tự đặt Người A, B, C… kể cả khi cùng nói 1 thứ tiếng, nhiều người cũng được. " +
            "Nếu gán nhầm, vào ⋮ → Xác định lại người nói. 'Tự nhận theo ngôn ngữ': ai nói tiếng Việt là Người B, tiếng nước ngoài là Người A. " +
            "Câu của A được dịch sang tiếng Việt; câu của B được dịch sang ngôn ngữ của A.\n" +
            "4. Chọn sẵn 'Người A nói' nếu biết trước ngôn ngữ để nhận biết chính xác hơn.\n" +
            "5. Chế độ Offline: nhận dạng giọng nói chạy trên máy; dịch offline cần tải gói ngôn ngữ 1 lần (⋮ → Tải gói dịch offline). " +
            "Tiếng Lào, Khmer, Myanmar, Tây Tạng, Duy Ngô Nhĩ, Mông Cổ, Kazakh, H'Mông chỉ dịch được khi online. " +
            "Duy Ngô Nhĩ và H'Mông chưa có mô hình nhận giọng nói – gõ chữ để dịch.\n" +
            "Tiếng Trung: tự phân biệt Phổ thông và Quảng Đông; chọn sẵn phồn thể / Mân Nam / Triều Châu / Hakka ở mục 'Người A nói' để hiển thị và dịch đúng kiểu chữ.\n" +
            "6. Bấm 📝 TÓM TẮT để tổng hợp nội dung hai người. Có khóa Gemini (miễn phí) thì tóm tắt bằng AI khi online.\n" +
            "7. ⋮ → Tải giọng đọc tiếng Việt chuẩn (1 lần, ~60 MB) để nghe lại phát âm tiếng Việt chuẩn, đọc offline.\n" +
            "Bấm 🔊 NGHE LẠI để nghe lại cả hội thoại (giọng nói gốc + đọc bản dịch), hoặc bấm '🔊 Nghe lại câu này' dưới từng câu. Câu nhập bằng chữ sẽ được đọc bằng giọng máy.\n" +
            "8. Phát bản dịch: Loa ngoài (mọi người cùng nghe); Tai nghe chia đôi (2 người mỗi người đeo 1 bên tai nghe Bluetooth – mặc định tai TRÁI là người Việt, tai PHẢI là người nước ngoài, đổi trong Cài đặt); " +
            "hoặc 1 người đeo tai nghe, người kia nghe loa. Bấm 🎧 để kết nối tai nghe Bluetooth.\n" +
            "9. Lịch sử tự lưu; ⋮ → Lưu vào Download để lấy file TXT."
    }
}
