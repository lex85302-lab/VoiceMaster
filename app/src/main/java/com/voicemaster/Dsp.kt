package com.voicemaster

import kotlin.math.*

object Dsp {
    const val SR = 48000

    class Biquad(
        private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0
        fun process(x: Float): Float {
            val xd = x.toDouble()
            val y = b0 * xd + z1
            z1 = b1 * xd - a1 * y + z2
            z2 = b2 * xd - a2 * y
            return y.toFloat()
        }
        fun filt(buf: FloatArray) { for (i in buf.indices) buf[i] = process(buf[i]) }
    }

    private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
        Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

    fun highpass(f: Double, q: Double = 0.7071): Biquad {
        val w = 2 * PI * f / SR; val c = cos(w); val al = sin(w) / (2 * q)
        return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
    }

    fun peaking(f: Double, q: Double, gDb: Double): Biquad {
        val a = 10.0.pow(gDb / 40); val w = 2 * PI * f / SR
        val c = cos(w); val al = sin(w) / (2 * q)
        return make(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
    }

    fun highShelf(f: Double, gDb: Double): Biquad {
        val a = 10.0.pow(gDb / 40); val w = 2 * PI * f / SR
        val c = cos(w); val al = sin(w) / 2 * sqrt(2.0)
        val t = 2 * sqrt(a) * al
        return make(
            a * ((a + 1) + (a - 1) * c + t), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - t),
            (a + 1) - (a - 1) * c + t, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - t
        )
    }

    /** step = source samples per output sample (Catmull-Rom interpolation) */
    fun resample(x: FloatArray, step: Double): FloatArray {
        val n = (x.size / step).toInt()
        val out = FloatArray(n)
        val last = x.size - 1
        for (i in 0 until n) {
            val p = i * step
            val i1 = p.toInt()
            val t = (p - i1).toFloat()
            val y0 = x[max(i1 - 1, 0)]; val y1 = x[i1]
            val y2 = x[min(i1 + 1, last)]; val y3 = x[min(i1 + 2, last)]
            val a = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3
            val b = y0 - 2.5f * y1 + 2f * y2 - 0.5f * y3
            val c = -0.5f * y0 + 0.5f * y2
            out[i] = ((a * t + b) * t + c) * t + y1
        }
        return out
    }

    /** WSOLA time-stretch. ratio = outLen / inLen. Pitch မပြောင်းပါ။ */
    fun stretch(x: FloatArray, ratio: Double): FloatArray {
        val win = 2048; val hs = win / 2; val tol = 400
        val outLen = (x.size * ratio).toInt()
        val ha = hs / ratio
        val xp = FloatArray(x.size + win + 2 * tol + 16)
        System.arraycopy(x, 0, xp, tol, x.size)
        val out = FloatArray(outLen + win)
        val norm = FloatArray(outLen + win)
        val w = FloatArray(win) { (0.5 - 0.5 * cos(2 * PI * it / win)).toFloat() }
        var prev = -1
        var k = 0
        while (k * hs < outLen) {
            val nominal = tol + (k * ha).toInt()
            var best = nominal
            if (prev >= 0) {
                val target = prev + hs
                var bestC = -1e30
                var d = -tol
                while (d <= tol) {
                    val cand = nominal + d
                    var c = 0.0
                    var j = 0
                    while (j < hs) { c += xp[cand + j] * xp[target + j]; j += 4 }
                    if (c > bestC) { bestC = c; best = cand }
                    d += 2
                }
            }
            val o = k * hs
            for (j in 0 until win) { out[o + j] += xp[best + j] * w[j]; norm[o + j] += w[j] }
            prev = best
            k++
        }
        return FloatArray(outLen) { i -> if (norm[i] > 1e-3f) out[i] / norm[i] else out[i] }
    }

    fun pitch(x: FloatArray, semis: Double): FloatArray {
        if (abs(semis) < 0.01) return x
        val r = 2.0.pow(semis / 12)
        val y = resample(x, r)
        return stretch(y, x.size.toDouble() / y.size)
    }

    fun trimSilence(x: FloatArray, thr: Float = 0.004f, keep: Int = SR / 20): FloatArray {
        var s = 0
        while (s < x.size && abs(x[s]) < thr) s++
        var e = x.size - 1
        while (e > s && abs(x[e]) < thr) e--
        if (s >= e) return x
        s = max(0, s - keep); e = min(x.size - 1, e + keep)
        return x.copyOfRange(s, e + 1)
    }

    fun normalizeActive(x: FloatArray, targetDb: Double = -20.0) {
        var sum = 0.0; var n = 0
        for (v in x) if (abs(v) > 0.01f) { sum += v * v; n++ }
        if (n == 0) return
        val g = (10.0.pow(targetDb / 20) / sqrt(sum / n)).toFloat()
        for (i in x.indices) x[i] *= g
    }

