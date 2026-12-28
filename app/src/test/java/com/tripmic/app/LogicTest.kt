package com.tripmic.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Pure-logic tests (no phone needed): lyrics timing, parsing, languages, translation checks, audio packing. */
class LogicTest {
    @Test fun lrcParsesTimestampsOffsetAndDuet() {
        val l = Lrc.parse("[ti:x]\n[offset:500]\n[00:01.50]A: Hello\n[00:05.00][00:35.00]B: World")
        assertEquals(listOf(1000L, 4500L, 34500L), l.map { it.t })
        assertEquals("A: Hello", l[0].text)
    }

    @Test fun lrcPlainTextHasNoTiming() {
        val l = Lrc.parse("one\ntwo\n\nthree")
        assertEquals(3, l.size)
        assertTrue(l.all { it.t < 0 })
    }

    @Test fun lyricSyncGetsBetterWithTaps() {
        val lines = 40; val dur = 300_000L
        fun start(i: Int) = 20_000L + i * 6_500L
        fun truth(t: Long): Int { var k = -1; for (i in 0 until lines) if (start(i) <= t) k = i; return k }
        fun score(an: List<LyricSync.Anchor>): Double {
            var ok = 0; var n = 0; var t = 20_000L
            while (t < start(lines - 1)) { if (abs(LyricSync.index(t, lines, dur, an, 4) - truth(t)) <= 1) ok++; n++; t += 500 }
            return 100.0 * ok / n
        }
        val taps = listOf(LyricSync.Anchor(1, start(1)), LyricSync.Anchor(12, start(12)), LyricSync.Anchor(25, start(25)))
        assertTrue(score(taps) > 85.0)
        assertTrue(score(taps) > score(emptyList()))
    }

    @Test fun lyricSyncTimesAreIncreasing() {
        val t = LyricSync.times(30, 240_000L, listOf(LyricSync.Anchor(2, 30_000L), LyricSync.Anchor(20, 150_000L)), 4)
        assertEquals(30, t.size)
        assertTrue(t.zipWithNext().all { it.second >= it.first })
    }

    @Test fun scriptDetectionAndSplit() {
        assertEquals("ta", Script.detect("வணக்கம்"))
        assertEquals("hi", Script.detect("नमस्ते"))
        assertEquals("te", Script.detect("తెలుగు"))
        assertEquals("ml", Script.detect("മലയാളം"))
        assertEquals("en", Script.detect("hello"))
        assertEquals(listOf("en", "ta", "hi"), Script.split("Hello வணக்கம் नमस्ते").map { it.second })
        assertEquals("hi", Script.lineLang("मेरा सनम", "ta"))      // Indian script wins over the chosen language
        assertEquals("hi", Script.lineLang("mera sanam", "hi"))   // chosen language applies to English letters
    }

    @Test fun titleCleaning() {
        val c = TitleClean.candidates("Kadhal Rojave (Official Video) | Roja | A.R. Rahman", "SonyMusicSouthVEVO")
        assertEquals("Kadhal Rojave", c.first().first)
    }

    @Test fun ulawRoundTrip() {
        for (v in -30000..30000 step 123) {
            val d = Ulaw.dec(Ulaw.enc(v))
            assertTrue("v=$v d=$d", abs(d - v) <= 0.04 * abs(v) + 100)
        }
    }

    @Test fun translationAnswerChecks() {
        assertFalse(Translate.looksTranslated("करम रे", "करम रे", "hi", "ta"))
        assertFalse(Translate.looksTranslated("मेरा सनम", "मेरा सनम हुआ", "hi", "ta"))
        assertTrue(Translate.looksTranslated("मेरा सनम", "என் காதலி", "hi", "ta"))
        assertEquals("உணவு", Translate.parseMyMemory("""{"responseData":{"translatedText":"உணவு"},"responseStatus":200}"""))
        assertNull(Translate.parseMyMemory("""{"responseData":{"translatedText":"MYMEMORY WARNING: x"},"responseStatus":429}"""))
        assertEquals("என் காதலி", Translate.parseGtx("""[[["என் காதலி","मेरा सनम",null,null,10]],null,"hi"]"""))
    }

    @Test fun lyricMatchPrefersSyncedAndRightLength() {
        val body = """[{"duration":240,"syncedLyrics":"[00:01.00]a","plainLyrics":"a"},{"duration":331,"syncedLyrics":"[00:02.00]b","plainLyrics":"b"}]"""
        assertEquals("[00:02.00]b", LyricsFinder.pick(body, 331.0))
        assertEquals("only plain", LyricsFinder.pick("""[{"duration":1,"syncedLyrics":null,"plainLyrics":"only plain"}]""", 1.0))
    }

    @Test fun englishWordsInTamilLetters() {
        val m = mapOf("food" to "பூட்", "love" to "லவ்")
        assertEquals("லவ் பூட்!", Translit.englishWith(m, "love food!"))
    }
}
