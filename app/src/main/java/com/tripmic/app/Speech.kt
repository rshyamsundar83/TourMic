package com.tripmic.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioTrack
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale

/** Languages the app can speak, picked automatically from the script of each part of the text. */
object Script {
    val speakable = listOf("ta" to "தமிழ்", "en" to "English", "hi" to "हिन्दी", "te" to "తెలుగు", "ml" to "മലയാളം", "kn" to "ಕನ್ನಡ")

    fun langOf(c: Char): String? = when (c.code) {
        in 0x0B80..0x0BFF -> "ta"
        in 0x0900..0x097F -> "hi"
        in 0x0C00..0x0C7F -> "te"
        in 0x0C80..0x0CFF -> "kn"
        in 0x0D00..0x0D7F -> "ml"
        else -> if (c.isLetter()) "en" else null
    }

    /** Main language of a text: the most common script, or "en". */
    fun detect(text: String): String {
        val counts = HashMap<String, Int>()
        for (c in text) langOf(c)?.let { counts[it] = (counts[it] ?: 0) + 1 }
        return counts.maxByOrNull { it.value }?.key ?: "en"
    }

    /** Language of one lyric line: Indian scripts are recognised by themselves; the chosen language only matters for Latin letters. */
    fun lineLang(text: String, forced: String): String {
        val d = detect(text)
        return if (d != "en") d else if (forced == "auto") "en" else forced
    }

    /** Splits text into runs (text, language tag) so each run is spoken with the right voice. */
    fun split(text: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val sb = StringBuilder()
        var cur: String? = null
        for (c in text) {
            val k = langOf(c)
            if (k != null && cur != null && k != cur) {
                if (sb.isNotBlank()) out.add(sb.toString().trim() to cur)
                sb.clear()
            }
            if (k != null) cur = k
            sb.append(c)
        }
        if (sb.isNotBlank()) out.add(sb.toString().trim() to (cur ?: "en"))
        return out
    }

    fun locale(tag: String): Locale = if (tag == "en") Locale("en", "IN") else Locale(tag, "IN")
}

/** Offline-capable text-to-speech: 6 languages, repeat, gap, pitch, voice choice, and a loudness/tone boost. */
class Speaker(
    private val ctx: Context,
    private val handler: Handler,
    private val onBusy: (Boolean) -> Unit,
) {
    private class Job(val segs: List<Pair<String, String>>, var left: Int, val gapMs: Long, val rate: Float)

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

    private fun preferredVoice(lang: String): String =
        ConfigRepo.config.value.ttsVoices.split(";").firstOrNull { it.startsWith("$lang=") }?.substringAfter("=") ?: ""

    private fun speakSeg(j: Job) {
        val t = tts ?: return
        val (text, lang) = j.segs[idx]
        val cfg = ConfigRepo.config.value
        var ok = false
        val pv = preferredVoice(lang)
        if (pv.isNotEmpty()) {
            val v = try { t.voices?.firstOrNull { it.name == pv } } catch (e: Exception) { null }
            if (v != null) { ok = t.setVoice(v) == TextToSpeech.SUCCESS }
        }
        if (!ok) {
            val r = t.setLanguage(Script.locale(lang))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                MicState.message.value = tr("Voice for this language is not installed (see Setup)", "இந்த மொழிக்கான குரல் நிறுவப்படவில்லை (தொடக்க அமைப்பைப் பார்க்கவும்)")
                if (lang == "en") t.setLanguage(Locale.ENGLISH)
            }
        }
        t.setSpeechRate(j.rate)
        t.setPitch(cfg.ttsPitch / 100f)
        val my = ++gen
        curId = "u$my"
        // render to a file first so we can make it loud and shape the tone, then play it ourselves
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
            val cfg = ConfigRepo.config.value
            val pcm = Wav.read(f)
            val target = when (cfg.ttsLoud) { 0 -> 0.12f; 1 -> 0.2f; else -> 0.3f }
            if (pcm != null) {
                val pref = AudioRoute.outputFor(ctx, cfg.annOut, cfg.keepBt)
                Wav.boostAndPlay(pcm, target, cfg.ttsBass, cfg.ttsTreble, cfg.ttsReverb, { gen != my }, { playing = it }, pref)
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

data class VoiceInfo(val name: String, val lang: String, val tag: String, val offline: Boolean)

object VoiceCheck {
    /** Which of the languages have an offline voice installed, plus every installed voice. */
    fun check(ctx: Context, done: (Map<String, Boolean>, List<VoiceInfo>) -> Unit) {
        var t: TextToSpeech? = null
        t = TextToSpeech(ctx) { status ->
            val e = t
            if (status != TextToSpeech.SUCCESS || e == null) {
                done(emptyMap(), emptyList())
            } else {
                val list = try {
                    e.voices?.map { VoiceInfo(it.name, it.locale.language, it.locale.toLanguageTag(), !it.isNetworkConnectionRequired) } ?: emptyList()
                } catch (x: Exception) { emptyList() }
                e.shutdown()
                done(Script.speakable.associate { (l, _) -> l to list.any { it.lang == l && it.offline } }, list)
            }
        }
    }
}
