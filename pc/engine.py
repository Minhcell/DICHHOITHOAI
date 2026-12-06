# -*- coding: utf-8 -*-
"""Lõi xử lý: thu âm, ngắt câu bằng VAD, nhận dạng giọng nói, dịch."""
import os
import re
import sys
import json
import time
import queue
import socket
import threading
import urllib.parse
import urllib.request

import numpy as np

import langs

SR = 16000


def base_dir():
    if getattr(sys, "frozen", False):
        return os.path.dirname(sys.executable)
    return os.path.dirname(os.path.abspath(__file__))


def models_dir():
    return os.path.join(base_dir(), "models")


# ---------------------------------------------------------------- VAD
class SileroVAD:
    """Silero VAD (onnx, bản có đầu vào x/h/c) – xác suất có tiếng nói cho khung 512 mẫu."""

    def __init__(self, path):
        import onnxruntime as ort
        so = ort.SessionOptions()
        so.inter_op_num_threads = 1
        so.intra_op_num_threads = 1
        self.sess = ort.InferenceSession(path, sess_options=so, providers=["CPUExecutionProvider"])
        names = [i.name for i in self.sess.get_inputs()]
        self.v5 = "state" in names
        self.reset()

    def reset(self):
        if self.v5:
            self.state = np.zeros((2, 1, 128), dtype=np.float32)
        else:
            self.h = np.zeros((2, 1, 64), dtype=np.float32)
            self.c = np.zeros((2, 1, 64), dtype=np.float32)

    def prob(self, frame):
        x = frame.reshape(1, -1).astype(np.float32)
        if self.v5:
            out, self.state = self.sess.run(None, {"input": x, "state": self.state,
                                                   "sr": np.array(SR, dtype=np.int64)})
        else:
            out, self.h, self.c = self.sess.run(None, {"x": x, "h": self.h, "c": self.c})
        return float(np.asarray(out).reshape(-1)[0])


class EnergyVAD:
    """Dự phòng khi thiếu file silero: dựa trên năng lượng tín hiệu."""

    def __init__(self):
        self.noise = 0.003

    def reset(self):
        pass

    def prob(self, frame):
        rms = float(np.sqrt(np.mean(frame ** 2)) + 1e-9)
        if rms < self.noise * 2:
            self.noise = 0.95 * self.noise + 0.05 * rms
        return min(1.0, max(0.0, (rms / (self.noise * 3.5)) - 0.5))


