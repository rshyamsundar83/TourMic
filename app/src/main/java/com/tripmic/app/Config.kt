package com.tripmic.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

enum class Lang { EN, TA }
enum class Mode { ANNOUNCE, KARAOKE, BUS }
enum class Trigger { HOLD, TOGGLE }
enum class MicSource { PHONE, HEADSET, BLUETOOTH }
enum class DuckMode { DUCK, PAUSE, NONE }
enum class Latency(val mult: Int) { LOWEST(1), BALANCED(2), SAFE(4) }
enum class Guard { OFF, LIGHT, STRONG, AUTO }
enum class Fx { NONE, ECHO, ROBOT, CHILD, LOW, HARMONY }

/** repeat = 0 means "use the default repeat from Settings". */
data class Phrase(val text: String, val repeat: Int = 0)
data class Reminder(val id: Long, val text: String, val everyMin: Int, val atMs: Long)

val DEFAULT_PHRASES = listOf(
    Phrase("Attention please. We will take a short break in ten minutes."),
    Phrase("கவனியுங்கள்! பத்து நிமிடங்களில் ஓய்வு இடைவேளை."),
    Phrase("Everyone, please wear your seat belts."),
    Phrase("அனைவரும் இருக்கை பெல்ட் அணிந்து கொள்ளுங்கள்."),
    Phrase("Please keep the volume low, someone is sleeping."),
    Phrase("தயவுசெய்து சத்தத்தைக் குறைக்கவும், சிலர் தூங்குகிறார்கள்."),
    Phrase("The next stop is coming soon. Please be ready."),
    Phrase("அடுத்த நிறுத்தம் விரைவில் வரும். தயாராக இருங்கள்."),
    Phrase("Please drink some water."),
    Phrase("அனைவரும் தண்ணீர் குடியுங்கள்."),
    Phrase("Meal time! Everyone please come."),
    Phrase("உணவு நேரம்! அனைவரும் வாருங்கள்."),
)

data class Config(
    val lang: Lang = Lang.EN,
    val advanced: Boolean = false,
    val setupDone: Boolean = false,
    val mode: Mode = Mode.ANNOUNCE,
    val trigger: Trigger = Trigger.HOLD,
    val autoStopSec: Int = 8,          // widget/tile sessions; 0 = never
    val silenceSens: Int = 40,         // 0..100, higher = quieter sounds count as silence
    val micSource: MicSource = MicSource.PHONE,
    val duck: DuckMode = DuckMode.DUCK,
    val latency: Latency = Latency.LOWEST,
    val guard: Guard = Guard.AUTO,
    val systemAec: Boolean = false,
    val noiseSuppress: Boolean = false,
    val gateOn: Boolean = true,
    val gateDb: Int = -50,
    val highPassHz: Int = 140,
    val micGainPct: Int = 100,
    val reverbPct: Int = 0,
    val fx: Fx = Fx.NONE,
    val hangMs: Int = 500,
    val chime: Boolean = true,
    val ttsRatePct: Int = 100,
    val ttsRepeat: Int = 1,            // 0 = repeat until stopped
    val ttsGapSec: Int = 3,
    val quietOn: Boolean = false,
    val quietFrom: Int = 22,
    val quietTo: Int = 6,
    val quietCapPct: Int = 40,
    val limitPct: Int = 100,
    val batterySaver: Boolean = true,
    val fontSp: Int = 26,
    val secPerLine: Int = 4,
    val autoFetch: Boolean = true,
    val loudness: Int = 2,             // 0 off, 1 medium, 2 high, 3 max (automatic voice leveler)
    val clarity: Boolean = true,       // voice EQ: presence boost, less boxiness
    val noiseRed: Int = 1,             // background-noise remover: 0 off, 1 medium, 2 strong
    val antiHowlHz: Int = 3,           // tiny frequency shift that stops feedback building up (speaker only)
    val ttsLoud: Int = 1,              // announcement loudness: 0 normal, 1 loud, 2 max
    val keepBt: Boolean = true,        // keep sound on the Bluetooth speaker when a wired mic is plugged in
    val aiNoise: Boolean = true,       // AI noise remover (RNNoise)
    val voiceOut: String = "",         // chosen output for the live voice ("" = automatic)
    val annOut: String = "",           // chosen output for announcements
    val monitorOut: String = "",       // optional second output to hear yourself
    val monitorVol: Int = 70,
    val ttsPitch: Int = 100,
    val ttsBass: Int = 0,
    val ttsTreble: Int = 0,
    val ttsReverb: Int = 0,
    val ttsVoices: String = "",        // preferred voice per language: "ta=name;en=name"
    val lyricView: Int = 0,            // 0 original, 1 Tamil letters, 2 Tamil meaning, 3 original + meaning
    val srcLang: String = "auto",
    val guestName: String = "",
    val lastHost: String = "",
    val autoMix: Boolean = true,
    val headsetKey: Boolean = false,
    val guestMonitor: Boolean = false,   // guest hears their own voice in their headphones
    val guestMonVol: Int = 70,
    val keepAwake: Boolean = true,
    val lyricOffsetMs: Int = 0,           // shifts the lyrics (negative = later), e.g. to match Bluetooth delay
    val autoTranslate: Boolean = true,    // translate lyrics by itself when a translated view is chosen
    val offlineOnly: Boolean = false,     // never use the internet for translation
    val aec: Boolean = false,          // echo canceller (experimental)
    val roomNotches: String = "",      // from the room check: "freq:gain;freq:gain"
    val roomSafe: Int = 0,             // safe total mic gain x100 from the room check (0 = not measured)
    val roomOut: String = "",          // output the room check was made on
    val playerPkg: String = "",   // "" = auto (AIMP first)
    val phrases: List<Phrase> = DEFAULT_PHRASES,
    val names: List<String> = emptyList(),
    val favs: List<String> = emptyList(),
    val recents: List<String> = emptyList(),
)

