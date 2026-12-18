package com.tripmic.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
private fun PhraseDialog(initial: Phrase?, onSave: (Phrase) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial?.text ?: "") }
    var rep by remember { mutableIntStateOf(initial?.repeat ?: 0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) T("New phrase", "புதிய சொற்றொடர்") else T("Edit phrase", "சொற்றொடரைத் திருத்து")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text(T("Text (Tamil or English)", "உரை (தமிழ் அல்லது ஆங்கிலம்)")) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                NumField(T("Repeat (0 = use default)", "திரும்பச் சொல் (0 = இயல்புநிலை)"), rep, { rep = it }, Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { if (text.isNotBlank()) onSave(Phrase(text.trim(), rep)) }) { Text(T("Save", "சேமி")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(T("Cancel", "ரத்து")) } },
    )
}

@Composable
fun AnnounceTab() {
    val ctx = LocalContext.current
    val cfg by ConfigRepo.config.collectAsState()
    val speaking by MicState.speaking.collectAsState()
    val reminders by MicState.reminders.collectAsState()
    var text by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Int?>(null) }   // -1 = new phrase
    var remText by remember { mutableStateOf("") }
    var remMin by remember { mutableIntStateOf(10) }
    var remEvery by remember { mutableIntStateOf(0) }
    var nameInput by remember { mutableStateOf("") }
    val present = remember { mutableStateMapOf<String, Boolean>() }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(20_000) } }

    fun say(t: String, rep: Int = -1) = MicService.send(ctx, MicService.ACTION_SPEAK, text = t, repeat = rep)

    editing?.let { i ->
        PhraseDialog(
            initial = cfg.phrases.getOrNull(i),
            onSave = { p ->
                ConfigRepo.update { c ->
                    val l = c.phrases.toMutableList()
                    if (i < 0) l.add(p) else l[i] = p
                    c.copy(phrases = l)
                }
                editing = null
            },
            onDismiss = { editing = null },
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        OutlinedTextField(text, { text = it }, label = { Text(T("Type an announcement", "அறிவிப்பை எழுதுங்கள்")) }, minLines = 2, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { say(text) }, enabled = text.isNotBlank()) { Text("🔊 " + if (speaking) T("Speaking...", "பேசுகிறது...") else T("Speak", "பேசு")) }
            OutlinedButton(onClick = { MicService.send(ctx, MicService.ACTION_STOP_SPEECH) }) { Text(T("Stop", "நிறுத்து")) }
            OutlinedButton(onClick = {
                if (text.isNotBlank()) ConfigRepo.update { c -> c.copy(phrases = c.phrases + Phrase(text.trim())) }
            }) { Text("＋ " + T("Save", "சேமி")) }
        }
        Text(
            T("Repeat: ", "திரும்பச் சொல்: ") + (if (cfg.ttsRepeat == 0) T("until stopped", "நிறுத்தும் வரை") else "${cfg.ttsRepeat}x") +
                T("  (change in Settings)", "  (அமைப்புகளில் மாற்றலாம்)"),
            style = MaterialTheme.typography.bodySmall,
        )

        Text(T("Quick phrases", "விரைவு சொற்றொடர்கள்"), style = MaterialTheme.typography.titleMedium)
        cfg.phrases.forEachIndexed { i, p ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Text(p.text + if (p.repeat > 0) "  (${p.repeat}x)" else "")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { say(p.text, if (p.repeat > 0) p.repeat else -1) }) { Text("🔊") }
                        TextButton(onClick = { editing = i }) { Text("✎ " + T("Edit", "திருத்து")) }
                        TextButton(onClick = { ConfigRepo.update { c -> c.copy(phrases = c.phrases.filterIndexed { j, _ -> j != i }) } }) { Text("✕") }
                        TextButton(enabled = i > 0, onClick = {
                            ConfigRepo.update { c -> val l = c.phrases.toMutableList(); val x = l.removeAt(i); l.add(i - 1, x); c.copy(phrases = l) }
                        }) { Text("▲") }
                        TextButton(enabled = i < cfg.phrases.size - 1, onClick = {
                            ConfigRepo.update { c -> val l = c.phrases.toMutableList(); val x = l.removeAt(i); l.add(i + 1, x); c.copy(phrases = l) }
                        }) { Text("▼") }
                    }
                }
            }
        }
        OutlinedButton(onClick = { editing = -1 }, modifier = Modifier.fillMaxWidth()) { Text("＋ " + T("Add phrase", "சொற்றொடர் சேர்")) }

        AnnounceVoiceCard()
        TranslateSpeakCard()

        Expander(T("⏰ Timed reminders", "⏰ நேர நினைவூட்டல்கள்")) {
            OutlinedTextField(remText, { remText = it }, label = { Text(T("What to announce", "என்ன அறிவிக்க வேண்டும்")) }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumField(T("In (minutes)", "எத்தனை நிமிடத்தில்"), remMin, { remMin = it }, Modifier.weight(1f))
                NumField(T("Repeat every (min, 0=once)", "ஒவ்வொரு (நிமிடம், 0=ஒருமுறை)"), remEvery, { remEvery = it }, Modifier.weight(1f))
            }
            Button(enabled = remText.isNotBlank() && remMin > 0, onClick = {
                MicService.send(ctx, MicService.ACTION_REMIND, text = remText.trim(), min = remMin, every = remEvery)
                remText = ""
            }) { Text(T("Schedule", "அமை")) }
            reminders.forEach { r ->
                val left = ((r.atMs - now) / 60_000L).coerceAtLeast(0)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.text}\n" + T("in ", "") + "$left " + T("min", "நிமிடத்தில்") + if (r.everyMin > 0) "  🔁 ${r.everyMin}" else "", Modifier.weight(1f))
                    TextButton(onClick = { MicService.send(ctx, MicService.ACTION_CANCEL, id = r.id) }) { Text("✕") }
                }
            }
            Text(T("Reminders work while the app's notification is showing.", "செயலியின் அறிவிப்பு தெரியும் வரை நினைவூட்டல்கள் வேலை செய்யும்."), style = MaterialTheme.typography.bodySmall)
        }

        QuizCard()

        Expander(T("👥 Head count", "👥 எண்ணிக்கை")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(nameInput, { nameInput = it }, label = { Text(T("Name", "பெயர்")) }, singleLine = true, modifier = Modifier.weight(1f))
                Button(onClick = {
                    val n = nameInput.trim()
                    if (n.isNotEmpty()) ConfigRepo.update { c -> c.copy(names = (c.names + n).distinct()) }
                    nameInput = ""
                }) { Text("＋") }
            }
            cfg.names.forEach { n ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = present[n] == true, onCheckedChange = { present[n] = it })
                    Text(n, Modifier.weight(1f))
                    TextButton(onClick = { ConfigRepo.update { c -> c.copy(names = c.names - n) }; present.remove(n) }) { Text("✕") }
                }
            }
            val missing = cfg.names.filter { present[it] != true }
            Text(T("Present", "வந்தவர்கள்") + ": ${cfg.names.size - missing.size} / ${cfg.names.size}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = missing.isNotEmpty() && cfg.names.isNotEmpty(), onClick = {
                    say(tr("Missing: ", "வராதவர்கள்: ") + missing.joinToString(", "), 1)
                }) { Text("🔊 " + T("Announce missing", "வராதவர்களை அறிவி")) }
                OutlinedButton(onClick = { present.clear() }) { Text(T("Reset", "மீட்டமை")) }
            }
        }
    }
}
