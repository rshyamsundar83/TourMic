package com.tripmic.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/** Empty listener: enabling it lets the app read the now-playing session of AIMP / YouTube Music / VLC etc. */
class PlayerListener : NotificationListenerService()

object PlayerBridge {
    const val AIMP = "com.aimp.player"

    data class Info(
        val pkg: String, val title: String, val artist: String,
        val playing: Boolean, val posMs: Long, val durMs: Long,
    )

    fun enabled(ctx: Context) = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    private fun controllers(ctx: Context): List<MediaController> = try {
        ctx.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(ctx, PlayerListener::class.java)).filter { it.packageName != ctx.packageName }
    } catch (e: SecurityException) { emptyList() } catch (e: Exception) { emptyList() }

    private fun isPlaying(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING

    /** AIMP first (if playing), then anything playing, then AIMP, then any session. */
    private fun pick(ctx: Context): MediaController? {
        val l = controllers(ctx)
        val want = ConfigRepo.config.value.playerPkg
        if (want.isNotEmpty()) return l.firstOrNull { it.packageName == want }
        return l.firstOrNull { it.packageName == AIMP && isPlaying(it) }
            ?: l.firstOrNull { isPlaying(it) }
            ?: l.firstOrNull { it.packageName == AIMP }
            ?: l.firstOrNull()
    }

    private val names = mapOf(
        AIMP to "AIMP", "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.music" to "YouTube Music", "org.videolan.vlc" to "VLC",
    )

    /** Players that currently have a media session: (package, label). */
    fun activePlayers(ctx: Context): List<Pair<String, String>> = controllers(ctx).map { c ->
        c.packageName to (names[c.packageName] ?: runCatching {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(c.packageName, 0)).toString()
        }.getOrDefault(c.packageName))
    }.distinctBy { it.first }

    /** The built-in player is used when it is playing, or when no other player is open. */
    private fun useLocal(ctx: Context) = LocalPlayer.hasSongs() && (LocalPlayer.isPlaying() || pick(ctx) == null)

    fun info(ctx: Context): Info? {
        if (useLocal(ctx)) LocalPlayer.info()?.let { return it }
        val c = pick(ctx) ?: return null
        val md = c.metadata
        val ps = c.playbackState
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        var pos = ps?.position ?: 0L
        if (pos < 0) pos = 0
        val playing = ps?.state == PlaybackState.STATE_PLAYING
        if (playing && ps != null) pos += ((SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime) * ps.playbackSpeed).toLong()
        return Info(c.packageName, title, artist, playing, pos, md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
    }

    fun toggle(ctx: Context) {
        if (useLocal(ctx)) { LocalPlayer.toggle(ctx); return }
        val c = pick(ctx) ?: return
        if (isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
    }
    fun pause(ctx: Context) { LocalPlayer.pause(); pick(ctx)?.let { if (isPlaying(it)) it.transportControls.pause() } }
    fun next(ctx: Context) { if (useLocal(ctx)) LocalPlayer.next(ctx) else pick(ctx)?.transportControls?.skipToNext() }
    fun prev(ctx: Context) { if (useLocal(ctx)) LocalPlayer.prev(ctx) else pick(ctx)?.transportControls?.skipToPrevious() }

    fun launchAimp(ctx: Context) {
        val i = ctx.packageManager.getLaunchIntentForPackage(AIMP)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$AIMP"))
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