    fun deess(x: FloatArray, amount: Double) {
        if (amount <= 0.0) return
        val hp = highpass(5500.0)
        val att = exp(-1.0 / (0.001 * SR)); val rel = exp(-1.0 / (0.03 * SR))
        val thr = 0.03
        var env = 0.0
        for (i in x.indices) {
            val s = hp.process(x[i])
            val a = abs(s).toDouble()
            env = a + (if (a > env) att else rel) * (env - a)
            if (env > thr) {
                val g = (thr / env).pow(amount)
                x[i] = (x[i] - s * (1.0 - g)).toFloat()
            }
        }
    }

    fun compress(x: FloatArray, thrDb: Double, ratio: Double, attMs: Double, relMs: Double) {
        val att = exp(-1.0 / (attMs * 0.001 * SR)); val rel = exp(-1.0 / (relMs * 0.001 * SR))
        var envDb = -120.0
        for (i in x.indices) {
            val lv = 20 * log10(max(abs(x[i]).toDouble(), 1e-6))
            envDb = lv + (if (lv > envDb) att else rel) * (envDb - lv)
            val over = envDb - thrDb
            if (over > 0) x[i] = (x[i] * 10.0.pow(-over * (1 - 1 / ratio) / 20)).toFloat()
        }
    }
     fun shortenPauses(x: FloatArray, maxSec: Double, thr: Float = 0.008f): FloatArray {
        val maxLen = (maxSec * SR).toInt()
        val out = FloatList()
        var run = 0
        for (v in x) {
            if (abs(v) < thr) {
                run++
                if (run <= maxLen) out.add(v)
            } else {
                run = 0
                out.add(v)
            }
        }
        return out.toArray()
        }

    fun voiceChain(x0: FloatArray, srcSr: Int, s: Settings, preview: Boolean): FloatArray {
        var x = if (srcSr != SR) resample(x0, srcSr.toDouble() / SR) else x0
        if (preview) x = x.copyOf(min(x.size, 20 * SR))
        x = trimSilence(x)
        if (s.maxPause > 0.0) x = shortenPauses(x, s.maxPause)
        normalizeActive(x)
        x = pitch(x, s.pitch)
        highpass(80.0).filt(x)
        peaking(250.0, 1.0, -2.0).filt(x)
        if (s.bass != 0.0) peaking(120.0, 0.9, s.bass).filt(x)
        if (s.clarity != 0.0) {
            peaking(3500.0, 1.0, s.clarity).filt(x)
            highShelf(10000.0, s.clarity * 0.5).filt(x)
        }
        deess(x, s.deess)
        compress(x, -18.0, 1.0 + s.comp * 3.0, 5.0, 150.0)
        val f = min(480, x.size / 2)
        for (i in 0 until f) { val g = i / f.toFloat(); x[i] *= g; x[x.size - 1 - i] *= g }
        return x
    }

    /** BS.1770 loudness (48kHz). Voice ကို mono၊ output က dual-mono ဖြစ်လို့ +3dB ထည့်တွက်ထားတယ် */
    class LufsMeter {
        private val s1 = Biquad(1.53512485958697, -2.69169618940638, 1.19839281085285, -1.69065929318241, 0.73248077421585)
        private val s2 = Biquad(1.0, -2.0, 1.0, -1.99004745483398, 0.99007225036621)
        private val subs = ArrayList<Double>()
        private var acc = 0.0
        private var cnt = 0
        fun add(v: Float) {
            val y = s2.process(s1.process(v))
            acc += y * y
            if (++cnt == 4800) { subs.add(acc); acc = 0.0; cnt = 0 }
        }
        private fun l(z: Double) = -0.691 + 10 * log10(2 * z)
        fun lufs(): Double {
            val blocks = ArrayList<Double>()
            for (i in 0..subs.size - 4) blocks.add((subs[i] + subs[i + 1] + subs[i + 2] + subs[i + 3]) / 19200.0)
            val g1 = blocks.filter { l(it) > -70 }
            if (g1.isEmpty()) return -70.0
            val rel = l(g1.average()) - 10
            val g2 = g1.filter { l(it) > rel }
            if (g2.isEmpty()) return -70.0
            return l(g2.average())
        }
    }

    fun soft(x: Float): Float {
        val a = abs(x)
        if (a <= 0.7f) return x
        val o = 0.7f + 0.19f * tanh((a - 0.7f) / 0.19f)
        return if (x < 0) -o else o
    }

    fun wavHeader(frames: Long): ByteArray {
        val dataLen = frames * 4
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt((36 + dataLen).toInt())
        b.put("WAVE".toByteArray()); b.put("fmt ".toByteArray())
        b.putInt(16); b.putShort(1); b.putShort(2)
        b.putInt(SR); b.putInt(SR * 4); b.putShort(4); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(dataLen.toInt())
        return b.array()
    }
}
