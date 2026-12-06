# -*- coding: utf-8 -*-
"""Nghe lại hội thoại: phát giọng nói gốc đã ghi + đọc bản dịch (online: giọng AI Microsoft Edge;
offline: giọng đọc có sẵn của Windows)."""
import asyncio
import os
import queue
import tempfile
import threading
import wave

import numpy as np

import langs

EDGE_VOICE = {
    "vi": "vi-VN-HoaiMyNeural", "en": "en-US-AriaNeural", "zh": "zh-CN-XiaoxiaoNeural",
    "zh-sc": "zh-CN-XiaoxiaoNeural", "zh-db": "zh-CN-XiaoxiaoNeural", "wuu": "zh-CN-XiaoxiaoNeural",
    "zh-Hant": "zh-TW-HsiaoChenNeural", "nan": "zh-TW-HsiaoChenNeural", "zh-teo": "zh-TW-HsiaoChenNeural",
    "hak": "zh-TW-HsiaoChenNeural", "yue": "zh-HK-HiuGaaiNeural", "ja": "ja-JP-NanamiNeural",
    "ko": "ko-KR-SunHiNeural", "fr": "fr-FR-DeniseNeural", "de": "de-DE-KatjaNeural",
    "ru": "ru-RU-SvetlanaNeural", "es": "es-ES-ElviraNeural", "pt": "pt-BR-FranciscaNeural",
    "it": "it-IT-ElsaNeural", "th": "th-TH-PremwadeeNeural", "lo": "lo-LA-KeomanyNeural",
    "km": "km-KH-SreymomNeural", "my": "my-MM-NilarNeural", "id": "id-ID-GadisNeural",
    "ms": "ms-MY-YasminNeural", "tl": "fil-PH-BlessicaNeural", "hi": "hi-IN-SwaraNeural",
    "ar": "ar-SA-ZariyahNeural", "tr": "tr-TR-EmelNeural", "nl": "nl-NL-ColetteNeural",
    "pl": "pl-PL-ZofiaNeural", "uk": "uk-UA-PolinaNeural", "cs": "cs-CZ-VlastaNeural",
    "sv": "sv-SE-SofieNeural", "da": "da-DK-ChristelNeural", "fi": "fi-FI-NooraNeural",
    "no": "nb-NO-PernilleNeural", "el": "el-GR-AthinaNeural", "hu": "hu-HU-NoemiNeural",
    "ro": "ro-RO-AlinaNeural", "he": "he-IL-HilaNeural", "fa": "fa-IR-DilaraNeural",
    "bn": "bn-BD-NabanitaNeural", "ur": "ur-PK-UzmaNeural", "ta": "ta-IN-PallaviNeural",
    "kk": "kk-KZ-AigulNeural", "mn": "mn-MN-YesuiNeural",
}

# từ khóa để chọn giọng đọc Windows (SAPI) theo ngôn ngữ
SAPI_KEYS = {
    "vi": ["vietnam", "vi-vn", "an "], "en": ["english", "en-us", "en-gb", "zira", "david"],
    "zh": ["chinese", "zh-cn", "huihui", "yaoyao", "kangkang"],
    "zh-Hant": ["zh-tw", "taiwan", "hanhan", "yating"], "yue": ["zh-hk", "hong kong", "tracy", "danny"],
    "ja": ["japan", "haruka", "ayumi"], "ko": ["korean", "heami"], "fr": ["french"], "de": ["german"],
    "ru": ["russian"], "es": ["spanish"], "pt": ["portug"], "it": ["italian"], "th": ["thai"],
    "id": ["indonesia"], "ms": ["malay"], "hi": ["hindi"], "ar": ["arabic"], "tr": ["turkish"],
    "nl": ["dutch"], "pl": ["polish"], "uk": ["ukrain"], "cs": ["czech"], "sv": ["swedish"],
    "da": ["danish"], "fi": ["finnish"], "no": ["norweg"], "el": ["greek"], "hu": ["hungar"],
    "ro": ["romanian"], "he": ["hebrew"], "ta": ["tamil"],
}


def _sapi_key(lang):
    if lang in ("zh-sc", "zh-db", "wuu"):
        return "zh"
    if lang in ("nan", "zh-teo", "hak"):
        return "zh-Hant"
    return lang


