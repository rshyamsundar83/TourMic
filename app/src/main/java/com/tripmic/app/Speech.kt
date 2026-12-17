package com.tripmic.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioTrack
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale

object Script {
    private fun isTamil(c: Char) = c.code in 0x0B80..0x0BFF

    /** Splits text into runs of Tamil / non-Tamil so each run is spoken with the right voice. */
    fun split(text: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val sb = StringBuilder()
        var cur: Boolean? = null
        for (c in text) {
            val kind: Boolean? = if (isTamil(c)) true else if (c.isLetter()) false else null
            if (kind != null && cur != null && kind != cur) {
                if (sb.isNotBlank()) out.add(sb.toString().trim() to cur)
                sb.clear()
            }
            if (kind != null) cur = kind
            sb.append(c)
        }
        if (sb.isNotBlank()) out.add(sb.toString().trim() to (cur ?: false))
        return out
    }
}

/** Offline-capable text-to-speech: Tamil/English switching, repeat, gap, and a loudness boost. */
class Speaker(
    private val ctx: Context,
    private val handler: Handler,
    private val onBusy: (Boolean) -> Unit,
) {
    private class Job(val segs: List<Pair<String, Boolean>>, var left: Int, val gapMs: Long, val rate: Float)

    private var tts: TextToSpeech? = null
    private var ready = false
    private val pendingStart = ArrayList<() -> Unit>()
    private val jobs = ArrayDeque<Job>()
    private var cur: Job? = null
    private var idx = 0
    private var running = false
    @Volatile private var gen = 0
    private var curId = ""
    private var curFile: File? = null
    private var viaFile = true
    @Volatile private var playing: AudioTrack? = null
    private val gapRunnable = Runnable { cur?.let { speakSeg(it) } }

    /** repeat: number of times; 0 = until stopped. */
    fun enqueue(text: String, repeat: Int, gapSec: Int, ratePct: Int) {
        val segs = Script.split(text)
        if (segs.isEmpty()) { if (!running) onBusy(false); return }
        jobs.addLast(Job(segs, if (repeat <= 0) -1 else repeat, gapSec * 1000L, ratePct / 100f))
        whenReady { pump() }
    }

    fun stop() {
        handler.removeCallbacks(gapRunnable)
        jobs.clear(); cur = null; running = false; gen++
        tts?.stop()
        runCatching { playing?.stop() }
        onBusy(false)
    }

    fun shutdown() {
        handler.removeCallbacks(gapRunnable)
        gen++
        runCatching { playing?.stop() }
        tts?.stop(); tts?.shutdown(); tts = null; ready = false
    }

    private fun whenReady(block: () -> Unit) {
        if (ready) { block(); return }
        pendingStart.add(block)
        if (tts != null) return
        tts = TextToSpeech(ctx) { status ->
            handler.post {
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { handler.post { synthDone(id) } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { handler.post { segDone(id) } }
                    })
                    val l = ArrayList(pendingStart); pendingStart.clear(); l.forEach { it() }
                } else {
                    MicState.message.value = tr("Speech engine not available", "பேச்சு இயந்திரம் கிடைக்கவில்லை")
                    pendingStart.clear(); tts = null; onBusy(false)
                }
            }
        }
    }

    private fun pump() {
        if (running) return
        val j = jobs.removeFirstOrNull()
        if (j == null) { onBusy(false); return }
        cur = j; idx = 0; running = true; onBusy(true)
        speakSeg(j)
    }

    private fun speakSeg(j: Job) {
        val t = tts ?: return
        val (text, ta) = j.segs[idx]
        val loc = if (ta) Locale("ta", "IN") else Locale("en", "IN")
        val r = t.setLanguage(loc)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (ta) MicState.message.value = tr("Tamil voice is not installed (see Setup)", "தமிழ் குரல் நிறுவப்படவில்லை (தொடக்க அமைப்பைப் பார்க்கவும்)")
            else t.setLanguage(Locale.ENGLISH)
        }
        t.setSpeechRate(j.rate)
        val my = ++gen
        curId = "u$my"
        // render to a file first so we can make it loud and even, then play it ourselves
        val f = File(ctx.cacheDir, "tts_$my.wav")
        curFile = f
        viaFile = t.synthesizeToFile(text, null, f, curId) == TextToSpeech.SUCCESS
        if (!viaFile) t.speak(text, TextToSpeech.QUEUE_FLUSH, null, curId)
    }

    private fun synthDone(id: String?) {
        if (id != curId) return
        if (!viaFile) { segDone(id); return }
        val f = curFile ?: run { segDone(id); return }
        val my = gen
        Thread {
            val pcm = Wav.read(f)
            val target = when (ConfigRepo.config.value.ttsLoud) { 0 -> 0.12f; 1 -> 0.2f; else -> 0.3f }
            if (pcm != null) {
                val pref = if (ConfigRepo.config.value.keepBt) AudioRoute.bluetoothOutWhenWired(ctx) else null
                Wav.boostAndPlay(pcm, target, { gen != my }, { playing = it }, pref)
            }
            f.delete()
            handler.post { segDone(id) }
        }.start()
    }

    private fun segDone(id: String?) {
        val j = cur ?: return
        if (id != curId) return
        idx++
        if (idx < j.segs.size) { speakSeg(j); return }
        idx = 0
        if (j.left > 0) j.left--
        if (j.left == 0) { cur = null; running = false; pump(); return }
        handler.postDelayed(gapRunnable, j.gapMs)
    }
}

/** Checks whether offline Tamil / English voices are installed. */
object VoiceCheck {
    fun check(ctx: Context, done: (tamil: Boolean, english: Boolean) -> Unit) {
        var t: TextToSpeech? = null
        t = TextToSpeech(ctx) { status ->
            val e = t
            if (status != TextToSpeech.SUCCESS || e == null) {
                done(false, false)
            } else {
                fun ok(lang: String): Boolean = try {
                    e.voices?.any { it.locale.language == lang && !it.isNetworkConnectionRequired } == true
                } catch (x: Exception) { false }
                val ta = ok("ta")
                val en = ok("en")
                e.shutdown()
                done(ta, en)
            }
        }
    }
}
