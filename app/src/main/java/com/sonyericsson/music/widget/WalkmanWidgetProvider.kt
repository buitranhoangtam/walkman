package com.sonyericsson.music.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.RemoteViews
import com.sonyericsson.music.R
import com.sonyericsson.music.WalkmanApp
import com.sonyericsson.music.ui.MainActivity

class WalkmanWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val controller = (context.applicationContext as? WalkmanApp)?.playbackController ?: return
        when (intent.action) {
            ACTION_PLAY_PAUSE -> controller.togglePlayPause()
            ACTION_NEXT -> controller.next()
            ACTION_PREV -> controller.previous()
        }
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "com.sonyericsson.music.widget.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.sonyericsson.music.widget.ACTION_NEXT"
        const val ACTION_PREV = "com.sonyericsson.music.widget.ACTION_PREV"

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, WalkmanWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                updateWidgets(context, manager, ids)
            }
        }

        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
        ) {
            val state = (context.applicationContext as? WalkmanApp)?.playbackController?.state?.value
            val title = state?.currentTrack?.title ?: context.getString(R.string.app_name)
            val artist = state?.currentTrack?.artist ?: context.getString(R.string.tap_to_play)
            val playIcon = if (state?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play
            val artBitmap = state?.currentTrack?.artworkUri?.let { loadScaledArtwork(context, it, 128) }

            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            for (id in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.walkman_widget).apply {
                    setTextViewText(R.id.widget_title, title)
                    setTextViewText(R.id.widget_artist, artist)
                    setImageViewResource(R.id.widget_play_pause, playIcon)
                    if (artBitmap != null) {
                        setImageViewBitmap(R.id.widget_artwork, artBitmap)
                    } else {
                        setImageViewResource(R.id.widget_artwork, R.drawable.ic_walkman_launcher)
                    }
                    setOnClickPendingIntent(R.id.widget_root, openIntent)
                    setOnClickPendingIntent(R.id.widget_prev, actionPendingIntent(context, ACTION_PREV, 1))
                    setOnClickPendingIntent(R.id.widget_play_pause, actionPendingIntent(context, ACTION_PLAY_PAUSE, 2))
                    setOnClickPendingIntent(R.id.widget_next, actionPendingIntent(context, ACTION_NEXT, 3))
                }
                manager.updateAppWidget(id, views)
            }
        }

        private fun loadScaledArtwork(context: Context, uri: Uri, maxSizePx: Int): Bitmap? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                var sample = 1
                while (bounds.outWidth / sample > maxSizePx || bounds.outHeight / sample > maxSizePx) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }.getOrNull()
        }

        private fun actionPendingIntent(context: Context, action: String, code: Int): PendingIntent {
            val intent = Intent(context, WalkmanWidgetProvider::class.java).apply { this.action = action }
            return PendingIntent.getBroadcast(
                context,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