class Segmenter:
    """Gom khung âm thanh thành từng câu nói trọn vẹn.

    - Có đệm trước (pre-roll) để không mất từ đầu câu.
    - Chỉ chốt câu khi im lặng đủ lâu (silence_sec) -> không cắt giữa câu.
    - Câu quá dài sẽ được chốt tại khoảng nghỉ ngắn gần nhất.
    """
    FRAME = 512

    def __init__(self, vad, silence_sec=0.8, threshold=0.5, pre_roll=0.45,
                 post_pad=0.25, min_speech=0.3, max_speech=28.0):
        self.vad = vad
        self.silence_sec = silence_sec
        self.threshold = threshold
        self.pre_frames = int(pre_roll * SR / self.FRAME)
        self.post_frames = int(post_pad * SR / self.FRAME)
        self.min_speech = min_speech
        self.max_speech = max_speech
        self.long_cut = 8.0
        self.reset()

    def reset(self):
        self.vad.reset()
        self.pending = np.zeros(0, dtype=np.float32)
        self.ring = []          # các khung trước khi nói
        self.cur = []           # các khung của câu đang nói
        self.speaking = False
        self.silent = 0
        self.voiced = 0
        self.last_prob = 0.0
        if not hasattr(self, "utt_id"):
            self.utt_id = 0

    def partial(self):
        """Âm thanh của câu đang nói (để nhận biết ngôn ngữ sớm)."""
        if not self.speaking or not self.cur:
            return None
        return np.concatenate(list(self.cur))

    def feed(self, samples):
        """Nạp mẫu float32; trả về danh sách các câu (mảng numpy) đã hoàn chỉnh."""
        out = []
        self.pending = np.concatenate([self.pending, samples.astype(np.float32)])
        n = len(self.pending) // self.FRAME
        for i in range(n):
            fr = self.pending[i * self.FRAME:(i + 1) * self.FRAME]
            p = self.vad.prob(fr)
            self.last_prob = p
            seg = self._step(fr, p)
            if seg is not None:
                out.append(seg)
        self.pending = self.pending[n * self.FRAME:]
        return out

    def _step(self, fr, p):
        fsec = self.FRAME / SR
        if not self.speaking:
            self.ring.append(fr)
            if len(self.ring) > self.pre_frames:
                self.ring.pop(0)
            if p >= self.threshold:
                self.voiced += 1
                if self.voiced >= 2:          # >= 64ms tiếng nói liên tục
                    self.speaking = True
                    self.utt_id += 1
                    self.cur = list(self.ring)
                    self.ring = []
                    self.silent = 0
            else:
                self.voiced = 0
            return None
        # đang nói
        self.cur.append(fr)
        if p >= self.threshold - 0.15:
            self.silent = 0
        else:
            self.silent += 1
        dur = len(self.cur) * fsec
        need = self.silence_sec
        if dur > self.long_cut:
            need = min(need, 0.3)    # nói liền mạch dài: chốt ở khoảng ngắt hơi ngắn để dịch liên tục
        if self.silent * fsec >= need or dur >= self.max_speech:
            return self._finish()
        return None

    def _finish(self):
        keep = len(self.cur) - max(0, self.silent - self.post_frames)
        frames = self.cur[:max(keep, 1)]
        self.speaking = False
        self.voiced = 0
        self.silent = 0
        self.cur = []
        self.ring = []
        audio = np.concatenate(frames) if frames else np.zeros(0, np.float32)
        if len(audio) / SR < self.min_speech:
            return None
        return audio

    def flush(self):
        if self.speaking and self.cur:
            self.silent = 0
            return self._finish()
        return None


# ---------------------------------------------------------------- STT
class Recognizer:
    def __init__(self, model_path, threads=0):
        from faster_whisper import WhisperModel
        if threads <= 0:
            threads = max(1, min(8, (os.cpu_count() or 4)))
        self.model = WhisperModel(model_path, device="cpu", compute_type="int8",
                                  cpu_threads=threads)

    def detect(self, audio):
        """Trả về dict {mã: xác suất} các ngôn ngữ."""
        try:
            lang, prob, allp = self.model.detect_language(audio)
            return dict(allp)
        except Exception:
            segs, info = self.model.transcribe(audio, beam_size=1, without_timestamps=True)
            probs = dict(info.all_language_probs or [(info.language, info.language_probability)])
            return probs

    def transcribe(self, audio, lang, fast=False):
        lang = langs.base(lang)
        segs, info = self.model.transcribe(
            audio, language=lang, beam_size=1 if fast else 5, best_of=1 if fast else 5,
            temperature=0.0 if fast else [0.0, 0.2, 0.4, 0.6],
            condition_on_previous_text=False, without_timestamps=True,
            vad_filter=False, no_speech_threshold=0.6,
            compression_ratio_threshold=2.4)
        parts = [s.text.strip() for s in segs if s.text.strip()]
        sep = "" if lang in langs.NO_SPACE else " "
        return sep.join(parts).strip()


class ChineseASR:
    """SenseVoice (sherpa-onnx): nhận dạng nhanh tiếng Trung Phổ thông, Quảng Đông (+Anh/Nhật/Hàn)
    và tự phân biệt Phổ thông / Quảng Đông."""

    def __init__(self, model_dir, threads=0):
        import sherpa_onnx
        if threads <= 0:
            threads = max(1, min(4, (os.cpu_count() or 4)))
        self.r = sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=os.path.join(model_dir, "model.int8.onnx"),
            tokens=os.path.join(model_dir, "tokens.txt"),
            use_itn=True, num_threads=threads)
        self.lock = threading.Lock()

    def transcribe(self, audio):
        with self.lock:
            st = self.r.create_stream()
            st.accept_waveform(SR, audio)
            self.r.decode_stream(st)
            res = st.result
        lang = (getattr(res, "lang", "") or "").replace("<|", "").replace("|>", "").strip()
        return res.text.strip(), (lang or "zh")


