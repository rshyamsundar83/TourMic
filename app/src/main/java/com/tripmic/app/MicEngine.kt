package com.tripmic.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlin.math.log10

/** Low-latency mic -> processing -> speaker loop running on its own thread. */
class MicEngine(
    private val ctx: Context,
    private val autoStopSec: Int,
    private val onAutoStop: () -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() { running = true; thread = Thread({ loop() }, "TripMicAudio").also { it.start() } }
    fun stop() { running = false; thread?.join(1500); thread = null }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val cfg = ConfigRepo.config.value
        val am = ctx.getSystemService(AudioManager::class.java)
        val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        val fpb = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 192
        val chunk = fpb * cfg.latency.mult
        var rec: AudioRecord? = null
        var track: AudioTrack? = null
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        var wav: WavWriter? = null
        var btOn = false
        try {
            var dev = when (cfg.micSource) {
                MicSource.PHONE -> AudioRoute.findInput(am, MicSource.PHONE)
                MicSource.HEADSET -> AudioRoute.findInput(am, MicSource.HEADSET)
                MicSource.BLUETOOTH -> {
                    btOn = AudioRoute.beginBluetoothMic(am)
                    Thread.sleep(1200)
                    AudioRoute.findInput(am, MicSource.BLUETOOTH)
                }
            }
            if (!running) return
            if (dev == null && cfg.micSource != MicSource.PHONE) {
                MicState.message.value = tr("Headset mic not found - using phone mic", "ஹெட்செட் மைக் கிடைக்கவில்லை - போன் மைக் பயன்படுத்தப்படுகிறது")
                dev = AudioRoute.findInput(am, MicSource.PHONE)
            }
            val (kind, _) = AudioRoute.outputInfo(ctx)
            val guard = when (cfg.guard) {
                Guard.AUTO -> if (kind == OutKind.HEADPHONES) Guard.LIGHT else Guard.STRONG
                else -> cfg.guard
            }

            val inFmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val minRec = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord.Builder()
                .setAudioSource(when {
                    cfg.systemAec -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    Build.VERSION.SDK_INT >= 29 -> MediaRecorder.AudioSource.VOICE_PERFORMANCE   // made for live karaoke: lowest latency, no processing
                    else -> MediaRecorder.AudioSource.MIC
                })
                .setAudioFormat(inFmt).setBufferSizeInBytes(maxOf(minRec, chunk * 4)).build()
            rec = r
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                MicState.message.value = tr("Could not open the microphone", "மைக்கை திறக்க முடியவில்லை"); return
            }
            dev?.let { r.setPreferredDevice(it) }
            if (cfg.systemAec && AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(r.audioSessionId)?.also { it.enabled = true }
            if (cfg.noiseSuppress && NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = true }

            val minTrk = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(maxOf(minTrk, chunk * 4)).build()
            track = t
            if (cfg.keepBt) AudioRoute.bluetoothOutWhenWired(ctx)?.let { t.setPreferredDevice(it) }
            val extraMs = (if (cfg.noiseRed > 0) 2 * 256 * 1000 / sr else 0) + 1
            t.setBufferSizeInFrames(chunk * 2)
            var target = chunk * 2
            var lastUnder = 0
            var lastUnderCheck = 0L
            MicState.appDelayMs.value = ((chunk + t.bufferSizeInFrames) * 1000f / sr).toInt() + extraMs

            val chain = VoiceChain(sr).also {
                it.setGuard(guard)
                it.setShiftHz(if (kind == OutKind.HEADPHONES || guard == Guard.OFF) 0 else cfg.antiHowlHz)
            }
            val inBuf = ShortArray(chunk)
            val outBuf = ShortArray(chunk)
            val chunkMs = chunk * 1000f / sr
            val silenceThr = 0.004f + cfg.silenceSens / 100f * 0.03f
            var quietMs = 0f
            var lastUi = 0L
            var lastCheck = 0L
            var outGain = 1f
            var lowBatt = false

            t.play(); r.startRecording()
            while (running) {
                val n = r.read(inBuf, 0, chunk, AudioRecord.READ_BLOCKING)
                if (n < 0) { MicState.message.value = tr("Microphone error", "மைக் பிழை"); break }
                if (n == 0) continue
                val now = SystemClock.elapsedRealtime()
                if (now - lastCheck > 5000) {
                    lastCheck = now
                    val cc = ConfigRepo.config.value
                    outGain = cc.limitPct / 100f * (if (cc.quietNow()) cc.quietCapPct / 100f else 1f)
                    lowBatt = cc.batterySaver && batteryPct(ctx) <= 20
                }
                chain.process(inBuf, n, outBuf, ConfigRepo.config.value, if (MicState.muted.value) 0f else outGain, lowBatt)
                t.write(outBuf, 0, n)
                // self-tuning: keep the buffer as small as the phone can handle without crackle
                if (now - lastUnderCheck > 400) {
                    lastUnderCheck = now
                    val u = t.underrunCount
                    if (u > lastUnder && target < chunk * 8) {
                        target += chunk
                        t.setBufferSizeInFrames(target)
                        MicState.appDelayMs.value = ((chunk + t.bufferSizeInFrames) * 1000f / sr).toInt() + extraMs
                    }
                    lastUnder = u
                }

                if (MicState.recording.value) {
                    if (wav == null) wav = WavWriter.create(ctx, sr)
                    wav.write(outBuf, n)
                } else if (wav != null) { wav.close(); wav = null; MicState.recTick.value++ }

                if (autoStopSec > 0) {
                    if (chain.lastInRms < silenceThr) {
                        quietMs += chunkMs
                        if (quietMs > autoStopSec * 1000) { running = false; onAutoStop() }
                    } else quietMs = 0f
                }
                if (now - lastUi > 60) {
                    lastUi = now
                    val db = 20f * log10(chain.lastInRms + 1e-6f)
                    MicState.level.value = ((db + 60f) / 60f).coerceIn(0f, 1f)
                    MicState.feedback.value = chain.notches
                }
            }
        } catch (e: Exception) {
            MicState.message.value = tr("Audio error: ", "ஆடியோ பிழை: ") + (e.message ?: "")
        } finally {
            runCatching { rec?.stop() }
            rec?.release()
            runCatching { track?.pause(); track?.flush() }
            track?.release()
            aec?.release(); ns?.release()
            if (wav != null) { wav.close(); MicState.recTick.value++ }
            if (btOn) AudioRoute.endBluetoothMic(am)
            MicState.level.value = 0f
            MicState.feedback.value = 0
            MicState.appDelayMs.value = 0
        }
    }
}
