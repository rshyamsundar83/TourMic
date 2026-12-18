package com.tripmic.app

import android.content.Context
import android.media.AudioFormat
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
        try {
            val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord.Builder()
                .setAudioSource(if (Build.VERSION.SDK_INT >= 29) MediaRecorder.AudioSource.VOICE_PERFORMANCE else MediaRecorder.AudioSource.MIC)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(min, frame * 8)).build()
            rec = r
            if (r.state != AudioRecord.STATE_INITIALIZED) { MicState.message.value = tr("Could not open the microphone", "மைக்கை திறக்க முடியவில்லை"); return }
            val c = VoiceChain(sr, frame).also { chain = it; it.setGuard(Guard.OFF); it.setShiftHz(0) }
            val inBuf = ShortArray(frame)
            val outBuf = ShortArray(frame)
            var lastUi = 0L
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
                c.process(inBuf, frame, outBuf, ConfigRepo.config.value, 1f, false)
                if (!MicState.muted.value && !GroupGuest.hostMuted.value) GroupGuest.sendAudio(outBuf)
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
            chain?.release()
            MicState.singing.value = false
            MicState.level.value = 0f
        }
    }
}