def choose_language(probs, fixed_a=None, known_a=None):
    """Chọn ngôn ngữ một cách 'nhạy' và ổn định.

    - Nếu đã cố định ngôn ngữ người A: chỉ so giữa A và tiếng Việt.
    - Nếu tự động: ưu tiên các ngôn ngữ đã xuất hiện trong cuộc hội thoại,
      chỉ đổi sang ngôn ngữ mới khi máy đủ chắc chắn.
    """
    fixed_a = langs.base(fixed_a) if fixed_a else None   # None nếu ngôn ngữ không có giọng nói
    known_a = langs.base(known_a) if known_a else None
    if probs and "yue" in probs:
        probs = dict(probs)
        probs["zh"] = probs.get("zh", 0) + probs.pop("yue")
    if not probs:
        return fixed_a or known_a or "vi"
    if fixed_a:
        return fixed_a if probs.get(fixed_a, 0) >= probs.get("vi", 0) else "vi"
    ranked = sorted(probs.items(), key=lambda kv: kv[1], reverse=True)
    top, ptop = ranked[0]
    if top in ("vi", known_a):
        return top
    if top in langs.CODES and ptop >= 0.55:
        return top
    cands = [c for c in ("vi", known_a) if c]
    best = max(cands, key=lambda c: probs.get(c, 0))
    if probs.get(best, 0) >= 0.12 or top not in langs.CODES:
        return best
    return top


# ---------------------------------------------------------------- Dịch
_SENT_RE = re.compile(r"(?<=[\.\!\?…;])\s+|(?<=[。！？；])")


def split_sentences(text, max_chars=220):
    text = re.sub(r"\s+", " ", text or "").strip()
    if not text:
        return []
    out = []
    for s in _SENT_RE.split(text):
        s = s.strip()
        if not s:
            continue
        while len(s) > max_chars:   # câu quá dài -> tách ở dấu phẩy gần giới hạn
            cut = max(s.rfind(",", 0, max_chars), s.rfind("，", 0, max_chars),
                      s.rfind("、", 0, max_chars), s.rfind(" ", 0, max_chars))
            if cut < max_chars // 3:
                cut = max_chars
            out.append(s[:cut + 1].strip())
            s = s[cut + 1:].strip()
        if s:
            out.append(s)
    return out


class OfflineTranslator:
    def __init__(self, model_path, threads=0):
        import ctranslate2
        import sentencepiece as spm
        if threads <= 0:
            threads = max(1, min(8, (os.cpu_count() or 4)))
        self.tr = ctranslate2.Translator(model_path, device="cpu", compute_type="int8",
                                         inter_threads=1, intra_threads=threads)
        self.sp = spm.SentencePieceProcessor()
        self.sp.load(os.path.join(model_path, "sentencepiece.bpe.model"))

    def translate(self, text, src, tgt):
        sents = split_sentences(text)
        if not sents or src == tgt:
            return text
        s_code, t_code = langs.NLLB.get(src, "eng_Latn"), langs.NLLB.get(tgt, "vie_Latn")
        if not s_code or not t_code:
            raise ValueError("Không có gói dịch offline cho ngôn ngữ này")
        batch = [[s_code] + self.sp.encode(s, out_type=str) + ["</s>"] for s in sents]
        res = self.tr.translate_batch(batch, target_prefix=[[t_code]] * len(batch),
                                      beam_size=4, max_decoding_length=256,
                                      repetition_penalty=1.1, no_repeat_ngram_size=4)
        outs = []
        for r in res:
            toks = r.hypotheses[0]
            if toks and toks[0] == t_code:
                toks = toks[1:]
            outs.append(self.sp.decode(toks))
        sep = "" if tgt in langs.NO_SPACE else " "
        out = sep.join(o.strip() for o in outs).strip()
        return langs.s2t(out) if tgt in langs.TRAD else out


def online_translate(text, src, tgt, timeout=8):
    """Dịch online qua Google Translate (miễn phí, không cần khóa)."""
    sl = langs.GOOGLE.get(src, src) if src else "auto"
    tl = langs.GOOGLE.get(tgt, tgt)
    try:
        return _google(text, sl, tl, timeout)
    except Exception:
        if "yue" in (sl, tl):   # dự phòng nếu máy chủ không nhận mã Quảng Đông
            return _google(text, "zh-TW" if sl == "yue" else sl, "zh-TW" if tl == "yue" else tl, timeout)
        raise


