package com.tripmic.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Self-test and measurements, so problems can be found on the phone itself. */
object Diag {
    private fun db(rms: Double) = if (rms <= 1e-9) -99 else (20 * log10(rms)).toInt()

    /** Opens each microphone source for 0.3 s and reports the level. */
    fun probeSources(ctx: Context): List<String> {
        if (!hasMic(ctx)) return listOf("❌ " + tr("Microphone permission is not allowed", "மைக் அனுமதி வழங்கப்படவில்லை"))
        val out = ArrayList<String>()
        val sr = 48000
        for (src in MicSourceFinder.sources(false)) {
            val r = MicSourceFinder.tryOpen(sr, sr / 2, src)
            if (r == null) { out.add("❌ ${MicSourceFinder.name(src)}: " + tr("cannot open", "திறக்க முடியவில்லை")); continue }
            try {
                r.startRecording()
                val buf = ShortArray(sr / 10)
                var sum = 0.0; var n = 0
                val end = SystemClock.elapsedRealtime() + 400
                while (SystemClock.elapsedRealtime() < end) {
                    val k = r.read(buf, 0, buf.size)
                    if (k <= 0) break
                    for (i in 0 until k) { val v = buf[i] / 32768.0; sum += v * v }
                    n += k
                }
                val level = if (n > 0) db(sqrt(sum / n)) else -99
                out.add((if (level > -85) "✅" else "⚠") + " ${MicSourceFinder.name(src)}: " + tr("opens, level", "திறக்கிறது, அளவு") + " $level dB" +
                    if (level <= -85) tr(" (silent - blocked by another app or the phone?)", " (அமைதி - வேறு செயலி அல்லது போன் தடுக்கிறதா?)") else "")
            } catch (e: Exception) { out.add("❌ ${MicSourceFinder.name(src)}: ${e.message}") }
            finally { runCatching { r.stop() }; r.release() }
        }
        return out
    }

    /** Plays short clicks and listens for them with the microphone: round-trip delay in milliseconds, or null. */
    fun lagTest(ctx: Context): Int? {
        if (!hasMic(ctx)) return null
        val sr = 48000
        val cfg = ConfigRepo.config.value
        val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = MicSourceFinder.open(sr, max(min, sr), listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION))?.first ?: return null
        val click = ShortArray(sr / 25) { if (it < 140) (28000 * sin(2 * Math.PI * 1800 * it / sr)).toInt().toShort() else 0 }
        val results = ArrayList<Int>()
        var trk: AudioTrack? = null
        try {
            val tMin = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            trk = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(max(tMin, click.size * 4)).build()
            AudioRoute.outputFor(ctx, cfg.voiceOut, cfg.keepBt)?.let { trk.setPreferredDevice(it) }
            rec.startRecording(); trk.play()
            val chunk = ShortArray(96)
            for (trial in 0 until 4) {
                // quiet period, measure background
                var noisePeak = 0
                val quietEnd = SystemClock.elapsedRealtime() + 500
                while (SystemClock.elapsedRealtime() < quietEnd) {
                    val k = rec.read(chunk, 0, chunk.size); if (k <= 0) break
                    for (i in 0 until k) noisePeak = max(noisePeak, abs(chunk[i].toInt()))
                }
                val threshold = max(4000, noisePeak * 6)
                val t0 = System.nanoTime()
                trk.write(click, 0, click.size)
                var found = -1
                val listenEnd = SystemClock.elapsedRealtime() + 1500
                while (SystemClock.elapsedRealtime() < listenEnd && found < 0) {
                    val k = rec.read(chunk, 0, chunk.size); if (k <= 0) break
                    var pk = 0
                    for (i in 0 until k) pk = max(pk, abs(chunk[i].toInt()))
                    if (pk > threshold) found = ((System.nanoTime() - t0) / 1_000_000L).toInt()
                }
                if (found >= 0 && trial > 0) results.add(found)   // first trial warms up the audio path
            }
        } catch (e: Exception) {
        } finally {
            runCatching { rec.stop() }; rec.release()
            runCatching { trk?.stop() }; trk?.release()
        }
        if (results.size < 2) return null
        results.sort()
        return results[results.size / 2]
    }

    private fun yn(b: Boolean) = if (b) "✅" else "❌"

    /** Runs all checks on a background thread and reports each line as it is ready. */
    fun runSelfTest(ctx: Context, onLine: (String) -> Unit, onDone: (String) -> Unit) {
        Thread {
            val all = ArrayList<String>()
            fun add(s: String) { all.add(s); onLine(s) }
            val am = ctx.getSystemService(AudioManager::class.java)
            add("TripMic ${try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }}  |  ${Build.MANUFACTURER} ${Build.MODEL}  |  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            add("${yn(hasMic(ctx))} " + tr("Microphone permission", "மைக் அனுமதி"))
            add("${yn(PlayerBridge.enabled(ctx))} " + tr("Notification access (lyrics follow the song)", "அறிவிப்பு அணுகல் (வரிகள் பாடலைப் பின்தொடர)"))
            add("ℹ " + tr("Audio: sample rate", "ஆடியோ: மாதிரி வீதம்") + " ${am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)}, " + tr("buffer", "பஃபர்") + " ${am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)}")
            val outs = AudioRoute.listOutputs(ctx)
            add("🔊 " + tr("Outputs", "வெளியீடுகள்") + ": " + (if (outs.isEmpty()) "-" else outs.joinToString("; ") { it.label }))
            add("🎚 " + tr("Active output", "செயலில் உள்ள வெளியீடு") + ": " + AudioRoute.outputInfo(ctx).second)
            add("${yn(RnNoise.available)} " + tr("AI noise remover available", "AI இரைச்சல் நீக்கி உள்ளது"))
            if (MicState.running.value) add("⚠ " + tr("The mic is on. Stop it first for a clean test.", "மைக் இயங்குகிறது. சரியான சோதனைக்கு முதலில் நிறுத்துங்கள்."))
            else probeSources(ctx).forEach { add(it) }
            // offline voices
            val latch = CountDownLatch(1)
            VoiceCheck.check(ctx) { m, _ ->
                add("🗣 " + tr("Offline voices", "இணையமில்லா குரல்கள்") + ": " + Script.speakable.joinToString("  ") { (l, n) -> (if (m[l] == true) "✅" else "❌") + n })
                latch.countDown()
            }
            latch.await(8, TimeUnit.SECONDS)
            val info = PlayerBridge.info(ctx)
            add((if (info != null) "✅" else "ℹ") + " " + tr("Player", "பிளேயர்") + ": " + (info?.let { "${it.title.ifBlank { "?" }} (${it.pkg}) ${if (it.playing) "▶" else "⏸"}" } ?: tr("no song detected", "பாடல் கண்டறியப்படவில்லை")))
            val c = ConfigRepo.config.value
            add("⚙ " + "mode=${c.mode} loudness=${c.loudness} gate=${c.gateOn} ai=${c.aiNoise} noiseRed=${c.noiseRed} latency=${c.latency} guard=${c.guard} duck=${c.duck}")
            add("🌐 " + tr("Translation", "மொழிபெயர்ப்பு") + ": " + (Translate.lastEngine.ifBlank { tr("not used yet", "இன்னும் பயன்படுத்தப்படவில்லை") }) + (if (Translate.lastError.isNotBlank()) "  (${Translate.lastError})" else ""))
            add("👥 " + "host=${GroupHost.running.value} guest=${GroupGuest.status.value}")
            onDone(all.joinToString("\n"))
        }.start()
    }
}
