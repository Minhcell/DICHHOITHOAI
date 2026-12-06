# -*- coding: utf-8 -*-
"""Bảng ngôn ngữ thông dụng: mã Whisper -> (tên tiếng Việt, mã NLLB)."""

LANGS = [
    # code, ten, nllb
    ("vi", "Tiếng Việt", "vie_Latn"),
    ("en", "Tiếng Anh", "eng_Latn"),
    ("zh", "Tiếng Trung (Phổ thông – giản thể)", "zho_Hans"),
    ("zh-Hant", "Tiếng Trung (Phổ thông – phồn thể, Đài Loan)", "zho_Hant"),
    ("yue", "Tiếng Quảng Đông (Hồng Kông, Quảng Châu, Ma Cao)", "yue_Hant"),
    ("zh-sc", "Tiếng Trung giọng Tứ Xuyên / Tây Nam", "zho_Hans"),
    ("zh-db", "Tiếng Trung giọng Đông Bắc / Bắc Kinh", "zho_Hans"),
    ("nan", "Tiếng Mân Nam / Phúc Kiến (gần đúng)", "zho_Hant"),
    ("zh-teo", "Tiếng Triều Châu (gần đúng)", "zho_Hant"),
    ("hak", "Tiếng Khách Gia / Hakka (gần đúng)", "zho_Hant"),
    ("wuu", "Tiếng Thượng Hải / tiếng Ngô (gần đúng)", "zho_Hans"),
    # Tiếng các dân tộc thiểu số ở Trung Quốc
    ("bo", "Tiếng Tây Tạng", "bod_Tibt"),
    ("ug", "Tiếng Duy Ngô Nhĩ (Uyghur – Tân Cương)", "uig_Arab"),
    ("mn", "Tiếng Mông Cổ", "khk_Cyrl"),
    ("kk", "Tiếng Kazakh", "kaz_Cyrl"),
    ("hmn", "Tiếng H'Mông / Miêu", ""),
    ("ja", "Tiếng Nhật", "jpn_Jpan"),
    ("ko", "Tiếng Hàn", "kor_Hang"),
    ("fr", "Tiếng Pháp", "fra_Latn"),
    ("de", "Tiếng Đức", "deu_Latn"),
    ("ru", "Tiếng Nga", "rus_Cyrl"),
    ("es", "Tiếng Tây Ban Nha", "spa_Latn"),
    ("pt", "Tiếng Bồ Đào Nha", "por_Latn"),
    ("it", "Tiếng Ý", "ita_Latn"),
    ("th", "Tiếng Thái", "tha_Thai"),
    ("lo", "Tiếng Lào", "lao_Laoo"),
    ("km", "Tiếng Khmer (Campuchia)", "khm_Khmr"),
    ("my", "Tiếng Myanmar", "mya_Mymr"),
    ("id", "Tiếng Indonesia", "ind_Latn"),
    ("ms", "Tiếng Mã Lai", "zsm_Latn"),
    ("tl", "Tiếng Philippines", "tgl_Latn"),
    ("hi", "Tiếng Hindi (Ấn Độ)", "hin_Deva"),
    ("ar", "Tiếng Ả Rập", "arb_Arab"),
    ("tr", "Tiếng Thổ Nhĩ Kỳ", "tur_Latn"),
    ("nl", "Tiếng Hà Lan", "nld_Latn"),
    ("pl", "Tiếng Ba Lan", "pol_Latn"),
    ("uk", "Tiếng Ukraina", "ukr_Cyrl"),
    ("cs", "Tiếng Séc", "ces_Latn"),
    ("sv", "Tiếng Thụy Điển", "swe_Latn"),
    ("da", "Tiếng Đan Mạch", "dan_Latn"),
    ("fi", "Tiếng Phần Lan", "fin_Latn"),
    ("no", "Tiếng Na Uy", "nob_Latn"),
    ("el", "Tiếng Hy Lạp", "ell_Grek"),
    ("hu", "Tiếng Hungary", "hun_Latn"),
    ("ro", "Tiếng Romania", "ron_Latn"),
    ("he", "Tiếng Do Thái", "heb_Hebr"),
    ("fa", "Tiếng Ba Tư", "pes_Arab"),
    ("bn", "Tiếng Bengal", "ben_Beng"),
    ("ur", "Tiếng Urdu", "urd_Arab"),
    ("ta", "Tiếng Tamil", "tam_Taml"),
]

