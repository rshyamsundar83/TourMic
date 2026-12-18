package com.tripmic.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.pow

/** Built-in karaoke player: key change, tempo, A-B loop and a song list. Plays the phone's own song files. */
object LocalPlayer {
    data class Song(val uri: Uri, val title: String)

    val songs = MutableStateFlow<List<Song>>(emptyList())
    val index = MutableStateFlow(-1)
    val playing = MutableStateFlow(false)
    val key = MutableStateFlow(0)          // semitones, -6..+6
    val tempo = MutableStateFlow(100)      // percent
    val loopA = MutableStateFlow(-1L)
    val loopB = MutableStateFlow(-1L)
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    private val loopTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val a = loopA.value; val b = loopB.value
            if (a >= 0 && b > a && p.currentPosition >= b) p.seekTo(a)
            handler.postDelayed(this, 100)
        }
    }

    private fun ensure(ctx: Context): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(ctx.applicationContext).build()
        // let Android lower or pause the song for announcements, like any other music app
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(m: MediaItem?, reason: Int) { index.value = p.currentMediaItemIndex; loopA.value = -1; loopB.value = -1 }
            override fun onIsPlayingChanged(b: Boolean) { playing.value = b }
        })
        p.prepare()
        player = p
        handler.post(loopTick)
        return p
    }

    private fun nameOf(ctx: Context, u: Uri): String = try {
        ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
        } ?: u.lastPathSegment ?: "Song"
    } catch (e: Exception) { u.lastPathSegment ?: "Song" }

    fun add(ctx: Context, uris: List<Uri>) {
        val p = ensure(ctx)
        val added = ArrayList<Song>()
        for (u in uris) {
            try { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
            val title = nameOf(ctx, u)
            p.addMediaItem(MediaItem.Builder().setUri(u).setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build())
            added.add(Song(u, title))
        }
        songs.value = songs.value + added
        if (index.value < 0) index.value = 0
    }

    fun hasSongs() = songs.value.isNotEmpty()
    fun isPlaying() = playing.value

    fun toggle(ctx: Context) { val p = ensure(ctx); if (p.isPlaying) p.pause() else p.play() }
    fun pause() { player?.pause() }
    fun next(ctx: Context) { ensure(ctx).seekToNextMediaItem() }
    fun prev(ctx: Context) { ensure(ctx).seekToPreviousMediaItem() }
    fun playIndex(ctx: Context, i: Int) { val p = ensure(ctx); p.seekTo(i, 0L); p.play() }
    fun seekBy(ms: Long) { player?.let { it.seekTo((it.currentPosition + ms).coerceAtLeast(0L)) } }

    private fun applyParams() {
        val pitch = 2.0.pow(key.value / 12.0).toFloat()
        player?.playbackParameters = PlaybackParameters(tempo.value / 100f, pitch)
    }
    fun setKey(semi: Int) { key.value = semi.coerceIn(-6, 6); applyParams() }
    fun setTempo(pct: Int) { tempo.value = pct.coerceIn(60, 140); applyParams() }

    fun markA() { loopA.value = player?.currentPosition ?: -1L }
    fun markB() { loopB.value = player?.currentPosition ?: -1L }
    fun clearLoop() { loopA.value = -1L; loopB.value = -1L }

    fun setOutput(ctx: Context, key: String) { player?.setPreferredAudioDevice(AudioRoute.find(ctx, key)) }

    fun info(): PlayerBridge.Info? {
        val p = player ?: return null
        val s = songs.value.getOrNull(p.currentMediaItemIndex) ?: return null
        return PlayerBridge.Info("local", s.title, "", p.isPlaying, p.currentPosition.coerceAtLeast(0L), p.duration.coerceAtLeast(0L))
    }
}
