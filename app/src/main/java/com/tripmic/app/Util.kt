package com.tripmic.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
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