fun Config.quietNow(): Boolean {
    if (!quietOn) return false
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return if (quietFrom <= quietTo) h in quietFrom until quietTo else (h >= quietFrom || h < quietTo)
}

object MicState {
    val running = MutableStateFlow(false)
    val speaking = MutableStateFlow(false)
    val muted = MutableStateFlow(false)
    val recording = MutableStateFlow(false)
    val recTick = MutableStateFlow(0)
    val level = MutableStateFlow(0f)
    val feedback = MutableStateFlow(0)
    val message = MutableStateFlow<String?>(null)
    val reminders = MutableStateFlow<List<Reminder>>(emptyList())
    val appDelayMs = MutableStateFlow(0)
    val calibrating = MutableStateFlow(false)
    val singing = MutableStateFlow(false)
    val micSource = MutableStateFlow("")
    val calibProgress = MutableStateFlow(0f)
}

fun tr(en: String, ta: String): String = if (ConfigRepo.config.value.lang == Lang.TA) ta else en

private inline fun <reified T : Enum<T>> SharedPreferences.enumOf(k: String, d: T): T =
    runCatching { enumValueOf<T>(getString(k, d.name) ?: d.name) }.getOrDefault(d)

private fun SharedPreferences.strList(k: String, d: List<String>): List<String> {
    val s = getString(k, null) ?: return d
    return runCatching { val a = JSONArray(s); List(a.length()) { a.getString(it) } }.getOrDefault(d)
}

private fun SharedPreferences.phraseList(k: String, d: List<Phrase>): List<Phrase> {
    val s = getString(k, null) ?: return d
    return runCatching {
        val a = JSONArray(s)
        List(a.length()) { val o = a.getJSONObject(it); Phrase(o.getString("t"), o.optInt("r", 0)) }
    }.getOrDefault(d)
}

