# -*- coding: utf-8 -*-
"""Dịch Hội Thoại AI – bản PC (Windows). Dịch hội thoại 2 người, offline + online."""
import html
import json
import os
import queue
import sys
import threading
import time
import traceback

from PySide6.QtCore import Qt, QTimer, Signal, QObject
from PySide6.QtGui import QFont, QTextCursor, QIcon
from PySide6.QtWidgets import (
    QApplication, QMainWindow, QWidget, QVBoxLayout, QHBoxLayout, QLabel, QPushButton,
    QComboBox, QSlider, QProgressBar, QTextBrowser, QTextEdit, QSplitter, QLineEdit,
    QFileDialog, QMessageBox, QDialog, QFormLayout, QCheckBox, QDialogButtonBox, QGroupBox,
    QButtonGroup, QSpinBox,
)

import engine
import langs
import summary
import player

APP_NAME = "Dịch Hội Thoại AI"
VERSION = "1.0.0"
COPYRIGHT = "copyright@ by Minh Hotboy"

DEFAULT_CFG = {
    "mode": "auto",            # auto | online | offline
    "lang_a": "",              # "" = tự động
    "speaker_mode": "voice",   # voice | lang | alternate | manual
    "spk_threshold": 0.45,     # độ giống giọng để coi là cùng 1 người
    "cfg_ver": 2,
    "out_mode": 0,             # 0 tắt | 1 loa | 2 tai nghe chia đôi | 3 Việt đeo tai nghe | 4 nước ngoài đeo tai nghe
    "dev_headset": None,
    "dev_speaker": None,
    "swap_lr": False,
    "silence": 0.8,
    "device": None,
    "gemini_key": "",
    "gemini_model": "gemini-flash-latest",
    "tts": False,
    "font": 12,
    "live": True,              # dịch liên tục khi đang nói
}


def list_output_devices():
    try:
        import sounddevice as sd
        out, seen = [], set()
        for i, d in enumerate(sd.query_devices()):
            if d.get("max_output_channels", 0) > 0 and d["name"] not in seen:
                seen.add(d["name"])
                out.append((i, d["name"]))
        return out
    except Exception:
        return []


def cfg_path():
    p = os.path.join(engine.base_dir(), "config.json")
    try:
        with open(p, "a", encoding="utf-8"):
            pass
        return p
    except OSError:
        d = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "DichHoiThoai")
        os.makedirs(d, exist_ok=True)
        return os.path.join(d, "config.json")


def load_cfg():
    cfg = dict(DEFAULT_CFG)
    try:
        with open(cfg_path(), encoding="utf-8") as f:
            cfg.update(json.load(f))
    except Exception:
        pass
    if int(cfg.get("cfg_ver", 0)) < 2:     # bản cũ: chuyển sang phân người theo giọng
        cfg["speaker_mode"] = "voice"
        cfg["spk_threshold"] = 0.45
        cfg["cfg_ver"] = 2
    return cfg


def save_cfg(cfg):
    try:
        with open(cfg_path(), "w", encoding="utf-8") as f:
            json.dump(cfg, f, ensure_ascii=False, indent=2)
    except Exception:
        pass


class Bus(QObject):
    status = Signal(str)
    turn = Signal(dict)
    loaded = Signal(str)
    summary = Signal(str)
    error = Signal(str)
    early = Signal(int, str)
    live = Signal(int, str)
    play_status = Signal(str)
    voice_done = Signal()


