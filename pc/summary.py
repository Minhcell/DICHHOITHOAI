# -*- coding: utf-8 -*-
"""Tóm tắt nội dung hội thoại (offline: trích ý chính; online: Gemini nếu có khóa)."""
import json
import math
import re
import urllib.request
from collections import Counter

import langs

STOP = set("""
và là của có không được cho với các những một này đó thì mà để khi đã đang sẽ rất
cũng như vậy nên ra vào lại về theo từ trong ngoài trên dưới bị bởi hay hoặc nhưng
tôi bạn anh chị em ông bà chúng ta mình họ nó ấy kia đây đấy nào gì sao thế à ạ ừ ờ nhé nha
nhỉ vâng dạ rồi còn chỉ đi làm biết muốn nói thể cái con người việc lúc nữa thôi luôn
rằng vì nếu thì tại đâu bao nhiêu mấy hơn nhất quá lắm đều cả tất mỗi từng chưa hết
ok okay xin cảm ơn chào
""".split())

_WORD = re.compile(r"[0-9A-Za-zÀ-ỹ]+", re.UNICODE)


def _words(s):
    return [w for w in _WORD.findall(s.lower())]


def _keywords(texts, k=8):
    cnt = Counter()
    for t in texts:
        ws = _words(t)
        for a, b in zip(ws, ws[1:]):
            if a not in STOP and b not in STOP and len(a) > 1 and len(b) > 1:
                cnt[a + " " + b] += 2
        for w in ws:
            if w not in STOP and len(w) > 2:
                cnt[w] += 1
    out = []
    for w, _ in cnt.most_common(40):
        if any(w in o or o in w for o in out):
            continue
        out.append(w)
        if len(out) >= k:
            break
    return out


def _pick(sentences, freq, k):
    scored = []
    for i, s in enumerate(sentences):
        ws = [w for w in _words(s) if w not in STOP]
        if not ws:
            continue
        sc = sum(freq[w] for w in ws) / math.sqrt(len(ws) + 2)
        scored.append((sc, i, s))
    best = sorted(scored, reverse=True)[:k]
    return [s for _, i, s in sorted(best, key=lambda x: x[1])]


def extractive(turns):
    """turns: list dict {speaker:'A'|'B', lang, text, vi, time}"""
    if not turns:
        return "Chưa có nội dung hội thoại để tóm tắt."
    vi_all = [t["vi"] for t in turns if t.get("vi")]
    freq = Counter(w for s in vi_all for w in _words(s) if w not in STOP)
    lines = ["TÓM TẮT NỘI DUNG HỘI THOẠI", ""]
    t0, t1 = turns[0]["time"], turns[-1]["time"]
    mins = max(1, round((t1 - t0) / 60)) if t1 > t0 else 1
    import time as _t
    lines.append(f"• Thời gian: {_t.strftime('%H:%M', _t.localtime(t0))} – "
                 f"{_t.strftime('%H:%M', _t.localtime(t1))} (khoảng {mins} phút), {len(turns)} lượt nói.")
    for sp in sorted(set(t["speaker"] for t in turns)):
        ts = [t for t in turns if t["speaker"] == sp]
        if not ts:
            continue
        lg = Counter(t["lang"] for t in ts).most_common(1)[0][0]
        lines.append(f"• Người {sp}: {len(ts)} lượt, nói {langs.name(lg)}.")
    kw = _keywords(vi_all)
    if kw:
        lines.append("• Từ khóa chính: " + ", ".join(kw) + ".")
    lines.append("")
    for sp in sorted(set(t["speaker"] for t in turns)):
        ts = [t for t in turns if t["speaker"] == sp]
        if not ts:
            continue
        sents = []
        for t in ts:
            from engine import split_sentences
            sents.extend(split_sentences(t["vi"]))
        k = max(1, min(6, math.ceil(len(sents) * 0.4)))
        picked = _pick(sents, freq, k)
        lines.append(f"▶ NGƯỜI {sp} trình bày:")
        for s in picked:
            lines.append(f"   - {s}")
        lines.append("")
    lines.append("(Tóm tắt offline: tự trích các câu mang ý chính của từng người.)")
    return "\n".join(lines)


def transcript_text(turns, a_lang_name="", for_ai=False):
    import time as _t
    rows = []
    for t in turns:
        hh = _t.strftime("%H:%M:%S", _t.localtime(t["time"]))
        if t["lang"] == "vi":
            rows.append(f"[{hh}] Người {t['speaker']} (Tiếng Việt): {t['text']}")
        else:
            rows.append(f"[{hh}] Người {t['speaker']} ({langs.name(t['lang'])}): {t['text']}\n"
                        f"      → Tiếng Việt: {t['vi']}")
    return "\n".join(rows)


def gemini(turns, api_key, model="gemini-flash-latest", timeout=40):
    convo = transcript_text(turns, for_ai=True)
    prompt = ("Dưới đây là đoạn hội thoại giữa nhiều người (Người A, B, C…, đã có bản dịch tiếng Việt). "
              "Hãy viết bằng tiếng Việt: 1) Tóm tắt chung 3-5 câu; 2) Ý chính của từng người (gạch đầu dòng); "
              "3) Các thỏa thuận/việc cần làm (nếu có). "
              "Không bịa thêm thông tin.\n\n" + convo)
    url = (f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key="
           + api_key)
    body = json.dumps({"contents": [{"parts": [{"text": prompt}]}]}).encode("utf-8")
    req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        data = json.loads(r.read().decode("utf-8"))
    text = "".join(p.get("text", "") for p in data["candidates"][0]["content"]["parts"])
    return "TÓM TẮT NỘI DUNG HỘI THOẠI (AI online)\n\n" + text.strip()