object ConfigRepo {
    private lateinit var prefs: SharedPreferences
    private val state = MutableStateFlow(Config())
    val config: StateFlow<Config> get() = state

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("tripmic", Context.MODE_PRIVATE)
        state.value = load()
    }

    fun update(block: (Config) -> Config) { val c = block(state.value); state.value = c; save(c) }

    fun applyMode(m: Mode) = update { c ->
        when (m) {
            Mode.ANNOUNCE -> c.copy(mode = m, trigger = Trigger.HOLD, duck = DuckMode.DUCK, reverbPct = 0, fx = Fx.NONE,
                gateOn = true, noiseSuppress = false, hangMs = 500)
            Mode.BUS -> c.copy(mode = m, trigger = Trigger.TOGGLE, duck = DuckMode.DUCK, reverbPct = 0, fx = Fx.NONE,
                gateOn = true, noiseSuppress = false, guard = Guard.STRONG, hangMs = 900)
            Mode.KARAOKE -> c.copy(mode = m, trigger = Trigger.TOGGLE, duck = DuckMode.NONE, reverbPct = 25,
                gateOn = false, noiseSuppress = false, noiseRed = 0, aiNoise = false, aec = false, latency = Latency.LOWEST)
        }
    }

    fun exportJson(): String {
        val o = JSONObject()
        for ((k, v) in prefs.all) o.put(k, v)
        return o.toString(2)
    }

    fun importJson(s: String): Boolean = runCatching {
        val o = JSONObject(s)
        val e = prefs.edit()
        for (k in o.keys()) {
            when (val v = o.get(k)) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putInt(k, v.toInt())
                is String -> e.putString(k, v)
            }
        }
        e.apply()
        state.value = load()
        true
    }.getOrDefault(false)

    private fun load(): Config {
        val d = Config(); val p = prefs
        val loaded = Config(
            lang = p.enumOf("lang", d.lang), advanced = p.getBoolean("advanced", d.advanced),
            setupDone = p.getBoolean("setupDone", d.setupDone), mode = p.enumOf("mode", d.mode),
            trigger = p.enumOf("trigger", d.trigger), autoStopSec = p.getInt("autoStopSec", d.autoStopSec),
            silenceSens = p.getInt("silenceSens", d.silenceSens), micSource = p.enumOf("micSource", d.micSource),
            duck = p.enumOf("duck", d.duck), latency = p.enumOf("latency", d.latency), guard = p.enumOf("guard", d.guard),
            systemAec = p.getBoolean("systemAec", d.systemAec), noiseSuppress = p.getBoolean("noiseSuppress", d.noiseSuppress),
            gateOn = p.getBoolean("gateOn", d.gateOn), gateDb = p.getInt("gateDb", d.gateDb),
            highPassHz = p.getInt("highPassHz", d.highPassHz), micGainPct = p.getInt("micGainPct", d.micGainPct),
            reverbPct = p.getInt("reverbPct", d.reverbPct), fx = p.enumOf("fx", d.fx), hangMs = p.getInt("hangMs", d.hangMs),
            chime = p.getBoolean("chime", d.chime), ttsRatePct = p.getInt("ttsRatePct", d.ttsRatePct),
            ttsRepeat = p.getInt("ttsRepeat", d.ttsRepeat), ttsGapSec = p.getInt("ttsGapSec", d.ttsGapSec),
            quietOn = p.getBoolean("quietOn", d.quietOn), quietFrom = p.getInt("quietFrom", d.quietFrom),
            quietTo = p.getInt("quietTo", d.quietTo), quietCapPct = p.getInt("quietCapPct", d.quietCapPct),
            limitPct = p.getInt("limitPct", d.limitPct), batterySaver = p.getBoolean("batterySaver", d.batterySaver),
            fontSp = p.getInt("fontSp", d.fontSp), secPerLine = p.getInt("secPerLine", d.secPerLine),
            autoFetch = p.getBoolean("autoFetch", d.autoFetch), loudness = p.getInt("loudness", d.loudness), clarity = p.getBoolean("clarity", d.clarity),
            noiseRed = p.getInt("noiseRed", d.noiseRed), aiNoise = p.getBoolean("aiNoise", d.aiNoise),
            voiceOut = p.getString("voiceOut", d.voiceOut) ?: "", annOut = p.getString("annOut", d.annOut) ?: "", monitorOut = p.getString("monitorOut", d.monitorOut) ?: "",
            monitorVol = p.getInt("monitorVol", d.monitorVol), ttsPitch = p.getInt("ttsPitch", d.ttsPitch), ttsBass = p.getInt("ttsBass", d.ttsBass),
            ttsTreble = p.getInt("ttsTreble", d.ttsTreble), ttsReverb = p.getInt("ttsReverb", d.ttsReverb), ttsVoices = p.getString("ttsVoices", d.ttsVoices) ?: "",
            lyricView = p.getInt("lyricView", d.lyricView), srcLang = p.getString("srcLang", d.srcLang) ?: "auto", guestName = p.getString("guestName", d.guestName) ?: "",
            lastHost = p.getString("lastHost", d.lastHost) ?: "", autoMix = p.getBoolean("autoMix", d.autoMix), headsetKey = p.getBoolean("headsetKey", d.headsetKey),
            guestMonitor = p.getBoolean("guestMonitor", d.guestMonitor), guestMonVol = p.getInt("guestMonVol", d.guestMonVol), keepAwake = p.getBoolean("keepAwake", d.keepAwake),
            lyricOffsetMs = p.getInt("lyricOffsetMs", d.lyricOffsetMs), autoTranslate = p.getBoolean("autoTranslate", d.autoTranslate), offlineOnly = p.getBoolean("offlineOnly", d.offlineOnly), aec = p.getBoolean("aec", d.aec),
            roomNotches = p.getString("roomNotches", d.roomNotches) ?: "", roomSafe = p.getInt("roomSafe", d.roomSafe), roomOut = p.getString("roomOut", d.roomOut) ?: "", antiHowlHz = p.getInt("antiHowlHz", d.antiHowlHz),
            ttsLoud = p.getInt("ttsLoud", d.ttsLoud), keepBt = p.getBoolean("keepBt", d.keepBt), playerPkg = p.getString("playerPkg", d.playerPkg) ?: d.playerPkg,
            phrases = p.phraseList("phrases", d.phrases), names = p.strList("names", d.names),
            favs = p.strList("favs", d.favs), recents = p.strList("recents", d.recents),
        )
        // v3: noise removal, anti-feedback and louder announcements for existing installs
        val ver = p.getInt("ver", 1)
        var cur = loaded
        if (ver < 3) cur = cur.copy(micGainPct = 100, noiseSuppress = false, limitPct = 100, loudness = 2, clarity = true,
            highPassHz = 140, gateOn = true, noiseRed = 1, antiHowlHz = 3, ttsLoud = 1, keepBt = true)
        // v4: singing must not be gated or "denoised" (the AI noise remover treats sung notes as noise)
        if (ver < 4 && cur.mode == Mode.KARAOKE) cur = cur.copy(gateOn = false, noiseRed = 0, aiNoise = false, aec = false)
        if (ver < 4) { save(cur); prefs.edit().putInt("ver", 4).apply() }
        return cur
    }

    private fun save(c: Config) {
        val ph = JSONArray(); c.phrases.forEach { ph.put(JSONObject().put("t", it.text).put("r", it.repeat)) }
        prefs.edit()
            .putString("lang", c.lang.name).putBoolean("advanced", c.advanced).putBoolean("setupDone", c.setupDone)
            .putString("mode", c.mode.name).putString("trigger", c.trigger.name).putInt("autoStopSec", c.autoStopSec)
            .putInt("silenceSens", c.silenceSens).putString("micSource", c.micSource.name).putString("duck", c.duck.name)
            .putString("latency", c.latency.name).putString("guard", c.guard.name).putBoolean("systemAec", c.systemAec)
            .putBoolean("noiseSuppress", c.noiseSuppress).putBoolean("gateOn", c.gateOn).putInt("gateDb", c.gateDb)
            .putInt("highPassHz", c.highPassHz).putInt("micGainPct", c.micGainPct).putInt("reverbPct", c.reverbPct)
            .putString("fx", c.fx.name).putInt("hangMs", c.hangMs).putBoolean("chime", c.chime)
            .putInt("ttsRatePct", c.ttsRatePct).putInt("ttsRepeat", c.ttsRepeat).putInt("ttsGapSec", c.ttsGapSec)
            .putBoolean("quietOn", c.quietOn).putInt("quietFrom", c.quietFrom).putInt("quietTo", c.quietTo)
            .putInt("quietCapPct", c.quietCapPct).putInt("limitPct", c.limitPct).putBoolean("batterySaver", c.batterySaver)
            .putInt("fontSp", c.fontSp).putInt("secPerLine", c.secPerLine)
            .putInt("loudness", c.loudness).putBoolean("clarity", c.clarity)
            .putBoolean("aiNoise", c.aiNoise).putString("voiceOut", c.voiceOut).putString("annOut", c.annOut).putString("monitorOut", c.monitorOut)
            .putInt("monitorVol", c.monitorVol).putInt("ttsPitch", c.ttsPitch).putInt("ttsBass", c.ttsBass).putInt("ttsTreble", c.ttsTreble).putInt("ttsReverb", c.ttsReverb)
            .putString("ttsVoices", c.ttsVoices).putInt("lyricView", c.lyricView).putString("srcLang", c.srcLang).putString("guestName", c.guestName)
            .putString("lastHost", c.lastHost).putBoolean("autoMix", c.autoMix).putBoolean("headsetKey", c.headsetKey).putBoolean("guestMonitor", c.guestMonitor).putInt("guestMonVol", c.guestMonVol).putBoolean("keepAwake", c.keepAwake).putInt("lyricOffsetMs", c.lyricOffsetMs).putBoolean("autoTranslate", c.autoTranslate).putBoolean("offlineOnly", c.offlineOnly).putBoolean("aec", c.aec).putString("roomNotches", c.roomNotches).putInt("roomSafe", c.roomSafe).putString("roomOut", c.roomOut)
            .putInt("noiseRed", c.noiseRed).putInt("antiHowlHz", c.antiHowlHz).putInt("ttsLoud", c.ttsLoud).putBoolean("keepBt", c.keepBt).putBoolean("autoFetch", c.autoFetch).putString("playerPkg", c.playerPkg)
            .putString("phrases", ph.toString())
            .putString("names", JSONArray(c.names).toString())
            .putString("favs", JSONArray(c.favs).toString())
            .putString("recents", JSONArray(c.recents).toString())
            .apply()
    }
}
