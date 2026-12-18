package com.tripmic.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** RBJ biquad filter. */
class Biquad {
    private var b0 = 1f; private var b1 = 0f; private var b2 = 0f
    private var a1 = 0f; private var a2 = 0f
    private var z1 = 0f; private var z2 = 0f

    private fun set(nb0: Double, nb1: Double, nb2: Double, na0: Double, na1: Double, na2: Double) {
        b0 = (nb0 / na0).toFloat(); b1 = (nb1 / na0).toFloat(); b2 = (nb2 / na0).toFloat()
        a1 = (na1 / na0).toFloat(); a2 = (na2 / na0).toFloat()
    }

    fun highpass(sr: Int, fc: Double, q: Double = 0.7071) {
        val w = 2 * PI * fc / sr; val c = cos(w); val al = sin(w) / (2 * q)
        set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
    }

    fun peaking(sr: Int, f0: Double, q: Double, gainDb: Double) {
        val a = 10.0.pow(gainDb / 40); val w = 2 * PI * f0 / sr; val c = cos(w); val al = sin(w) / (2 * q)
        set(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
    }

    fun reset() { z1 = 0f; z2 = 0f }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

/** Small Freeverb-style reverb (4 combs + 2 allpass). */
class Reverb {
    private class Comb(n: Int) {
        val buf = FloatArray(n); var i = 0; var s = 0f
        fun p(x: Float): Float {
            val o = buf[i]; s = o * 0.8f + s * 0.2f; buf[i] = x + s * 0.84f
            if (++i == buf.size) i = 0
            return o
        }
    }
    private class Allpass(n: Int) {
        val buf = FloatArray(n); var i = 0
        fun p(x: Float): Float {
            val b = buf[i]; buf[i] = x + b * 0.5f
            if (++i == buf.size) i = 0
            return b - x
        }
    }
    private val combs = intArrayOf(1557, 1617, 1491, 1422).map { Comb(it) }
    private val aps = intArrayOf(225, 556).map { Allpass(it) }

    fun process(x: Float): Float {
        val inp = x * 0.25f
        var s = 0f
        for (c in combs) s += c.p(inp)
        for (a in aps) s = a.p(s)
        return s
    }
}

class Echo(sr: Int) {
    private val buf = FloatArray(sr * 28 / 100); private var i = 0
    fun process(x: Float): Float {
        val d = buf[i]; buf[i] = x + d * 0.4f
        if (++i == buf.size) i = 0
        return d
    }
}

/** Two-tap crossfaded delay-line pitch shifter (ratio 1.0 = no change). */
class PitchShifter {
    private val size = 2048
    private val win = 1024f
    private val buf = FloatArray(size)
    private var w = 0
    private var phase = 0f

    private fun read(d: Float): Float {
        var p = w - d
        if (p < 0f) p += size
        val i = p.toInt() % size
        val f = p - p.toInt()
        val i2 = if (i + 1 == size) 0 else i + 1
        return buf[i] * (1 - f) + buf[i2] * f
    }

    fun process(x: Float, ratio: Float): Float {
        buf[w] = x
        var pb = phase + 0.5f
        if (pb >= 1f) pb -= 1f
        val ga = 1f - abs(2f * phase - 1f)
        val gb = 1f - abs(2f * pb - 1f)
        val y = read(phase * win) * ga + read(pb * win) * gb
        phase += (1f - ratio) / win
        if (phase >= 1f) phase -= 1f
        if (phase < 0f) phase += 1f
        if (++w == size) w = 0
        return y
    }
}

/**
 * Automatic feedback (howl) suppressor.
 * Watches for a narrow tone that keeps growing and drops a notch filter on it; notches expire after 30 s.
 */
class FeedbackGuard(private val sr: Int) {
    private val n = 2048
    private val hop = 512
    private val maxNotches = 8
    private val win = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / (n - 1))).toFloat() }
    private val cosT = DoubleArray(n / 2) { cos(-2.0 * PI * it / n) }
    private val sinT = DoubleArray(n / 2) { sin(-2.0 * PI * it / n) }
    private val ring = FloatArray(n)
    private var pos = 0
    private var sinceHop = 0
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val mag = FloatArray(n / 2)
    private val filters = Array(maxNotches) { Biquad() }
    private val freq = DoubleArray(maxNotches)
    private val gains = DoubleArray(maxNotches)
    private val life = IntArray(maxNotches)
    private var lastPeak = -10
    private var lastMag = 0f
    private var runStart = 0f
    private var persist = 0
    var level: Guard = Guard.STRONG
    var triggers = 0

    val activeNotches: Int get() = life.count { it > 0 }

    /** (frequency Hz, gain dB) of the filters that are active now. */
    fun exportNotches(): List<Pair<Double, Double>> =
        (0 until maxNotches).filter { life[it] > 0 }.map { freq[it] to gains[it] }

    /** Filters learned by the room check: always on. */
    fun preload(list: List<Pair<Double, Double>>) {
        var i = 0
        for ((f, g) in list) {
            if (i >= maxNotches) break
            freq[i] = f; gains[i] = g
            filters[i].peaking(sr, f, if (f < 400.0) 8.0 else 20.0, g)
            filters[i].reset()
            life[i] = Int.MAX_VALUE / 2
            i++
        }
    }

    fun process(x: Float): Float {
        if (level == Guard.OFF) return x
        ring[pos] = x
        if (++pos == n) pos = 0
        if (++sinceHop >= hop) { sinceHop = 0; analyze() }
        var y = x
        for (i in 0 until maxNotches) if (life[i] > 0) y = filters[i].process(y)
        return y
    }

    private fun analyze() {
        for (i in 0 until maxNotches) if (life[i] > 0) life[i]--
        for (i in 0 until n) { re[i] = ring[(pos + i) % n] * win[i]; im[i] = 0f }
        fft()
        val lo = (100.0 * n / sr).toInt()
        val hi = (8000.0 * n / sr).toInt()
        var peak = lo
        var sum = 0f
        for (k in lo..hi) {
            val m = sqrt(re[k] * re[k] + im[k] * im[k]); mag[k] = m; sum += m
            if (m > mag[peak]) peak = k
        }
        val mean = sum / (hi - lo + 1)
        val pm = mag[peak]
        val db = 20f * log10(pm / (n / 4f) + 1e-9f)
        val strong = level == Guard.STRONG
        val tonal = pm > (if (strong) 10f else 16f) * mean && db > (if (strong) -48f else -40f) && peak > lo && peak < hi
        val same = abs(peak - lastPeak) <= 1
        if (tonal && same && pm >= lastMag * 0.97f) persist++
        else { persist = if (tonal) 1 else 0; runStart = pm }
        lastPeak = if (tonal) peak else -10
        lastMag = pm
        val need = if (strong) 3 else 6
        val rise = if (strong) 1.3f else 1.7f
        val loud = db > -10f && persist >= 2 && pm >= runStart * 1.2f
        if ((persist >= need && pm >= runStart * rise) || loud) {
            addNotch(peak); persist = 0; lastPeak = -10
        }
    }

    private fun addNotch(bin: Int) {
        val a = mag[bin - 1]; val b = mag[bin]; val c = mag[bin + 1]
        val den = a - 2 * b + c
        val delta = if (abs(den) > 1e-9f) (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) else 0f
        val f = (bin + delta) * sr.toDouble() / n
        var slot = -1
        for (i in 0 until maxNotches) if (life[i] > 0 && abs(freq[i] - f) < f * 0.03) { slot = i; break }
        val fresh = slot < 0
        if (fresh) slot = (0 until maxNotches).firstOrNull { life[it] == 0 } ?: (0 until maxNotches).minByOrNull { life[it] }!!
        gains[slot] = if (fresh) (if (level == Guard.STRONG) -16.0 else -10.0) else (gains[slot] - 4.0).coerceAtLeast(-30.0)
        freq[slot] = f
        filters[slot].peaking(sr, f, if (f < 400.0) 8.0 else 20.0, gains[slot])
        if (fresh) filters[slot].reset()
        life[slot] = 30 * sr / hop
        triggers++
    }

    private fun fft() {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2; val step = n / len
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = sinT[k * step]
                    val xr = re[i + k + half]; val xi = im[i + k + half]
                    val vr = (xr * wr - xi * wi).toFloat(); val vi = (xr * wi + xi * wr).toFloat()
                    re[i + k + half] = re[i + k] - vr; im[i + k + half] = im[i + k] - vi
                    re[i + k] += vr; im[i + k] += vi
                }
                i += len
            }
            len = len shl 1
        }
    }
}

