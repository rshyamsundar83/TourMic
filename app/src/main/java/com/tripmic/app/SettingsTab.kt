package com.tripmic.app

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun SettingsTab(requestPerms: () -> Unit) {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    fun up(b: (Config) -> Config) = ConfigRepo.update(b)

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(ConfigRepo.exportJson().toByteArray()) } }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val s = runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() }.getOrNull()
            val ok = s != null && ConfigRepo.importJson(s)
            Toast.makeText(ctx, if (ok) tr("Restored", "மீட்டெடுக்கப்பட்டது") else tr("Invalid file", "தவறான கோப்பு"), Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        Section(T("Language", "மொழி")) {
            Choice(cfg.lang, listOf(Lang.EN to "English", Lang.TA to "தமிழ்")) { l -> up { it.copy(lang = l) } }
        }
        Section(T("Mode", "முறை"), T("Simple shows only the basics. Advanced shows every option.", "எளிய முறை அடிப்படை மட்டும் காட்டும். மேம்பட்ட முறை அனைத்தையும் காட்டும்.")) {
            Choice(cfg.advanced, listOf(false to T("Simple", "எளிய"), true to T("Advanced", "மேம்பட்ட"))) { a -> up { it.copy(advanced = a) } }
        }
        Section(T("Talk button", "பேசும் பொத்தான்"),
            T("The widget and Quick Settings tile always use tap on/off (Android cannot detect press-and-hold there).",
                "விட்ஜெட் மற்றும் குயிக் செட்டிங்ஸ் டைல் எப்போதும் தொடு-இயக்கு/நிறுத்து முறையையே பயன்படுத்தும்.")) {
            Choice(cfg.trigger, listOf(Trigger.HOLD to T("Hold to talk", "அழுத்திப் பேசு"), Trigger.TOGGLE to T("Tap on / tap off", "தொடு இயக்கு / நிறுத்து"))) { v -> up { it.copy(trigger = v) } }
        }
        Section(T("Auto-stop after silence", "அமைதிக்குப் பின் தானாக நிறுத்து"),
            T("For the widget and tile. 0 = never stop by itself.", "விட்ஜெட் மற்றும் டைலுக்கு. 0 = தானாக நிறுத்தாது.")) {
            SliderRow(T("Timer", "நேரம்"), cfg.autoStopSec, 0..300, " s") { v -> up { it.copy(autoStopSec = v) } }
            if (cfg.advanced) SliderRow(T("Silence level (higher = treats quiet sounds as silence)", "அமைதி நிலை (அதிகம் = மெல்லிய ஒலியும் அமைதி)"), cfg.silenceSens, 0..100, "") { v -> up { it.copy(silenceSens = v) } }
        }
        Section(T("Music while you talk", "பேசும்போது இசை"),
            T("Duck = song gets quieter. Pause = song stops, then continues. Leave = song is not touched (karaoke).",
                "குறை = பாடல் மெதுவாகும். இடைநிறுத்து = பாடல் நின்று தொடரும். விடு = பாடலைத் தொடாது (கரோக்கி).")) {
            Choice(cfg.duck, listOf(DuckMode.DUCK to T("Duck", "குறை"), DuckMode.PAUSE to T("Pause", "இடைநிறுத்து"), DuckMode.NONE to T("Leave", "விடு"))) { v -> up { it.copy(duck = v) } }
            SliderRow(T("Restore delay", "திரும்பும் தாமதம்"), cfg.hangMs, 0..3000, " ms") { v -> up { it.copy(hangMs = v) } }
            SwitchRow(T("Chime before announcements", "அறிவிப்புக்கு முன் மணி ஒலி"), cfg.chime) { v -> up { it.copy(chime = v) } }
        }
        Section(T("Voice", "குரல்"),
            T("Loudness keeps your voice steady and as strong as the song. Higher loudness can cause echo on a speaker: hold the phone close to your mouth and away from the speaker.",
                "ஒலி அளவு உங்கள் குரலை பாடலைப் போல உறுதியாக வைக்கும். அதிக ஒலி ஸ்பீக்கரில் எதிரொலி தரலாம்: போனை வாய்க்கு அருகிலும் ஸ்பீக்கரிலிருந்து தொலைவிலும் வைக்கவும்.")) {
            Choice(cfg.loudness, listOf(0 to T("Off", "இல்லை"), 1 to T("Medium", "நடுத்தரம்"), 2 to T("High", "அதிகம்"), 3 to T("Max", "மிக அதிகம்"))) { v -> up { it.copy(loudness = v) } }
            SliderRow(T("Mic volume", "மைக் ஒலியளவு"), cfg.micGainPct, 20..1000, "%") { v -> up { it.copy(micGainPct = v) } }
            SwitchRow(T("Clear voice (speech boost)", "தெளிவான குரல்"), cfg.clarity) { v -> up { it.copy(clarity = v) } }
            if (RnNoise.available) SwitchRow(T("AI noise remover (best quality, +10 ms)", "AI இரைச்சல் நீக்கி (சிறந்த தரம், +10 ms)"), cfg.aiNoise) { v -> up { it.copy(aiNoise = v) } }
            SwitchRow(T("Echo canceller (experimental, +11 ms)", "எதிரொலி நீக்கி (சோதனை, +11 ms)"), cfg.aec) { v -> up { it.copy(aec = v) } }
            Text(T("Background noise reduction (used when AI noise remover is off)", "பின்னணி இரைச்சல் குறைப்பு (AI நீக்கி அணைந்திருக்கும்போது)"))
            Choice(cfg.noiseRed, listOf(0 to T("Off", "இல்லை"), 1 to T("Medium", "நடுத்தரம்"), 2 to T("Strong", "வலிமை"))) { v -> up { it.copy(noiseRed = v) } }
            SliderRow(T("Anti-howl shift (used with speakers)", "ஃபீட்பேக் தடுப்பு மாற்றம் (ஸ்பீக்கருடன்)"), cfg.antiHowlHz, 0..8, " Hz") { v -> up { it.copy(antiHowlHz = v) } }
            Text(T("Announcement loudness", "அறிவிப்பு ஒலி அளவு"))
            Choice(cfg.ttsLoud, listOf(0 to T("Normal", "சாதாரண"), 1 to T("Loud", "அதிகம்"), 2 to T("Max", "மிக அதிகம்"))) { v -> up { it.copy(ttsLoud = v) } }
        }
        OutputSection()
        RoomCheckSection()
        Section(T("Microphone", "மைக்"),
            T("Phone mic keeps music in high quality. A Bluetooth headset mic switches Android to call mode: thinner sound and more delay.",
                "போன் மைக் இசையின் தரத்தைக் காக்கும். புளூடூத் ஹெட்செட் மைக் அழைப்பு முறைக்கு மாற்றும்: ஒலி மெலிந்து தாமதம் கூடும்.")) {
            Choice(cfg.micSource, listOf(
                MicSource.PHONE to T("Phone mic (best)", "போன் மைக் (சிறந்தது)"),
                MicSource.HEADSET to T("Wired / USB headset", "வயர் / USB ஹெட்செட்"),
                MicSource.BLUETOOTH to T("Bluetooth headset", "புளூடூத் ஹெட்செட்"),
            )) { v -> up { it.copy(micSource = v) } }
            SwitchRow(T("Keep sound on the Bluetooth speaker when a wired mic is plugged in", "வயர் மைக் இணைத்தாலும் ஒலியை புளூடூத் ஸ்பீக்கரிலேயே வை"), cfg.keepBt) { v -> up { it.copy(keepBt = v) } }
        }
        Section(T("Announcements (speech)", "அறிவிப்புகள் (பேச்சு)"),
            T("Tamil and English are chosen automatically for each part of the text. Install offline voices in Setup.",
                "உரையின் ஒவ்வொரு பகுதிக்கும் தமிழ்/ஆங்கிலம் தானாகத் தேர்வாகும். இணையமில்லா குரல்களை தொடக்க அமைப்பில் நிறுவவும்.")) {
            SwitchRow(T("Repeat until I stop it", "நான் நிறுத்தும் வரை திரும்பச் சொல்"), cfg.ttsRepeat == 0) { v -> up { it.copy(ttsRepeat = if (v) 0 else 1) } }
            if (cfg.ttsRepeat != 0) NumField(T("Repeat times", "எத்தனை முறை"), cfg.ttsRepeat, { v -> up { it.copy(ttsRepeat = v.coerceAtLeast(1)) } })
            SliderRow(T("Gap between repeats", "திரும்பச் சொல்லும் இடைவெளி"), cfg.ttsGapSec, 0..60, " s") { v -> up { it.copy(ttsGapSec = v) } }
            SliderRow(T("Speaking speed", "பேசும் வேகம்"), cfg.ttsRatePct, 50..200, "%") { v -> up { it.copy(ttsRatePct = v) } }
        }
        Section(T("Safety", "பாதுகாப்பு")) {
            SliderRow(T("Maximum loudness", "அதிகபட்ச ஒலி"), cfg.limitPct, 30..100, "%") { v -> up { it.copy(limitPct = v) } }
            SwitchRow(T("Quiet hours (lower volume at night)", "அமைதி நேரம் (இரவில் ஒலி குறைவு)"), cfg.quietOn) { v -> up { it.copy(quietOn = v) } }
            if (cfg.quietOn) {
                SliderRow(T("From hour", "தொடக்க மணி"), cfg.quietFrom, 0..23, ":00") { v -> up { it.copy(quietFrom = v) } }
                SliderRow(T("To hour", "முடிவு மணி"), cfg.quietTo, 0..23, ":00") { v -> up { it.copy(quietTo = v) } }
                SliderRow(T("Volume during quiet hours", "அமைதி நேரத்தில் ஒலி"), cfg.quietCapPct, 10..100, "%") { v -> up { it.copy(quietCapPct = v) } }
            }
            SwitchRow(T("Battery saver (turn off effects when battery is low)", "பேட்டரி சேமிப்பு (பேட்டரி குறைவாக இருந்தால் விளைவுகள் நிறுத்தம்)"), cfg.batterySaver) { v -> up { it.copy(batterySaver = v) } }
        }

        if (cfg.advanced) {
            Section(T("Feedback protection", "ஃபீட்பேக் (சீழ்க்கை ஒலி) பாதுகாப்பு"),
                T("Auto = light for headphones, strong for speakers. It finds a howling tone and filters it out.",
                    "தானாக = ஹெட்போனுக்கு இலகு, ஸ்பீக்கருக்கு வலிமை. சீழ்க்கை ஒலியைக் கண்டு வடிகட்டும்.")) {
                Choice(cfg.guard, listOf(Guard.AUTO to T("Auto", "தானாக"), Guard.OFF to T("Off", "இல்லை"), Guard.LIGHT to T("Light", "இலகு"), Guard.STRONG to T("Strong", "வலிமை"))) { v -> up { it.copy(guard = v) } }
                SwitchRow(T("Noise gate (silence the mic between words)", "சத்தத் தடுப்பு (சொற்களுக்கு இடையே மைக் அமைதி)"), cfg.gateOn) { v -> up { it.copy(gateOn = v) } }
                if (cfg.gateOn) SliderRow(T("Gate level", "தடுப்பு நிலை"), cfg.gateDb, -70..-30, " dB") { v -> up { it.copy(gateDb = v) } }
                SliderRow(T("Low-cut filter", "குறைந்த அதிர்வெண் வடிகட்டி"), cfg.highPassHz, 60..300, " Hz") { v -> up { it.copy(highPassHz = v) } }
                SwitchRow(T("Phone noise suppression", "போன் இரைச்சல் குறைப்பு"), cfg.noiseSuppress) { v -> up { it.copy(noiseSuppress = v) } }
                SwitchRow(T("Phone echo canceller (experimental)", "போன் எதிரொலி நீக்கி (சோதனை)"), cfg.systemAec) { v -> up { it.copy(systemAec = v) } }
            }
            Section(T("Delay (latency)", "தாமதம்"),
                T("Lowest is fastest. If the sound crackles, choose Balanced or Safe. Bluetooth adds its own delay that no app can remove.",
                    "குறைவு = வேகம். ஒலி வெடித்தால் நடுநிலை அல்லது பாதுகாப்பு தேர்வு செய்யவும். புளூடூத்தின் தாமதத்தை எந்த செயலியாலும் நீக்க முடியாது.")) {
                Choice(cfg.latency, listOf(Latency.LOWEST to T("Lowest", "மிகக் குறைவு"), Latency.BALANCED to T("Balanced", "நடுநிலை"), Latency.SAFE to T("Safe", "பாதுகாப்பு"))) { v -> up { it.copy(latency = v) } }
            }
        }

        Section(T("Lyrics", "பாடல் வரிகள்"), T("Needs internet. Found lyrics are saved on the phone, so next time they load offline.", "இணையம் தேவை. கிடைத்த வரிகள் போனில் சேமிக்கப்படும்; அடுத்த முறை இணையமின்றி வரும்.")) {
            SwitchRow(T("Find lyrics automatically when a song starts", "பாடல் தொடங்கும்போது வரிகளைத் தானாகத் தேடு"), cfg.autoFetch) { v -> up { it.copy(autoFetch = v) } }
        }
        Section(T("Extras", "கூடுதல்"), T("Language packs let Hindi, Telugu, Kannada and English be translated to Tamil without internet (about 30 MB each, one time, use Wi-Fi).",
            "மொழித் தொகுப்புகள் இந்தி, தெலுங்கு, கன்னடம், ஆங்கிலத்தை இணையமின்றி தமிழுக்கு மொழிபெயர்க்க உதவும் (ஒவ்வொன்றும் ~30 MB, ஒருமுறை, Wi-Fi பயன்படுத்தவும்).")) {
            Button(onClick = {
                Toast.makeText(ctx, tr("Downloading language packs...", "மொழித் தொகுப்புகளை பதிவிறக்குகிறது..."), Toast.LENGTH_SHORT).show()
                Translate.downloadPacks(listOf("hi", "te", "kn", "en")) { ok, total ->
                    Toast.makeText(ctx, tr("Language packs ready: $ok / $total", "மொழித் தொகுப்புகள் தயார்: $ok / $total"), Toast.LENGTH_LONG).show()
                }
            }) { Text(T("Download language packs", "மொழித் தொகுப்புகளைப் பதிவிறக்கு")) }
            SwitchRow(T("Translate lyrics by itself when a translated view is chosen", "மொழிபெயர்ப்பு பார்வை தேர்ந்தால் வரிகளைத் தானாக மொழிபெயர்"), cfg.autoTranslate) { v -> up { it.copy(autoTranslate = v) } }
            SwitchRow(T("Translate offline only (never use the internet; lower quality)", "இணையமின்றி மட்டும் மொழிபெயர் (தரம் குறைவு)"), cfg.offlineOnly) { v -> up { it.copy(offlineOnly = v) } }
            SwitchRow(T("Keep the screen on during karaoke and group singing", "கரோக்கி மற்றும் குழு பாடலின்போது திரையை இயக்கத்தில் வை"), cfg.keepAwake) { v -> up { it.copy(keepAwake = v) } }
            SwitchRow(T("Headset button starts/stops the mic (takes over the media button)", "ஹெட்செட் பொத்தான் மைக்கைத் தொடங்கும்/நிறுத்தும் (மீடியா பொத்தானை எடுத்துக்கொள்ளும்)"), cfg.headsetKey) { v -> up { it.copy(headsetKey = v) } }
        }
        DiagCard()
        Section(T("Backup", "காப்புப்பிரதி"), T("Saves settings and phrases to one file. Lyrics are stored separately on the phone.", "அமைப்புகளும் சொற்றொடர்களும் ஒரே கோப்பில் சேமிக்கப்படும். வரிகள் போனில் தனியாக இருக்கும்.")) {
            Button(onClick = { exporter.launch("tripmic-backup.json") }) { Text(T("Save backup", "காப்புப்பிரதி சேமி")) }
            OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text(T("Restore backup", "மீட்டெடு")) }
        }
        Section(T("Help", "உதவி")) {
            OutlinedButton(onClick = { up { it.copy(setupDone = false) } }) { Text(T("Run setup again", "தொடக்க அமைப்பை மீண்டும் இயக்கு")) }
            Text(T("Music not getting quieter? Choose Pause above. Sound crackles? Choose Balanced delay. Echo or howling? Use Strong feedback protection and hold the phone away from the speaker.",
                "இசை குறையவில்லையா? மேலே இடைநிறுத்து தேர்வு செய்யவும். ஒலி வெடிக்கிறதா? நடுநிலை தாமதம் தேர்வு செய்யவும். எதிரொலியா? வலிமை பாதுகாப்பைப் பயன்படுத்தி போனை ஸ்பீக்கரிலிருந்து தள்ளி வைக்கவும்."))
        }
    }
}
