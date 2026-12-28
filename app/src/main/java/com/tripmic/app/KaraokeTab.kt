package com.tripmic.app

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object SingerQueue {
    class Entry(val singer: String, val song: String)
    val items = mutableStateListOf<Entry>()
}

object KSession {
    var hits = BooleanArray(0)
    var micUsed = false
    var lastTitle = ""
}

private fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

@Composable
internal fun LyricLine(line: LrcLine, current: Boolean, sizeSp: Int) {
    val t = line.text
    val (who, body) = when {
        t.startsWith("AB:") -> 'C' to t.drop(3).trim()
        t.startsWith("A:") -> 'A' to t.drop(2).trim()
        t.startsWith("B:") -> 'B' to t.drop(2).trim()
        else -> ' ' to t
    }
    val base = when (who) {
        'A' -> Color(0xFF42A5F5)
        'B' -> Color(0xFFEC407A)
        'C' -> Color(0xFFAB47BC)
        else -> if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        body, color = base.copy(alpha = if (current) 1f else 0.5f),
        fontSize = (if (current) sizeSp + 2 else (sizeSp - 4).coerceAtLeast(12)).sp,
        lineHeight = ((if (current) sizeSp + 2 else (sizeSp - 4).coerceAtLeast(12)) * 1.3f).sp,
        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = if (current) 8.dp else 3.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KaraokeTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    KeepAwake()
    var fullLyrics by remember { mutableStateOf(false) }
    val cfg by ConfigRepo.config.collectAsState()
    val live by MicState.running.collectAsState()
    val level by MicState.level.collectAsState()
    val rec by MicState.recording.collectAsState()
    val recTick by MicState.recTick.collectAsState()

    var info by remember { mutableStateOf<PlayerBridge.Info?>(null) }
    var pinned by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    val msg by MicState.message.collectAsState()
    val micSrc by MicState.micSource.collectAsState()
    var dialog by remember { mutableStateOf("") }
    var score by remember { mutableIntStateOf(0) }
    var listenerOk by remember { mutableStateOf(PlayerBridge.enabled(ctx)) }
    var players by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var fetching by remember { mutableStateOf(false) }
    val tried = remember { mutableSetOf<String>() }

    LaunchedEffect(Unit) { if (ConfigRepo.config.value.mode != Mode.KARAOKE) ConfigRepo.applyMode(Mode.KARAOKE) }
    LaunchedEffect(Unit) {
        while (true) { info = PlayerBridge.info(ctx); listenerOk = PlayerBridge.enabled(ctx); delay(250) }
    }
    LaunchedEffect(Unit) { while (true) { players = PlayerBridge.activePlayers(ctx); delay(2000) } }

    val playerTitle = info?.title.orEmpty()
    val title = pinned ?: playerTitle

    // fun score when the song changes
    LaunchedEffect(playerTitle) {
        if (KSession.lastTitle.isNotEmpty() && playerTitle != KSession.lastTitle && KSession.micUsed && KSession.hits.size >= 4) {
            score = (40 + 60 * KSession.hits.count { it } / KSession.hits.size).coerceIn(40, 100)
            dialog = "score"
            Chime.applause()
        }
        KSession.lastTitle = playerTitle
        KSession.micUsed = false
        if (playerTitle.isNotBlank()) ConfigRepo.update { c -> c.copy(recents = (listOf(playerTitle) + c.recents.filter { it != playerTitle }).take(30)) }
    }
    LaunchedEffect(title) {
        text = if (title.isBlank()) "" else LyricsStore.load(ctx, title) ?: ""
        val isAd = title.contains("advert", ignoreCase = true)
        if (text.isEmpty() && title.isNotBlank() && !isAd && pinned == null &&
            ConfigRepo.config.value.autoFetch && tried.add(title)
        ) {
            fetching = true
            val a = info?.artist.orEmpty()
            val r = withContext(Dispatchers.IO) { LyricsFinder.find(title, a, info?.durMs ?: 0L) }
            fetching = false
            if (r != null && title == (pinned ?: info?.title.orEmpty())) { LyricsStore.save(ctx, title, r); text = r }
        }
    }

    val lines = remember(text) { Lrc.parse(text) }
    val srcLang = if (cfg.srcLang == "auto") remember(text) { Script.detect(text) } else cfg.srcLang
    LaunchedEffect(Unit) { Translit.preload(ctx) }
    var meanings by remember(title) { mutableStateOf(MeaningStore.load(ctx, title) ?: emptyList<String>()) }
    var translating by remember { mutableStateOf(false) }
    var wordCard by remember { mutableStateOf<String?>(null) }
    val shown by produceState(initialValue = lines, lines, Triple(cfg.lyricView, srcLang, meanings)) {
        value = withContext(Dispatchers.Default) {
            when (cfg.lyricView) {
                1 -> lines.map { LrcLine(it.t, tamilKeep(ctx, it.text, Script.lineLang(it.text, cfg.srcLang))) }
                2 -> lines.mapIndexed { i, l -> LrcLine(l.t, meanings.getOrNull(i)?.takeIf { it.isNotBlank() } ?: l.text) }
                else -> lines
            }
        }
    }
    val anchors = remember(title) { mutableStateListOf<LyricSync.Anchor>() }
    val startTranslate: () -> Unit = {
        scope.launch {
            translating = true
            val acc = ArrayList<String>()
            meanings = emptyList()
            MeaningStore.translateAll(ctx, title, lines.map { it.text }, cfg.srcLang) { _, r -> acc.add(r); meanings = acc.toList() }
            translating = false
            if (acc.none { it.isNotBlank() }) toast(ctx, tr("Could not translate (", "மொழிபெயர்க்க முடியவில்லை (") + Translate.lastError + tr("). Check internet, or download language packs in Settings.", "). இணையத்தை சரிபார்க்கவும் அல்லது அமைப்புகளில் மொழித் தொகுப்புகளைப் பதிவிறக்கவும்."))
        }
    }
    // translated views translate by themselves (fast, several lines at once)
    LaunchedEffect(lines, cfg.lyricView) {
        if (cfg.autoTranslate && cfg.lyricView >= 2 && meanings.isEmpty() && lines.isNotEmpty() && title.isNotBlank() && !translating) startTranslate()
    }
    LaunchedEffect(lines) { KSession.hits = BooleanArray(lines.size) }
    val synced = lines.isNotEmpty() && lines[0].t >= 0
    val pos = (info?.posMs ?: 0L) + cfg.lyricOffsetMs
    val idx = when {
        lines.isEmpty() -> -1
        synced -> lines.indexOfLast { it.t <= pos }
        else -> LyricSync.index(pos, lines.size, info?.durMs ?: 0L, anchors, cfg.secPerLine)
    }
    val loud = live && level > 0.25f
    LaunchedEffect(idx, loud) {
        if (loud && idx in KSession.hits.indices) { KSession.hits[idx] = true; KSession.micUsed = true }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val s = runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() }.getOrNull()
            if (s.isNullOrBlank()) toast(ctx, tr("Could not read the file", "கோப்பைப் படிக்க முடியவில்லை"))
            else if (title.isBlank()) toast(ctx, tr("Play a song first", "முதலில் ஒரு பாடலை இயக்கவும்"))
            else { LyricsStore.save(ctx, title, s); text = s }
        }
    }

    if (dialog == "score") {
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("🎉 " + T("Your score", "உங்கள் மதிப்பெண்")) },
            text = { Text("$score / 100\n" + T("Just for fun - based on how often you sang along the lyrics.", "வேடிக்கைக்காக மட்டும் - வரிகளுடன் எவ்வளவு பாடினீர்கள் என்பதன் அடிப்படையில்.")) },
            confirmButton = { TextButton(onClick = { dialog = "" }) { Text(T("OK", "சரி")) } },
        )
    }
    if (dialog == "edit") {
        var t by remember { mutableStateOf(title) }
        var body by remember { mutableStateOf(text) }
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text(T("Lyrics", "பாடல் வரிகள்")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(t, { t = it }, label = { Text(T("Song title", "பாடல் தலைப்பு")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(body, { body = it }, label = { Text(T("Paste lyrics (plain or .lrc). Use A: / B: for duets.", "வரிகளை ஒட்டவும் (சாதாரண அல்லது .lrc). டூயட்டுக்கு A: / B:")) },
                        minLines = 8, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (t.isNotBlank()) { LyricsStore.save(ctx, t.trim(), body); pinned = if (t.trim() != playerTitle) t.trim() else null; text = body; dialog = "" }
                }) { Text(T("Save", "சேமி")) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { if (title.isNotBlank()) { LyricsStore.delete(ctx, title); text = "" }; dialog = "" }) { Text(T("Delete", "நீக்கு")) }
                    TextButton(onClick = { dialog = "" }) { Text(T("Cancel", "ரத்து")) }
                }
            },
        )
    }
    if (dialog == "sync") {
        val raw = lines.filter { it.t < 0 }
        val stamps = remember { mutableStateListOf<Long>() }
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("⏱ " + T("Tap to sync", "நேரத்தை அமை")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(T("Play the song. Tap the big button exactly when each line starts.", "பாடலை இயக்கவும். ஒவ்வொரு வரியும் தொடங்கும் நேரத்தில் பெரிய பொத்தானைத் தொடவும்."), style = MaterialTheme.typography.bodySmall)
                    Text(raw.getOrNull(stamps.size)?.text ?: "✔", fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Button(modifier = Modifier.fillMaxWidth().height(80.dp), onClick = {
                        val p = PlayerBridge.info(ctx)?.posMs ?: 0L
                        stamps.add(p)
                        if (stamps.size == raw.size) {
                            val synced2 = raw.mapIndexed { i, l -> LrcLine(stamps[i], l.text) }
                            val out = Lrc.toLrc(title, synced2)
                            LyricsStore.save(ctx, title, out); text = out; dialog = ""
                        }
                    }) { Text("TAP  (${stamps.size}/${raw.size})", fontSize = 22.sp) }
                }
            },
            confirmButton = { TextButton(onClick = { if (stamps.isNotEmpty()) stamps.removeAt(stamps.size - 1) }) { Text(T("Undo", "செயல்தவிர்")) } },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text(T("Cancel", "ரத்து")) } },
        )
    }

    wordCard?.let { WordCardDialog(it, Script.lineLang(it, cfg.srcLang)) { wordCard = null } }
    if (fullLyrics) FullLyricsDialog(shown, idx) { fullLyrics = false }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ---- player ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (title.isBlank()) T("No song playing", "பாடல் எதுவும் இயங்கவில்லை") else title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                info?.artist?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (pinned != null) TextButton(onClick = { pinned = null }) { Text("↩ " + T("Follow the player again", "பிளேயரைப் பின்தொடர்")) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { PlayerBridge.prev(ctx) }) { Text("⏮") }
                    Button(onClick = { PlayerBridge.toggle(ctx) }) { Text(if (info?.playing == true) "⏸" else "▶") }
                    OutlinedButton(onClick = { PlayerBridge.next(ctx) }) { Text("⏭") }
                    OutlinedButton(onClick = { PlayerBridge.launchAimp(ctx) }) { Text("AIMP") }
                }
                Text(T("Follow this player:", "இந்த பிளேயரைப் பின்தொடர்:"), style = MaterialTheme.typography.bodySmall)
                val opts = listOf("" to T("Auto", "தானாக")) + players +
                    (if (cfg.playerPkg.isNotEmpty() && players.none { it.first == cfg.playerPkg }) listOf(cfg.playerPkg to cfg.playerPkg) else emptyList())
                Choice(cfg.playerPkg, opts) { p -> ConfigRepo.update { it.copy(playerPkg = p) } }
                if (!listenerOk) {
                    Text(T("Allow notification access so lyrics can follow the song.", "பாடலுடன் வரிகள் நகர அறிவிப்பு அணுகலை அனுமதிக்கவும்."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text(T("Allow", "அனுமதி")) }
                }
            }
        }

        // ---- lyrics ----
        val ls = rememberLazyListState()
        LaunchedEffect(idx) { if (idx >= 0) ls.animateScrollToItem(idx, -(ls.layoutInfo.viewportSize.height / 3)) }
        Box(Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (lines.isEmpty()) {
                Text(if (fetching) T("Searching for lyrics...", "வரிகளைத் தேடுகிறது...") else T("No lyrics yet. Paste, import, or fetch them below.", "இன்னும் வரிகள் இல்லை. கீழே ஒட்டவும், இறக்குமதி செய்யவும் அல்லது பெறவும்."),
                    Modifier.align(Alignment.Center).padding(16.dp), textAlign = TextAlign.Center)
            } else {
                LazyColumn(state = ls, contentPadding = PaddingValues(16.dp)) {
                    itemsIndexed(shown) { i, l ->
                        Column(Modifier.fillMaxWidth().clickable { wordCard = lines.getOrNull(i)?.text }) {
                            LyricLine(l, i == idx, cfg.fontSp)
                            if (cfg.lyricView == 3) {
                                meanings.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { m ->
                                    Text(m, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = (cfg.fontSp - 6).coerceAtLeast(12).sp,
                                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
            }
            val left = (lines.firstOrNull()?.t ?: -1L) - pos
            if (synced && info?.playing == true && left in 1..3500) {
                Text(((left + 999) / 1000).toString(), Modifier.align(Alignment.Center), fontSize = 96.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { ConfigRepo.update { it.copy(fontSp = (it.fontSp - 2).coerceAtLeast(14)) } }) { Text("A−") }
            OutlinedButton(onClick = { ConfigRepo.update { it.copy(fontSp = (it.fontSp + 2).coerceAtMost(48)) } }) { Text("A+") }
            OutlinedButton(onClick = { ConfigRepo.update { it.copy(lyricOffsetMs = it.lyricOffsetMs - 250) } }) { Text("⏪ 0.25s") }
            OutlinedButton(onClick = { ConfigRepo.update { it.copy(lyricOffsetMs = it.lyricOffsetMs + 250) } }) { Text("0.25s ⏩") }
            if (cfg.lyricOffsetMs != 0) OutlinedButton(onClick = { ConfigRepo.update { it.copy(lyricOffsetMs = 0) } }) { Text("${cfg.lyricOffsetMs / 1000f}s ✕") }
            OutlinedButton(onClick = { fullLyrics = true }) { Text("⛶ " + T("Full screen", "முழுத்திரை")) }
            OutlinedButton(onClick = { dialog = "edit" }) { Text("✎ " + T("Paste/Edit", "ஒட்டு/திருத்து")) }
            OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("📂 " + T("Import", "இறக்குமதி")) }
            OutlinedButton(enabled = title.isNotBlank(), onClick = {
                toast(ctx, tr("Searching online...", "இணையத்தில் தேடுகிறது..."))
                val a = info?.artist.orEmpty()
                scope.launch {
                    val r = withContext(Dispatchers.IO) { LyricsFinder.find(title, a, info?.durMs ?: 0L) }
                    if (r != null) { LyricsStore.save(ctx, title, r); text = r } else toast(ctx, tr("Not found (needs internet)", "கிடைக்கவில்லை (இணையம் தேவை)"))
                }
            }) { Text("🌐 " + T("Fetch online", "இணையத்தில் பெறு")) }
            OutlinedButton(enabled = lines.isNotEmpty() && !synced && title.isNotBlank(), onClick = { dialog = "sync" }) { Text("⏱ " + T("Tap-sync", "நேரம் அமை")) }
            OutlinedButton(enabled = title.isNotBlank(), onClick = {
                ConfigRepo.update { c -> c.copy(favs = if (title in c.favs) c.favs - title else c.favs + title) }
            }) { Text(if (title in cfg.favs) "★" else "☆") }
        }
        Text(T("Show lyrics as (tap any line for its meaning)", "வரிகளைக் காட்டு (பொருளுக்கு எந்த வரியையும் தொடவும்)"), style = MaterialTheme.typography.bodySmall)
        Choice(cfg.lyricView, listOf(0 to T("Original", "மூலம்"), 1 to T("Tamil letters", "தமிழ் எழுத்தில்"), 2 to T("Tamil meaning", "தமிழ் பொருள்"), 3 to T("Both", "இரண்டும்"))) { v -> ConfigRepo.update { it.copy(lyricView = v) } }
        if (cfg.lyricView >= 2 && lines.isNotEmpty() && title.isNotBlank()) {
            Button(enabled = !translating, onClick = { startTranslate() }) { Text(if (translating) T("Translating...", "மொழிபெயர்க்கிறது...") + " ${meanings.size}/${lines.size}" else "🌐 " + T("Translate lyrics to Tamil", "வரிகளை தமிழுக்கு மொழிபெயர்")) }
        }
        Text(T("Language of the English-letter lines (Indian scripts are detected by themselves)", "ஆங்கில எழுத்து வரிகளின் மொழி (இந்திய எழுத்துகள் தானாக அறியப்படும்)"), style = MaterialTheme.typography.bodySmall)
        Choice(cfg.srcLang, listOf("auto" to T("Auto", "தானாக")) + Script.speakable) { v -> ConfigRepo.update { it.copy(srcLang = v) } }
        if (!synced && lines.isNotEmpty()) {
            Text(T("These lyrics have no timing. Each time the next line starts in the song, tap 'Next line starts now' (3 or 4 taps are enough). Then save.",
                "இந்த வரிகளுக்கு நேரம் இல்லை. பாடலில் அடுத்த வரி தொடங்கும்போது 'அடுத்த வரி இப்போது' தொடவும் (3 அல்லது 4 முறை போதும்). பிறகு சேமிக்கவும்."), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { anchors.add(LyricSync.Anchor((idx + 1).coerceAtMost(lines.size - 1), pos)) }) { Text("⏭ " + T("Next line starts now", "அடுத்த வரி இப்போது")) }
                OutlinedButton(onClick = { anchors.add(LyricSync.Anchor((idx - 1).coerceAtLeast(0), pos)) }) { Text("⏮ " + T("Back one line", "ஒரு வரி பின்னே")) }
                OutlinedButton(onClick = { anchors.clear() }) { Text(T("Reset", "மீட்டமை")) }
                OutlinedButton(enabled = anchors.size >= 2 && title.isNotBlank(), onClick = {
                    val times = LyricSync.times(lines.size, info?.durMs ?: 0L, anchors.toList(), cfg.secPerLine)
                    val out = Lrc.toLrc(title, lines.mapIndexed { i, l -> LrcLine(times[i], l.text) })
                    LyricsStore.save(ctx, title, out); text = out; anchors.clear()
                    toast(ctx, tr("Saved. These lyrics are now synced.", "சேமிக்கப்பட்டது. இந்த வரிகள் இப்போது ஒத்திசைந்தவை."))
                }) { Text("💾 " + T("Save as synced", "ஒத்திசைவாகச் சேமி")) }
            }
        }

        // ---- mic ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TalkButton(Trigger.TOGGLE, live, 130)
                LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().height(8.dp))
                if (live) Text("🎙 " + T("Mic is on", "மைக் இயங்குகிறது") + if (micSrc.isNotBlank()) " ($micSrc)" else "", style = MaterialTheme.typography.bodySmall)
                msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text(T("Lag? A wired connection or the phone speaker has the least delay; Bluetooth adds 150-300 ms (see Self-test below).", "தாமதமா? வயர் இணைப்பு அல்லது போன் ஸ்பீக்கரில் தாமதம் குறைவு; புளூடூத் 150-300 ms சேர்க்கும் (கீழே சுய-சோதனையைப் பார்க்கவும்)."), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { MicState.recording.value = !rec },
                        colors = if (rec) ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)) else ButtonDefaults.buttonColors(),
                    ) { Text(if (rec) "⏹ " + T("Stop recording", "பதிவை நிறுத்து") else "⏺ " + T("Record voice", "குரலைப் பதிவு செய்")) }
                }
                if (rec && !live) Text(T("Recording starts when the mic is on.", "மைக் இயங்கும்போது பதிவு தொடங்கும்."), style = MaterialTheme.typography.bodySmall)
                Choice(cfg.fx, listOf(
                    Fx.NONE to T("Normal", "சாதாரண"), Fx.ECHO to T("Echo", "எதிரொலி"), Fx.ROBOT to T("Robot", "ரோபோ"),
                    Fx.CHILD to T("Child", "குழந்தை குரல்"), Fx.LOW to T("Deep", "ஆழ்ந்த குரல்"), Fx.HARMONY to T("Harmony", "இசைவு குரல்"),
                )) { f -> ConfigRepo.update { it.copy(fx = f) } }
                Text(T("Voice loudness", "குரல் ஒலி அளவு"))
                Choice(cfg.loudness, listOf(0 to T("Off", "இல்லை"), 1 to T("Medium", "நடுத்தரம்"), 2 to T("High", "அதிகம்"), 3 to T("Max", "மிக அதிகம்"))) { v -> ConfigRepo.update { it.copy(loudness = v) } }
                SliderRow(T("Mic volume", "மைக் ஒலியளவு"), cfg.micGainPct, 20..1000, "%") { v -> ConfigRepo.update { it.copy(micGainPct = v) } }
                SliderRow(T("Reverb", "எதிரொலி விளைவு"), cfg.reverbPct, 0..100, "%") { v -> ConfigRepo.update { it.copy(reverbPct = v) } }
            }
        }

        // ---- built-in player and word helper ----
        BuiltInPlayerCard()
        WordHelperCard { wordCard = it }

        // ---- singer queue ----
        Expander("🎤 " + T("Who sings next", "அடுத்து யார் பாடுவது")) {
            var singer by remember { mutableStateOf("") }
            var song by remember { mutableStateOf("") }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(singer, { singer = it }, label = { Text(T("Singer", "பாடகர்")) }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(song, { song = it }, label = { Text(T("Song", "பாடல்")) }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Button(enabled = singer.isNotBlank(), onClick = { SingerQueue.items.add(SingerQueue.Entry(singer.trim(), song.trim())); singer = ""; song = "" }) { Text("＋ " + T("Add to queue", "வரிசையில் சேர்")) }
            SingerQueue.items.forEachIndexed { i, e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}. ${e.singer}" + if (e.song.isNotBlank()) " - ${e.song}" else "", Modifier.weight(1f))
                    TextButton(onClick = { SingerQueue.items.removeAt(i) }) { Text("✕") }
                }
            }
            Button(enabled = SingerQueue.items.isNotEmpty(), onClick = {
                val e = SingerQueue.items.removeAt(0)
                val s = if (e.song.isBlank()) "" else tr(". Song: ${e.song}", ". பாடல்: ${e.song}")
                MicService.send(ctx, MicService.ACTION_SPEAK, text = tr("Next singer: ${e.singer}", "அடுத்த பாடகர்: ${e.singer}") + s, repeat = 1)
                if (GroupHost.running.value && GroupHost.stage) GroupHost.soloByName(e.singer)
            }) { Text("▶ " + T("Call next singer", "அடுத்த பாடகரை அழை")) }
        }

        // ---- songs ----
        Expander("⭐ " + T("Songs and lyrics library", "பாடல்கள் மற்றும் வரிகள் நூலகம்")) {
            var q by remember { mutableStateOf("") }
            OutlinedTextField(q, { q = it }, label = { Text(T("Search title or lyrics", "தலைப்பு அல்லது வரிகளைத் தேடு")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val saved = remember(q, text) { LyricsStore.all(ctx).filter { q.isBlank() || it.first.contains(q, true) || it.second.contains(q, true) } }
            if (q.isBlank()) {
                if (cfg.favs.isNotEmpty()) Text("★ " + T("Favourites", "பிடித்தவை"), fontWeight = FontWeight.Bold)
                cfg.favs.forEach { f -> TextButton(onClick = { pinned = f }) { Text("★ $f") } }
                if (cfg.recents.isNotEmpty()) Text(T("Recent", "சமீபத்தியவை"), fontWeight = FontWeight.Bold)
                cfg.recents.take(10).forEach { r -> TextButton(onClick = { pinned = r }) { Text(r) } }
            }
            Text(T("Saved lyrics", "சேமித்த வரிகள்") + " (${saved.size})", fontWeight = FontWeight.Bold)
            saved.forEach { (tt, _) -> TextButton(onClick = { pinned = tt }) { Text("📄 $tt") } }
        }

        // ---- recordings ----
        DiagCard()

        Expander("🎧 " + T("My recordings", "என் பதிவுகள்")) {
            var bump by remember { mutableIntStateOf(0) }
            val files = remember(recTick, bump) { recordingsDir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList() }
            val player = remember { arrayOfNulls<MediaPlayer>(1) }
            DisposableEffect(Unit) { onDispose { player[0]?.release() } }
            if (files.isEmpty()) Text(T("No recordings yet.", "இன்னும் பதிவுகள் இல்லை."))
            files.forEach { f ->
                Column {
                    Text(f.name, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            player[0]?.release()
                            player[0] = runCatching { MediaPlayer().apply { setDataSource(f.path); prepare(); start() } }.getOrNull()
                        }) { Text("▶") }
                        TextButton(onClick = {
                            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            val i = Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            ctx.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text(T("Share", "பகிர்")) }
                        TextButton(onClick = { f.delete(); bump++ }) { Text(T("Delete", "நீக்கு")) }
                    }
                }
            }
        }
    }
}