# ------------------------------------------------------------------ Bộ xử lý
class Processor(threading.Thread):
    def __init__(self, app):
        super().__init__(daemon=True)
        self.app = app
        self.q = queue.Queue()
        self.rec = None
        self.trans = None
        self.zh = None
        self.spk = None
        self.diar = engine.Diarizer(0.5)
        self.last_question = False
        self.asker = None
        self._last_idx = None
        self.hints = {}
        self.known_a = None
        self.last_speaker = "B"
        self.manual_speaker = "A"

    def load_models(self):
        bus = self.app.bus
        md = engine.models_dir()
        msgs = []
        wp = os.path.join(md, "whisper")
        if os.path.isdir(wp):
            bus.status.emit("Đang nạp mô hình nhận dạng giọng nói…")
            try:
                self.rec = engine.Recognizer(wp)
            except Exception as e:
                msgs.append("Lỗi nạp mô hình giọng nói: %s" % e)
        else:
            msgs.append("Thiếu thư mục models/whisper (nhận dạng giọng nói).")
        sp_dir = os.path.join(md, "speaker")
        if os.path.isdir(sp_dir):
            bus.status.emit("Đang nạp mô hình nhận diện giọng người nói…")
            try:
                self.spk = engine.SpeakerID(sp_dir)
            except Exception as e:
                msgs.append("Lỗi nạp mô hình nhận diện giọng: %s" % e)
        zp = os.path.join(md, "sensevoice")
        if os.path.isdir(zp):
            bus.status.emit("Đang nạp mô hình tiếng Trung / Quảng Đông…")
            try:
                self.zh = engine.ChineseASR(zp)
            except Exception as e:
                msgs.append("Lỗi nạp mô hình tiếng Trung: %s" % e)
        np_ = os.path.join(md, "nllb")
        if os.path.isdir(np_):
            bus.status.emit("Đang nạp mô hình dịch offline…")
            try:
                self.trans = engine.OfflineTranslator(np_)
            except Exception as e:
                msgs.append("Lỗi nạp mô hình dịch offline: %s" % e)
        else:
            msgs.append("Thiếu thư mục models/nllb (dịch offline) – chỉ dịch được khi online.")
        bus.loaded.emit("\n".join(msgs))

    def run(self):
        try:
            self.load_models()
        except Exception:
            self.app.bus.error.emit(traceback.format_exc())
        while True:
            item = self.q.get()
            try:
                if item[0] == "audio":
                    self.handle_audio(item[1], item[2], item[3] if len(item) > 3 else None)
                elif item[0] == "text":
                    self.handle_text(item[1], item[2], item[3])
            except Exception as e:
                self.app.bus.error.emit("Lỗi xử lý: %s" % e)
            finally:
                if self.q.empty():
                    self.app.bus.status.emit("__idle__")

    # --- tiện ích
    def use_online(self):
        m = self.app.cfg["mode"]
        if m == "online":
            return True
        if m == "offline":
            return False
        return engine.internet_ok()

    def translate(self, text, src, tgt, online):
        if src == tgt or not text:
            return text, online
        if online:
            try:
                return engine.online_translate(text, src, tgt), True
            except Exception:
                pass
        if self.trans is not None:
            try:
                return self.trans.translate(text, src, tgt), False
            except ValueError:
                pass
        if not online:
            try:
                return engine.online_translate(text, src, tgt), True
            except Exception:
                pass
        if not langs.NLLB.get(src) or not langs.NLLB.get(tgt):
            return "(%s chỉ dịch được khi có mạng)" % langs.name(src if not langs.NLLB.get(src) else tgt), False
        return "(Chưa dịch được: không có mạng và thiếu mô hình dịch offline)", False

    def pick_speaker(self, lang, emb=None, dur=0.0):
        sm = self.app.cfg["speaker_mode"]
        if sm == "voice" and emb is not None:
            self.diar.threshold = float(self.app.cfg.get("spk_threshold", 0.45))
            idx = self.diar.assign(emb, dur, self.last_question, self.asker is not None)
            if self.asker is not None and idx == self.asker:
                self.asker = None       # người hỏi nói tiếp -> hết lượt trả lời
            sp = engine.speaker_name(idx)
            self._last_idx = idx
        elif sm == "manual":
            sp = self.manual_speaker
        elif sm == "alternate":
            sp = "A" if self.last_speaker == "B" else "B"
        else:
            sp = "B" if lang == "vi" else "A"
        self.last_speaker = sp
        return sp

    def finish_turn(self, sp, lang, text, t, online, dur=0.0, uid=None, audio=None, emb=None):
        fixed = self.app.cfg["lang_a"] or None
        if lang != "vi":
            self.known_a = lang
            vi, on = self.translate(text, lang, "vi", online)
            other, other_lang = "", ""
        else:
            vi = text
            other_lang = fixed or self.known_a or "en"
            self.app.bus.status.emit("Đang dịch sang %s…" % langs.name(other_lang))
            other, on = self.translate(text, "vi", other_lang, online)
        turn = dict(speaker=sp, lang=lang, text=text, vi=vi, other=other,
                    other_lang=other_lang, time=t, online=on, dur=dur, uid=uid, audio=audio, emb=emb)
        self.app.bus.turn.emit(turn)

    def recognize(self, audio, uid=None, early=False):
        """Nhận biết ngôn ngữ + nhận dạng. Trả về (mã ngôn ngữ, văn bản, xác suất)."""
        fixed = self.app.cfg["lang_a"] or None
        hint = self.hints.pop(uid, None) if (uid is not None and not early) else None
        if hint and hint[1] >= 0.85:
            probs = hint[0]          # đã nhận biết sớm khi đang nói -> bỏ qua bước dò lại
        else:
            probs = self.rec.detect(audio)
        base = engine.choose_language(probs, fixed, self.known_a)
        if base not in langs.CODES:
            base = langs.base(self.known_a) if self.known_a else "en"
        text = ""
        if base == "zh":
            if self.zh is not None:
                text, d = self.zh.transcribe(audio)
                if d in ("en", "ja", "ko") and not early:
                    lang = d
                else:
                    lang = langs.zh_label(d if d == "yue" else "zh", fixed, self.known_a)
            else:
                lang = langs.zh_label("zh", fixed, self.known_a)
                if not early:
                    text = self.rec.transcribe(audio, "zh")
        else:
            lang = base
            if not early:
                text = self.rec.transcribe(audio, lang)
        if lang in langs.TRAD:
            text = langs.s2t(text)
        if lang != "vi" and langs.looks_vietnamese(text):
            lang = "vi"
        return lang, text, probs

    def transcribe_as(self, audio, lang, fast=True):
        """Nhận dạng nhanh với ngôn ngữ đã biết (dùng cho dịch liên tục)."""
        if lang in langs.CHINESE:
            if self.zh is not None:
                text, _ = self.zh.transcribe(audio)
            else:
                text = self.rec.transcribe(audio, "zh", fast=fast)
        else:
            text = self.rec.transcribe(audio, lang, fast=fast)
        return langs.s2t(text) if lang in langs.TRAD else text

    def live_translate(self, lang, text):
        online = self.use_online()
        if lang != "vi":
            vi, _ = self.translate(text, lang, "vi", online)
            return vi, "", ""
        tgt = self.app.cfg["lang_a"] or self.known_a or "en"
        other, _ = self.translate(text, "vi", tgt, online)
        return text, other, tgt

    def handle_audio(self, audio, t, uid=None):
        if self.rec is None:
            self.app.bus.error.emit("Chưa có mô hình nhận dạng giọng nói (models/whisper).")
            return
        dur = len(audio) / engine.SR
        t0 = t - dur
        self.app.bus.status.emit("Đang nhận dạng câu nói (%.1f giây)…" % dur)
        lang, text, _ = self.recognize(audio, uid)
        if not text or len(text.strip(" .,!?…。，！？")) == 0:
            return
        if _is_hallucination(text):
            return
        online = self.use_online()
        emb = None
        if self.spk is not None and self.app.cfg["speaker_mode"] == "voice":
            try:
                emb = self.spk.embed(audio)
            except Exception:
                emb = None
        self._last_idx = None
        sp = self.pick_speaker(lang, emb, dur)
        q = is_question(text)
        self.last_question = q
        if q and self._last_idx is not None:
            self.asker = self._last_idx
        self.app.bus.status.emit("Người %s (%s) – đang dịch…" % (sp, langs.name(lang)))
        self.finish_turn(sp, lang, text, t0, online, dur, uid, audio, emb)

    def guess_speaker(self, lang, audio=None):
        sm = self.app.cfg["speaker_mode"]
        if sm == "voice":
            if self.spk is not None and audio is not None and len(audio) > engine.SR * 0.8:
                try:
                    return engine.speaker_name(self.diar.peek(self.spk.embed(audio)))
                except Exception:
                    pass
            return "?"
        if sm == "manual":
            return self.manual_speaker
        if sm == "alternate":
            return "A" if self.last_speaker == "B" else "B"
        return "B" if lang == "vi" else "A"

    def handle_text(self, sp, text, t):
        fixed = self.app.cfg["lang_a"] or None
        if langs.looks_vietnamese(text):
            lang = "vi"
        elif any("\u4e00" <= ch <= "\u9fff" for ch in text):
            lang = fixed if fixed in langs.CHINESE else (self.known_a if self.known_a in langs.CHINESE else "zh")
        else:
            lang = fixed or self.known_a or ("vi" if sp == "B" else "en")
        self.last_speaker = sp
        self.finish_turn(sp, lang, text, t, self.use_online())