def _google(text, sl, tl, timeout):
    pieces, buf = [], ""
    for s in split_sentences(text, 1500):
        if len(buf) + len(s) > 3500:
            pieces.append(buf)
            buf = ""
        buf += (" " if buf else "") + s
    if buf:
        pieces.append(buf)
    result = []
    for p in pieces:
        url = ("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t"
               f"&sl={sl}&tl={tl}&q=" + urllib.parse.quote(p))
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
        with urllib.request.urlopen(req, timeout=timeout) as r:
            data = json.loads(r.read().decode("utf-8"))
        result.append("".join(seg[0] for seg in data[0] if seg and seg[0]))
    out = " ".join(result).strip()
    return langs.s2t(out) if tl in ("zh-TW", "yue") else out


_net_cache = {"t": 0, "ok": False}


def internet_ok():
    now = time.time()
    if now - _net_cache["t"] < 20:
        return _net_cache["ok"]
    ok = False
    for host, port in (("translate.googleapis.com", 443), ("8.8.8.8", 53)):
        try:
            with socket.create_connection((host, port), timeout=1.5):
                ok = True
                break
        except OSError:
            continue
    _net_cache.update(t=now, ok=ok)
    return ok


# ---------------------------------------------------------------- Thu âm
class Listener:
    """Thu âm micro, chạy VAD, đẩy từng câu vào hàng đợi."""

    def __init__(self, segmenter, out_queue, device=None):
        self.seg = segmenter
        self.q = out_queue
        self.device = device
        self.stream = None
        self.level = 0.0
        self.muted = False
        self._lock = threading.Lock()

    def _cb(self, indata, frames, t, status):
        x = indata[:, 0].copy()
        self.level = float(np.sqrt(np.mean(x ** 2)))
        if self.muted:
            return
        with self._lock:
            uid = self.seg.utt_id
            for seg in self.seg.feed(x):
                self.q.put(("audio", seg, time.time(), uid))
                uid = self.seg.utt_id

    def start(self):
        import sounddevice as sd
        self.seg.reset()
        self.stream = sd.InputStream(samplerate=SR, channels=1, dtype="float32",
                                     blocksize=1600, device=self.device, callback=self._cb)
        self.stream.start()

    def stop(self):
        if self.stream:
            try:
                self.stream.stop()
                self.stream.close()
            except Exception:
                pass
            self.stream = None
        with self._lock:
            uid = self.seg.utt_id
            seg = self.seg.flush()
            if seg is not None:
                self.q.put(("audio", seg, time.time(), uid))

    def speaking(self):
        return self.seg.speaking

    def partial(self):
        with self._lock:
            return self.seg.utt_id, self.seg.partial()


def list_input_devices():
    try:
        import sounddevice as sd
        devs = []
        for i, d in enumerate(sd.query_devices()):
            if d.get("max_input_channels", 0) > 0:
                devs.append((i, d["name"]))
        return devs
    except Exception:
        return []


# ---------------------------------------------------------------- Nhận diện người nói theo giọng
class SpeakerID:
    """Tạo 'dấu vân giọng' (embedding) cho mỗi câu nói – kết hợp 2 mô hình để phân biệt tốt hơn."""

    def __init__(self, model_dir):
        import sherpa_onnx
        self.ex = []
        for name in ("eres2net.onnx", "titanet.onnx"):
            p = os.path.join(model_dir, name)
            if os.path.isfile(p):
                self.ex.append(sherpa_onnx.SpeakerEmbeddingExtractor(
                    sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=p, num_threads=2)))
        if not self.ex:
            raise FileNotFoundError("Thiếu mô hình nhận diện giọng")
        self.lock = threading.Lock()

    def embed(self, audio):
        vs = []
        with self.lock:
            for ex in self.ex:
                st = ex.create_stream()
                st.accept_waveform(SR, audio)
                st.input_finished()
                v = np.array(ex.compute(st), dtype=np.float32)
                vs.append(v / (np.linalg.norm(v) + 1e-9))
        v = np.concatenate(vs) / np.sqrt(len(vs))
        return v


