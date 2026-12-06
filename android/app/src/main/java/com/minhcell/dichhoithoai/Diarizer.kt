package com.minhcell.dichhoithoai

import kotlin.math.sqrt

/** Gom các câu nói theo giọng: A, B, C, D… (không phụ thuộc ngôn ngữ). */
class Diarizer(var threshold: Float = 0.5f) {
    private val minNew = 1.2f   // câu ngắn hơn (giây) không tạo người nói mới
    private val cent = ArrayList<FloatArray>()
    private var prev = -1

    @Synchronized fun reset() { cent.clear(); prev = -1 }

    private fun norm(v: FloatArray): Float { var s = 0f; for (x in v) s += x * x; return sqrt(s) + 1e-9f }
    private fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }
    private fun sims(e: FloatArray) = cent.map { dot(e, it) / norm(it) }

    @Synchronized fun peek(e: FloatArray): Int {
        if (cent.isEmpty()) return 0
        val s = sims(e)
        val b = s.indices.maxByOrNull { s[it] }!!
        return if (s[b] >= threshold) b else cent.size
    }

    @Synchronized fun assign(e: FloatArray, dur: Float): Int {
        if (cent.isNotEmpty()) {
            val s = sims(e)
            val order = s.indices.sortedByDescending { s[it] }
            var b = order[0]
            // giống nhau ngang ngửa -> ưu tiên đổi lượt (hội thoại thường luân phiên)
            if (cent.size > 1 && b == prev && s[b] - s[order[1]] < 0.03f && s[order[1]] >= threshold) b = order[1]
            if (s[b] >= threshold || dur < minNew) {
                val c = cent[b]; for (i in c.indices) c[i] += e[i] * dur
                prev = b; return b
            }
        }
        cent.add(FloatArray(e.size) { e[it] * dur })
        prev = cent.size - 1
        return prev
    }

    /** Xác định lại toàn bộ hội thoại -> chỉ số người nói của từng câu. */
    @Synchronized fun recluster(embs: List<FloatArray>, durs: List<Float>): List<Int> {
        reset()
        var labs = embs.indices.map { assign(embs[it], durs[it]) }
        repeat(3) {
            val k = (labs.maxOrNull() ?: 0) + 1
            val cs = (0 until k).map { c ->
                val v = FloatArray(embs[0].size)
                for (i in embs.indices) if (labs[i] == c) for (j in v.indices) v[j] += embs[i][j] * durs[i]
                val n = norm(v); FloatArray(v.size) { v[it] / n }
            }
            labs = embs.map { e -> cs.indices.maxByOrNull { dot(e, cs[it]) }!! }
        }
        val map = LinkedHashMap<Int, Int>()
        val out = labs.map { map.getOrPut(it) { map.size } }
        cent.clear()
        for (c in 0 until map.size) {
            val v = FloatArray(embs[0].size)
            for (i in embs.indices) if (out[i] == c) for (j in v.indices) v[j] += embs[i][j] * durs[i]
            cent.add(v)
        }
        prev = out.lastOrNull() ?: -1
        return out
    }

    companion object {
        fun name(i: Int) = if (i < 10) "ABCDEFGHIJ"[i].toString() else (i + 1).toString()
    }
}
