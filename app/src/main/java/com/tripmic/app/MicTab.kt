package com.tripmic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TalkButton(trigger: Trigger, live: Boolean, size: Int = 200) {
    val ctx = LocalContext.current
    val color = if (live) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary
    val label = when {
        live -> T("MIC IS LIVE", "மைக் இயங்குகிறது")
        trigger == Trigger.HOLD -> T("Hold to talk", "அழுத்திப் பேசுங்கள்")
        else -> T("Tap to talk", "தொட்டுப் பேசுங்கள்")
    }
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(color).pointerInput(trigger) {
            detectTapGestures(
                onPress = {
                    if (trigger == Trigger.HOLD) {
                        MicService.send(ctx, MicService.ACTION_START)
                        tryAwaitRelease()
                        MicService.send(ctx, MicService.ACTION_STOP)
                    }
                },
                onTap = { if (trigger == Trigger.TOGGLE) MicService.send(ctx, MicService.ACTION_TOGGLE) },
            )
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("🎤", fontSize = (size / 3.5).sp)
            Text(label, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun MicTab() {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    val live by MicState.running.collectAsState()
    val level by MicState.level.collectAsState()
    val notches by MicState.feedback.collectAsState()
    val msg by MicState.message.collectAsState()
    val muted by MicState.muted.collectAsState()
    val outName = remember(live) { AudioRoute.outputInfo(ctx).second }
    val delayMs by MicState.appDelayMs.collectAsState()
    val wired = outName == tr("Wired headphones", "வயர் ஹெட்போன்") || outName == tr("Phone speaker", "போன் ஸ்பீக்கர்")

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Choice(cfg.mode, listOf(
            Mode.ANNOUNCE to ("📢 " + T("Announce", "அறிவிப்பு")),
            Mode.KARAOKE to ("🎤 " + T("Karaoke", "கரோக்கி")),
            Mode.BUS to ("🚌 " + T("Bus mic", "பேருந்து மைக்")),
        )) { ConfigRepo.applyMode(it) }
        Text(
            when (cfg.mode) {
                Mode.ANNOUNCE -> T("Songs get quieter while you speak, then come back.", "நீங்கள் பேசும்போது பாடல் மெதுவாகி, பின் திரும்பும்.")
                Mode.KARAOKE -> T("Music keeps playing; your voice is mixed on top.", "இசை தொடர்ந்து ஒலிக்கும்; உங்கள் குரல் அதன் மேல் கலக்கும்.")
                Mode.BUS -> T("Tap once to talk, tap again to stop. Good for a driver or guide.", "ஒருமுறை தொட்டுப் பேசவும், மீண்டும் தொட்டு நிறுத்தவும்.")
            },
            style = MaterialTheme.typography.bodySmall,
        )
        TalkButton(cfg.trigger, live)
        LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().height(10.dp))
        Text(T("Output", "வெளியீடு") + ": " + outName)
        if (live && delayMs > 0) Text(T("App delay", "செயலி தாமதம்") + " ≈ $delayMs ms", style = MaterialTheme.typography.bodySmall)
        if (!wired) Text(
            T("Bluetooth adds about 150-300 ms by itself. For no delay at all, use a wired connection.",
                "புளூடூத் தானாகவே சுமார் 150-300 ms தாமதம் சேர்க்கும். தாமதமே இல்லாமல் இருக்க வயர் இணைப்பைப் பயன்படுத்தவும்."),
            style = MaterialTheme.typography.bodySmall,
        )
        if (live && notches > 0) Text("🛡 " + T("Feedback guard active", "ஃபீட்பேக் பாதுகாப்பு செயலில்") + " ($notches)")
        msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text(T("Voice loudness", "குரல் ஒலி அளவு"))
        Choice(cfg.loudness, listOf(0 to T("Off", "இல்லை"), 1 to T("Medium", "நடுத்தரம்"), 2 to T("High", "அதிகம்"), 3 to T("Max", "மிக அதிகம்"))) { v -> ConfigRepo.update { it.copy(loudness = v) } }
        Text(T("Background noise reduction", "பின்னணி இரைச்சல் குறைப்பு"))
        Choice(cfg.noiseRed, listOf(0 to T("Off", "இல்லை"), 1 to T("Medium", "நடுத்தரம்"), 2 to T("Strong", "வலிமை"))) { v -> ConfigRepo.update { it.copy(noiseRed = v) } }
        SwitchRow(T("Mute my mic", "என் மைக்கை மியூட் செய்"), muted) { MicState.muted.value = it }
        SliderRow(T("Mic volume", "மைக் ஒலியளவு"), cfg.micGainPct, 20..1000, "%") { v -> ConfigRepo.update { it.copy(micGainPct = v) } }
        if (cfg.advanced) SliderRow(T("Reverb", "எதிரொலி விளைவு"), cfg.reverbPct, 0..100, "%") { v -> ConfigRepo.update { it.copy(reverbPct = v) } }
        Button(
            onClick = { MicService.send(ctx, MicService.ACTION_PANIC) },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("⛔ " + T("Silence everything", "அனைத்தையும் அமைதிப்படுத்து")) }
    }
}
