package com.tripmic.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

private val prefixRe = Regex("^(AB:|A:|B:)\\s*")

/** Tamil letters for a lyric line; keeps the duet marker (A: / B:). */
fun tamilKeep(ctx: Context, text: String, lang: String): String {
    val m = prefixRe.find(text)
    val pre = m?.value ?: ""
    return pre + Translit.toTamil(ctx, text.removePrefix(pre), lang)
}

private fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

private fun setVoice(lang: String, name: String) = ConfigRepo.update { c ->
    val m = c.ttsVoices.split(";").filter { it.isNotBlank() && !it.startsWith("$lang=") }.toMutableList()
    if (name.isNotEmpty()) m.add("$lang=$name")
    c.copy(ttsVoices = m.joinToString(";"))
}

private val sample = mapOf(
    "ta" to "இது ஒரு சோதனை அறிவிப்பு", "en" to "This is a test announcement", "hi" to "यह एक परीक्षण घोषणा है",
    "te" to "ఇది ఒక పరీక్ష ప్రకటన", "ml" to "ഇതൊരു പരീക്ഷണ അറിയിപ്പാണ്", "kn" to "ಇದು ಒಂದು ಪರೀಕ್ಷಾ ಪ್ರಕಟಣೆ",
)

private class Preset(val en: String, val ta: String, val pitch: Int, val bass: Int, val treble: Int, val rev: Int)
private val presets = listOf(
    Preset("Normal", "சாதாரண", 100, 0, 0, 0), Preset("Announcer", "அறிவிப்பாளர்", 90, 4, 1, 10),
    Preset("Bright", "பிரகாசம்", 110, -1, 4, 0), Preset("Radio", "ரேடியோ", 100, -3, 5, 0), Preset("Hall", "அரங்கம்", 100, 0, 0, 45),
)

