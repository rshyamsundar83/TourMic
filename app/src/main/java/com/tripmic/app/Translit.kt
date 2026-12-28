package com.tripmic.app

import android.content.Context
import android.icu.text.Transliterator
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume

/** Writes any language in Tamil letters, so Tamil readers can sing it. Works offline. */
object Translit {
    private var dict: HashMap<String, String>? = null
    private val icu = HashMap<String, Transliterator?>()

    @Synchronized
    private fun words(ctx: Context): HashMap<String, String> {
        dict?.let { return it }
        val m = HashMap<String, String>(140_000)
        try {
            ctx.assets.open("eng_ta.txt").bufferedReader(Charsets.UTF_8).useLines { seq ->
                for (l in seq) { val i = l.indexOf('\t'); if (i > 0) m[l.substring(0, i)] = l.substring(i + 1) }
            }
        } catch (e: Exception) { }
        dict = m
        return m
    }

    fun preload(ctx: Context) { Thread { words(ctx) }.start() }

    private val fallback = mapOf(
        'a' to "அ", 'e' to "எ", 'i' to "இ", 'o' to "ஒ", 'u' to "உ", 'b' to "ப்", 'c' to "க்", 'd' to "ட்", 'f' to "ப்", 'g' to "க்",
        'h' to "ஹ்", 'j' to "ஜ்", 'k' to "க்", 'l' to "ல்", 'm' to "ம்", 'n' to "ன்", 'p' to "ப்", 'q' to "க்", 'r' to "ர்", 's' to "ஸ்",
        't' to "ட்", 'v' to "வ்", 'w' to "வ்", 'x' to "க்ஸ்", 'y' to "ய்", 'z' to "ஸ்",
    )

    fun englishWith(map: Map<String, String>, text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isLetter() && c.code < 128 || c == '\'' && i + 1 < text.length && text[i + 1].isLetter() && text[i + 1].code < 128) {
                var j = i
                while (j < text.length && (text[j].code < 128 && (text[j].isLetter() || text[j] == '\''))) j++
                val w = text.substring(i, j).lowercase()
                sb.append(map[w] ?: map[w.trim('\'')] ?: w.map { fallback[it] ?: "" }.joinToString(""))
                i = j
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    fun english(ctx: Context, text: String) = englishWith(words(ctx), text)

    private fun indic(text: String, lang: String): String {
        val id = when (lang) { "hi" -> "Devanagari-Tamil"; "te" -> "Telugu-Tamil"; "kn" -> "Kannada-Tamil"; "ml" -> "Malayalam-Tamil"; else -> return text }
        val t = icu.getOrPut(id) { try { Transliterator.getInstance(id) } catch (e: Exception) { null } }
        return try { t?.transliterate(text) ?: text } catch (e: Exception) { text }
    }

    /** lang: "ta", "en", "hi", "te", "kn", "ml". */
    fun toTamil(ctx: Context, text: String, lang: String): String = when (lang) {
        "ta" -> text
        "en" -> english(ctx, text)
        else -> indic(text, lang)
    }
}

/**
 * Meaning in Tamil (or any language). Fast path: web translation, several lines at the same time.
 * Backups: a second free web service, then offline translation (after a one-time pack download).
 */
object Translate {
    private val offline = setOf("en", "ta", "hi", "te", "kn")
    private val clients = HashMap<String, Translator>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val pool: ExecutorService = Executors.newFixedThreadPool(6)
    private val cache = ConcurrentHashMap<String, String>()
    @Volatile private var appCtx: Context? = null
    @Volatile var lastEngine = ""
    @Volatile var lastError = ""

    fun init(ctx: Context) { appCtx = ctx.applicationContext }
    fun offlineSupported(from: String, to: String) = from in offline && to in offline

    private fun hasNetwork(): Boolean = try {
        appCtx?.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
    } catch (e: Exception) { true }

    @Synchronized
    private fun client(from: String, to: String): Translator = clients.getOrPut("$from>$to") {
        Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
    }

    private fun mlKit(text: String, from: String, to: String, cb: (String?) -> Unit) {
        try {
            val t = client(from, to)
            t.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { t.translate(text).addOnSuccessListener { r -> cb(r) }.addOnFailureListener { cb(null) } }
                .addOnFailureListener { cb(null) }
        } catch (e: Exception) { cb(null) }
    }

    private fun offlineBlocking(text: String, from: String, to: String): String? {
        var res: String? = null
        val latch = CountDownLatch(1)
        mlKit(text, from, to) { r -> res = r; latch.countDown() }
        latch.await(25, TimeUnit.SECONDS)
        return res
    }

    private fun httpGet(url: String, ua: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3500; c.readTimeout = 5000
        c.setRequestProperty("User-Agent", ua)
        if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null
    } catch (e: Exception) { null }

    /** [[["translated","original",...],...],...] */
    fun parseGtx(body: String): String? = try {
        val segs = JSONArray(body).getJSONArray(0)
        val sb = StringBuilder()
        for (i in 0 until segs.length()) sb.append(segs.getJSONArray(i).optString(0, ""))
        sb.toString().trim().ifBlank { null }
    } catch (e: Exception) { null }

