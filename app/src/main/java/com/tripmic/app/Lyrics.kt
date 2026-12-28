package com.tripmic.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** t = start time in ms, or -1 when the lyrics are plain text without timing. */
data class LrcLine(val t: Long, val text: String)

object Lrc {
    private val stamp = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val offsetTag = Regex("^\\[offset:\\s*([+-]?\\d+)]", RegexOption.IGNORE_CASE)
    private val metaTag = Regex("^\\[[a-zA-Z]+:.*]$")

    fun parse(src: String): List<LrcLine> {
        var offset = 0L
        val out = ArrayList<LrcLine>()
        for (raw in src.lines()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue
            val om = offsetTag.find(line)
            if (om != null) { offset = om.groupValues[1].toLong(); continue }
            val ms = stamp.findAll(line).toList()
            if (ms.isEmpty()) {
                if (!metaTag.matches(line)) out.add(LrcLine(-1, line))
                continue
            }
            val text = line.substring(ms.last().range.last + 1).trim()
            for (m in ms) {
                val mm = m.groupValues[1].toLong(); val ss = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val f = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').take(3).toLong()
                out.add(LrcLine((mm * 60000 + ss * 1000 + f - offset).coerceAtLeast(0), text))
            }
        }
        return if (out.any { it.t >= 0 }) out.filter { it.t >= 0 }.sortedBy { it.t } else out
    }

    fun toLrc(title: String, lines: List<LrcLine>): String =
        "[ti:$title]\n" + lines.joinToString("\n") { "[%02d:%02d.%02d]%s".format(it.t / 60000, it.t / 1000 % 60, it.t % 1000 / 10, it.text) }
}

object LyricsStore {
    private val titleTag = Regex("\\[ti:(.*)]")

    private fun dir(ctx: Context) = File(ctx.filesDir, "lyrics").apply { mkdirs() }
    private fun key(title: String) = title.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "untitled" }

    fun load(ctx: Context, title: String): String? =
        File(dir(ctx), key(title) + ".lrc").takeIf { it.exists() }?.readText()

    fun save(ctx: Context, title: String, text: String) {
        val body = if (titleTag.containsMatchIn(text)) text else "[ti:$title]\n$text"
        File(dir(ctx), key(title) + ".lrc").writeText(body)
    }

    fun delete(ctx: Context, title: String) { File(dir(ctx), key(title) + ".lrc").delete() }

    /** (title, full text) of every saved lyric file. */
    fun all(ctx: Context): List<Pair<String, String>> =
        (dir(ctx).listFiles() ?: emptyArray()).map { f ->
            val t = f.readText()
            val title = titleTag.find(t)?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: f.nameWithoutExtension
            title to t
        }.sortedBy { it.first.lowercase() }

    private fun str(j: JSONObject, k: String) = if (j.isNull(k)) "" else j.optString(k, "")

    /** Needs internet. Returns synced lyrics if available, else plain lyrics, else null. */
    fun fetch(title: String, artist: String): String? = try {
        val u = URL("https://lrclib.net/api/get?track_name=${URLEncoder.encode(title, "UTF-8")}&artist_name=${URLEncoder.encode(artist, "UTF-8")}")
        val c = u.openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "TripMic/1.0")
        if (c.responseCode != 200) null else {
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            str(j, "syncedLyrics").ifBlank { str(j, "plainLyrics") }.ifBlank { null }
        }
    } catch (e: Exception) { null }
}

/** Turns YouTube-style titles ("Song (Official Video) | Movie") into searchable ones. */
object TitleClean {
    private val brackets = Regex("[(\\[{\u3010\u300C\u300E].*?[)\\]}\u3011\u300D\u300F]")
    private val junk = Regex("(?i)\\b(official|lyrical|lyrics|lyric|video song|video|audio|full song|full|hd|4k|1080p|hq|music video|mv)\\b")
    private val spaces = Regex("\\s+")
    private val topic = Regex("(?i)\\s*-\\s*topic$")
    private val vevo = Regex("(?i)vevo$")

    fun tidy(s: String): String =
        spaces.replace(junk.replace(brackets.replace(s, " "), " "), " ").trim(' ', '-', '|', ':', '.', ',')

    /** (title, artist) guesses, best first. */
    fun candidates(rawTitle: String, rawArtist: String): List<Pair<String, String>> {
        val artist = tidy(vevo.replace(topic.replace(rawArtist, ""), ""))
        val t = tidy(rawTitle.substringBefore("|"))
        val out = LinkedHashSet<Pair<String, String>>()
        if (" - " in t) {
            val p = t.split(" - ", limit = 2).map { it.trim() }
            out.add(p[1] to p[0]); out.add(p[0] to p[1]); out.add(p[1] to artist); out.add(p[0] to artist)
        }
        out.add(t to artist)
        return out.filter { it.first.isNotBlank() }
    }
}

/** Online lyric lookup (needs internet): exact match first, then a looser search. */
object LyricsFinder {
    private fun s(j: JSONObject, k: String) = if (j.isNull(k)) "" else j.optString(k, "")

    private fun http(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "TripMic/1.0")
        if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null
    } catch (e: Exception) { null }

    /** Picks the best result: synced first, and among synced the one whose length is closest to the playing song. */
    fun pick(body: String, durSec: Double): String? = try {
        val a = JSONArray(body)
        var bestSynced: String? = null; var bestDiff = Double.MAX_VALUE
        var plain: String? = null
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val sy = s(o, "syncedLyrics")
            if (sy.isNotBlank()) {
                val d = if (durSec > 0 && o.has("duration")) Math.abs(o.optDouble("duration", 0.0) - durSec) else 0.0
                if (d < bestDiff) { bestDiff = d; bestSynced = sy }
            } else if (plain == null) { val p = s(o, "plainLyrics"); if (p.isNotBlank()) plain = p }
        }
        bestSynced ?: plain
    } catch (e: Exception) { null }

    private fun search(q: String, durSec: Double): String? {
        val body = http("https://lrclib.net/api/search?q=" + URLEncoder.encode(q, "UTF-8")) ?: return null
        return pick(body, durSec)
    }

    fun find(title: String, artist: String, durMs: Long = 0L): String? {
        val dur = durMs / 1000.0
        val c = TitleClean.candidates(title, artist)
        var plain: String? = null
        for ((t, a) in c) if (a.isNotBlank()) {
            val r = LyricsStore.fetch(t, a)
            if (r != null) { if (r.contains(Regex("\\[\\d{1,3}:\\d{2}"))) return r else if (plain == null) plain = r }
        }
        for ((t, a) in c) {
            val r = search("$t $a".trim(), dur)
            if (r != null) { if (r.contains(Regex("\\[\\d{1,3}:\\d{2}"))) return r else if (plain == null) plain = r }
        }
        return plain
    }
}
