package com.tripmic.app

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/** Transparent below 0.7, squeezes peaks smoothly towards 1.0 (no harsh clipping). */
fun softLimit(x: Float): Float {
    val a = abs(x)
    if (a < 0.7f) return x
    val y = 0.7f + 0.3f * tanh((a - 0.7f) / 0.3f)
    return if (x < 0f) -y else y
}

/** Reads the WAV the speech engine writes and plays it again, louder and evened out. */
object Wav {
    class Pcm(val sr: Int, val data: ShortArray)

    fun read(f: File): Pcm? {
        return try {
            val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            if (b.limit() < 44) return null
            var pos = 12
            var sr = 0
            var ch = 1
            var bits = 16
            var dataStart = -1
            var dataLen = 0
            while (pos + 8 <= b.limit()) {
                val id = String(ByteArray(4) { b.get(pos + it) })
                val len = b.getInt(pos + 4)
                if (id == "fmt ") { ch = b.getShort(pos + 10).toInt(); sr = b.getInt(pos + 12); bits = b.getShort(pos + 22).toInt() }
                if (id == "data") {
                    dataStart = pos + 8
                    dataLen = if (len <= 0 || dataStart + len > b.limit()) b.limit() - dataStart else len
                    break
                }
                pos += 8 + len + (len and 1)
            }
            if (dataStart < 0 || bits != 16 || sr <= 0 || ch < 1) return null
            val frames = dataLen / (2 * ch)
            val out = ShortArray(frames)
            for (i in 0 until frames) {
                var s = 0
                for (c in 0 until ch) s += b.getShort(dataStart + (i * ch + c) * 2).toInt()
                out[i] = (s / ch).toShort()
            }
            Pcm(sr, out)
        } catch (e: Exception) { null }
    }

    fun boostAndPlay(
        p: Pcm, targetRms: Float, bassDb: Int, trebleDb: Int, reverbPct: Int, stopped: () -> Boolean,
        onTrack: (AudioTrack?) -> Unit, preferred: AudioDeviceInfo?,
    ) {
        if (p.data.isEmpty()) return
        // tone shaping and hall before the loudness step
        val extra = if (reverbPct > 0) p.sr * 6 / 10 else 0
        val n = p.data.size + extra
        val lo = Biquad().also { it.peaking(p.sr, 120.0, 0.8, bassDb.toDouble()) }
        val hi = Biquad().also { it.peaking(p.sr, 6000.0, 0.8, trebleDb.toDouble()) }
        val rv = Reverb()
        val f = FloatArray(n)
        for (i in 0 until n) {
            var x = if (i < p.data.size) p.data[i] / 32768f else 0f
            if (bassDb != 0) x = lo.process(x)
            if (trebleDb != 0) x = hi.process(x)
            if (reverbPct > 0) x += rv.process(x) * reverbPct / 100f * 1.5f
            f[i] = x
        }
        var sum = 0.0
        for (x in f) sum += x.toDouble() * x
        val rms = sqrt(sum / n)
        val g = (targetRms / max(rms, 1e-4)).toFloat().coerceIn(1f, 10f)
        val out = ShortArray(n) { (softLimit(f[it] * g) * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
        val minBuf = AudioTrack.getMinBufferSize(p.sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(p.sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(minBuf, 16384)).build()
        preferred?.let { t.setPreferredDevice(it) }
        onTrack(t)
        try {
            t.play()
            var off = 0
            while (off < n && !stopped()) {
                val w = t.write(out, off, min(4096, n - off))
                if (w <= 0) break
                off += w
            }
            val end = SystemClock.elapsedRealtime() + n * 1000L / p.sr + 700
            while (!stopped() && t.playbackHeadPosition < n && SystemClock.elapsedRealtime() < end) Thread.sleep(20)
        } catch (e: Exception) {
        } finally {
            runCatching { t.stop() }
            t.release()
            onTrack(null)
        }
    }
}