class Diarizer:
    """Gom các câu nói theo giọng: A, B, C, D… (không phụ thuộc ngôn ngữ)."""
    MIN_NEW = 1.2      # câu ngắn hơn (giây) không tạo người nói mới (giọng chưa đủ tin cậy)

    def __init__(self, threshold=0.5):
        self.threshold = threshold
        self.reset()

    def reset(self):
        self.cent = []     # tổng embedding * thời lượng của từng người
        self.prev = None

    def _sims(self, e):
        return np.array([float(e @ (c / (np.linalg.norm(c) + 1e-9))) for c in self.cent])

    def peek(self, e):
        """Đoán người nói (không cập nhật) – dùng khi đang nói."""
        if not self.cent:
            return 0
        s = self._sims(e)
        b = int(np.argmax(s))
        return b if s[b] >= self.threshold else len(self.cent)

    def assign(self, e, dur, after_question=False, answering=False):
        """after_question: câu ngay trước là câu hỏi -> câu này nhiều khả năng là người KHÁC trả lời.
        answering: đang trong lượt nhiều người cùng trả lời 1 câu hỏi (B, C, D… lần lượt)."""
        T = self.threshold
        if self.cent:
            s = self._sims(e)
            order = np.argsort(-s)
            b = int(order[0])
            second = int(order[1]) if len(self.cent) > 1 else None
            # giống nhau ngang ngửa -> ưu tiên đổi lượt (hội thoại thường luân phiên)
            if second is not None and b == self.prev and s[b] - s[second] < 0.03 and s[second] >= T:
                b = second
            # vừa có câu hỏi: người trả lời thường là người khác (B, C, D… lần lượt trả lời)
            if after_question and b == self.prev and s[b] < T + 0.12:
                if second is not None and s[second] >= T - 0.05:
                    b = second
                elif dur >= 0.6:
                    b = -1
            if b >= 0:
                # câu ngắn: giọng kém tin cậy -> chỉ tạo người mới khi khác hẳn
                # (chỉ tách người mới cho câu ngắn khi đó là câu trả lời ngay sau câu hỏi)
                if dur >= self.MIN_NEW:
                    ok = s[b] >= T
                else:
                    if after_question:
                        ok = s[b] >= T - 0.12
                    elif answering:
                        ok = s[b] >= T - 0.2
                    else:
                        ok = True
                if ok:
                    self.cent[b] = self.cent[b] + e * dur
                    self.prev = b
                    return b
        self.cent.append(e * dur)
        self.prev = len(self.cent) - 1
        return self.prev

    def recluster(self, embs, durs, questions=None):
        """Xác định lại toàn bộ hội thoại (gom nhóm lại từ đầu) -> danh sách chỉ số người nói."""
        self.reset()
        questions = questions or [False] * len(embs)
        labs = []
        asker = None
        for i, (e, d) in enumerate(zip(embs, durs)):
            l = self.assign(e, d, i > 0 and questions[i - 1], asker is not None)
            if asker is not None and l == asker:
                asker = None
            if questions[i]:
                asker = l
            labs.append(l)
        # tinh chỉnh: gán lại mỗi câu về nhóm gần nhất, lặp vài lần
        for _ in range(3):
            C = []
            for k in range(len(self.cent)):
                c = sum((e * d for e, d, l in zip(embs, durs, labs) if l == k), np.zeros_like(embs[0]))
                C.append(c / (np.linalg.norm(c) + 1e-9))
            labs = [int(np.argmax([e @ c for c in C])) for e in embs]
        # đánh số lại theo thứ tự xuất hiện
        order = {}
        out = []
        for l in labs:
            if l not in order:
                order[l] = len(order)
            out.append(order[l])
        self.cent = [sum((e * d for e, d, l in zip(embs, durs, out) if l == k), np.zeros_like(embs[0]))
                     for k in range(len(order))]
        self.prev = out[-1] if out else None
        return out


def speaker_name(idx):
    return "ABCDEFGHIJ"[idx] if idx < 10 else str(idx + 1)
