package com.tripmic.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.TileService
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Foreground service: live mic, announcements, reminders, room check, group hosting / singing, panic mute. */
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
        const val ACTION_CALIBRATE = "com.tripmic.app.CALIBRATE"
        const val ACTION_HOST_START = "com.tripmic.app.HOST_START"
        const val ACTION_HOST_STOP = "com.tripmic.app.HOST_STOP"
        const val ACTION_GUEST_JOIN = "com.tripmic.app.GUEST_JOIN"
        const val ACTION_GUEST_LEAVE = "com.tripmic.app.GUEST_LEAVE"
        const val EXTRA_AUTO = "auto"
        const val EXTRA_TEXT = "text"
        const val EXTRA_REPEAT = "repeat"
        const val EXTRA_MIN = "min"
        const val EXTRA_EVERY = "every"
        const val EXTRA_ID = "id"
        const val EXTRA_HOST = "host"
        const val EXTRA_NAME = "name"
        const val EXTRA_PIN = "pin"
        private const val CH = "tripmic"
        private const val NID = 7

        fun send(
            ctx: Context, action: String, auto: Boolean = false, text: String? = null,
            repeat: Int = -1, min: Int = 0, every: Int = 0, id: Long = 0L,
            host: String? = null, name: String? = null, pin: String? = null,
        ) {
            val needsMic = action == ACTION_START || action == ACTION_TOGGLE || action == ACTION_CALIBRATE ||
                action == ACTION_HOST_START || action == ACTION_GUEST_JOIN
            if (needsMic && !hasMic(ctx)) {
                MicState.message.value = tr("Allow microphone permission first", "முதலில் மைக் அனுமதியை வழங்கவும்"); return
            }
            val i = Intent(ctx, MicService::class.java).setAction(action)
                .putExtra(EXTRA_AUTO, auto).putExtra(EXTRA_REPEAT, repeat)
                .putExtra(EXTRA_MIN, min).putExtra(EXTRA_EVERY, every).putExtra(EXTRA_ID, id)
            text?.let { i.putExtra(EXTRA_TEXT, it) }
            host?.let { i.putExtra(EXTRA_HOST, it) }
            name?.let { i.putExtra(EXTRA_NAME, it) }
            pin?.let { i.putExtra(EXTRA_PIN, it) }
            try { ContextCompat.startForegroundService(ctx, i) }
            catch (e: Exception) { MicState.message.value = tr("Open the app once and try again", "செயலியை ஒருமுறை திறந்து மீண்டும் முயற்சிக்கவும்") }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var am: AudioManager
    private var engine: MicEngine? = null
    private var singer: SingerEngine? = null
    private var focus: AudioFocusRequest? = null
    private lateinit var speaker: Speaker
    private val timers = HashMap<Long, Runnable>()
    private var keys: MediaSession? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lyricsTitle = ""
    private var lyricsText = ""

    private val releaseRunnable = Runnable {
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        if (idle()) shutdown()
    }

    /** Every 250 ms: tell guests what is playing; leave the group if the connection is lost. */
    private val tick = object : Runnable {
        override fun run() {
            if (GroupHost.running.value) {
                val info = PlayerBridge.info(this@MicService)
                val title = info?.title ?: ""
                if (title != lyricsTitle) { lyricsTitle = title; lyricsText = if (title.isBlank()) "" else LyricsStore.load(this@MicService, title) ?: "" }
                GroupHost.autoMix = ConfigRepo.config.value.autoMix
                GroupHost.pushState(info, lyricsText)
            }
            if (singer != null && GroupGuest.status.value != "connected") stopSinger()
            if (GroupGuest.status.value == "lost" && GroupGuest.wantsConnection()) GroupGuest.retry { handler.post { startSinger() } }
            lockWifi(GroupHost.running.value || singer != null || GroupGuest.wantsConnection())
            if (GroupHost.running.value || singer != null || GroupGuest.status.value == "connecting" || GroupGuest.wantsConnection()) handler.postDelayed(this, 250)
        }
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
        val mic = engine != null || singer != null || action == ACTION_START || action == ACTION_TOGGLE ||
            action == ACTION_CALIBRATE || action == ACTION_HOST_START || action == ACTION_GUEST_JOIN
        promote(mic)
        syncKeys()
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
            ACTION_CALIBRATE -> startMic(false, calibrate = true)
            ACTION_HOST_START -> {
                GroupHost.start(this, intent?.getStringExtra(EXTRA_PIN) ?: "0000")
                if (engine == null) startMic(false)
                handler.removeCallbacks(tick); handler.post(tick)
            }
            ACTION_HOST_STOP -> { GroupHost.stop(); handler.removeCallbacks(tick); stopMic() }
            ACTION_GUEST_JOIN -> {
                val host = intent?.getStringExtra(EXTRA_HOST).orEmpty()
                val name = intent?.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Singer" }
                val pin = intent?.getStringExtra(EXTRA_PIN).orEmpty()
                GroupGuest.connect(host, name, pin) { handler.post { startSinger() } }
                handler.removeCallbacks(tick); handler.post(tick)
            }
            ACTION_GUEST_LEAVE -> { stopSinger(); GroupGuest.disconnect() }
        }
        if (idle()) shutdown() else updateNotification()
        return START_NOT_STICKY
    }

    // ---- headset button as a talk key ----
    private fun syncKeys() {
        val want = ConfigRepo.config.value.headsetKey
        if (want && keys == null) {
            val s = MediaSession(this, "TripMicKeys")
            s.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val ev = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    if (ev.action == KeyEvent.ACTION_DOWN && ev.keyCode in intArrayOf(
                            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE)) {
                        handler.post { if (engine != null) stopMic() else startMic(false) }
                        return true
                    }
                    return false
                }
            })
            s.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 0L, 1f).build())
            s.isActive = true
            keys = s
        } else if (!want && keys != null) { keys?.release(); keys = null }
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
            MicState.calibrating.value -> tr("Room check - please stay quiet", "அறை சோதனை - அமைதியாக இருங்கள்")
            GroupHost.running.value -> tr("Hosting a group (${GroupHost.singers.value.size} singers)", "குழுவை நடத்துகிறது (${GroupHost.singers.value.size} பாடகர்கள்)")
            singer != null -> tr("Singing with the group", "குழுவுடன் பாடுகிறது")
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

    /** Keeps Wi-Fi awake and fast while hosting or singing in a group. */
    private fun lockWifi(on: Boolean) {
        if (on && wifiLock == null) {
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "tripmic").also { it.acquire() }
            } catch (e: Exception) { }
        } else if (!on && wifiLock != null) { runCatching { wifiLock?.release() }; wifiLock = null }
    }

    private fun idle() = engine == null && singer == null && !MicState.speaking.value && focus == null &&
        MicState.reminders.value.isEmpty() && !GroupHost.running.value && GroupGuest.status.value != "connected" &&
        GroupGuest.status.value != "connecting" && !GroupGuest.wantsConnection()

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
    private fun startMic(auto: Boolean, calibrate: Boolean = false) {
        if (engine != null) return
        val cfg = ConfigRepo.config.value
        MicState.message.value = null
        requestFocus(if (calibrate) DuckMode.PAUSE else cfg.duck)
        if (!calibrate && cfg.chime && cfg.mode != Mode.KARAOKE) Chime.play()
        am.registerAudioDeviceCallback(deviceCb, handler)
        if (calibrate) { MicState.calibrating.value = true; MicState.calibProgress.value = 0f }
        engine = MicEngine(applicationContext, if (auto) cfg.autoStopSec else 0, calibrate) { handler.post { stopMic() } }.also { it.start() }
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
        MicState.calibrating.value = false
        scheduleRelease()
        surfaces()
        if (idle()) shutdown() else updateNotification()
    }

    // ---- group singing (guest side) ----
    private fun startSinger() {
        if (singer != null || GroupGuest.status.value != "connected") return
        singer = SingerEngine(applicationContext).also { it.start() }
        updateNotification()
    }

    private fun stopSinger() {
        singer?.stop(); singer = null
        if (GroupGuest.status.value == "connected") GroupGuest.disconnect()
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
        if (GroupHost.running.value) GroupHost.message(text)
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
        singer?.stop(); singer = null
        GroupHost.stop()
        if (GroupGuest.status.value != "idle") GroupGuest.disconnect()
        keys?.release(); keys = null
        lockWifi(false)
        speaker.shutdown()
        focus?.let { am.abandonAudioFocusRequest(it) }
        MicState.running.value = false
        MicState.speaking.value = false
        MicState.reminders.value = emptyList()
        surfaces()
        super.onDestroy()
    }
}
