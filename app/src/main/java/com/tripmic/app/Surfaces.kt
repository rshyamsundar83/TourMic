package com.tripmic.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.os.Build
import android.widget.RemoteViews
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

class MicWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) mgr.updateAppWidget(id, views(ctx))
    }

    companion object {
        fun views(ctx: Context): RemoteViews {
            val live = MicState.running.value
            val rv = RemoteViews(ctx.packageName, R.layout.widget_mic)
            rv.setTextViewText(R.id.widget_label, if (live) tr("ON AIR", "ஒலிபரப்பு") else tr("Tap to talk", "தொட்டுப் பேசுங்கள்"))
            rv.setInt(R.id.widget_root, "setBackgroundResource", if (live) R.drawable.widget_bg_live else R.drawable.widget_bg_idle)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = if (hasMic(ctx))
                PendingIntent.getForegroundService(ctx, 1,
                    Intent(ctx, MicService::class.java).setAction(MicService.ACTION_TOGGLE).putExtra(MicService.EXTRA_AUTO, true), flags)
            else PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java), flags)
            rv.setOnClickPendingIntent(R.id.widget_root, pi)
            return rv
        }

        fun refresh(ctx: Context) {
            val m = AppWidgetManager.getInstance(ctx)
            val ids = m.getAppWidgetIds(ComponentName(ctx, MicWidget::class.java))
            if (ids.isNotEmpty()) m.updateAppWidget(ids, views(ctx))
        }
    }
}

class MicTileService : TileService() {
    override fun onStartListening() { update() }

    override fun onClick() {
        if (!hasMic(this)) {
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 3, i, PendingIntent.FLAG_IMMUTABLE))
            else startActivityAndCollapse(i)
            return
        }
        MicService.send(this, MicService.ACTION_TOGGLE, auto = true)
    }

    private fun update() {
        val t = qsTile ?: return
        t.state = if (MicState.running.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = tr("Mic", "மைக்")
        t.updateTile()
    }
}

/** Short generated sounds: announcement chime, applause. */
object Chime {
    private const val SR = 48000

    private fun playPcm(pcm: ShortArray) {
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        t.write(pcm, 0, pcm.size)
        t.play()
        Thread.sleep(pcm.size * 1000L / SR + 80)
        t.release()
    }

    private fun tone(f: Double, ms: Int): ShortArray {
        val n = SR * ms / 1000
        return ShortArray(n) {
            val t = it / SR.toDouble()
            val env = exp(-4.0 * t / (ms / 1000.0)) * min(1.0, t / 0.005)
            (sin(2 * PI * f * t) * env * 0.4 * 32767).toInt().toShort()
        }
    }

    fun playBlocking() = playPcm(tone(880.0, 300) + tone(660.0, 450))

    fun applauseBlocking() {
        val r = java.util.Random()
        val n = SR * 2
        playPcm(ShortArray(n) {
            val t = it / SR.toDouble()
            val env = min(1.0, t * 8) * (1.0 - t / 2.0) * (0.5 + 0.5 * abs(sin(2 * PI * 11 * t)))
            (r.nextGaussian() * 0.22 * env).coerceIn(-1.0, 1.0).times(32767).toInt().toShort()
        })
    }

    fun buzzer() { Thread { runCatching { playPcm(ShortArray(SR * 6 / 10) { val t = it / SR.toDouble(); (if (sin(2 * PI * 330 * t) > 0) 9000 else -9000).toShort() }) } }.start() }
    fun play() { Thread { runCatching { playBlocking() } }.start() }
    fun applause() { Thread { runCatching { applauseBlocking() } }.start() }
}
