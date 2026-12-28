package com.tripmic.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun hasMic(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

fun batteryPct(ctx: Context): Int {
    val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
    val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
    val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
    val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    return if (plugged) 100 else l * 100 / s
}

fun recordingsDir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "recordings").apply { mkdirs() }

/** Minimal 16-bit mono PCM WAV writer. */
class WavWriter private constructor(private val f: RandomAccessFile, private val sr: Int) {
    private var bytes = 0L
    init { f.write(ByteArray(44)) }

    fun write(buf: ShortArray, n: Int) {
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) bb.putShort(buf[i])
        f.write(bb.array()); bytes += n * 2
    }

    fun close() {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt((36 + bytes).toInt()); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(sr); h.putInt(sr * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(bytes.toInt())
        f.seek(0); f.write(h.array()); f.close()
    }

    companion object {
        fun create(ctx: Context, sr: Int): WavWriter {
            val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".wav"
            return WavWriter(RandomAccessFile(File(recordingsDir(ctx), name), "rw"), sr)
        }
    }
}

/** Phones differ in which microphone "source" they accept; try them in order until one opens. */
object MicSourceFinder {
    fun sources(systemAec: Boolean): List<Int> {
        val l = ArrayList<Int>()
        if (systemAec) l.add(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        if (Build.VERSION.SDK_INT >= 29) l.add(MediaRecorder.AudioSource.VOICE_PERFORMANCE)
        l.add(MediaRecorder.AudioSource.MIC)
        l.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 24) l.add(MediaRecorder.AudioSource.UNPROCESSED)
        l.add(MediaRecorder.AudioSource.CAMCORDER)
        return l
    }

    fun name(src: Int) = when (src) {
        MediaRecorder.AudioSource.MIC -> "MIC"
        MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
        10 -> "VOICE_PERFORMANCE"
        else -> "source $src"
    }

    fun tryOpen(sr: Int, bytes: Int, src: Int): AudioRecord? = try {
        val r = AudioRecord.Builder().setAudioSource(src)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(bytes).build()
        if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
    } catch (e: Exception) { null }

    /** First source that opens: (record, source). */
    fun open(sr: Int, bytes: Int, list: List<Int>): Pair<AudioRecord, Int>? {
        for (s in list) { val r = tryOpen(sr, bytes, s); if (r != null) return r to s }
        return null
    }
}
