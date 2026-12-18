package com.tripmic.app

import android.content.Context
import android.icu.text.Transliterator
import android.os.Handler
import android.os.Looper
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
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

/** Meaning in Tamil. Offline (after a one-time model download) for English, Hindi, Telugu, Kannada; others use the internet. */
object Translate {
    private val offline = setOf("en", "ta", "hi", "te", "kn")
    private val clients = HashMap<String, Translator>()
    private val main = Handler(Looper.getMainLooper())

    fun offlineSupported(from: String, to: String) = from in offline && to in offline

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

    /** Unofficial web fallback (needs internet): used for languages the offline translator does not have, such as Malayalam. */
    private fun web(text: String, from: String, to: String): String? = try {
        val u = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=$from&tl=$to&dt=t&q=" + URLEncoder.encode(text, "UTF-8"))
        val c = u.openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        if (c.responseCode != 200) null else {
            val segs = JSONArray(c.inputStream.bufferedReader().readText()).getJSONArray(0)
            val sb = StringBuilder()
            for (i in 0 until segs.length()) sb.append(segs.getJSONArray(i).optString(0))
            sb.toString().ifBlank { null }
        }
    } catch (e: Exception) { null }

    fun translate(text: String, from: String, to: String, cb: (String?) -> Unit) {
        if (text.isBlank() || from == to) { cb(text); return }
        val viaWeb = { Thread { val r = web(text, from, to); main.post { cb(r) } }.start() }
        if (offlineSupported(from, to)) mlKit(text, from, to) { r -> if (r != null) cb(r) else viaWeb() } else viaWeb()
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
    private fun dir(ctx: Context) = File(ctx.filesDir, "lyrics_ta").apply { mkdirs() }
    private fun key(t: String) = t.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "untitled" }
    fun load(ctx: Context, title: String): List<String>? =
        File(dir(ctx), key(title) + ".txt").takeIf { it.exists() }?.readText()?.split("\n")
    fun save(ctx: Context, title: String, lines: List<String>) { File(dir(ctx), key(title) + ".txt").writeText(lines.joinToString("\n")) }

    private val prefix = Regex("^(AB|A|B):\\s*")
    fun clean(t: String) = prefix.replace(t, "")

    /** Translates line by line. [onLine] is called as soon as each line is ready. */
    suspend fun translateAll(ctx: Context, title: String, lines: List<String>, src: String, onLine: (Int, String) -> Unit): List<String> {
        val out = ArrayList<String>()
        for ((i, l) in lines.withIndex()) {
            val r = if (l.isBlank()) "" else Translate.translateSuspend(clean(l), src, "ta") ?: ""
            out.add(r); onLine(i, r)
        }
        if (out.any { it.isNotBlank() }) save(ctx, title, out)
        return out
    }
}
