package com.tripmic.app

import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
private fun Step(num: Int, title: String, status: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$num. $title", style = MaterialTheme.typography.titleMedium)
            status?.let { Text(it) }
            content()
        }
    }
}

/** First-run guide: language, permissions, lyrics sync, offline voices, player, mic test. */
@Composable
fun SetupScreen(requestPerms: () -> Unit) {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    val live by MicState.running.collectAsState()
    val level by MicState.level.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var voices by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    LaunchedEffect(Unit) { while (true) { tick++; delay(1000) } }
    LaunchedEffect(Unit) { VoiceCheck.check(ctx) { ta, en -> voices = ta to en } }
    val micOk = remember(tick) { hasMic(ctx) }
    val listenerOk = remember(tick) { PlayerBridge.enabled(ctx) }
    fun open(i: Intent) { try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { } }
    fun mark(b: Boolean) = if (b) "✅" else "❌"

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(T("Welcome to TripMic", "TripMic-க்கு வரவேற்கிறோம்"), style = MaterialTheme.typography.headlineMedium)
        Text(T("Let's get ready in a few easy steps.", "சில எளிய படிகளில் தயாராகலாம்."))

        Step(1, T("Language", "மொழி")) {
            Choice(cfg.lang, listOf(Lang.EN to "English", Lang.TA to "தமிழ்")) { l -> ConfigRepo.update { it.copy(lang = l) } }
        }
        Step(2, T("Permissions", "அனுமதிகள்"), mark(micOk) + " " + T("Microphone", "மைக்")) {
            Button(onClick = requestPerms) { Text(T("Allow microphone and notifications", "மைக் மற்றும் அறிவிப்புகளை அனுமதி")) }
        }
        Step(3, T("Lyrics follow the song", "பாடலுடன் வரிகள் நகரும்"), mark(listenerOk) + " " + T("Notification access", "அறிவிப்பு அணுகல்")) {
            Text(T("Lets the app see which song AIMP (or another player) is playing.", "AIMP (அல்லது வேறு பிளேயர்) எந்தப் பாடலை இயக்குகிறது என்பதை செயலி அறிய உதவும்."),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) { Text(T("Open settings", "அமைப்புகளைத் திற")) }
        }
        val v = voices
        Step(4, T("Offline voices", "இணையமில்லா குரல்கள்"),
            if (v == null) T("Checking...", "சரிபார்க்கிறது...")
            else "${mark(v.first)} " + T("Tamil", "தமிழ்") + "   ${mark(v.second)} " + T("English", "ஆங்கிலம்")) {
            Text(T("Install the voice data once, then announcements work without internet.", "குரல் தரவை ஒருமுறை நிறுவினால், இணையம் இல்லாமலும் அறிவிப்புகள் வேலை செய்யும்."),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { open(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }) { Text(T("Install voice data", "குரல் தரவை நிறுவு")) }
            OutlinedButton(onClick = { open(Intent("com.android.settings.TTS_SETTINGS")) }) { Text(T("Speech settings", "பேச்சு அமைப்புகள்")) }
        }
        Step(5, T("Karaoke player", "கரோக்கி பிளேயர்")) {
            Text(T("AIMP plays the songs; TripMic adds your voice and lyrics.", "AIMP பாடல்களை இயக்கும்; TripMic உங்கள் குரலையும் வரிகளையும் சேர்க்கும்."),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { PlayerBridge.launchAimp(ctx) }) { Text(T("Open AIMP", "AIMP-ஐத் திற")) }
        }
        Step(6, T("Test your microphone", "மைக்கைச் சோதிக்கவும்")) {
            Text(T("Use headphones for the test to avoid echo.", "எதிரொலியைத் தவிர்க்க சோதனைக்கு ஹெட்போன் பயன்படுத்துங்கள்."), style = MaterialTheme.typography.bodySmall)
            Button(onClick = { MicService.send(ctx, MicService.ACTION_TOGGLE) }) {
                Text(if (live) T("Stop test", "சோதனையை நிறுத்து") else T("Start test", "சோதனையைத் தொடங்கு"))
            }
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().height(10.dp))
        }
        Button(onClick = {
            if (live) MicService.send(ctx, MicService.ACTION_STOP)
            ConfigRepo.update { it.copy(setupDone = true) }
        }, modifier = Modifier.fillMaxWidth()) { Text(T("Finish", "முடி")) }
    }
}