class Player:
    """Chạy trên 1 luồng riêng: phát lần lượt từng câu, có thể dừng bất cứ lúc nào."""

    def __init__(self, is_online, on_status, on_mute):
        self.is_online = is_online      # hàm trả về True nếu đang online
        self.on_status = on_status      # hàm(str)
        self.on_mute = on_mute          # hàm(bool) – tắt micro khi đang phát
        self.q = queue.Queue()
        self.stop_flag = threading.Event()
        self.playing = False
        self._sapi = None
        self._voices = None
        threading.Thread(target=self._loop, daemon=True).start()

    # ------------------------------------------------------------ API
    def play_turns(self, turns, start=0, only_one=False):
        self.stop()
        self.q.put((list(turns), start, only_one))

    def stop(self):
        self.stop_flag.set()
        try:
            import sounddevice as sd
            sd.stop()
        except Exception:
            pass
        while not self.q.empty():
            try:
                self.q.get_nowait()
            except queue.Empty:
                break

    # ------------------------------------------------------------ luồng phát
    def _loop(self):
        try:
            import comtypes
            comtypes.CoInitialize()
        except Exception:
            pass
        while True:
            turns, start, only_one = self.q.get()
            self.stop_flag.clear()
            self.playing = True
            self.on_mute(True)
            try:
                end = start + 1 if only_one else len(turns)
                for i in range(start, end):
                    if self.stop_flag.is_set():
                        break
                    self._play_turn(turns[i], i + 1, len(turns))
                if not self.stop_flag.is_set():
                    self.on_status("🔊 Đã phát xong.")
                else:
                    self.on_status("⏹ Đã dừng phát.")
            except Exception as e:
                self.on_status("⚠ Lỗi phát: %s" % e)
            finally:
                self.playing = False
                self.on_mute(False)

    def _play_turn(self, t, idx, total):
        sp = t["speaker"]
        # 1) câu gốc: giọng nói đã ghi (nếu có), nếu nhập bằng chữ thì đọc bằng giọng máy
        self.on_status("🔊 Câu %d/%d – Người %s (%s): câu gốc" % (idx, total, sp, langs.name(t["lang"])))
        audio = t.get("audio")
        if audio is not None and len(audio):
            self._play(audio, 16000)
        else:
            self._say(t["text"], t["lang"])
        if self.stop_flag.is_set():
            return
        # 2) bản dịch
        if t["lang"] != "vi":
            text, lang = t["vi"], "vi"
        else:
            text, lang = t.get("other", ""), t.get("other_lang", "en")
        if text and not text.startswith("("):
            self.on_status("🔊 Câu %d/%d – bản dịch %s" % (idx, total, langs.name(lang)))
            self._say(text, lang)

    def _play(self, audio, sr):
        if self.stop_flag.is_set():
            return
        import sounddevice as sd
        sd.play(np.asarray(audio, dtype=np.float32), sr)
        sd.wait()
        if not self.stop_flag.is_set():
            self.stop_flag.wait(0.25)

    def _say(self, text, lang):
        if not text or self.stop_flag.is_set():
            return
        res = None
        if self.is_online() and lang in EDGE_VOICE:
            res = self._edge(text, lang)
        if res is None:
            res = self._sapi_wav(text, lang)
        if res is None and lang in EDGE_VOICE and not self.is_online():
            self.on_status("⚠ Máy chưa có giọng đọc %s (Windows: Cài đặt > Thời gian & ngôn ngữ > Giọng nói)"
                           % langs.name(lang))
            return
        if res is not None:
            self._play(*res)

    def _edge(self, text, lang):
        try:
            import edge_tts
            fd, path = tempfile.mkstemp(suffix=".mp3")
            os.close(fd)

            async def go():
                await edge_tts.Communicate(text, EDGE_VOICE[lang]).save(path)
            asyncio.run(go())
            from faster_whisper.audio import decode_audio
            a = decode_audio(path, sampling_rate=24000)
            os.remove(path)
            return (a, 24000) if len(a) else None
        except Exception:
            return None

    def _sapi_wav(self, text, lang):
        try:
            import pyttsx3
            if self._sapi is None:
                self._sapi = pyttsx3.init()
                self._voices = self._sapi.getProperty("voices")
            keys = SAPI_KEYS.get(_sapi_key(lang))
            if not keys:
                return None
            voice = None
            for v in self._voices:
                desc = (" ".join([v.id or "", v.name or ""] + [str(x) for x in (v.languages or [])]) + " ").lower()
                if any(k in desc for k in keys):
                    voice = v
                    break
            if voice is None:
                return None
            self._sapi.setProperty("voice", voice.id)
            fd, path = tempfile.mkstemp(suffix=".wav")
            os.close(fd)
            self._sapi.save_to_file(text, path)
            self._sapi.runAndWait()
            with wave.open(path, "rb") as w:
                sr = w.getframerate()
                ch = w.getnchannels()
                data = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768
            os.remove(path)
            if ch > 1:
                data = data.reshape(-1, ch).mean(axis=1)
            return (data, sr) if len(data) else None
        except Exception:
            return None
