package com.tripmic.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlin.math.log10

/** Guest phone: microphone -> clean-up -> network. No sound is played locally. */
class SingerEngine(private val ctx: Context) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() { running = true; thread = Thread({ loop() }, "TripMicSinger").also { it.start() } }
    fun stop() { running = false; thread?.join(1500); thread = null }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val sr = 48000
        val frame = 480
        var rec: AudioRecord? = null
        var chain: VoiceChain? = null
        var mon: AudioTrack? = null
        try {
            val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val opened = MicSourceFinder.open(sr, maxOf(min, frame * 8), MicSourceFinder.sources(false))
            if (opened == null) { MicState.message.value = tr("Could not open the microphone", "மைக்கை திறக்க முடியவில்லை"); return }
            val r = opened.first
            rec = r
            MicState.micSource.value = MicSourceFinder.name(opened.second)
            val c = VoiceChain(sr, frame).also { chain = it; it.setGuard(Guard.OFF); it.setShiftHz(0) }
            val inBuf = ShortArray(frame)
            val outBuf = ShortArray(frame)
            var lastUi = 0L
            val cfg0 = ConfigRepo.config.value
            if (cfg0.guestMonitor) {
                // hear yourself in your own headphones (use headphones: a phone speaker would feed back)
                val m = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setBufferSizeInBytes(frame * 8).build()
                AudioRoute.find(ctx, cfg0.monitorOut)?.let { m.setPreferredDevice(it) }
                m.play(); mon = m
            }
            r.startRecording()
            MicState.singing.value = true
            while (running) {
                var got = 0
                while (got < frame && running) {
                    val n = r.read(inBuf, got, frame - got, AudioRecord.READ_BLOCKING)
                    if (n <= 0) break
                    got += n
                }
                if (got < frame) continue
                var cc = ConfigRepo.config.value
                val rg = GroupGuest.remoteGain; val rl = GroupGuest.remoteLoud; val rn = GroupGuest.remoteNoise
                if (rg > 0) cc = cc.copy(micGainPct = rg)          // the host controls this phone's mic
                if (rl >= 0) cc = cc.copy(loudness = rl)
                if (rn >= 0) cc = cc.copy(aiNoise = rn == 2, noiseRed = if (rn == 1) 1 else 0)
                c.process(inBuf, frame, outBuf, cc, 1f, false)
                if (!MicState.muted.value && !GroupGuest.hostMuted.value) GroupGuest.sendAudio(outBuf)
                mon?.let { m ->
                    val v = ConfigRepo.config.value.guestMonVol / 100f
                    m.write(ShortArray(frame) { (outBuf[it] * v).toInt().toShort() }, 0, frame, AudioTrack.WRITE_NON_BLOCKING)
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastUi > 60) {
                    lastUi = now
                    MicState.level.value = ((20f * log10(c.lastInRms + 1e-6f) + 60f) / 60f).coerceIn(0f, 1f)
                }
            }
        } catch (e: Exception) {
            MicState.message.value = tr("Audio error: ", "ஆடியோ பிழை: ") + (e.message ?: "")
        } finally {
            runCatching { rec?.stop() }
            rec?.release()
            runCatching { mon?.pause(); mon?.flush() }
            mon?.release()
            chain?.release()
            MicState.singing.value = false
            MicState.level.value = 0f
        }
    }
}