CODES = [c for c, _, _ in LANGS]
NAME = {c: n for c, n, _ in LANGS}
NLLB = {c: x for c, _, x in LANGS}

# Bộ ký tự đặc trưng tiếng Việt để kiểm tra chéo kết quả nhận dạng
_VI_CHARS = set("ăâđêôơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ"
                "ĂÂĐÊÔƠƯẠẢẤẦẨẪẬẮẰẲẴẶẸẺẼẾỀỂỄỆỈỊỌỎỐỒỔỖỘỚỜỞỠỢỤỦỨỪỬỮỰỲỴỶỸ")


# Nhóm tiếng Trung: nhận dạng bằng SenseVoice (Phổ thông + Quảng Đông), dịch theo chữ Hán
CHINESE = {"zh", "zh-Hant", "yue", "zh-sc", "zh-db", "nan", "zh-teo", "hak", "wuu"}
# các biến thể dùng chữ phồn thể
TRAD = {"zh-Hant", "yue", "nan", "zh-teo", "hak"}
NO_SPACE = CHINESE | {"ja", "th", "lo", "km", "my"}
# mã Google Translate
GOOGLE = {"zh": "zh-CN", "zh-sc": "zh-CN", "zh-db": "zh-CN", "wuu": "zh-CN",
          "zh-Hant": "zh-TW", "nan": "zh-TW", "zh-teo": "zh-TW", "hak": "zh-TW",
          "yue": "yue", "he": "iw"}
# Ngôn ngữ Whisper KHÔNG nhận dạng được giọng nói (chỉ dịch văn bản gõ vào)
NO_VOICE = {"ug", "hmn"}


def is_chinese(code):
    return code in CHINESE


def base(code):
    """Mã dùng cho Whisper (nhóm tiếng Trung quy về 'zh')."""
    if code in CHINESE:
        return "zh"
    return None if code in NO_VOICE else code


def zh_label(detected, fixed=None, known=None):
    """Gán nhãn biến thể tiếng Trung. detected: 'zh' hoặc 'yue' (từ SenseVoice)."""
    for pref in (fixed, known):
        if pref in CHINESE and pref not in ("zh", "yue", "zh-Hant", "zh-sc", "zh-db"):
            return pref          # phương ngữ người dùng đã chọn (Mân Nam, Hakka…)
    if detected == "yue":
        return "yue"
    for pref in (fixed, known):
        if pref in ("zh-Hant", "zh-sc", "zh-db"):
            return pref
    return "zh"


_S2T = None


def s2t(text):
    """Chuyển chữ Hán giản thể -> phồn thể (bảng OpenCC)."""
    global _S2T
    if _S2T is None:
        _S2T = {}
        try:
            import os, sys
            d = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
            with open(os.path.join(d, "s2t.txt"), encoding="utf-8") as f:
                data = "".join(l for l in f if not l.startswith("#")).strip()
            _S2T = {data[i]: data[i + 1] for i in range(0, len(data) - 1, 2)}
        except Exception:
            pass
    return "".join(_S2T.get(ch, ch) for ch in text)


def name(code):
    return NAME.get(code, code or "?")


def looks_vietnamese(text):
    """True nếu văn bản có nhiều ký tự đặc trưng tiếng Việt."""
    letters = [ch for ch in text if ch.isalpha()]
    if len(letters) < 6:
        return False
    vi = sum(1 for ch in letters if ch in _VI_CHARS)
    return vi / len(letters) >= 0.08