// ---------------------------------------------------------------- Announce tab extras

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnnounceVoiceCard() {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    var voices by remember { mutableStateOf<List<VoiceInfo>>(emptyList()) }
    var pickLang by remember { mutableStateOf("ta") }
    LaunchedEffect(Unit) { VoiceCheck.check(ctx) { _, list -> voices = list } }
    Expander("🎚 " + T("Announcement voice", "அறிவிப்பு குரல்")) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            presets.forEach { p ->
                OutlinedButton(onClick = { ConfigRepo.update { it.copy(ttsPitch = p.pitch, ttsBass = p.bass, ttsTreble = p.treble, ttsReverb = p.rev) } }) { Text(T(p.en, p.ta)) }
            }
        }
        SliderRow(T("Pitch (voice height)", "குரல் உயரம்"), cfg.ttsPitch, 50..200, "%") { v -> ConfigRepo.update { it.copy(ttsPitch = v) } }
        SliderRow(T("Speaking speed", "பேசும் வேகம்"), cfg.ttsRatePct, 50..200, "%") { v -> ConfigRepo.update { it.copy(ttsRatePct = v) } }
        SliderRow(T("Bass", "பேஸ்"), cfg.ttsBass, -6..9, " dB") { v -> ConfigRepo.update { it.copy(ttsBass = v) } }
        SliderRow(T("Treble", "ட்ரெபிள்"), cfg.ttsTreble, -6..9, " dB") { v -> ConfigRepo.update { it.copy(ttsTreble = v) } }
        SliderRow(T("Hall / echo", "அரங்க எதிரொலி"), cfg.ttsReverb, 0..100, "%") { v -> ConfigRepo.update { it.copy(ttsReverb = v) } }
        Text(T("Loudness", "ஒலி அளவு"))
        Choice(cfg.ttsLoud, listOf(0 to T("Normal", "சாதாரண"), 1 to T("Loud", "அதிகம்"), 2 to T("Max", "மிக அதிகம்"))) { v -> ConfigRepo.update { it.copy(ttsLoud = v) } }
        Text(T("Voice for each language", "ஒவ்வொரு மொழிக்கும் குரல்"), fontWeight = FontWeight.Bold)
        Choice(pickLang, Script.speakable) { pickLang = it }
        val cur = cfg.ttsVoices.split(";").firstOrNull { it.startsWith("$pickLang=") }?.substringAfter("=") ?: ""
        val mine = voices.filter { it.lang == pickLang }
        if (mine.isEmpty()) Text(T("No voice installed for this language. Install voice data in Settings > Run setup again.", "இந்த மொழிக்கு குரல் இல்லை. தொடக்க அமைப்பில் குரல் தரவை நிறுவவும்."), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { setVoice(pickLang, "") }) { Text(T("Phone default", "போன் இயல்புநிலை") + if (cur.isEmpty()) "  ✓" else "") }
        mine.take(14).forEach { v ->
            TextButton(onClick = { setVoice(pickLang, v.name) }) {
                Text(v.name + (if (v.offline) "  (offline)" else "  (online)") + if (cur == v.name) "  ✓" else "")
            }
        }
        Button(onClick = { MicService.send(ctx, MicService.ACTION_SPEAK, text = sample[pickLang] ?: "Test", repeat = 1) }) { Text("🔊 " + T("Test this voice", "இந்த குரலைச் சோதி")) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TranslateSpeakCard() {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("ta") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Expander("🌐 " + T("Translate and speak", "மொழிபெயர்த்துப் பேசு")) {
        OutlinedTextField(text, { text = it }, label = { Text(T("Type in any language", "எந்த மொழியிலும் எழுதுங்கள்")) }, minLines = 2, modifier = Modifier.fillMaxWidth())
        Text(T("Translate into", "மொழிபெயர்க்க"))
        Choice(target, Script.speakable) { target = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = text.isNotBlank() && !busy, onClick = {
                busy = true
                Translate.translate(text, Script.detect(text), target) { r ->
                    busy = false; result = r ?: ""
                    if (r == null) toast(ctx, tr("Could not translate. Check internet or download language packs in Settings.", "மொழிபெயர்க்க முடியவில்லை. இணையம் அல்லது மொழித் தொகுப்பை சரிபார்க்கவும்."))
                }
            }) { Text(if (busy) T("Working...", "செய்கிறது...") else T("Translate", "மொழிபெயர்")) }
            Button(enabled = result.isNotBlank(), onClick = { MicService.send(ctx, MicService.ACTION_SPEAK, text = result) }) { Text("🔊 " + T("Speak", "பேசு")) }
        }
        if (result.isNotBlank()) Text(result, fontSize = 18.sp)
        Text(T("English, Hindi, Telugu, Kannada and Tamil work offline after a one-time language-pack download (Settings). Malayalam needs internet.",
            "ஆங்கிலம், இந்தி, தெலுங்கு, கன்னடம், தமிழ் ஆகியவை மொழித் தொகுப்பை ஒருமுறை பதிவிறக்கிய பின் இணையமின்றி வேலை செய்யும் (அமைப்புகள்). மலையாளத்துக்கு இணையம் தேவை."),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun QuizCard() {
    val ctx = LocalContext.current
    val names = remember { mutableStateListOf("Team A", "Team B") }
    val scores = remember { mutableStateListOf(0, 0) }
    var secs by remember { mutableIntStateOf(30) }
    var left by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    LaunchedEffect(running) {
        if (running) {
            left = secs
            while (left > 0) { delay(1000); left-- }
            running = false
            Chime.buzzer()
            MicService.send(ctx, MicService.ACTION_SPEAK, text = tr("Time is up", "நேரம் முடிந்தது"), repeat = 1)
        }
    }
    Expander("🎯 " + T("Quiz and games", "வினாடி வினா மற்றும் விளையாட்டு")) {
        names.forEachIndexed { i, n ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(n, { names[i] = it }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = { scores[i] = scores[i] - 1 }) { Text("−") }
                Text("${scores[i]}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { scores[i] = scores[i] + 1 }) { Text("+") }
                TextButton(onClick = {
                    Chime.buzzer()
                    MicService.send(ctx, MicService.ACTION_SPEAK, text = names[i] + tr(" buzzed", " பதில் சொல்ல தயார்"), repeat = 1)
                }) { Text("🔔") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (names.size < 6) OutlinedButton(onClick = { names.add("Team ${'A' + names.size}"); scores.add(0) }) { Text("＋ " + T("Team", "குழு")) }
            OutlinedButton(onClick = { for (i in scores.indices) scores[i] = 0 }) { Text(T("Reset scores", "மதிப்பெண் மீட்டமை")) }
        }
        SliderRow(T("Timer", "நேரம்"), secs, 5..120, " s") { secs = it }
        Button(onClick = { running = !running }) {
            Text(if (running) "⏹ $left s" else "⏱ " + T("Start timer", "நேரம் தொடங்கு"))
        }
    }
}

// ---------------------------------------------------------------- Settings extras

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OutputSection() {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { tick++; delay(2000) } }
    val outs = remember(tick) { AudioRoute.listOutputs(ctx) }
    fun options(current: String, auto: String): List<Pair<String, String>> =
        listOf("" to auto) + outs.map { it.key to it.label } +
            (if (current.isNotEmpty() && outs.none { it.key == current }) listOf(current to (current.split("|").getOrNull(1) ?: current) + " (" + tr("not connected", "இணைக்கப்படவில்லை") + ")") else emptyList())
    Section(T("Output devices", "வெளியீட்டு சாதனங்கள்"),
        T("Choose where your voice and announcements are played. Many phones keep only one Bluetooth device active at a time, so a second Bluetooth device may not appear until you switch to it in Android's output panel.",
            "உங்கள் குரலும் அறிவிப்புகளும் எங்கு ஒலிக்க வேண்டும் என்பதைத் தேர்வு செய்யுங்கள். பல போன்களில் ஒரே நேரத்தில் ஒரு புளூடூத் சாதனம் மட்டுமே செயலில் இருக்கும்; இரண்டாவது சாதனம் Android வெளியீட்டுப் பலகையில் மாற்றிய பின்னரே தெரியலாம்.")) {
        Text(T("Live voice goes to", "நேரடி குரல் செல்லும் இடம்"), fontWeight = FontWeight.Bold)
        Choice(cfg.voiceOut, options(cfg.voiceOut, T("Automatic", "தானாக"))) { v -> ConfigRepo.update { it.copy(voiceOut = v) } }
        Text(T("Announcements go to", "அறிவிப்புகள் செல்லும் இடம்"), fontWeight = FontWeight.Bold)
        Choice(cfg.annOut, options(cfg.annOut, T("Automatic", "தானாக"))) { v -> ConfigRepo.update { it.copy(annOut = v) } }
        Text(T("Hear myself on (optional second output)", "என்னைக் கேட்க (விருப்ப இரண்டாம் வெளியீடு)"), fontWeight = FontWeight.Bold)
        Choice(cfg.monitorOut, options(cfg.monitorOut, T("Off", "இல்லை"))) { v -> ConfigRepo.update { it.copy(monitorOut = v) } }
        if (cfg.monitorOut.isNotEmpty()) SliderRow(T("Monitor volume", "மானிட்டர் ஒலி"), cfg.monitorVol, 10..100, "%") { v -> ConfigRepo.update { it.copy(monitorVol = v) } }
        OutlinedButton(onClick = {
            try {
                val i = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_VOLUME) else Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) { }
        }) { Text("🔀 " + T("Open Android output switcher", "Android வெளியீட்டு மாற்றியைத் திற")) }
        Text(T("Changes apply the next time the mic starts.", "மாற்றங்கள் அடுத்த முறை மைக் தொடங்கும்போது செயல்படும்."), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun RoomCheckSection() {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    val calibrating by MicState.calibrating.collectAsState()
    val prog by MicState.calibProgress.collectAsState()
    val msg by MicState.message.collectAsState()
    Section(T("Room check (stops howling before it starts)", "அறை சோதனை (சீழ்க்கை ஒலியை முன்பே தடுக்கும்)"),
        T("Put the speaker where it will be used, set a normal volume, stay quiet for 25 seconds. The app slowly raises the mic, learns which sounds make your room howl and filters them, and sets a safe maximum.",
            "ஸ்பீக்கரை பயன்படுத்தும் இடத்தில் வைத்து, சாதாரண ஒலியில், 25 விநாடி அமைதியாக இருங்கள். ஆப் மைக்கை மெதுவாக உயர்த்தி, உங்கள் அறையில் சீழ்க்கை ஒலி தரும் அதிர்வெண்களைக் கண்டறிந்து வடிகட்டி, பாதுகாப்பான அளவை அமைக்கும்.")) {
        if (cfg.roomSafe > 0) Text("✅ " + T("Last check: safe gain x${cfg.roomSafe / 100f} on ${cfg.roomOut}", "கடைசி சோதனை: பாதுகாப்பான அளவு x${cfg.roomSafe / 100f} (${cfg.roomOut})"))
        Button(enabled = !calibrating, onClick = { MicService.send(ctx, MicService.ACTION_CALIBRATE) }) {
            Text("🎚 " + T("Start room check", "அறை சோதனையைத் தொடங்கு"))
        }
        if (calibrating) {
            LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth().height(10.dp))
            Text(T("Stay quiet... a short whistle may be heard.", "அமைதியாக இருங்கள்... சிறிய சீழ்க்கை ஒலி கேட்கலாம்."))
        }
        msg?.let { if (!calibrating && it.contains("Room check") || it.contains("அறை சோதனை")) Text(it) }
        if (cfg.roomSafe > 0) OutlinedButton(onClick = { ConfigRepo.update { it.copy(roomNotches = "", roomSafe = 0, roomOut = "") } }) { Text(T("Forget the room check", "அறை சோதனையை நீக்கு")) }
    }
}

// ---------------------------------------------------------------- Lyrics helpers

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordCardDialog(text: String, lang: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var meaning by remember(text) { mutableStateOf<String?>(null) }
    val clean = remember(text) { MeaningStore.clean(text) }
    val letters = remember(text, lang) { tamilKeep(ctx, clean, lang) }
    val target = if (lang == "ta") "en" else "ta"
    LaunchedEffect(text) { Translate.translate(clean, lang, target) { meaning = it ?: "" } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T("Word helper", "சொல் உதவி")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(clean, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (lang != "ta") { Text(T("In Tamil letters", "தமிழ் எழுத்தில்"), style = MaterialTheme.typography.labelMedium); Text(letters, fontSize = 20.sp) }
                Text(if (lang == "ta") T("In English", "ஆங்கிலத்தில்") else T("Meaning in Tamil", "தமிழ் பொருள்"), style = MaterialTheme.typography.labelMedium)
                Text(when (meaning) { null -> T("Translating...", "மொழிபெயர்க்கிறது..."); "" -> T("Not available (needs internet or language pack)", "கிடைக்கவில்லை (இணையம் அல்லது மொழித் தொகுப்பு தேவை)"); else -> meaning!! }, fontSize = 20.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close", "மூடு")) } },
        dismissButton = { TextButton(onClick = { MicService.send(ctx, MicService.ACTION_SPEAK, text = clean, repeat = 1) }) { Text("🔊") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordHelperCard(onShow: (String) -> Unit) {
    var q by remember { mutableStateOf("") }
    Expander("🔤 " + T("Word helper (any word, any language)", "சொல் உதவி (எந்த சொல்லும், எந்த மொழியும்)")) {
        OutlinedTextField(q, { q = it }, label = { Text(T("Type a word or line: food, खाना, ఆహారం...", "ஒரு சொல் அல்லது வரி: food, खाना, ఆహారం...")) }, modifier = Modifier.fillMaxWidth())
        Button(enabled = q.isNotBlank(), onClick = { onShow(q.trim()) }) { Text(T("Show Tamil letters and meaning", "தமிழ் எழுத்தும் பொருளும் காட்டு")) }
    }
}

// ---------------------------------------------------------------- Built-in player

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BuiltInPlayerCard() {
    val ctx = LocalContext.current
    val songs by LocalPlayer.songs.collectAsState()
    val idx by LocalPlayer.index.collectAsState()
    val playing by LocalPlayer.playing.collectAsState()
    val key by LocalPlayer.key.collectAsState()
    val tempo by LocalPlayer.tempo.collectAsState()
    val a by LocalPlayer.loopA.collectAsState()
    val b by LocalPlayer.loopB.collectAsState()
    val cfg by ConfigRepo.config.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) LocalPlayer.add(ctx, uris)
    }
    Expander("🎵 " + T("My songs (built-in player: key, tempo, loop)", "என் பாடல்கள் (உள்ளமைந்த பிளேயர்: கீ, வேகம், லூப்)")) {
        Button(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("📂 " + T("Add songs from the phone", "போனிலிருந்து பாடல்களைச் சேர்")) }
        songs.forEachIndexed { i, s ->
            TextButton(onClick = { LocalPlayer.playIndex(ctx, i) }) { Text((if (i == idx) "▶ " else "") + s.title) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { LocalPlayer.prev(ctx) }) { Text("⏮") }
            OutlinedButton(onClick = { LocalPlayer.seekBy(-10_000) }) { Text("-10s") }
            Button(onClick = { LocalPlayer.toggle(ctx) }) { Text(if (playing) "⏸" else "▶") }
            OutlinedButton(onClick = { LocalPlayer.seekBy(10_000) }) { Text("+10s") }
            OutlinedButton(onClick = { LocalPlayer.next(ctx) }) { Text("⏭") }
        }
        SliderRow(T("Key (semitones, to suit your voice)", "கீ (உங்கள் குரலுக்கு ஏற்ப)"), key, -6..6, "") { LocalPlayer.setKey(it) }
        SliderRow(T("Tempo", "வேகம்"), tempo, 60..140, "%") { LocalPlayer.setTempo(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { LocalPlayer.markA() }) { Text("A") }
            OutlinedButton(onClick = { LocalPlayer.markB() }) { Text("B") }
            OutlinedButton(onClick = { LocalPlayer.clearLoop() }) { Text(T("Clear loop", "லூப் நீக்கு")) }
            if (a >= 0) Text("A ${a / 1000}s" + if (b > a) "  B ${b / 1000}s" else "")
        }
        val outs = remember(songs.size) { AudioRoute.listOutputs(ctx) }
        Text(T("Play the songs on", "பாடல்களை இதில் இயக்கு"))
        Choice(cfg.voiceOut, listOf("" to T("Automatic", "தானாக")) + outs.map { it.key to it.label }) { v ->
            ConfigRepo.update { it.copy(voiceOut = v) }; LocalPlayer.setOutput(ctx, v)
        }
        Text(T("Songs played here follow the same output as your voice, which keeps both on the Bluetooth speaker even when a wired mic is plugged in. Lyrics sync automatically.",
            "இங்கே இயக்கும் பாடல்கள் உங்கள் குரலின் அதே வெளியீட்டில் ஒலிக்கும்; வயர் மைக் இணைத்தாலும் இரண்டும் புளூடூத் ஸ்பீக்கரிலேயே இருக்கும். வரிகள் தானாக ஒத்திசையும்."),
            style = MaterialTheme.typography.bodySmall)
    }
}

// ---------------------------------------------------------------- Group tab

@Composable
private fun GuestLyrics() {
    val cfg by ConfigRepo.config.collectAsState()
    val text by GroupGuest.lyrics.collectAsState()
    val title by GroupGuest.title.collectAsState()
    val hostMsg by GroupGuest.hostMsg.collectAsState()
    var pos by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { pos = GroupGuest.position(); delay(100) } }
    val lines = remember(text) { Lrc.parse(text) }
    val synced = lines.isNotEmpty() && lines[0].t >= 0
    val idx = when {
        lines.isEmpty() -> -1
        synced -> lines.indexOfLast { it.t <= pos }
        else -> (pos / (cfg.secPerLine * 1000L)).toInt().coerceIn(0, lines.size - 1)
    }
    val ls = rememberLazyListState()
    LaunchedEffect(idx) { if (idx >= 0) ls.animateScrollToItem((idx - 1).coerceAtLeast(0)) }
    Text(if (title.isBlank()) T("Waiting for the host's song...", "ஹோஸ்டின் பாடலுக்காகக் காத்திருக்கிறது...") else title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    if (hostMsg.isNotBlank()) Text("📢 $hostMsg")
    Box(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (lines.isEmpty()) Text(T("No lyrics for this song yet.", "இந்த பாடலுக்கு வரிகள் இல்லை."), Modifier.align(Alignment.Center).padding(16.dp), textAlign = TextAlign.Center)
        else LazyColumn(state = ls, contentPadding = PaddingValues(16.dp)) { itemsIndexed(lines) { i, l -> LyricLine(l, i == idx, cfg.fontSp) } }
    }
}

/** Navigation requests from outside the screens (QR / link opened the app). */
object Nav {
    val tab = MutableStateFlow(-1)
    val join = MutableStateFlow<Pair<String, String>?>(null)
}

/** tripmic://join?host=192.168.43.1&pin=1234 -> (host, pin) */
fun parseJoin(raw: String): Pair<String, String>? {
    val u = Uri.parse(raw.trim())
    if (u.scheme != "tripmic" || u.host != "join") return null
    val h = u.getQueryParameter("host") ?: return null
    return h to (u.getQueryParameter("pin") ?: "")
}

@Composable
fun KeepAwake() {
    val cfg by ConfigRepo.config.collectAsState()
    val view = LocalView.current
    DisposableEffect(cfg.keepAwake) {
        view.keepScreenOn = cfg.keepAwake
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
fun QrCode(text: String, size: Int = 220) {
    val bmp = remember(text) {
        try {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 512, 512)
            val b = Bitmap.createBitmap(512, 512, Bitmap.Config.RGB_565)
            for (x in 0 until 512) for (y in 0 until 512) b.setPixel(x, y, if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            b.asImageBitmap()
        } catch (e: Exception) { null }
    }
    if (bmp != null) Image(bitmap = bmp, contentDescription = "QR", modifier = Modifier.size(size.dp))
}

private fun scanQr(ctx: Context, onResult: (String) -> Unit) {
    try {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(ctx, opts).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let { onResult(it) } }
            .addOnFailureListener { toast(ctx, tr("Scan cancelled or not available on this phone", "ஸ்கேன் ரத்து அல்லது இந்த போனில் கிடைக்கவில்லை")) }
    } catch (e: Exception) { toast(ctx, tr("Scanner not available", "ஸ்கேனர் கிடைக்கவில்லை")) }
}

/** Big lyrics for a TV / projector or just reading from a distance. Tap to close. */
@Composable
fun FullLyricsDialog(lines: List<LrcLine>, idx: Int, onDismiss: () -> Unit) {
    val ls = rememberLazyListState()
    LaunchedEffect(idx) { if (idx >= 0) ls.animateScrollToItem((idx - 1).coerceAtLeast(0)) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable { onDismiss() }) {
            LazyColumn(state = ls, contentPadding = PaddingValues(24.dp), modifier = Modifier.fillMaxSize()) {
                itemsIndexed(lines) { i, l ->
                    val body = MeaningStore.clean(l.text)
                    Text(body, color = if (i == idx) Color(0xFFFFEB3B) else Color(0xFFBDBDBD),
                        fontSize = if (i == idx) 40.sp else 30.sp, fontWeight = if (i == idx) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
                }
            }
        }
    }
}

private fun qualityText(loss: Int) = if (loss <= 2) "📶 " + tr("good", "நன்று") else if (loss <= 8) "📶 " + tr("ok", "சரி") else "📶 " + tr("weak", "பலவீனம்")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupTab() {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    val hostRun by GroupHost.running.collectAsState()
    val singers by GroupHost.singers.collectAsState()
    val addr by GroupHost.address.collectAsState()
    val reaction by GroupHost.reaction.collectAsState()
    val status by GroupGuest.status.collectAsState()
    val rtt by GroupGuest.rtt.collectAsState()
    val level by MicState.level.collectAsState()
    val muted by MicState.muted.collectAsState()
    val hostMuted by GroupGuest.hostMuted.collectAsState()
    val navJoin by Nav.join.collectAsState()
    var pin by remember { mutableStateOf((1000..9999).random().toString()) }
    var joinPin by remember { mutableStateOf("") }
    var host by remember { mutableStateOf(cfg.lastHost) }
    var found by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var request by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf(false) }
    var master by remember { mutableIntStateOf(100) }
    KeepAwake()
    fun connect(h: String, p: String) {
        ConfigRepo.update { it.copy(lastHost = h) }
        GroupGuest.status.value = "idle"
        MicService.send(ctx, MicService.ACTION_GUEST_JOIN, host = h, name = cfg.guestName.ifBlank { "Singer" }, pin = p)
    }
    DisposableEffect(Unit) {
        val f = HostFinder(ctx) { found = it }
        f.start()
        onDispose { f.stop() }
    }
    // a QR code or link opened the app: fill in and connect
    LaunchedEffect(navJoin) {
        navJoin?.let { (h, p) -> host = h; joinPin = p; Nav.join.value = null; if (h.isNotBlank() && p.isNotBlank()) connect(h, p) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(T("Sing together from several phones. One phone (the host) is connected to the speaker; everyone else joins over Wi-Fi. No internet needed.",
            "பல போன்களிலிருந்து சேர்ந்து பாடுங்கள். ஒரு போன் (ஹோஸ்ட்) ஸ்பீக்கருடன் இணைந்திருக்கும்; மற்றவர்கள் Wi-Fi வழியாக சேருவார்கள். இணையம் தேவையில்லை."),
            style = MaterialTheme.typography.bodySmall)

        Expander("📡 " + T("Host: I have the speaker", "ஹோஸ்ட்: என்னிடம் ஸ்பீக்கர் உள்ளது"), initiallyOpen = true) {
            if (!hostRun) {
                Text(T("1. Turn on this phone's Wi-Fi hotspot (or use a shared Wi-Fi).  2. Connect this phone to the speaker.  3. Press Start, then let guests scan the QR code.",
                    "1. இந்த போனின் Wi-Fi ஹாட்ஸ்பாட்டை இயக்குங்கள் (அல்லது பகிரப்பட்ட Wi-Fi).  2. போனை ஸ்பீக்கருடன் இணையுங்கள்.  3. தொடங்கு அழுத்தி, விருந்தினர்கள் QR குறியீட்டை ஸ்கேன் செய்யட்டும்."),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    try { ctx.startActivity(Intent("android.settings.TETHER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: Exception) { try { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (x: Exception) { } }
                }) { Text("📶 " + T("Open hotspot settings", "ஹாட்ஸ்பாட் அமைப்புகளைத் திற")) }
                OutlinedTextField(pin, { pin = it.filter { c -> c.isDigit() }.take(6) }, label = { Text("PIN") }, singleLine = true)
                Button(enabled = pin.length >= 4, onClick = { MicService.send(ctx, MicService.ACTION_HOST_START, pin = pin) }) { Text("▶ " + T("Start hosting", "ஹோஸ்டிங் தொடங்கு")) }
            } else {
                Text("📶 $addr", fontWeight = FontWeight.Bold)
                Text(T("Guests: scan this QR code (Group > Join > Scan QR, or the phone's camera)", "விருந்தினர்கள்: இந்த QR குறியீட்டை ஸ்கேன் செய்யுங்கள் (குழு > சேர் > QR ஸ்கேன், அல்லது போன் கேமரா)"), style = MaterialTheme.typography.bodySmall)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrCode(GroupHost.joinLink(), 220) }
                OutlinedButton(onClick = {
                    val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "TripMic: " + GroupHost.joinLink() + "\n" + addr)
                    ctx.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("📤 " + T("Share invite", "அழைப்பைப் பகிர்")) }
                if (reaction.isNotBlank()) Text(reaction, fontSize = 20.sp)
                SwitchRow(T("Auto-mix (quiet mics are lowered, less noise and howling)", "தானியங்கி கலவை (மெல்லிய மைக்குகள் குறைக்கப்படும்)"), cfg.autoMix) { v -> ConfigRepo.update { it.copy(autoMix = v) } }
                SwitchRow(T("Stage mode: only the called singer is heard", "மேடை முறை: அழைக்கப்பட்ட பாடகர் மட்டும் கேட்கும்"), stage) { stage = it; GroupHost.stage = it; if (!it) GroupHost.clearSolo() }
                SwitchRow(T("Lock the room (no new guests)", "அறையைப் பூட்டு (புதிய விருந்தினர் இல்லை)"), locked) { locked = it; GroupHost.locked = it }
                SliderRow(T("All guests volume", "அனைத்து விருந்தினர் ஒலி"), master, 0..200, "%") { master = it; GroupHost.masterPct = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { GroupHost.muteAll(true) }) { Text("🔇 " + T("Mute all", "அனைவரையும் மியூட்")) }
                    OutlinedButton(onClick = { GroupHost.muteAll(false) }) { Text("🔊 " + T("Unmute all", "மியூட் நீக்கு")) }
                }
                if (singers.isEmpty()) Text(T("Waiting for singers to join...", "பாடகர்கள் சேரக் காத்திருக்கிறது..."))
                singers.forEach { s ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("🎤 ${s.name}  " + qualityText(s.loss), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            TextButton(onClick = { GroupHost.solo(s.id) }) { Text(if (s.solo) "⭐" else "☆") }
                            Switch(!s.muted, { on -> GroupHost.setMuted(s.id, !on) })
                            TextButton(onClick = { GroupHost.kick(s.id) }) { Text("✕") }
                        }
                        LinearProgressIndicator(progress = { s.level }, modifier = Modifier.fillMaxWidth().height(6.dp))
                        Slider(value = s.gainPct.toFloat(), onValueChange = { GroupHost.setGain(s.id, it.toInt()) }, valueRange = 0f..200f)
                        var open by remember(s.id) { mutableStateOf(false) }
                        TextButton(onClick = { open = !open }) { Text("⚙ " + T("Settings for ", "அமைப்புகள்: ") + s.name + if (open) "  ▲" else "  ▼") }
                        if (open) {
                            SliderRow(T("Reverb", "எதிரொலி"), s.reverb, 0..100, "%") { GroupHost.setTone(s.id, it, s.bass, s.treble) }
                            SliderRow(T("Bass", "பேஸ்"), s.bass, -6..9, " dB") { GroupHost.setTone(s.id, s.reverb, it, s.treble) }
                            SliderRow(T("Treble", "ட்ரெபிள்"), s.treble, -6..9, " dB") { GroupHost.setTone(s.id, s.reverb, s.bass, it) }
                            Text(T("Their phone's microphone (you control it from here)", "அவர்கள் போனின் மைக் (இங்கிருந்து கட்டுப்படுத்தலாம்)"), fontWeight = FontWeight.Bold)
                            SliderRow(T("Mic sensitivity", "மைக் உணர்திறன்"), if (s.rGain > 0) s.rGain else 100, 20..1000, "%") { GroupHost.setRemote(s.id, it, s.rLoud, s.rNoise) }
                            Text(T("Loudness", "ஒலி அளவு"))
                            Choice(s.rLoud, listOf(-1 to T("Their own", "அவர்களுடையது"), 0 to T("Off", "இல்லை"), 1 to T("Medium", "நடுத்தரம்"), 2 to T("High", "அதிகம்"), 3 to T("Max", "மிக அதிகம்"))) { GroupHost.setRemote(s.id, s.rGain, it, s.rNoise) }
                            Text(T("Noise reduction", "இரைச்சல் குறைப்பு"))
                            Choice(s.rNoise, listOf(-1 to T("Their own", "அவர்களுடையது"), 0 to T("Off", "இல்லை"), 1 to T("Normal", "சாதாரண"), 2 to "AI")) { GroupHost.setRemote(s.id, s.rGain, s.rLoud, it) }
                        }
                    }
                }
                Text(T("⭐ = solo (only this singer is heard). Song requests from guests appear in 'Who sings next' on the Karaoke tab.",
                    "⭐ = தனிப்பாடல் (இந்த பாடகர் மட்டும் கேட்கும்). விருந்தினர்களின் கோரிக்கைகள் கரோக்கி தாவலில் 'அடுத்து யார் பாடுவது' என்பதில் தெரியும்."), style = MaterialTheme.typography.bodySmall)
                Button(onClick = { MicService.send(ctx, MicService.ACTION_HOST_STOP) }) { Text("⏹ " + T("Stop hosting", "ஹோஸ்டிங் நிறுத்து")) }
            }
        }

        Expander("🎤 " + T("Join: I want to sing", "சேர்: நான் பாட விரும்புகிறேன்"), initiallyOpen = true) {
            if (status == "idle" || status == "denied") {
                if (status == "denied") Text(T("Wrong PIN, room locked, or the host refused.", "தவறான PIN, அறை பூட்டப்பட்டது, அல்லது ஹோஸ்ட் மறுத்தது."), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(cfg.guestName, { v -> ConfigRepo.update { it.copy(guestName = v.take(24)) } }, label = { Text(T("Your name", "உங்கள் பெயர்")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    scanQr(ctx) { raw ->
                        val j = parseJoin(raw)
                        if (j == null) toast(ctx, tr("This is not a TripMic QR code", "இது TripMic QR குறியீடு அல்ல"))
                        else { host = j.first; joinPin = j.second; connect(j.first, j.second) }
                    }
                }) { Text("📷 " + T("Scan QR code", "QR குறியீட்டை ஸ்கேன் செய்")) }
                Text(T("or type it:", "அல்லது தட்டச்சு செய்யுங்கள்:"), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(joinPin, { joinPin = it.filter { c -> c.isDigit() }.take(6) }, label = { Text("PIN") }, singleLine = true)
                if (found.isNotEmpty()) Text(T("Found on this Wi-Fi:", "இந்த Wi-Fi-யில் கிடைத்தவை:"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    found.forEach { (n, ip) -> OutlinedButton(onClick = { host = ip }) { Text("$n ($ip)") } }
                }
                OutlinedTextField(host, { host = it.trim() }, label = { Text(T("Host address (e.g. 192.168.43.1)", "ஹோஸ்ட் முகவரி (எ.கா. 192.168.43.1)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = host.isNotBlank() && joinPin.length >= 4, onClick = { connect(host, joinPin) }) { Text(T("Connect", "இணை")) }
            } else if (status == "connecting") {
                Text(T("Connecting...", "இணைக்கிறது..."))
            } else if (status == "lost") {
                Text("⚠ " + T("Connection lost. Trying again...", "இணைப்பு துண்டிக்கப்பட்டது. மீண்டும் முயல்கிறது..."), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { MicService.send(ctx, MicService.ACTION_GUEST_LEAVE) }) { Text(T("Give up", "விடு")) }
            } else {
                KeepAwake()
                Text("✅ " + T("Connected. Sing into your phone: your voice is sent to the host's speaker.", "இணைக்கப்பட்டது. உங்கள் போனில் பாடுங்கள்: உங்கள் குரல் ஹோஸ்டின் ஸ்பீக்கருக்குச் செல்லும்."))
                Text("📶 $rtt ms", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().height(10.dp))
                SwitchRow(T("Mute my mic", "என் மைக்கை மியூட் செய்"), muted) { MicState.muted.value = it }
                if (hostMuted) Text(T("The host has muted you.", "ஹோஸ்ட் உங்களை மியூட் செய்துள்ளார்."), color = MaterialTheme.colorScheme.error)
                val hostCtl by GroupGuest.hostControls.collectAsState()
                if (hostCtl) Text("🎛 " + T("The host is controlling your mic settings.", "ஹோஸ்ட் உங்கள் மைக் அமைப்புகளைக் கட்டுப்படுத்துகிறார்."), style = MaterialTheme.typography.bodySmall)
                SliderRow(T("Mic volume", "மைக் ஒலியளவு"), cfg.micGainPct, 20..1000, "%") { v -> ConfigRepo.update { it.copy(micGainPct = v) } }
                SwitchRow(T("Hear myself in my headphones (use headphones!)", "என் ஹெட்போனில் என்னைக் கேள் (ஹெட்போன் பயன்படுத்துங்கள்!)"), cfg.guestMonitor) { v -> ConfigRepo.update { it.copy(guestMonitor = v) } }
                if (cfg.guestMonitor) {
                    SliderRow(T("Headphone volume", "ஹெட்போன் ஒலி"), cfg.guestMonVol, 10..100, "%") { v -> ConfigRepo.update { it.copy(guestMonVol = v) } }
                    Text(T("Changes apply the next time you join.", "மாற்றங்கள் அடுத்த முறை சேரும்போது செயல்படும்."), style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("\uD83D\uDC4F", "\uD83C\uDF89", "\uD83D\uDD25", "\u2764\uFE0F").forEach { e ->
                        OutlinedButton(onClick = { GroupGuest.react(e) }) { Text(e, fontSize = 20.sp) }
                    }
                }
                GuestLyrics()
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(request, { request = it }, label = { Text(T("Request a song", "பாடலைக் கோரு")) }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(enabled = request.isNotBlank(), onClick = { GroupGuest.sendRequest(request.trim()); request = "" }) { Text(T("Send", "அனுப்பு")) }
                }
                Button(onClick = { MicService.send(ctx, MicService.ACTION_GUEST_LEAVE) }) { Text(T("Leave", "வெளியேறு")) }
            }
        }
    }
}

// ---------------------------------------------------------------- Self-test

@Composable
fun DiagCard() {
    val ctx = LocalContext.current
    val h = remember { Handler(Looper.getMainLooper()) }
    val lines = remember { mutableStateListOf<String>() }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("") }
    var lag by remember { mutableStateOf<Int?>(null) }
    var lagBusy by remember { mutableStateOf(false) }
    var lagDone by remember { mutableStateOf(false) }
    val live by MicState.running.collectAsState()
    val level by MicState.level.collectAsState()
    Expander("🩺 " + T("Self-test (mic, speaker, delay)", "சுய-சோதனை (மைக், ஸ்பீக்கர், தாமதம்)")) {
        Text(T("Checks permissions, which microphone modes open on this phone, outputs, voices, player and translation. If something does not work, run this and send me the copied report.",
            "அனுமதிகள், இந்த போனில் எந்த மைக் முறைகள் திறக்கின்றன, வெளியீடுகள், குரல்கள், பிளேயர், மொழிபெயர்ப்பு ஆகியவற்றைச் சரிபார்க்கும். ஏதாவது வேலை செய்யவில்லை என்றால் இதை இயக்கி நகலெடுத்த அறிக்கையை அனுப்புங்கள்."), style = MaterialTheme.typography.bodySmall)
        Button(enabled = !running, onClick = {
            running = true; lines.clear(); report = ""
            Diag.runSelfTest(ctx, { l -> h.post { lines.add(l) } }, { r -> h.post { report = r; running = false } })
        }) { Text(if (running) T("Testing...", "சோதிக்கிறது...") else "▶ " + T("Run self-test", "சுய-சோதனையை இயக்கு")) }
        lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (report.isNotBlank()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("TripMic report", report))
                    toast(ctx, tr("Report copied", "அறிக்கை நகலெடுக்கப்பட்டது"))
                }) { Text("📋 " + T("Copy report", "அறிக்கையை நகலெடு")) }
                OutlinedButton(onClick = {
                    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    ctx.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("📤 " + T("Share", "பகிர்")) }
            }
        }
        Text(T("Microphone level", "மைக் அளவு"), fontWeight = FontWeight.Bold)
        Button(onClick = { MicService.send(ctx, MicService.ACTION_TOGGLE) }) { Text(if (live) "⏹ " + T("Stop mic test", "மைக் சோதனையை நிறுத்து") else "🎤 " + T("Start mic test (speak and watch the bar)", "மைக் சோதனையைத் தொடங்கு (பேசி பாரைப் பாருங்கள்)")) }
        LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().height(10.dp))
        OutlinedButton(onClick = { Chime.play() }) { Text("🔊 " + T("Speaker beep", "ஸ்பீக்கர் ஒலி")) }
        Text(T("Delay between playing a sound and hearing it back", "ஒலி இயக்கி மீண்டும் கேட்பதற்கான தாமதம்"), fontWeight = FontWeight.Bold)
        Button(enabled = !lagBusy, onClick = {
            lagBusy = true; lag = null; lagDone = false
            Thread { val r = Diag.lagTest(ctx); h.post { lag = r; lagBusy = false; lagDone = true } }.start()
        }) { Text("⏱ " + if (lagBusy) T("Listening for clicks...", "கிளிக் ஒலிகளைக் கேட்கிறது...") else T("Measure delay (put the phone near the speaker)", "தாமதத்தை அளவிடு (போனை ஸ்பீக்கர் அருகே வைக்கவும்)")) }
        if (lagDone) {
            val v = lag
            if (v == null) Text(T("No click heard. Raise the volume, put the phone next to the speaker, stay quiet, and try again.", "கிளிக் ஒலி கேட்கவில்லை. ஒலியை உயர்த்தி, போனை ஸ்பீக்கர் அருகே வைத்து, அமைதியாக இருந்து மீண்டும் முயலுங்கள்."))
            else {
                Text("⏱ $v ms  -  " + when { v <= 80 -> T("excellent (wired or phone speaker)", "மிக நன்று (வயர் அல்லது போன் ஸ்பீக்கர்)"); v <= 160 -> T("good", "நன்று"); else -> T("high: typical for Bluetooth, cannot be removed by any app", "அதிகம்: புளூடூத்துக்கு இயல்பு, எந்த செயலியாலும் நீக்க முடியாது") }, fontSize = 16.sp)
                Button(onClick = { ConfigRepo.update { it.copy(lyricOffsetMs = -(v - 40).coerceIn(0, 800)) }; toast(ctx, tr("Lyrics timing adjusted", "வரிகளின் நேரம் சரிசெய்யப்பட்டது")) }) {
                    Text(T("Match lyrics to what I hear", "நான் கேட்பதற்கு வரிகளைப் பொருத்து"))
                }
            }
        }
    }
}