class Fft(private val n: Int) {
    private val cosT = DoubleArray(n / 2) { cos(-2.0 * PI * it / n) }
    private val sinT = DoubleArray(n / 2) { sin(-2.0 * PI * it / n) }

    fun forward(re: FloatArray, im: FloatArray) {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2; val step = n / len
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = sinT[k * step]
                    val xr = re[i + k + half]; val xi = im[i + k + half]
                    val vr = (xr * wr - xi * wi).toFloat(); val vi = (xr * wi + xi * wr).toFloat()
                    re[i + k + half] = re[i + k] - vr; im[i + k + half] = im[i + k] - vi
                    re[i + k] += vr; im[i + k] += vi
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * Background-noise remover (spectral subtraction with a slowly learned noise profile).
 * Removes steady noise such as engine, fan, wind and hiss. Adds about 11 ms of delay.
 * level: 0 off, 1 medium, 2 strong.
 */
class SpectralDenoiser(sr: Int) {
    private val n = 512
    private val hop = 256
    private val bins = n / 2 + 1
    private val fft = Fft(n)
    private val win = FloatArray(n) { sin(PI * (it + 0.5) / n).toFloat() }
    private val frame = FloatArray(n)
    private val acc = FloatArray(n)
    private val ready = FloatArray(hop)
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val noise = FloatArray(bins) { 1e-7f }
    private val gPrev = FloatArray(bins) { 1f }
    private val ps = FloatArray(bins)
    private var count = 0
    private var warm = 0
    var level = 1

    fun process(x: Float): Float {
        if (level == 0) return x
        val y = ready[count]
        frame[hop + count] = x
        if (++count == hop) {
            run()
            System.arraycopy(frame, hop, frame, 0, hop)
            count = 0
        }
        return y
    }

    private fun run() {
        for (i in 0 until n) { re[i] = frame[i] * win[i]; im[i] = 0f }
        fft.forward(re, im)
        val os = if (level >= 2) 2.5f else 1.5f
        val floorG = if (level >= 2) 0.12f else 0.3f
        for (k in 0 until bins) {
            val p = re[k] * re[k] + im[k] * im[k]
            val nz = noise[k]
            noise[k] = when {
                warm < 40 -> nz + (p - nz) * 0.15f          // first 0.2 s: learn the room
                p < 4f * nz -> nz + (p - nz) * 0.02f        // noise-like bin: follow it
                else -> nz + (p - nz) * 0.0005f             // speech-like bin: almost ignore
            }
            ps[k] = 0.6f * ps[k] + 0.4f * p
            var g = if (ps[k] > 1e-12f) sqrt(max(floorG * floorG, 1f - os * noise[k] / ps[k])) else floorG
            g = if (g > gPrev[k]) gPrev[k] + (g - gPrev[k]) * 0.85f else gPrev[k] + (g - gPrev[k]) * 0.35f
            gPrev[k] = g
            re[k] *= g; im[k] *= g
            if (k in 1 until n / 2) { re[n - k] *= g; im[n - k] *= g }
        }
        warm++
        for (i in 0 until n) im[i] = -im[i]
        fft.forward(re, im)
        for (i in 0 until n) acc[i] += re[i] / n * win[i]
        System.arraycopy(acc, 0, ready, 0, hop)
        System.arraycopy(acc, hop, acc, 0, hop)
        java.util.Arrays.fill(acc, hop, n, 0f)
    }
}

/** Tiny frequency shift (a few Hz): stops feedback from building up, barely audible on speech. */
class FreqShifter(private val sr: Int) {
    private val taps = 63
    private val mid = 31
    private val h = FloatArray(taps) { i ->
        val k = i - mid
        if (k % 2 == 0) 0f else (2.0 / (PI * k) * (0.54 + 0.46 * cos(PI * k / mid))).toFloat()
    }
    private val buf = FloatArray(taps)
    private var pos = 0
    private var ph = 0.0

    fun process(x: Float, hz: Float): Float {
        buf[pos] = x
        var hx = 0f
        var idx = pos
        for (i in 0 until taps) { hx += h[i] * buf[idx]; if (--idx < 0) idx = taps - 1 }
        var di = pos - mid
        if (di < 0) di += taps
        val xd = buf[di]
        ph += 2.0 * PI * hz / sr
        if (ph > 2.0 * PI) ph -= 2.0 * PI
        val y = (xd * cos(ph) - hx * sin(ph)).toFloat()
        if (++pos == taps) pos = 0
        return y
    }
}

/**
 * Echo canceller (partitioned-block frequency-domain NLMS). The reference is our own output, so it removes
 * our voice coming back through the room / Bluetooth speaker (up to about 0.45 s later). Adds ~11 ms of delay.
 * [lag] must be at least the largest audio chunk the engine processes at once.
 */
class EchoCanceller(private val lag: Int) {
    private val b = 512
    private val n = 1024
    private val parts = 44
    private val fft = Fft(n)
    private val xr = Array(parts) { FloatArray(b + 1) }
    private val xi = Array(parts) { FloatArray(b + 1) }
    private val wr = Array(parts) { FloatArray(b + 1) }
    private val wi = Array(parts) { FloatArray(b + 1) }
    private var head = 0
    private val pw = FloatArray(b + 1) { 1e-3f }
    private val mask = (1 shl 16) - 1
    private val ring = FloatArray(1 shl 16)
    private var refCount = 0L
    private var micCount = 0L
    private val mic = FloatArray(b)
    private val err = FloatArray(b)
    private val ready = FloatArray(b)
    private var cnt = 0
    private val tr = FloatArray(n)
    private val ti = FloatArray(n)
    private var hist = 1f
    private var rr = 0

    /** Call with every sample that is sent to the speaker. */
    fun pushRef(v: Float) { ring[(refCount and mask.toLong()).toInt()] = v; refCount++ }

    fun process(x: Float): Float {
        val y = ready[cnt]
        mic[cnt] = x
        micCount++
        if (++cnt == b) { block(); cnt = 0 }
        return y
    }

    private fun ifft() {
        for (i in 0 until n) ti[i] = -ti[i]
        fft.forward(tr, ti)
        val s = 1f / n
        for (i in 0 until n) { tr[i] *= s; ti[i] = -ti[i] * s }
    }

    private fun mirror() { for (k in 1 until b) { tr[n - k] = tr[k]; ti[n - k] = -ti[k] } }

    private fun block() {
        val m = micCount
        val start = m - lag - n
        if (start < 0 || refCount < m - lag) { System.arraycopy(mic, 0, ready, 0, b); return }
        for (i in 0 until n) { tr[i] = ring[((start + i) and mask.toLong()).toInt()]; ti[i] = 0f }
        fft.forward(tr, ti)
        head = (head - 1 + parts) % parts
        System.arraycopy(tr, 0, xr[head], 0, b + 1)
        System.arraycopy(ti, 0, xi[head], 0, b + 1)
        // echo estimate
        for (k in 0..b) {
            var sr = 0f; var si = 0f
            for (p in 0 until parts) {
                val h = (head + p) % parts
                val a = xr[h][k]; val bb = xi[h][k]; val c = wr[p][k]; val d = wi[p][k]
                sr += a * c - bb * d; si += a * d + bb * c
            }
            tr[k] = sr; ti[k] = si
        }
        mirror(); ifft()
        var ey = 0f; var yy = 0f; var dd = 0f
        for (i in 0 until b) {
            val yv = tr[b + i]
            val e = mic[i] - yv
            err[i] = e; ey += e * e; yy += yv * yv; dd += mic[i] * mic[i]
        }
        // error spectrum
        for (i in 0 until b) { tr[i] = 0f; tr[b + i] = err[i] }
        java.util.Arrays.fill(ti, 0f)
        fft.forward(tr, ti)
        for (k in 0..b) {
            var s = 0f
            for (p in 0 until parts) { val h = (head + p) % parts; s += xr[h][k] * xr[h][k] + xi[h][k] * xi[h][k] }
            pw[k] = 0.9f * pw[k] + 0.1f * s
        }
        val mu = if (ey < 2f * yy + 1e-6f) 0.4f else 0.08f      // near-end talking: adapt slowly
        for (k in 0..b) {
            val g = mu / (pw[k] + 1e-6f)
            val er = tr[k]; val ei = ti[k]
            for (p in 0 until parts) {
                val h = (head + p) % parts
                val a = xr[h][k]; val bb = xi[h][k]
                wr[p][k] += g * (a * er + bb * ei)
                wi[p][k] += g * (a * ei - bb * er)
            }
        }
        // keep the filter causal: constrain one partition per block
        val p = rr; rr = (rr + 1) % parts
        for (k in 0..b) { tr[k] = wr[p][k]; ti[k] = wi[p][k] }
        mirror(); ifft()
        for (i in b until n) { tr[i] = 0f; ti[i] = 0f }
        for (i in 0 until b) ti[i] = 0f
        fft.forward(tr, ti)
        System.arraycopy(tr, 0, wr[p], 0, b + 1)
        System.arraycopy(ti, 0, wi[p], 0, b + 1)
        // safeguard: only use the result once it really reduces the echo
        hist = hist * 0.8f + 0.2f * (ey / (dd + 1e-9f))
        System.arraycopy(if (hist < 0.9f) err else mic, 0, ready, 0, b)
    }
}

/**
 * Whole voice path: echo canceller -> gain -> low-cut -> AI/spectral noise remover -> adaptive gate -> clarity EQ
 * -> leveler (AGC) -> anti-howl shift -> feedback guard -> effect -> reverb -> soft limiter.
 */
class VoiceChain(private val sr: Int, private val maxChunk: Int = 1024) {
    private val hp = Biquad(); private var hpHz = -1
    private val presence = Biquad().also { it.peaking(sr, 3000.0, 0.9, 4.0) }
    private val box = Biquad().also { it.peaking(sr, 280.0, 1.0, -2.5) }
    private val denoiser = SpectralDenoiser(sr)
    private val rn: RnNoise? = if (sr == 48000 && RnNoise.available) RnNoise() else null
    private var aec: EchoCanceller? = null
    private val shifter = FreqShifter(sr)
    private val guard = FeedbackGuard(sr)
    private val reverb = Reverb(); private val echo = Echo(sr); private val pitch = PitchShifter()
    private var env = 0f; private var gate = 1f; private var hold = 0; private var ph = 0.0
    private var floorRms = 0.001f
    private var highMs = 0f
    private var tmp = FloatArray(1024)
    private var pw = 0f
    private var agc = 1f
    private var shiftHz = 0
    private var lastTrig = 0
    private var fbPenalty = 0f
    private var roomSafe = 0f
    private var calib = false
    private var calibGain = 1f
    private var calibDb = 0f
    private var baseTrig = 0
    var calibFirstHowlDb = Float.NaN
    var lastInRms = 0f
    val notches: Int get() = guard.activeNotches
    val aiAvailable: Boolean get() = rn != null

    fun setGuard(g: Guard) { guard.level = g }
    fun setShiftHz(h: Int) { shiftHz = h }
    fun release() { rn?.release() }

    /** Filters and safe gain found by the room check. */
    fun setRoom(list: List<Pair<Double, Double>>, safeGain: Float) { guard.preload(list); roomSafe = safeGain }

    fun startCalibration() { calib = true; baseTrig = guard.triggers; calibFirstHowlDb = Float.NaN; guard.level = Guard.STRONG }
    fun setCalibDb(db: Float) { calibDb = db; calibGain = 10f.pow(db / 20f) }
    fun exportNotches() = guard.exportNotches()
    val calibHowls: Int get() = guard.triggers - baseTrig

    fun process(inp: ShortArray, n: Int, out: ShortArray, c: Config, outGain: Float, lowBatt: Boolean) {
        if (tmp.size < n) tmp = FloatArray(n)
        if (hpHz != c.highPassHz) { hpHz = c.highPassHz; hp.highpass(sr, hpHz.toDouble()) }
        val ai = rn != null && c.aiNoise && !calib && !lowBatt
        denoiser.level = if (ai || calib || lowBatt) 0 else c.noiseRed
        val useAec = c.aec && !calib
        if (useAec && aec == null) aec = EchoCanceller(maxChunk)
        val ae = if (useAec) aec else null
        val gain = c.micGainPct / 100f * (if (calib) calibGain else 1f)
        val thr = 10.0.pow(c.gateDb / 20.0).toFloat()
        val thrEff = max(thr, floorRms * 6f)
        val wet = if (lowBatt || calib) 0f else c.reverbPct / 100f
        val fx = if (lowBatt || calib) Fx.NONE else c.fx
        val holdMax = sr / 4
        var si = 0f
        var sp = 0f
        var sg = 0f
        for (i in 0 until n) {
            var x = inp[i] / 32768f
            si += x * x
            if (ae != null) x = ae.process(x)
            x = hp.process(x * gain)
            x = if (ai) rn!!.process(x) else denoiser.process(x)
            sp += x * x
            if (c.gateOn && !calib) {
                val a = abs(x)
                env = if (a > env) a else env * 0.9995f
                if (env > thrEff) hold = holdMax else if (hold > 0) hold--
                val target = if (hold > 0) 1f else 0f
                gate += (target - gate) * (if (target > gate) 0.05f else 0.002f)
                x *= gate
            }
            if (c.clarity && !calib) x = box.process(presence.process(x))
            tmp[i] = x
            sg += x * x
        }
        lastInRms = sqrt(si / n)

        val br = sqrt(sp / n)
        if (br < floorRms) floorRms = floorRms * 0.9f + br * 0.1f
        else if (br < floorRms * 3f) { floorRms += (br - floorRms) * (n / (sr * 4f)); highMs = 0f }
        else { highMs += n * 1000f / sr; if (highMs > 10000f) { floorRms = br * 0.5f; highMs = 0f } }
        if (floorRms < 0.0003f) floorRms = 0.0003f

        val trig = guard.triggers
        if (trig != lastTrig) { fbPenalty = min(1f, fbPenalty + 0.3f * (trig - lastTrig)); lastTrig = trig }
        fbPenalty = max(0f, fbPenalty - n / (sr * 45f))
        if (calib && calibFirstHowlDb.isNaN() && guard.triggers > baseTrig) calibFirstHowlDb = calibDb

        val g0 = agc
        if (c.loudness > 0 && !calib) {
            val up = (n / (0.01f * sr)).coerceAtMost(1f)
            val down = (n / (0.15f * sr)).coerceAtMost(1f)
            val blockPow = sg / n
            pw += (blockPow - pw) * (if (blockPow > pw) up else down)
            val rms = sqrt(pw)
            val target = when (c.loudness) { 1 -> 0.10f; 2 -> 0.18f; else -> 0.28f }
            var maxG = when (c.loudness) { 1 -> 6f; 2 -> 12f; else -> 20f } * (1f - 0.6f * fbPenalty)
            if (roomSafe > 0f) maxG = min(maxG, max(1f, roomSafe / max(gain, 0.1f)))
            val voiced = rn == null || !ai || rn.vad > 0.5f
            if (rms > 0.006f && voiced) {
                val want = (target / rms).coerceIn(0.6f, maxG)
                agc += (want - agc) * (if (want < agc) 0.5f else 0.03f)
            }
            if (agc > maxG) agc += (maxG - agc) * 0.2f
        } else agc = 1f
        val g1 = agc

        for (i in 0 until n) {
            var x = tmp[i] * (g0 + (g1 - g0) * (i + 1) / n)
            if (shiftHz > 0 && !calib) x = shifter.process(x, shiftHz.toFloat())
            x = guard.process(x)
            x = when (fx) {
                Fx.NONE -> x
                Fx.ECHO -> x + echo.process(x) * 0.45f
                Fx.ROBOT -> { ph += 2 * PI * 70 / sr; if (ph > 2 * PI) ph -= 2 * PI; x * (0.35f + 0.65f * sin(ph).toFloat()) }
                Fx.CHILD -> pitch.process(x, 1.35f)
                Fx.LOW -> pitch.process(x, 0.75f)
                Fx.HARMONY -> x * 0.8f + pitch.process(x, 1.26f) * 0.5f
            }
            if (wet > 0f) x += reverb.process(x) * wet * 1.5f
            x = softLimit(x) * outGain
            ae?.pushRef(x)
            out[i] = (x * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
}