def is_question(text):
    t = (text or "").strip().rstrip("\"'”」』)").lower()
    return t.endswith(("?", "？", "吗", "嗎"))


_HALLU = ("subtitles by", "amara.org", "thanks for watching", "cảm ơn các bạn đã theo dõi",
          "hãy subscribe", "đăng ký kênh", "ghiền mì gõ", "字幕")


def _is_hallucination(text):
    low = text.lower()
    return any(h in low for h in _HALLU) and len(low) < 80


# ------------------------------------------------------------------ Cửa sổ cài đặt
class SettingsDlg(QDialog):
    def __init__(self, parent, cfg):
        super().__init__(parent)
        self.setWindowTitle("Cài đặt")
        self.cfg = cfg
        lay = QFormLayout(self)
        self.key = QLineEdit(cfg.get("gemini_key", ""))
        self.key.setEchoMode(QLineEdit.Password)
        self.key.setPlaceholderText("Không bắt buộc – dùng để tóm tắt bằng AI khi online")
        self.model = QLineEdit(cfg.get("gemini_model", "gemini-flash-latest"))
        self.tts = QCheckBox("Đọc to bản dịch (cần giọng đọc cài trên Windows)")
        self.tts.setChecked(bool(cfg.get("tts")))
        self.font = QSpinBox()
        self.font.setRange(9, 24)
        self.font.setValue(int(cfg.get("font", 12)))
        lay.addRow("Khóa Gemini (miễn phí):", self.key)
        lay.addRow("Mô hình Gemini:", self.model)
        self.thr = QSpinBox()
        self.thr.setRange(30, 75)
        self.thr.setValue(int(round(float(cfg.get("spk_threshold", 0.45)) * 100)))
        self.thr.setToolTip("Thấp hơn: dễ gộp thành cùng 1 người. Cao hơn: dễ tách thành người mới.")
        lay.addRow("Cỡ chữ hội thoại:", self.font)
        lay.addRow("Độ nhạy tách giọng (30–75, mặc định 45):", self.thr)
        lay.addRow("", self.tts)
        bb = QDialogButtonBox(QDialogButtonBox.Ok | QDialogButtonBox.Cancel)
        bb.accepted.connect(self.accept)
        bb.rejected.connect(self.reject)
        lay.addRow(bb)

    def apply(self):
        self.cfg["spk_threshold"] = self.thr.value() / 100.0
        self.cfg["gemini_key"] = self.key.text().strip()
        self.cfg["gemini_model"] = self.model.text().strip() or "gemini-flash-latest"
        self.cfg["tts"] = self.tts.isChecked()
        self.cfg["font"] = self.font.value()