    /** {"responseData":{"translatedText":"..."},"responseStatus":200} */
    fun parseMyMemory(body: String): String? = try {
        val j = JSONObject(body)
        val t = j.getJSONObject("responseData").optString("translatedText", "")
        if (j.optInt("responseStatus", 200) != 200 || t.contains("MYMEMORY WARNING", true) || t.isBlank()) null else t
    } catch (e: Exception) { null }

    private fun gtx(text: String, from: String, to: String): String? =
        httpGet("https://translate.googleapis.com/translate_a/single?client=gtx&sl=$from&tl=$to&dt=t&q=" + URLEncoder.encode(text, "UTF-8"), "Mozilla/5.0")?.let { parseGtx(it) }

    private fun myMemory(text: String, from: String, to: String): String? =
        httpGet("https://api.mymemory.translated.net/get?q=" + URLEncoder.encode(text, "UTF-8") + "&langpair=$from|$to", "TripMic/1.0")?.let { parseMyMemory(it) }

    /** Rejects answers that are just the input again, or still mostly in the source script. */
    fun looksTranslated(src: String, out: String, from: String, to: String): Boolean {
        if (out.isBlank() || out.trim().equals(src.trim(), true)) return false
        if (from != "en") {
            val letters = out.count { it.isLetter() }
            if (letters > 0 && out.count { Script.langOf(it) == from } * 100 / letters > 60) return false
        }
        return true
    }

    /** Blocking: call from a background thread. */
    fun translateNow(text: String, from: String, to: String): String? {
        val t = text.trim()
        if (t.isEmpty() || from == to) return text
        val key = "$from>$to|$t"
        cache[key]?.let { return it }
        val offlineOnly = ConfigRepo.config.value.offlineOnly
        val engines = ArrayList<Pair<String, () -> String?>>()
        if (!offlineOnly && hasNetwork()) {
            engines.add("web" to { gtx(t, from, to) })
            engines.add("web2" to { myMemory(t, from, to) })
        }
        if (offlineSupported(from, to)) engines.add("offline" to { offlineBlocking(t, from, to) })
        if (engines.isEmpty()) { lastError = "no internet and no offline pack for $from"; return null }
        for ((name, run) in engines) {
            val r = try { run() } catch (e: Exception) { null }
            if (r != null && looksTranslated(t, r, from, to)) { cache[key] = r; lastEngine = name; lastError = ""; return r }
        }
        lastError = "all engines failed for $from>$to"
        return null
    }

    fun translate(text: String, from: String, to: String, cb: (String?) -> Unit) {
        pool.execute { val r = translateNow(text, from, to); main.post { cb(r) } }
    }

    /** Many lines at once (6 in parallel). [onLine] is called as soon as each line is done. */
    fun translateAll(lines: List<String>, from: (String) -> String, to: String, onLine: (Int, String) -> Unit, onDone: () -> Unit) {
        if (lines.isEmpty()) { main.post { onDone() }; return }
        val left = AtomicInteger(lines.size)
        for ((i, l) in lines.withIndex()) pool.execute {
            val r = if (l.isBlank()) "" else (translateNow(l, from(l), to) ?: "")
            main.post { onLine(i, r) }
            if (left.decrementAndGet() == 0) main.post { onDone() }
        }
    }

    suspend fun translateSuspend(text: String, from: String, to: String): String? =
        suspendCancellableCoroutine { cont -> translate(text, from, to) { r -> if (cont.isActive) cont.resume(r) } }

    /** Downloads the offline language packs (about 30 MB each) so translation works without internet later. */
    fun downloadPacks(langs: List<String>, onDone: (Int, Int) -> Unit) {
        var ok = 0; var left = langs.size
        if (left == 0) { onDone(0, 0); return }
        for (l in langs) {
            if (l == "en") { ok++; left--; if (left == 0) onDone(ok, langs.size); continue }
            try {
                client(l, "ta").downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener { ok++; left--; if (left == 0) onDone(ok, langs.size) }
                    .addOnFailureListener { left--; if (left == 0) onDone(ok, langs.size) }
            } catch (e: Exception) { left--; if (left == 0) onDone(ok, langs.size) }
        }
    }
}

/** Tamil meaning of lyric lines, saved so it opens offline next time. */
object MeaningStore {
    private fun dir(ctx: Context) = File(ctx.filesDir, "lyrics_ta2").apply { mkdirs() }
    private fun key(t: String) = t.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "untitled" }
    fun load(ctx: Context, title: String): List<String>? =
        File(dir(ctx), key(title) + ".txt").takeIf { it.exists() }?.readText()?.split("\n")
    fun save(ctx: Context, title: String, lines: List<String>) { File(dir(ctx), key(title) + ".txt").writeText(lines.joinToString("\n")) }

    private val prefix = Regex("^(AB|A|B):\\s*")
    fun clean(t: String) = prefix.replace(t, "")

    /** Translates every line in parallel. [src] = "auto" detects the language of each line separately. */
    suspend fun translateAll(ctx: Context, title: String, lines: List<String>, src: String, onLine: (Int, String) -> Unit): List<String> {
        val out = Array(lines.size) { "" }
        suspendCancellableCoroutine<Unit> { cont ->
            Translate.translateAll(lines.map { clean(it) }, { l -> Script.lineLang(l, src) }, "ta",
                { i, r -> out[i] = r; onLine(i, r) }) { if (cont.isActive) cont.resume(Unit) }
        }
        if (out.any { it.isNotBlank() }) save(ctx, title, out.toList())
        return out.toList()
    }
}
