package com.tripmic.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Foreground service: live mic, announcements (TTS), reminders, panic mute, audio focus. */
class MicService : Service() {
    companion object {
        const val ACTION_START = "com.tripmic.app.START"
        const val ACTION_STOP = "com.tripmic.app.STOP"
        const val ACTION_TOGGLE = "com.tripmic.app.TOGGLE"
        const val ACTION_SPEAK = "com.tripmic.app.SPEAK"
        const val ACTION_STOP_SPEECH = "com.tripmic.app.STOP_SPEECH"
        const val ACTION_PANIC = "com.tripmic.app.PANIC"
        const val ACTION_REMIND = "com.tripmic.app.REMIND"
        const val ACTION_CANCEL = "com.tripmic.app.CANCEL"
        const val EXTRA_AUTO = "auto"
        const val EXTRA_TEXT = "text"
        const val EXTRA_REPEAT = "repeat"
        const val EXTRA_MIN = "min"
        const val EXTRA_EVERY = "every"
        const val EXTRA_ID = "id"
        private const val CH = "tripmic"
        private const val NID = 7

        fun send(
            ctx: android.content.Context, action: String, auto: Boolean = false, text: String? = null,
            repeat: Int = -1, min: Int = 0, every: Int = 0, id: Long = 0L,
        ) {
            if ((action == ACTION_START || action == ACTION_TOGGLE) && !hasMic(ctx)) {
                MicState.message.value = tr("Allow microphone permission first", "முதலில் மைக் அனுமதியை வழங்கவும்"); return
            }
            val i = Intent(ctx, MicService::class.java).setAction(action)
                .putExtra(EXTRA_AUTO, auto).putExtra(EXTRA_REPEAT, repeat)
                .putExtra(EXTRA_MIN, min).putExtra(EXTRA_EVERY, every).putExtra(EXTRA_ID, id)
            text?.let { i.putExtra(EXTRA_TEXT, it) }
            try { ContextCompat.startForegroundService(ctx, i) }
            catch (e: Exception) { MicState.message.value = tr("Open the app once and try again", "செயலியை ஒருமுறை திறந்து மீண்டும் முயற்சிக்கவும்") }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var am: AudioManager
    private var engine: MicEngine? = null
    private var focus: AudioFocusRequest? = null
    private lateinit var speaker: Speaker
    private val timers = HashMap<Long, Runnable>()

    private val releaseRunnable = Runnable {
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        if (idle()) shutdown()
    }

    private val deviceCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (removed.any { it.isSink }) {
                MicState.message.value = tr("Speaker or headphones disconnected!", "ஸ்பீக்கர் அல்லது ஹெட்போன் துண்டிக்கப்பட்டது!")
                Chime.play()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        am = getSystemService(AudioManager::class.java)
        speaker = Speaker(this, handler) { busy ->
            if (!busy) {
                MicState.speaking.value = false
                scheduleRelease()
                if (idle()) shutdown()
            }
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "TripMic", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val auto = intent?.getBooleanExtra(EXTRA_AUTO, false) ?: false
        promote(engine != null || action == ACTION_START || action == ACTION_TOGGLE)
        when (action) {
            ACTION_START -> startMic(auto)
            ACTION_STOP -> stopMic()
            ACTION_TOGGLE -> if (engine != null) stopMic() else startMic(auto)
            ACTION_SPEAK -> speak(intent?.getStringExtra(EXTRA_TEXT).orEmpty(), intent?.getIntExtra(EXTRA_REPEAT, -1) ?: -1)
            ACTION_STOP_SPEECH -> speaker.stop()
            ACTION_PANIC -> panic()
            ACTION_REMIND -> intent?.let {
                remind(it.getStringExtra(EXTRA_TEXT).orEmpty(), it.getIntExtra(EXTRA_MIN, 1), it.getIntExtra(EXTRA_EVERY, 0))
            }
            ACTION_CANCEL -> cancelReminder(intent?.getLongExtra(EXTRA_ID, 0L) ?: 0L)
        }
        if (idle()) shutdown() else updateNotification()
        return START_NOT_STICKY
    }

    // ---- foreground ----
    private fun promote(mic: Boolean) {
        var type = 0
        if (Build.VERSION.SDK_INT >= 29) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (mic && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            ServiceCompat.startForeground(this, NID, buildNotification(), type)
        } catch (e: Exception) {
            MicState.message.value = tr("Cannot start: ", "தொடங்க முடியவில்லை: ") + (e.message ?: "")
            try {
                ServiceCompat.startForeground(this, NID, buildNotification(),
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
            } catch (e2: Exception) { }
            stopSelf()
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun act(a: String, code: Int) = PendingIntent.getService(this, code,
            Intent(this, MicService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = when {
            engine != null -> tr("Mic is live", "மைக் இயங்குகிறது")
            MicState.speaking.value -> tr("Announcing...", "அறிவிக்கிறது...")
            MicState.reminders.value.isNotEmpty() -> tr("Reminders scheduled", "நினைவூட்டல்கள் அமைக்கப்பட்டுள்ளன")
            else -> "TripMic"
        }
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_mic).setContentTitle("TripMic").setContentText(text)
            .setOngoing(true).setContentIntent(open)
            .addAction(0, tr("Stop mic", "மைக் நிறுத்து"), act(ACTION_STOP, 1))
            .addAction(0, tr("Silence all", "அனைத்தும் அமைதி"), act(ACTION_PANIC, 2))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NID, buildNotification())
    }

    private fun idle() = engine == null && !MicState.speaking.value && focus == null && MicState.reminders.value.isEmpty()

    private fun shutdown() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun surfaces() {
        MicWidget.refresh(this)
        try { TileService.requestListeningState(this, ComponentName(this, MicTileService::class.java)) } catch (e: Exception) { }
    }

    // ---- audio focus ----
    private fun requestFocus(mode: DuckMode) {
        handler.removeCallbacks(releaseRunnable)
        if (mode == DuckMode.NONE || focus != null) return
        val gain = if (mode == DuckMode.DUCK) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        val req = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS) handler.post { stopMic() }
            }.build()
        am.requestAudioFocus(req)
        focus = req
    }

    private fun scheduleRelease() {
        handler.removeCallbacks(releaseRunnable)
        if (engine == null && !MicState.speaking.value) {
            handler.postDelayed(releaseRunnable, ConfigRepo.config.value.hangMs.toLong())
        }
    }

    // ---- mic ----
    private fun startMic(auto: Boolean) {
        if (engine != null) return
        val cfg = ConfigRepo.config.value
        MicState.message.value = null
        requestFocus(cfg.duck)
        if (cfg.chime && cfg.mode != Mode.KARAOKE) Chime.play()
        am.registerAudioDeviceCallback(deviceCb, handler)
        engine = MicEngine(applicationContext, if (auto) cfg.autoStopSec else 0) { handler.post { stopMic() } }.also { it.start() }
        MicState.running.value = true
        surfaces()
    }

    private fun stopMic() {
        val e = engine
        if (e == null) { if (idle()) shutdown(); return }
        engine = null
        e.stop()
        runCatching { am.unregisterAudioDeviceCallback(deviceCb) }
        MicState.running.value = false
        MicState.level.value = 0f
        scheduleRelease()
        surfaces()
        if (idle()) shutdown() else updateNotification()
    }

    // ---- announcements ----
    private fun speak(text: String, repeatArg: Int) {
        if (text.isBlank()) return
        val cfg = ConfigRepo.config.value
        val rep = if (repeatArg >= 0) repeatArg else cfg.ttsRepeat
        MicState.speaking.value = true
        MicState.message.value = null
        requestFocus(if (cfg.duck == DuckMode.NONE) DuckMode.DUCK else cfg.duck)
        if (cfg.chime) {
            Thread {
                Chime.playBlocking()
                handler.post { speaker.enqueue(text, rep, cfg.ttsGapSec, cfg.ttsRatePct) }
            }.start()
        } else speaker.enqueue(text, rep, cfg.ttsGapSec, cfg.ttsRatePct)
    }

    // ---- reminders ----
    private fun remind(text: String, minutes: Int, every: Int) {
        if (text.isBlank() || minutes < 1) return
        val id = System.currentTimeMillis()
        val first = minutes * 60_000L
        MicState.reminders.value = MicState.reminders.value + Reminder(id, text, every, id + first)
        val r = object : Runnable {
            override fun run() {
                speak(text, -1)
                if (every > 0) {
                    val next = System.currentTimeMillis() + every * 60_000L
                    MicState.reminders.value = MicState.reminders.value.map { if (it.id == id) it.copy(atMs = next) else it }
                    handler.postDelayed(this, every * 60_000L)
                } else {
                    timers.remove(id)
                    MicState.reminders.value = MicState.reminders.value.filter { it.id != id }
                }
            }
        }
        timers[id] = r
        handler.postDelayed(r, first)
    }

    private fun cancelReminder(id: Long) {
        timers.remove(id)?.let { handler.removeCallbacks(it) }
        MicState.reminders.value = MicState.reminders.value.filter { it.id != id }
    }

    private fun panic() {
        speaker.stop()
        PlayerBridge.pause(this)
        if (engine != null) stopMic()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        engine?.stop(); engine = null
        speaker.shutdown()
        focus?.let { am.abandonAudioFocusRequest(it) }
        MicState.running.value = false
        MicState.speaking.value = false
        MicState.reminders.value = emptyList()
        surfaces()
        super.onDestroy()
    }
}