# ------------------------------------------------------------------ Cửa sổ chính
class Main(QMainWindow):
    def __init__(self):
        super().__init__()
        self.cfg = load_cfg()
        self.bus = Bus()
        self.turns = []
        self.listener = None
        self.busy = False
        self.ready = False
        self.tts_engine = None
        self.proc = Processor(self)
        self.setWindowTitle("%s %s" % (APP_NAME, VERSION))
        self._build_ui()
        self.bus.status.connect(self.on_status)
        self.bus.turn.connect(self.on_turn)
        self.bus.loaded.connect(self.on_loaded)
        self.bus.summary.connect(self.on_summary)
        self.bus.error.connect(self.on_error)
        self.bus.early.connect(self.on_early)
        self.bus.live.connect(self.on_live)
        self.bus.play_status.connect(self.on_play_status)
        self.bus.voice_done.connect(self.on_voice_done)
        self.player = player.Player(lambda: self.proc.use_online(), self.bus.play_status.emit, self._mute)
        self.early_lang = {}
        self.early_last = {}
        self.final_uids = set()
        self.live_uid = None
        self.early_stage = {}
        self.early_text = {}
        self.early_running = False
        self._tickn = 0
        self.proc.start()
        self.timer = QTimer(self)
        self.timer.timeout.connect(self.tick)
        self.timer.start(100)
        self._fit_screen()

    def _fit_screen(self):
        g = QApplication.primaryScreen().availableGeometry()
        w, h = int(g.width() * 0.92), int(g.height() * 0.9)
        self.resize(w, h)
        self.move(g.x() + (g.width() - w) // 2, g.y() + (g.height() - h) // 2)

    def _build_ui(self):
        root = QWidget()
        v = QVBoxLayout(root)
        v.setContentsMargins(8, 8, 8, 4)
        top = QLabel(COPYRIGHT)
        top.setAlignment(Qt.AlignCenter)
        top.setStyleSheet("color:#1565c0;font-size:13px;font-weight:bold")
        v.addWidget(top)

        # Hàng 1: điều khiển chính
        r1 = QHBoxLayout()
        self.btn_start = QPushButton("🎙  BẮT ĐẦU NGHE")
        self.btn_start.setMinimumHeight(40)
        self.btn_start.setStyleSheet("QPushButton{background:#1e88e5;color:white;font-weight:bold;"
                                     "border-radius:6px;padding:4px 16px}"
                                     "QPushButton:disabled{background:#90a4ae}")
        self.btn_start.clicked.connect(self.toggle_listen)
        self.btn_start.setEnabled(False)
        r1.addWidget(self.btn_start)

        r1.addWidget(QLabel("Chế độ:"))
        self.cb_mode = QComboBox()
        for k, t in (("auto", "Tự động (có mạng → online)"), ("online", "Online"), ("offline", "Offline")):
            self.cb_mode.addItem(t, k)
        self.cb_mode.setCurrentIndex(max(0, self.cb_mode.findData(self.cfg["mode"])))
        self.cb_mode.currentIndexChanged.connect(self.save_controls)
        r1.addWidget(self.cb_mode)

        r1.addWidget(QLabel("Ngôn ngữ người A:"))
        self.cb_lang = QComboBox()
        self.cb_lang.addItem("🔎 Tự động nhận biết", "")
        for c, n, _ in langs.LANGS:
            if c != "vi":
                self.cb_lang.addItem(n, c)
        self.cb_lang.setCurrentIndex(max(0, self.cb_lang.findData(self.cfg["lang_a"])))
        self.cb_lang.currentIndexChanged.connect(self.save_controls)
        r1.addWidget(self.cb_lang)

        r1.addWidget(QLabel("Người B: Tiếng Việt"))
        r1.addStretch(1)
        b_set = QPushButton("⚙ Cài đặt")
        b_set.clicked.connect(self.open_settings)
        r1.addWidget(b_set)
        v.addLayout(r1)

        # Hàng 2: phân người nói, ngắt câu, mic
        r2 = QHBoxLayout()
        r2.addWidget(QLabel("Phân người nói:"))
        self.cb_spk = QComboBox()
        for k, t in (("voice", "Theo giọng nói – tự nhận A, B, C… (nhiều người)"),
                     ("lang", "Tự nhận theo ngôn ngữ (Việt = B)"),
                     ("alternate", "Luân phiên A ↔ B"),
                     ("manual", "Chọn tay (bấm A / B)")):
            self.cb_spk.addItem(t, k)
        self.cb_spk.setCurrentIndex(max(0, self.cb_spk.findData(self.cfg["speaker_mode"])))
        self.cb_spk.currentIndexChanged.connect(self.save_controls)
        r2.addWidget(self.cb_spk)

        self.bA = QPushButton("Người A đang nói")
        self.bB = QPushButton("Người B đang nói")
        for b in (self.bA, self.bB):
            b.setCheckable(True)
        self.bA.setChecked(True)
        grp = QButtonGroup(self)
        grp.addButton(self.bA)
        grp.addButton(self.bB)
        grp.setExclusive(True)
        self.bA.clicked.connect(lambda: self.set_manual("A"))
        self.bB.clicked.connect(lambda: self.set_manual("B"))
        r2.addWidget(self.bA)
        r2.addWidget(self.bB)

        r2.addWidget(QLabel("  Chốt câu khi im lặng:"))
        self.sl = QSlider(Qt.Horizontal)
        self.sl.setRange(4, 25)
        self.sl.setValue(int(round(self.cfg["silence"] * 10)))
        self.sl.setFixedWidth(130)
        self.sl_lbl = QLabel()
        self.sl.valueChanged.connect(self.on_silence)
        r2.addWidget(self.sl)
        r2.addWidget(self.sl_lbl)

        self.chk_live = QCheckBox("⚡ Dịch liên tục khi đang nói")
        self.chk_live.setChecked(bool(self.cfg.get("live", True)))
        self.chk_live.toggled.connect(self.save_controls)
        r2.addWidget(self.chk_live)

        r2.addWidget(QLabel("  Micro:"))
        self.cb_dev = QComboBox()
        self.cb_dev.addItem("Mặc định", None)
        for i, n in engine.list_input_devices():
            self.cb_dev.addItem(n, i)
        idx = self.cb_dev.findData(self.cfg.get("device"))
        self.cb_dev.setCurrentIndex(max(0, idx))
        self.cb_dev.currentIndexChanged.connect(self.save_controls)
        self.cb_dev.setMaximumWidth(260)
        r2.addWidget(self.cb_dev)
        r2.addStretch(1)
        v.addLayout(r2)

        # Hàng 2b: phát bản dịch qua tai nghe Bluetooth / loa
        r2b = QHBoxLayout()
        r2b.addWidget(QLabel("Phát bản dịch:"))
        self.cb_out = QComboBox()
        for i, t in enumerate(("Tắt – chỉ hiện chữ", "Loa ngoài – mọi người cùng nghe",
                               "Tai nghe chia đôi – mỗi người đeo 1 bên tai",
                               "Người Việt đeo tai nghe – người nước ngoài nghe loa",
                               "Người nước ngoài đeo tai nghe – người Việt nghe loa")):
            self.cb_out.addItem(t, i)
        self.cb_out.setCurrentIndex(int(self.cfg.get("out_mode", 0)))
        self.cb_out.currentIndexChanged.connect(self.save_controls)
        r2b.addWidget(self.cb_out)
        r2b.addWidget(QLabel("  🎧 Tai nghe:"))
        self.cb_hs = QComboBox()
        r2b.addWidget(self.cb_hs)
        r2b.addWidget(QLabel("  🔈 Loa:"))
        self.cb_spkdev = QComboBox()
        r2b.addWidget(self.cb_spkdev)
        for cb, key in ((self.cb_hs, "dev_headset"), (self.cb_spkdev, "dev_speaker")):
            cb.addItem("Mặc định", None)
            for i, n in list_output_devices():
                cb.addItem(n, i)
            cb.setCurrentIndex(max(0, cb.findData(self.cfg.get(key))))
            cb.setMaximumWidth(230)
            cb.currentIndexChanged.connect(self.save_controls)
        self.chk_swap = QCheckBox("Đổi bên tai")
        self.chk_swap.setToolTip("Mặc định: tai TRÁI = người Việt, tai PHẢI = người nước ngoài")
        self.chk_swap.setChecked(bool(self.cfg.get("swap_lr")))
        self.chk_swap.toggled.connect(self.save_controls)
        r2b.addWidget(self.chk_swap)
        bbt = QPushButton("Kết nối Bluetooth")
        bbt.clicked.connect(lambda: os.startfile("ms-settings:bluetooth") if hasattr(os, "startfile") else None)
        r2b.addWidget(bbt)
        r2b.addStretch(1)
        v.addLayout(r2b)

        # Hàng 3: trạng thái + mức âm
        r3 = QHBoxLayout()
        self.lbl_status = QLabel("Đang khởi động…")
        self.lbl_status.setStyleSheet("color:#455a64;font-weight:bold")
        self.meter = QProgressBar()
        self.meter.setRange(0, 100)
        self.meter.setTextVisible(False)
        self.meter.setFixedWidth(180)
        self.meter.setFixedHeight(12)
        self.lbl_net = QLabel()
        r3.addWidget(self.lbl_status, 1)
        r3.addWidget(self.lbl_net)
        r3.addWidget(QLabel("Âm lượng:"))
        r3.addWidget(self.meter)
        v.addLayout(r3)

        # Vùng chính
        sp = QSplitter(Qt.Horizontal)
        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(0, 0, 0, 0)
        lv.addWidget(QLabel("<b>NỘI DUNG HỘI THOẠI (từng câu)</b>"))
        self.chat = QTextBrowser()
        self.chat.setOpenExternalLinks(False)
        self.chat.setOpenLinks(False)
        self.chat.anchorClicked.connect(self.on_anchor)
        lv.addWidget(self.chat, 1)
        self.live_box = QLabel()
        self.live_box.setWordWrap(True)
        self.live_box.setTextFormat(Qt.RichText)
        self.live_box.setStyleSheet("QLabel{background:#fff8e1;border:2px dashed #ffb300;"
                                    "border-radius:6px;padding:8px}")
        self.live_box.setVisible(False)
        lv.addWidget(self.live_box)
        ti = QHBoxLayout()
        self.cb_type_sp = QComboBox()
        for x in "ABCDEF":
            self.cb_type_sp.addItem("Người " + x, x)
        self.ed = QLineEdit()
        self.ed.setPlaceholderText("Hoặc gõ câu cần dịch rồi nhấn Enter…")
        self.ed.returnPressed.connect(self.send_text)
        bsend = QPushButton("Dịch")
        bsend.clicked.connect(self.send_text)
        ti.addWidget(self.cb_type_sp)
        ti.addWidget(self.ed, 1)
        ti.addWidget(bsend)
        lv.addLayout(ti)
        sp.addWidget(left)

        right = QWidget()
        rv = QVBoxLayout(right)
        rv.setContentsMargins(0, 0, 0, 0)
        rv.addWidget(QLabel("<b>TÓM TẮT NỘI DUNG HỘI THOẠI</b>"))
        self.sum = QTextEdit()
        self.sum.setPlaceholderText("Bấm 'Tóm tắt' để tổng hợp nội dung hội thoại…")
        rv.addWidget(self.sum, 1)
        rb = QHBoxLayout()
        rp = QHBoxLayout()
        self.btn_play = QPushButton("🔊 NGHE LẠI HỘI THOẠI")
        self.btn_play.setMinimumHeight(34)
        self.btn_play.setStyleSheet("QPushButton{background:#6a1b9a;color:white;font-weight:bold;"
                                    "border-radius:6px;padding:4px 12px}")
        self.btn_play.clicked.connect(self.play_all)
        bstop = QPushButton("⏹ Dừng phát")
        bstop.setMinimumHeight(34)
        bstop.clicked.connect(self.player_stop)
        self.btn_voice = QPushButton()
        self.btn_voice.setMinimumHeight(34)
        self.btn_voice.clicked.connect(self.download_voice)
        self.update_voice_btn()
        rp.addWidget(self.btn_play, 1)
        rp.addWidget(bstop)
        rp.addWidget(self.btn_voice)
        rv.addLayout(rp)
        for text, fn in (("👥 Xác định lại người nói", self.recluster), ("📝 Tóm tắt", self.do_summary),
                         ("💾 Xuất Word", self.export_word),
                         ("📄 Xuất TXT", self.export_txt), ("🗑 Xóa hội thoại", self.clear)):
            b = QPushButton(text)
            b.clicked.connect(fn)
            rb.addWidget(b)
        rv.addLayout(rb)
        sp.addWidget(right)
        sp.setStretchFactor(0, 3)
        sp.setStretchFactor(1, 2)
        v.addWidget(sp, 1)

        self.setCentralWidget(root)
        self.on_silence(self.sl.value())
        self.apply_font()
        self.update_manual_buttons()

    # ---------------------------------------------------------- điều khiển
    def apply_font(self):
        f = QFont("Segoe UI", int(self.cfg.get("font", 12)))
        self.chat.setFont(f)
        self.sum.setFont(f)

    def on_silence(self, val):
        s = val / 10.0
        self.cfg["silence"] = s
        self.sl_lbl.setText("%.1f giây" % s)
        if self.listener:
            self.listener.seg.silence_sec = self.eff_silence()
        save_cfg(self.cfg)

    def eff_silence(self):
        """Chế độ theo giọng: tách câu ở khoảng nghỉ ngắn để bắt được lúc đổi người nói."""
        s = self.cfg["silence"]
        return min(s, 0.45) if self.cfg.get("speaker_mode") == "voice" else s

    def save_controls(self, *_):
        self.cfg["mode"] = self.cb_mode.currentData()
        self.cfg["lang_a"] = self.cb_lang.currentData()
        if hasattr(self, "cb_out"):
            self.cfg["out_mode"] = self.cb_out.currentData()
            self.cfg["dev_headset"] = self.cb_hs.currentData()
            self.cfg["dev_speaker"] = self.cb_spkdev.currentData()
            self.cfg["swap_lr"] = self.chk_swap.isChecked()
        self.cfg["speaker_mode"] = self.cb_spk.currentData()
        if self.listener:
            self.listener.seg.silence_sec = self.eff_silence()
        self.cfg["device"] = self.cb_dev.currentData()
        self.cfg["live"] = self.chk_live.isChecked()
        if not self.cfg["live"]:
            self.live_box.setVisible(False)
        if self.cfg["lang_a"]:
            self.proc.known_a = self.cfg["lang_a"]
        self.update_manual_buttons()
        save_cfg(self.cfg)

    def update_manual_buttons(self):
        manual = self.cb_spk.currentData() == "manual"
        self.bA.setVisible(manual)
        self.bB.setVisible(manual)

    def set_manual(self, sp):
        self.proc.manual_speaker = sp
        self.cb_type_sp.setCurrentIndex(0 if sp == "A" else 1)

    def keyPressEvent(self, e):
        # Phím tắt: F1 = người A, F2 = người B, F5 = bắt đầu/dừng
        if e.key() == Qt.Key_F1:
            self.bA.setChecked(True)
            self.set_manual("A")
        elif e.key() == Qt.Key_F2:
            self.bB.setChecked(True)
            self.set_manual("B")
        elif e.key() == Qt.Key_F5:
            self.toggle_listen()
        else:
            super().keyPressEvent(e)

    def open_settings(self):
        d = SettingsDlg(self, self.cfg)
        if d.exec():
            d.apply()
            save_cfg(self.cfg)
            self.apply_font()
            self.rerender()

    def toggle_listen(self):
        if not self.ready:
            return
        if self.listener:
            self.listener.stop()
            self.listener = None
            self.btn_start.setText("🎙  BẮT ĐẦU NGHE")
            self.btn_start.setStyleSheet(self.btn_start.styleSheet().replace("#e53935", "#1e88e5"))
            self.lbl_status.setText("Đã dừng nghe.")
            return
        try:
            vad_path = os.path.join(engine.models_dir(), "silero_vad.onnx")
            vad = engine.SileroVAD(vad_path) if os.path.isfile(vad_path) else engine.EnergyVAD()
            seg = engine.Segmenter(vad, silence_sec=self.eff_silence())
            self.listener = engine.Listener(seg, self.proc.q, self.cb_dev.currentData())
            self.listener.start()
        except Exception as e:
            self.listener = None
            QMessageBox.warning(self, APP_NAME, "Không mở được micro:\n%s" % e)
            return
        self.btn_start.setText("⏹  DỪNG NGHE")
        self.btn_start.setStyleSheet(self.btn_start.styleSheet().replace("#1e88e5", "#e53935"))

    def tick(self):
        if self.listener:
            lv = min(100, int(self.listener.level * 600))
            self.meter.setValue(lv)
            if not self.busy:
                if self.listener.speaking():
                    uid = self.listener.seg.utt_id
                    et = self.early_text.get(uid)
                    self.lbl_status.setText(("🔴 Đang nghe: " + et + " … (dứt câu mới dịch)") if et
                                            else "🔴 Đang nghe người nói… (chờ dứt câu mới dịch)")
                else:
                    self.lbl_status.setText("🎙 Sẵn sàng – mời nói")
            self._tickn += 1
            if self._tickn % 3 == 0:
                self.early_check()
        else:
            self.meter.setValue(0)

    def early_check(self):
        """Nhận biết ngôn ngữ SỚM (0,9 giây, 2,2 giây đầu) và DỊCH LIÊN TỤC khi người nói đang nói
        (cập nhật khoảng 1,5 giây/lần). Khi dứt câu, bản dịch đầy đủ, chính xác sẽ được chốt vào hội thoại."""
        if self.early_running or self.proc.rec is None or not self.listener.speaking():
            return
        uid, part = self.listener.partial()
        if part is None:
            return
        dur = len(part) / engine.SR
        stage = self.early_stage.get(uid, 0)
        live = self.cfg.get("live", True)
        if stage == 0 and dur >= 0.9 or stage == 1 and dur >= 2.2:
            detect = True
        elif stage >= 2 and live and dur >= self.early_last.get(uid, 0) + 1.5:
            detect = False
        else:
            return
        self.early_stage[uid] = stage + 1
        self.early_last[uid] = dur
        self.early_running = True
        if len(part) > engine.SR * 15:          # câu rất dài: chỉ dịch tạm 15 giây cuối
            part = part[-engine.SR * 15:]
            cut = True
        else:
            cut = False

        def run():
            try:
                text = ""
                if detect:
                    lang, text, probs = self.proc.recognize(part, early=True)
                    self.early_lang[uid] = lang
                    if stage == 1 and probs:
                        self.proc.hints[uid] = (probs, max(probs.values()))
                    sp = self.proc.guess_speaker(lang, part)
                    self.bus.early.emit(uid, "Người %s · %s" % (sp, langs.name(lang)))
                else:
                    lang = self.early_lang.get(uid, "en")
                    sp = self.proc.guess_speaker(lang, part)
                if not live:
                    return
                if not text:
                    text = self.proc.transcribe_as(part, lang, fast=True)
                text = text.strip()
                if not text or uid in self.final_uids:
                    return
                vi, other, olang = self.proc.live_translate(lang, text)
                e = html.escape
                pre = "… " if cut else ""
                head = ("<span style='color:#e65100;font-weight:bold'>🔴 Đang dịch liên tục – Người %s "
                        "(%s)</span><br>" % (sp, e(langs.name(lang))))
                if lang != "vi":
                    body = "<span style='color:#546e7a'>%s%s</span><br><b>🇻🇳 %s%s</b>" % (pre, e(text), pre, e(vi))
                else:
                    body = "<b>%s%s</b><br><span style='color:#546e7a'>→ %s: %s%s</span>" % (
                        pre, e(text), e(langs.name(olang)), pre, e(other))
                self.bus.live.emit(uid, head + body)
            except Exception:
                pass
            finally:
                self.early_running = False
        threading.Thread(target=run, daemon=True).start()

    def on_live(self, uid, html_text):
        if uid in self.final_uids or not self.cfg.get("live", True):
            return
        self.live_uid = uid
        self.live_box.setText(html_text)
        self.live_box.setVisible(True)

    def on_early(self, uid, text):
        self.early_text[uid] = text
        if len(self.early_text) > 50:
            for k in sorted(self.early_text)[:-10]:
                self.early_text.pop(k, None)
                self.early_stage.pop(k, None)

    def send_text(self):
        t = self.ed.text().strip()
        if not t or not self.ready:
            return
        self.ed.clear()
        self.busy = True
        self.lbl_status.setText("Đang dịch…")
        self.proc.q.put(("text", self.cb_type_sp.currentData(), t, time.time()))

    # ---------------------------------------------------------- tín hiệu
    def on_loaded(self, msg):
        self.ready = True
        self.btn_start.setEnabled(self.proc.rec is not None)
        net = "Tự động"
        self.lbl_status.setText("✅ Sẵn sàng. Bấm 'BẮT ĐẦU NGHE' (F5). " + net)
        if msg:
            QMessageBox.information(self, APP_NAME, msg)

    def on_status(self, s):
        if s == "__idle__":
            self.busy = False
            if not self.listener:
                self.lbl_status.setText("✅ Đã dịch xong – sẵn sàng.")
            return
        self.busy = True
        self.lbl_status.setText(s)

    def on_error(self, s):
        self.busy = False
        self.lbl_status.setText("⚠ " + s.splitlines()[-1][:150])

    def on_turn(self, t):
        uid = t.get("uid")
        if uid is not None:
            self.final_uids.add(uid)
            if self.live_uid == uid or self.live_uid is None or (self.listener and not self.listener.speaking()):
                self.live_box.setVisible(False)
                self.live_uid = None
        self.turns.append(t)
        self.append_turn_html(t)
        self.autosave()
        if int(self.cfg.get("out_mode", 0)):
            self.speak_routed(t)
        elif self.cfg.get("tts"):
            self.speak(t)

    def turn_html(self, t, idx):
        hh = time.strftime("%H:%M:%S", time.localtime(t["time"]))
        tag = "online" if t["online"] else "offline"
        pal = {"A": ("#e3f2fd", "#1e88e5"), "B": ("#e8f5e9", "#43a047"), "C": ("#fff3e0", "#ef6c00"),
               "D": ("#f3e5f5", "#8e24aa"), "E": ("#e0f7fa", "#00838f"), "F": ("#fce4ec", "#c2185b")}
        bg, border = pal.get(t["speaker"], ("#eceff1", "#546e7a"))
        align = "right" if t["lang"] == "vi" else "left"
        e = html.escape
        src = "giọng nói" if t.get("audio") is not None else "nhập văn bản"
        head = (f"<span style='color:{border};font-weight:bold'>Người {t['speaker']}</span>"
                f" <span style='color:#607d8b'>· {e(langs.name(t['lang']))} · {hh} · {tag} · {src} · câu {idx}</span>"
                f" &nbsp;<a href='play:{idx - 1}' style='color:#6a1b9a;text-decoration:none'>🔊 nghe lại</a>")
        if t["lang"] != "vi":
            body = (f"<div style='color:#37474f'>{e(t['text'])}</div>"
                    f"<div style='margin-top:4px'><b>🇻🇳 {e(t['vi'])}</b></div>")
        else:
            body = (f"<div><b>{e(t['text'])}</b></div>"
                    f"<div style='margin-top:4px;color:#37474f'>→ {e(langs.name(t['other_lang']))}: "
                    f"{e(t['other'])}</div>")
        w = "88%"
        return (f"<table width='100%' cellspacing='0' cellpadding='0'><tr><td align='{align}'>"
                f"<table width='{w}' cellpadding='8' style='background:{bg};border-left:4px solid {border}'>"
                f"<tr><td>{head}<br>{body}</td></tr></table></td></tr></table><div style='height:6px'></div>")

    def append_turn_html(self, t):
        self.chat.moveCursor(QTextCursor.End)
        self.chat.insertHtml(self.turn_html(t, len(self.turns)))
        self.chat.insertHtml("<br>")
        self.chat.moveCursor(QTextCursor.End)
        self.chat.ensureCursorVisible()

    def rerender(self):
        self.chat.clear()
        for i, t in enumerate(self.turns, 1):
            self.chat.moveCursor(QTextCursor.End)
            self.chat.insertHtml(self.turn_html(t, i))
            self.chat.insertHtml("<br>")

    # ---------------------------------------------------------- nghe lại hội thoại
    def _mute(self, on):
        if self.listener:
            self.listener.muted = on

    def play_all(self):
        if not self.turns:
            self.lbl_status.setText("Chưa có hội thoại để nghe lại.")
            return
        self.player.play_turns(self.turns, 0)

    def player_stop(self):
        self.player.stop()

    def on_anchor(self, url):
        s = url.toString()
        if s.startswith("play:"):
            try:
                i = int(s[5:])
            except ValueError:
                return
            if 0 <= i < len(self.turns):
                self.player.play_turns(self.turns, i, only_one=True)

    def update_voice_btn(self):
        if player.voice_installed():
            self.btn_voice.setText("✅ Giọng tiếng Việt chuẩn")
            self.btn_voice.setToolTip("Đã có giọng đọc tiếng Việt chuẩn (offline). Bấm để tải lại.")
        else:
            self.btn_voice.setText("⬇ Tải giọng đọc tiếng Việt")
            self.btn_voice.setToolTip("Tải giọng đọc tiếng Việt chuẩn (~60 MB, 1 lần) để nghe lại phát âm chuẩn, đọc offline.")

    def download_voice(self):
        if player.voice_installed() and QMessageBox.question(
                self, APP_NAME, "Đã có giọng đọc tiếng Việt chuẩn. Tải lại?") != QMessageBox.Yes:
            return
        if not engine.internet_ok():
            QMessageBox.information(self, APP_NAME, "Cần kết nối mạng để tải giọng đọc tiếng Việt.\n"
                                    "(Bản PC đã kèm sẵn giọng đọc trong thư mục models/tts-vi.)")
            return
        self.btn_voice.setEnabled(False)

        def run():
            try:
                ok = player.download_voice(lambda p: self.bus.play_status.emit("⬇ Đang tải giọng đọc tiếng Việt… %d%%" % p))
                self.player.vi.reset()
                self.bus.play_status.emit("✅ Đã tải xong giọng đọc tiếng Việt chuẩn." if ok else "⚠ Tải giọng đọc thất bại.")
            except Exception as e:
                self.bus.play_status.emit("⚠ Tải giọng đọc thất bại: %s" % e)
            finally:
                self.bus.voice_done.emit()
        threading.Thread(target=run, daemon=True).start()

    def on_voice_done(self):
        self.btn_voice.setEnabled(True)
        self.update_voice_btn()

    def recluster(self):
        """Gom nhóm lại giọng nói của toàn bộ hội thoại để xác định chính xác ai nói câu nào."""
        idx = [i for i, t in enumerate(self.turns) if t.get("emb") is not None]
        if len(idx) < 2:
            self.lbl_status.setText("Cần ít nhất 2 câu nói bằng giọng (chế độ 'Theo giọng nói').")
            return
        d = self.proc.diar
        d.threshold = float(self.cfg.get("spk_threshold", 0.45))
        labs = d.recluster([self.turns[i]["emb"] for i in idx], [max(self.turns[i]["dur"], 0.3) for i in idx],
                           [is_question(self.turns[i]["text"]) for i in idx])
        changed = 0
        for i, l in zip(idx, labs):
            sp = engine.speaker_name(l)
            if self.turns[i]["speaker"] != sp:
                changed += 1
                self.turns[i]["speaker"] = sp
        self.rerender()
        self.autosave()
        self.lbl_status.setText("👥 Đã xác định lại: %d người nói, sửa %d câu." % (len(set(labs)), changed))

    def on_play_status(self, s):
        self.lbl_status.setText(s)
        self.busy = self.player.playing

    def speak_routed(self, t):
        """Đọc bản dịch tới đúng người nghe: loa / tai nghe / 1 bên tai."""
        mode = int(self.cfg.get("out_mode", 0))
        if t["lang"] != "vi":
            text, lang = t["vi"], "vi"
        else:
            text, lang = t.get("other", ""), t.get("other_lang", "en")
        if not text or text.startswith("("):
            return
        for_vi = lang == "vi"
        hs, spk = self.cfg.get("dev_headset"), self.cfg.get("dev_speaker")
        pan, dev = 0, None
        if mode == 1:
            dev = spk
        elif mode == 2:
            dev = hs
            pan = -1 if (for_vi != bool(self.cfg.get("swap_lr"))) else 1
        elif mode == 3:
            dev = hs if for_vi else spk
        elif mode == 4:
            dev = spk if for_vi else hs
        to_speaker = mode == 1 or (mode == 3 and not for_vi) or (mode == 4 and for_vi)
        who = "người Việt" if for_vi else "người nói " + langs.name(lang)
        where = "tai trái" if pan < 0 else ("tai phải" if pan > 0 else ("loa" if to_speaker else "tai nghe"))
        self.player.speak_routed(text, lang, dev, pan, mute=to_speaker,
                                 label="Đọc bản dịch cho %s (%s)…" % (who, where))

    def speak(self, t):
        if t["lang"] != "vi":
            self.player.speak_text(t["vi"], "vi")
        elif t.get("other"):
            self.player.speak_text(t["other"], t.get("other_lang", "en"))

    # ---------------------------------------------------------- tóm tắt / xuất
    def do_summary(self):
        if not self.turns:
            self.sum.setPlainText("Chưa có nội dung hội thoại để tóm tắt.")
            return
        self.sum.setPlainText("Đang tóm tắt…")
        turns = list(self.turns)
        key = self.cfg.get("gemini_key", "").strip()
        mode = self.cfg["mode"]

        def run():
            text = None
            if key and mode != "offline" and engine.internet_ok():
                try:
                    text = summary.gemini(turns, key, self.cfg.get("gemini_model", "gemini-flash-latest"))
                except Exception as e:
                    text = None
            if not text:
                text = summary.extractive(turns)
            self.bus.summary.emit(text)
        threading.Thread(target=run, daemon=True).start()

    def on_summary(self, text):
        self.sum.setPlainText(text)

    def full_text(self):
        head = "%s – Biên bản hội thoại %s\n\n" % (APP_NAME, time.strftime("%d/%m/%Y %H:%M"))
        s = self.sum.toPlainText().strip()
        return head + summary.transcript_text(self.turns) + ("\n\n" + s if s else "")

    def export_txt(self):
        if not self.turns:
            return
        p, _ = QFileDialog.getSaveFileName(self, "Lưu TXT", "HoiThoai_%s.txt" % time.strftime("%Y%m%d_%H%M"),
                                           "Text (*.txt)")
        if p:
            with open(p, "w", encoding="utf-8") as f:
                f.write(self.full_text())
            self.lbl_status.setText("Đã lưu: " + p)

    def export_word(self):
        if not self.turns:
            return
        p, _ = QFileDialog.getSaveFileName(self, "Lưu Word", "HoiThoai_%s.docx" % time.strftime("%Y%m%d_%H%M"),
                                           "Word (*.docx)")
        if not p:
            return
        try:
            from docx import Document
            from docx.shared import Pt, RGBColor
            doc = Document()
            st = doc.styles["Normal"]
            st.font.name = "Times New Roman"
            st.font.size = Pt(13)
            doc.add_heading("BIÊN BẢN HỘI THOẠI (ĐÃ DỊCH)", level=1)
            doc.add_paragraph("Thời gian lập: " + time.strftime("%H:%M ngày %d/%m/%Y"))
            for i, t in enumerate(self.turns, 1):
                hh = time.strftime("%H:%M:%S", time.localtime(t["time"]))
                para = doc.add_paragraph()
                r = para.add_run(f"{i}. Người {t['speaker']} ({langs.name(t['lang'])}) – {hh}: ")
                r.bold = True
                r.font.color.rgb = RGBColor(0x1E, 0x88, 0xE5) if t["speaker"] == "A" else RGBColor(0x2E, 0x7D, 0x32)
                para.add_run(t["text"])
                if t["lang"] != "vi":
                    p2 = doc.add_paragraph()
                    p2.add_run("    → Tiếng Việt: ").italic = True
                    p2.add_run(t["vi"]).bold = True
                else:
                    p2 = doc.add_paragraph()
                    p2.add_run(f"    → {langs.name(t['other_lang'])}: ").italic = True
                    p2.add_run(t["other"])
            s = self.sum.toPlainText().strip()
            if s:
                doc.add_heading("TÓM TẮT", level=1)
                for line in s.splitlines():
                    doc.add_paragraph(line)
            doc.save(p)
            self.lbl_status.setText("Đã lưu: " + p)
        except Exception as e:
            QMessageBox.warning(self, APP_NAME, "Lỗi lưu Word: %s" % e)

    def autosave(self):
        try:
            d = os.path.join(engine.base_dir(), "LichSu")
            os.makedirs(d, exist_ok=True)
            if not hasattr(self, "_session"):
                self._session = time.strftime("%Y%m%d_%H%M%S")
            with open(os.path.join(d, "HoiThoai_%s.txt" % self._session), "w", encoding="utf-8") as f:
                f.write(self.full_text())
        except Exception:
            pass

    def clear(self):
        if self.turns and QMessageBox.question(self, APP_NAME, "Xóa toàn bộ hội thoại hiện tại?") \
                != QMessageBox.Yes:
            return
        self.player.stop()
        self.turns = []
        self.chat.clear()
        self.sum.clear()
        self.proc.known_a = self.cfg["lang_a"] or None
        self.proc.diar.reset()
        self.proc.asker = None
        self.proc.last_question = False
        if hasattr(self, "_session"):
            del self._session

    def closeEvent(self, e):
        if self.listener:
            self.listener.stop()
        save_cfg(self.cfg)
        e.accept()


def selftest():
    """Kiểm tra bản exe: nạp đủ mô hình, dịch thử, ghi kết quả ra selftest.txt."""
    out = []
    try:
        import numpy as np
        md = engine.models_dir()
        r = engine.Recognizer(os.path.join(md, "whisper"))
        out.append("whisper OK %s" % list(r.detect(np.zeros(16000, np.float32)).items())[:1])
        z = engine.ChineseASR(os.path.join(md, "sensevoice"))
        out.append("sensevoice OK %s" % (z.transcribe(np.zeros(16000, np.float32)),))
        t = engine.OfflineTranslator(os.path.join(md, "nllb"))
        out.append("nllb OK " + t.translate("Good morning, my friend.", "en", "vi"))
        out.append("s2t " + langs.s2t("广东话"))
        engine.SileroVAD(os.path.join(md, "silero_vad.onnx"))
        sid = engine.SpeakerID(os.path.join(md, "speaker"))
        out.append("speaker OK dim=%d" % len(sid.embed(np.random.randn(32000).astype(np.float32) * 0.1)))
        out.append("vad OK")
        import sounddevice, docx, edge_tts  # noqa
        v = player.ViVoice().generate("Xin chào, đây là giọng đọc tiếng Việt chuẩn.")
        out.append("vi-voice OK %.1fs" % (len(v[0]) / v[1]) if v else "vi-voice MISSING")
        out.append("PASS")
    except Exception:
        out.append("FAIL\n" + traceback.format_exc())
    with open(os.path.join(engine.base_dir(), "selftest.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(out))


def main():
    if "--selftest" in sys.argv:
        selftest()
        return
    app = QApplication(sys.argv)
    import minhcell_unlock; minhcell_unlock.require("DichHoiThoai")  # khóa mã kích hoạt
    app.setApplicationName(APP_NAME)
    ico = os.path.join(engine.base_dir(), "icon.ico")
    if os.path.isfile(ico):
        app.setWindowIcon(QIcon(ico))
    w = Main()
    w.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
