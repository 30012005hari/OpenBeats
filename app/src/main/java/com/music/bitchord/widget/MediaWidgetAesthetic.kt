package com.music.bitchord.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.music.bitchord.MainActivity
import com.music.bitchord.R
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.PlayerDeepLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Six size-aware native RemoteViews aesthetic home-screen widgets:
 * - [MediaWidgetPolaroid]: cream/dark editorial tile with dynamically sized rounded cover, note & Artist/Title.
 * - [MediaWidgetVinylPill]: snug 4×1 capsule with 64dp circular art, title/artist, progress & controls.
 * - [MediaWidgetSplit]: edge-to-edge top cover (top-rounded only) flush with bottom controls & progress bar.
 * - [MediaWidgetMinimal]: full-height left rounded cover beside title, artist, progress bar & controls.
 * - [MediaWidgetLyrics]: warm artwork-tinted card displaying live current & next synced lyrics.
 * - [MediaWidgetVolume]: vertical glass volume capsule — tap top half for +, bottom half for −.
 *
 * Every bitmap is rendered at the exact measured dimensions from [AppWidgetManager.getAppWidgetOptions]
 * so artwork, cards, and volume capsules never leave awkward gaps or stretch across launchers & resizes.
 */
abstract class MediaWidgetAesthetic : AppWidgetProvider() {
    protected abstract val style: AestheticStyle

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        renderAsync(context, ids)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        newOptions: Bundle?,
    ) {
        renderAsync(context, intArrayOf(id))
    }

    private fun renderAsync(context: Context, ids: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext
        val s = style
        scope.launch {
            try {
                render(app, ids, s)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    enum class AestheticStyle(
        val layoutRes: Int,
        val fallbackWidthDp: Int,
        val fallbackHeightDp: Int,
    ) {
        POLAROID(R.layout.widget_aesthetic_polaroid, 160, 160),
        VINYL(R.layout.widget_aesthetic_vinyl, 280, 78),
        SPLIT(R.layout.widget_aesthetic_split, 160, 160),
        MINIMAL(R.layout.widget_aesthetic_minimal, 300, 150),
        LYRICS(R.layout.widget_aesthetic_lyrics, 300, 150),
        VOLUME(R.layout.widget_aesthetic_volume, 68, 160),
    }

    companion object {
        private val PROVIDERS = listOf(
            MediaWidgetPolaroid::class.java to AestheticStyle.POLAROID,
            MediaWidgetVinylPill::class.java to AestheticStyle.VINYL,
            MediaWidgetSplit::class.java to AestheticStyle.SPLIT,
            MediaWidgetMinimal::class.java to AestheticStyle.MINIMAL,
            MediaWidgetLyrics::class.java to AestheticStyle.LYRICS,
            MediaWidgetVolume::class.java to AestheticStyle.VOLUME,
        )

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private const val RENDER_TIMEOUT_MS = 8_000L
        private const val MAX_BITMAP_PX = 1_080f
        private const val CARD_CORNER_DP = 26f
        private const val ALPHA_ENABLED = 255
        private const val ALPHA_DISABLED = 90
        private const val REQUEST_OPEN_PLAYER = 17
        private const val REQUEST_VOL_UP = 18
        private const val REQUEST_VOL_DOWN = 19

        /** Redraws every placed aesthetic widget. Called from [MediaWidget.refresh]. */
        internal fun refresh(context: Context) {
            val app = context.applicationContext
            scope.launch {
                val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return@launch
                for ((provider, style) in PROVIDERS) {
                    val ids = runCatching {
                        manager.getAppWidgetIds(ComponentName(app, provider))
                    }.getOrNull()
                    if (ids == null || ids.isEmpty()) continue
                    render(app, ids, style)
                }
            }
        }

        /** Lightweight text/progress update when the active synced lyric line changes. */
        internal fun refreshLyricsAndProgress(context: Context) {
            val app = context.applicationContext
            scope.launch {
                val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return@launch
                val snapshot = MediaWidgetSnapshot.load(app)
                val lyricsIds = runCatching {
                    manager.getAppWidgetIds(ComponentName(app, MediaWidgetLyrics::class.java))
                }.getOrNull() ?: intArrayOf()
                for (id in lyricsIds) {
                    val partial = RemoteViews(app.packageName, R.layout.widget_aesthetic_lyrics)
                    applyLyricsText(app, partial, snapshot)
                    runCatching { manager.partiallyUpdateAppWidget(id, partial) }
                }
                val permille = snapshot.progressPermille
                for ((cls, style) in listOf(
                    MediaWidgetVinylPill::class.java to AestheticStyle.VINYL,
                    MediaWidgetSplit::class.java to AestheticStyle.SPLIT,
                    MediaWidgetMinimal::class.java to AestheticStyle.MINIMAL,
                )) {
                    val ids = runCatching {
                        manager.getAppWidgetIds(ComponentName(app, cls))
                    }.getOrNull() ?: intArrayOf()
                    for (id in ids) {
                        val partial = RemoteViews(app.packageName, style.layoutRes)
                        partial.setProgressBar(R.id.widget_progress_light, 1000, permille, false)
                        partial.setProgressBar(R.id.widget_progress_dark, 1000, permille, false)
                        runCatching { manager.partiallyUpdateAppWidget(id, partial) }
                    }
                }
            }
        }

        internal fun refreshVolume(context: Context) {
            val app = context.applicationContext
            scope.launch {
                val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return@launch
                val ids = runCatching {
                    manager.getAppWidgetIds(ComponentName(app, MediaWidgetVolume::class.java))
                }.getOrNull()
                if (ids == null || ids.isEmpty()) return@launch
                render(app, ids, AestheticStyle.VOLUME)
            }
        }

        private class BoxSize(
            val widthPx: Int,
            val heightPx: Int,
            val densityPx: Float,
        )

        private fun measure(
            context: Context,
            manager: AppWidgetManager,
            id: Int,
            style: AestheticStyle,
        ): BoxSize {
            val options = runCatching { manager.getAppWidgetOptions(id) }.getOrNull()
            val landscape =
                context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val widthDp = options?.getInt(
                if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
                else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,
            )?.takeIf { it > 0 } ?: style.fallbackWidthDp
            val heightDp = options?.getInt(
                if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
                else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
            )?.takeIf { it > 0 } ?: style.fallbackHeightDp

            val d = context.resources.displayMetrics.density
            val rawW = widthDp * d
            val rawH = heightDp * d
            val longest = maxOf(rawW, rawH)
            val scale = if (longest > MAX_BITMAP_PX) MAX_BITMAP_PX / longest else 1f
            return BoxSize(
                widthPx = (rawW * scale).roundToInt().coerceAtLeast(1),
                heightPx = (rawH * scale).roundToInt().coerceAtLeast(1),
                densityPx = d * scale,
            )
        }

        private suspend fun render(context: Context, ids: IntArray, style: AestheticStyle) {
            val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return
            val transparent = AppSettings.isWidgetTransparent(context)
            val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

            if (style == AestheticStyle.VOLUME) {
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val max = (audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
                val cur = (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).coerceIn(0, max)
                val fraction = cur.toFloat() / max.toFloat()
                for (id in ids) {
                    val box = measure(context, manager, id, style)
                    val bmp = drawVolumeCapsule(box.widthPx, box.heightPx, box.densityPx, fraction, isDark, transparent)
                    val views = RemoteViews(context.packageName, style.layoutRes)
                    views.setImageViewBitmap(R.id.widget_bg, bmp)
                    views.setOnClickPendingIntent(R.id.widget_volume_up, volumePendingIntent(context, MediaWidgetVolumeAction.ACTION_VOL_UP, REQUEST_VOL_UP))
                    views.setOnClickPendingIntent(R.id.widget_volume_down, volumePendingIntent(context, MediaWidgetVolumeAction.ACTION_VOL_DOWN, REQUEST_VOL_DOWN))
                    runCatching { manager.updateAppWidget(id, views) }
                }
                return
            }

            val snapshot = MediaWidgetSnapshot.load(context)
            val cover = withTimeoutOrNull(RENDER_TIMEOUT_MS) { loadCover(context, snapshot.artworkUrl) }

            val bgRes = when {
                isDark && transparent -> R.drawable.widget_card_dark_glass
                isDark -> R.drawable.widget_card_dark
                transparent -> R.drawable.widget_card_light_glass
                else -> R.drawable.widget_card_light
            }
            val primaryColor = if (isDark || style == AestheticStyle.LYRICS) Color.WHITE else Color.parseColor("#FF111114")
            val secondaryColor = if (isDark || style == AestheticStyle.LYRICS) {
                Color.parseColor("#CCFFFFFF")
            } else {
                Color.parseColor("#99111114")
            }
            val open = openPlayer(context)

            for (id in ids) {
                val box = measure(context, manager, id, style)
                val d = box.densityPx
                val views = RemoteViews(context.packageName, style.layoutRes)
                if (style != AestheticStyle.LYRICS) {
                    views.setInt(R.id.widget_root, "setBackgroundResource", bgRes)
                }

                when (style) {
                    AestheticStyle.POLAROID -> {
                        val slotW = (box.widthPx - (24f * d).roundToInt()).coerceAtLeast(1)
                        val slotH = (box.heightPx - (68f * d).roundToInt()).coerceAtLeast(1)
                        val reserveNote = slotW >= (110f * d)
                        val bmp = drawPolaroidArt(cover, slotW, slotH, d, reserveNote)
                        if (bmp != null) {
                            views.setImageViewBitmap(R.id.widget_art, bmp)
                        } else {
                            views.setImageViewResource(R.id.widget_art, R.drawable.widget_art_rounded_placeholder)
                        }
                        views.setViewVisibility(R.id.widget_note, if (reserveNote) View.VISIBLE else View.GONE)
                        views.setInt(R.id.widget_note, "setColorFilter", primaryColor)
                    }
                    AestheticStyle.VINYL -> {
                        val side = (64f * d).roundToInt().coerceAtLeast(1)
                        val circle = cover?.let { roundBitmap(it, side, side, side / 2f) }
                        if (circle != null) {
                            views.setImageViewBitmap(R.id.widget_art, circle)
                        } else {
                            views.setImageViewResource(R.id.widget_art, R.drawable.widget_pill_art_placeholder)
                        }
                        bindProgress(views, snapshot.progressPermille, isDark)
                    }
                    AestheticStyle.SPLIT -> {
                        val topH = (box.heightPx * 0.52f).roundToInt().coerceAtLeast(1)
                        val radius = CARD_CORNER_DP * d
                        val topBmp = cover?.let { topRoundedBitmap(it, box.widthPx, topH, radius) }
                        if (topBmp != null) {
                            views.setImageViewBitmap(R.id.widget_art, topBmp)
                        } else {
                            views.setImageViewResource(R.id.widget_art, R.drawable.widget_art_rounded_placeholder)
                        }
                        bindProgress(views, snapshot.progressPermille, isDark)
                    }
                    AestheticStyle.MINIMAL -> {
                        val innerW = (box.widthPx - (24f * d).roundToInt()).coerceAtLeast(1)
                        val innerH = (box.heightPx - (24f * d).roundToInt()).coerceAtLeast(1)
                        val slotW = ((innerW - (14f * d).roundToInt()) * 0.42f).roundToInt().coerceAtLeast(1)
                        val bmp = cover?.let { fitSquareInSlot(it, slotW, innerH, 16f * d) }
                        if (bmp != null) {
                            views.setImageViewBitmap(R.id.widget_art, bmp)
                        } else {
                            views.setImageViewResource(R.id.widget_art, R.drawable.widget_art_rounded_placeholder)
                        }
                        bindProgress(views, snapshot.progressPermille, isDark)
                    }
                    AestheticStyle.LYRICS -> {
                        val bg = drawLyricsBackdrop(box.widthPx, box.heightPx, CARD_CORNER_DP * d, cover, transparent)
                        views.setImageViewBitmap(R.id.widget_bg, bg)
                        val miniSide = (42f * d).roundToInt().coerceAtLeast(1)
                        val mini = cover?.let { roundBitmap(it, miniSide, miniSide, 9f * d) }
                        if (mini != null) {
                            views.setImageViewBitmap(R.id.widget_art, mini)
                        } else {
                            views.setImageViewResource(R.id.widget_art, R.drawable.widget_art_rounded_placeholder)
                        }
                        applyLyricsText(context, views, snapshot)
                    }
                    AestheticStyle.VOLUME -> Unit
                }

                views.setTextViewText(
                    R.id.widget_title,
                    if (snapshot.hasTrack) snapshot.title else context.getString(R.string.widget_nothing_played),
                )
                views.setTextColor(R.id.widget_title, primaryColor)
                views.setTextViewText(R.id.widget_artist, snapshot.artist)
                views.setTextColor(R.id.widget_artist, secondaryColor)
                views.setViewVisibility(R.id.widget_artist, if (snapshot.artist.isBlank()) View.GONE else View.VISIBLE)
                views.setOnClickPendingIntent(R.id.widget_root, open)

                if (style == AestheticStyle.VINYL || style == AestheticStyle.SPLIT || style == AestheticStyle.MINIMAL) {
                    bindTransport(context, views, snapshot, primaryColor, open, includeSkip = true)
                } else if (style == AestheticStyle.LYRICS) {
                    bindTransport(context, views, snapshot, Color.WHITE, open, includeSkip = false)
                }

                runCatching { manager.updateAppWidget(id, views) }
            }
        }

        private fun bindProgress(views: RemoteViews, permille: Int, isDark: Boolean) {
            views.setViewVisibility(R.id.widget_progress_light, if (isDark) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_progress_dark, if (isDark) View.VISIBLE else View.GONE)
            views.setProgressBar(R.id.widget_progress_light, 1000, permille, false)
            views.setProgressBar(R.id.widget_progress_dark, 1000, permille, false)
        }

        private fun applyLyricsText(context: Context, views: RemoteViews, snapshot: MediaWidgetSnapshot) {
            val current = snapshot.currentLyric.ifBlank {
                if (snapshot.hasTrack) snapshot.title else context.getString(R.string.widget_nothing_played)
            }
            val next = snapshot.nextLyric.ifBlank {
                if (snapshot.hasTrack) snapshot.artist else "OpenBeats synced lyrics card"
            }
            views.setTextViewText(R.id.widget_lyric_current, current)
            views.setTextViewText(R.id.widget_lyric_next, next)
        }

        private fun bindTransport(
            context: Context,
            views: RemoteViews,
            snapshot: MediaWidgetSnapshot,
            tint: Int,
            open: PendingIntent,
            includeSkip: Boolean,
        ) {
            views.setImageViewResource(
                R.id.widget_toggle,
                if (snapshot.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            )
            views.setContentDescription(
                R.id.widget_toggle,
                context.getString(if (snapshot.isPlaying) R.string.widget_pause else R.string.widget_play),
            )
            views.setInt(R.id.widget_toggle, "setColorFilter", tint)
            if (includeSkip) {
                views.setInt(R.id.widget_previous, "setColorFilter", tint)
                views.setInt(R.id.widget_next, "setColorFilter", tint)
            }
            if (snapshot.hasTrack) {
                views.setInt(R.id.widget_toggle, "setImageAlpha", ALPHA_ENABLED)
                views.setOnClickPendingIntent(R.id.widget_toggle, MediaWidgetActions.pendingIntent(context, MediaWidgetActions.ACTION_TOGGLE))
                if (includeSkip) {
                    views.setInt(R.id.widget_previous, "setImageAlpha", if (snapshot.hasPrevious) ALPHA_ENABLED else ALPHA_DISABLED)
                    views.setInt(R.id.widget_next, "setImageAlpha", if (snapshot.hasNext) ALPHA_ENABLED else ALPHA_DISABLED)
                    views.setOnClickPendingIntent(R.id.widget_previous, MediaWidgetActions.pendingIntent(context, MediaWidgetActions.ACTION_PREVIOUS))
                    views.setOnClickPendingIntent(R.id.widget_next, MediaWidgetActions.pendingIntent(context, MediaWidgetActions.ACTION_NEXT))
                }
            } else {
                views.setInt(R.id.widget_toggle, "setImageAlpha", ALPHA_DISABLED)
                views.setOnClickPendingIntent(R.id.widget_toggle, open)
                if (includeSkip) {
                    views.setInt(R.id.widget_previous, "setImageAlpha", ALPHA_DISABLED)
                    views.setInt(R.id.widget_next, "setImageAlpha", ALPHA_DISABLED)
                    views.setOnClickPendingIntent(R.id.widget_previous, open)
                    views.setOnClickPendingIntent(R.id.widget_next, open)
                }
            }
        }

        private suspend fun loadCover(context: Context, url: String?): Bitmap? {
            if (url.isNullOrBlank()) return null
            val request = ImageRequest.Builder(context)
                .data(url.artworkAt(CARD_ART_PX) ?: url)
                .size(NOTIFICATION_ART_PX)
                .allowHardware(false)
                .build()
            val result = runCatching { SingletonImageLoader.get(context).execute(request) }.getOrNull()
            return (result as? SuccessResult)?.image?.toBitmap()
        }

        /** Crops cover into a generous rounded square flush top-left, leaving clean room for the top-right note badge. */
        private fun drawPolaroidArt(src: Bitmap?, slotW: Int, slotH: Int, density: Float, reserveNote: Boolean): Bitmap? {
            if (src == null) return null
            val out = Bitmap.createBitmap(slotW, slotH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val maxW = if (reserveNote) (slotW - (30f * density).roundToInt()).coerceAtLeast(1) else slotW
            val side = minOf(maxW, slotH).coerceAtLeast(1)
            val art = roundBitmap(src, side, side, side * 0.14f)
            val top = ((slotH - side) / 2f).coerceAtLeast(0f)
            canvas.drawBitmap(art, 0f, top, null)
            art.recycle()
            return out
        }

        /** Centers a crisp 1:1 rounded cover inside a slot of arbitrary aspect ratio without stretching. */
        private fun fitSquareInSlot(src: Bitmap, slotW: Int, slotH: Int, radius: Float): Bitmap {
            val out = Bitmap.createBitmap(slotW, slotH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val side = minOf(slotW, slotH).coerceAtLeast(1)
            val art = roundBitmap(src, side, side, radius.coerceAtMost(side * 0.16f))
            val left = (slotW - side) / 2f
            val top = (slotH - side) / 2f
            canvas.drawBitmap(art, left, top, null)
            art.recycle()
            return out
        }

        /** Center-crops and rounds only the top corners so Split Card art sits flush against the bottom panel. */
        private fun topRoundedBitmap(src: Bitmap, outW: Int, outH: Int, radius: Float): Bitmap {
            val w = outW.coerceAtLeast(1)
            val h = outH.coerceAtLeast(1)
            val cropped = centerCropBitmap(src, w, h)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(cropped, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val r = radius.coerceAtMost(minOf(w, h) / 2f)
            val path = Path().apply {
                addRoundRect(
                    RectF(0f, 0f, w.toFloat(), h.toFloat()),
                    floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f),
                    Path.Direction.CW,
                )
            }
            Canvas(out).drawPath(path, paint)
            cropped.recycle()
            return out
        }

        private fun centerCropBitmap(src: Bitmap, w: Int, h: Int): Bitmap {
            val cropped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cc = Canvas(cropped)
            val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
            val sw = (w / scale).coerceAtMost(src.width.toFloat())
            val sh = (h / scale).coerceAtMost(src.height.toFloat())
            val sl = (src.width - sw) / 2f
            val st = (src.height - sh) / 2f
            cc.drawBitmap(
                src,
                Rect(sl.toInt(), st.toInt(), (sl + sw).toInt(), (st + sh).toInt()),
                Rect(0, 0, w, h),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            return cropped
        }

        private fun roundBitmap(src: Bitmap, outW: Int, outH: Int, radius: Float): Bitmap {
            val w = outW.coerceAtLeast(1)
            val h = outH.coerceAtLeast(1)
            val cropped = centerCropBitmap(src, w, h)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(cropped, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            Canvas(out).drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, paint)
            cropped.recycle()
            return out
        }

        private fun drawLyricsBackdrop(w: Int, h: Int, radius: Float, cover: Bitmap?, transparent: Boolean): Bitmap {
            val avg = cover?.let(::dominantTint) ?: Color.rgb(142, 86, 66)
            val r = (Color.red(avg) * 0.76f).roundToInt().coerceIn(48, 168)
            val g = (Color.green(avg) * 0.68f).roundToInt().coerceIn(38, 132)
            val b = (Color.blue(avg) * 0.66f).roundToInt().coerceIn(38, 128)
            val alpha = if (transparent) 0xD0 else 0xFF
            val top = Color.argb(alpha, r, g, b)
            val bot = Color.argb(alpha, (r * 0.68f).roundToInt(), (g * 0.68f).roundToInt(), (b * 0.72f).roundToInt())
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
            val rad = radius.coerceAtMost(minOf(w, h) / 2f)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), top, bot, Shader.TileMode.CLAMP)
            }
            c.drawRoundRect(rect, rad, rad, p)
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = Color.argb(0x30, 255, 255, 255)
            }
            c.drawRoundRect(rect, rad, rad, border)
            return out
        }

        private fun dominantTint(bmp: Bitmap): Int {
            val sample = Bitmap.createScaledBitmap(bmp, 8, 8, true)
            var rs = 0L; var gs = 0L; var bs = 0L; var count = 0
            for (y in 0 until 8) for (x in 0 until 8) {
                val c = sample.getPixel(x, y)
                rs += Color.red(c); gs += Color.green(c); bs += Color.blue(c); count++
            }
            if (sample !== bmp) sample.recycle()
            return Color.rgb((rs / count).toInt(), (gs / count).toInt(), (bs / count).toInt())
        }

        /** Draws a crisp pill-proportioned volume capsule centered inside the exact cell bitmap. */
        private fun drawVolumeCapsule(w: Int, h: Int, density: Float, fraction: Float, isDark: Boolean, transparent: Boolean): Bitmap {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val padY = (2f * density)
            val capH = (h - padY * 2f).coerceAtLeast(1f)
            val capW = minOf(w * 0.90f, capH * 0.48f).coerceAtLeast(1f)
            val left = (w - capW) / 2f
            val rect = RectF(left, padY, left + capW, padY + capH)
            val r = capW * 0.44f
            val alpha = if (transparent) 0xB8 else 0xFF
            val trackColor = if (isDark) Color.argb(alpha, 18, 22, 34) else Color.argb(alpha, 232, 235, 240)
            val fillColor = if (isDark) Color.argb(0xFF, 245, 248, 252) else Color.argb(0xFF, 17, 22, 36)
            val clipPath = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
            c.save()
            c.clipPath(clipPath)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = trackColor
            c.drawRect(rect, p)
            val fillTop = rect.top + capH * (1f - fraction.coerceIn(0f, 1f))
            p.color = fillColor
            c.drawRect(rect.left, fillTop, rect.right, rect.bottom, p)
            c.restore()

            val iconScale = (capW / (62f * density)).coerceIn(0.65f, 1.35f)
            val iconColor = Color.parseColor("#FF38BDF8")
            val cx = rect.centerX()
            val cy = rect.bottom - 22f * density * iconScale
            val s = density * iconScale
            val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = iconColor; style = Paint.Style.FILL }
            val cone = Path().apply {
                moveTo(cx - 8f * s, cy - 4f * s)
                lineTo(cx - 3f * s, cy - 4f * s)
                lineTo(cx + 3f * s, cy - 9f * s)
                lineTo(cx + 3f * s, cy + 9f * s)
                lineTo(cx - 3f * s, cy + 4f * s)
                lineTo(cx - 8f * s, cy + 4f * s)
                close()
            }
            c.drawPath(cone, sp)
            sp.style = Paint.Style.STROKE
            sp.strokeWidth = 2f * s
            sp.strokeCap = Paint.Cap.ROUND
            c.drawArc(RectF(cx + 1f * s, cy - 5f * s, cx + 9f * s, cy + 5f * s), -45f, 90f, false, sp)
            if (fraction > 0.45f) {
                c.drawArc(RectF(cx - 1f * s, cy - 9f * s, cx + 13f * s, cy + 9f * s), -45f, 90f, false, sp)
            }
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f * density
                color = if (isDark) Color.argb(0x30, 255, 255, 255) else Color.argb(0x20, 0, 0, 0)
            }
            c.drawRoundRect(rect, r, r, border)
            return out
        }

        private fun openPlayer(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(PlayerDeepLink.EXTRA_OPEN_PLAYER, true)
            return PendingIntent.getActivity(
                context,
                REQUEST_OPEN_PLAYER,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun volumePendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
            val intent = Intent(context, MediaWidgetVolumeAction::class.java).setAction(action)
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

class MediaWidgetVolumeAction : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val dir = when (intent.action) {
            ACTION_VOL_UP -> AudioManager.ADJUST_RAISE
            ACTION_VOL_DOWN -> AudioManager.ADJUST_LOWER
            else -> return
        }
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0) }
        MediaWidgetAesthetic.refreshVolume(context)
    }

    companion object {
        const val ACTION_VOL_UP = "com.music.bitchord.widget.VOL_UP"
        const val ACTION_VOL_DOWN = "com.music.bitchord.widget.VOL_DOWN"
    }
}

class MediaWidgetPolaroid : MediaWidgetAesthetic() {
    override val style = AestheticStyle.POLAROID
}

class MediaWidgetVinylPill : MediaWidgetAesthetic() {
    override val style = AestheticStyle.VINYL
}

class MediaWidgetSplit : MediaWidgetAesthetic() {
    override val style = AestheticStyle.SPLIT
}

class MediaWidgetMinimal : MediaWidgetAesthetic() {
    override val style = AestheticStyle.MINIMAL
}

class MediaWidgetLyrics : MediaWidgetAesthetic() {
    override val style = AestheticStyle.LYRICS
}

class MediaWidgetVolume : MediaWidgetAesthetic() {
    override val style = AestheticStyle.VOLUME
}
