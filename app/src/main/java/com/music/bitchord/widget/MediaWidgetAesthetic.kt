package com.music.bitchord.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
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
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Four aesthetic home-screen widgets styled after clean editorial music cards:
 * - [MediaWidgetPolaroid]: rounded square tile with album art, note badge, and Artist / Title.
 * - [MediaWidgetVinylPill]: circular overlapping artwork on a rounded pill with controls.
 * - [MediaWidgetSplit]: edge-to-edge top cover with a crisp bottom control card.
 * - [MediaWidgetMinimal]: sleek horizontal card with overlapping raised artwork and controls.
 *
 * All four adapt automatically to system Light/Dark mode, honor the existing Widget Transparency
 * toggle ([AppSettings.isWidgetTransparent]), and refresh live from [MediaWidget.refresh].
 */
abstract class MediaWidgetAesthetic : AppWidgetProvider() {
    protected abstract val style: AestheticStyle
    protected abstract val fallbackWidthDp: Int
    protected abstract val fallbackHeightDp: Int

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
        val fw = fallbackWidthDp
        val fh = fallbackHeightDp
        scope.launch {
            try {
                render(app, ids, s, fw, fh)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    enum class AestheticStyle(val layoutRes: Int, val hasControls: Boolean) {
        POLAROID(R.layout.widget_aesthetic_polaroid, hasControls = false),
        VINYL(R.layout.widget_aesthetic_vinyl, hasControls = true),
        SPLIT(R.layout.widget_aesthetic_split, hasControls = true),
        MINIMAL(R.layout.widget_aesthetic_minimal, hasControls = true),
    }

    companion object {
        private val PROVIDERS = listOf(
            Triple(MediaWidgetPolaroid::class.java, AestheticStyle.POLAROID, 160 to 160),
            Triple(MediaWidgetVinylPill::class.java, AestheticStyle.VINYL, 270 to 90),
            Triple(MediaWidgetSplit::class.java, AestheticStyle.SPLIT, 160 to 176),
            Triple(MediaWidgetMinimal::class.java, AestheticStyle.MINIMAL, 270 to 124),
        )

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private const val RENDER_TIMEOUT_MS = 8_000L
        private const val MAX_SIDE_PX = 960f
        private const val ALPHA_ENABLED = 255
        private const val ALPHA_DISABLED = 90
        private const val REQUEST_OPEN_PLAYER = 17

        /** Redraws every placed aesthetic widget. Called from [MediaWidget.refresh]. */
        internal fun refresh(context: Context) {
            val app = context.applicationContext
            scope.launch {
                val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return@launch
                for ((provider, style, size) in PROVIDERS) {
                    val ids = runCatching {
                        manager.getAppWidgetIds(ComponentName(app, provider))
                    }.getOrNull()
                    if (ids == null || ids.isEmpty()) continue
                    render(app, ids, style, size.first, size.second)
                }
            }
        }

        private suspend fun render(
            context: Context,
            ids: IntArray,
            style: AestheticStyle,
            fallbackW: Int,
            fallbackH: Int,
        ) {
            val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return
            val snapshot = MediaWidgetSnapshot.load(context)
            val transparent = AppSettings.isWidgetTransparent(context)
            val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val cover = withTimeoutOrNull(RENDER_TIMEOUT_MS) {
                loadCover(context, snapshot.artworkUrl)
            }
            for (id in ids) {
                val (wPx, hPx) = measurePx(context, manager, id, fallbackW, fallbackH)
                val bg = drawCard(style, wPx, hPx, context.resources.displayMetrics.density, cover, isDark, transparent)
                val views = buildViews(context, style, snapshot, bg, isDark)
                runCatching { manager.updateAppWidget(id, views) }
            }
        }

        private suspend fun loadCover(context: Context, url: String?): Bitmap? {
            if (url.isNullOrBlank()) return null
            val px = CARD_ART_PX
            val request = ImageRequest.Builder(context)
                .data(url.artworkAt(px) ?: url)
                .size(NOTIFICATION_ART_PX)
                .allowHardware(false)
                .build()
            val result = runCatching { SingletonImageLoader.get(context).execute(request) }.getOrNull()
            return (result as? SuccessResult)?.image?.toBitmap()
        }

        private fun measurePx(
            context: Context,
            manager: AppWidgetManager,
            id: Int,
            fallbackW: Int,
            fallbackH: Int,
        ): Pair<Int, Int> {
            val opts = runCatching { manager.getAppWidgetOptions(id) }.getOrNull()
            val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val wDp = opts?.getInt(
                if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,
            )?.takeIf { it > 0 } ?: fallbackW
            val hDp = opts?.getInt(
                if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
            )?.takeIf { it > 0 } ?: fallbackH
            val d = context.resources.displayMetrics.density
            val rw = wDp * d
            val rh = hDp * d
            val scale = (MAX_SIDE_PX / maxOf(rw, rh)).coerceAtMost(1f)
            return ((rw * scale).roundToInt().coerceAtLeast(16)) to ((rh * scale).roundToInt().coerceAtLeast(16))
        }

        private fun buildViews(
            context: Context,
            style: AestheticStyle,
            snapshot: MediaWidgetSnapshot,
            bg: Bitmap,
            isDark: Boolean,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, style.layoutRes)
            views.setImageViewBitmap(R.id.widget_bg, bg)

            val primaryColor = if (isDark) Color.WHITE else Color.parseColor("#FF111114")
            val secondaryColor = if (isDark) Color.parseColor("#B3FFFFFF") else Color.parseColor("#A6111114")

            views.setTextViewText(
                R.id.widget_title,
                if (snapshot.hasTrack) snapshot.title else context.getString(R.string.widget_nothing_played),
            )
            views.setTextColor(R.id.widget_title, primaryColor)
            views.setTextViewText(R.id.widget_artist, snapshot.artist)
            views.setTextColor(R.id.widget_artist, secondaryColor)
            views.setViewVisibility(R.id.widget_artist, if (snapshot.artist.isBlank()) View.GONE else View.VISIBLE)

            val open = openPlayer(context)
            views.setOnClickPendingIntent(R.id.widget_root, open)

            if (style.hasControls) {
                views.setImageViewResource(
                    R.id.widget_toggle,
                    if (snapshot.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                )
                views.setContentDescription(
                    R.id.widget_toggle,
                    context.getString(if (snapshot.isPlaying) R.string.widget_pause else R.string.widget_play),
                )
                for (btn in intArrayOf(R.id.widget_previous, R.id.widget_toggle, R.id.widget_next)) {
                    views.setInt(btn, "setColorFilter", primaryColor)
                }
                if (snapshot.hasTrack) {
                    views.setInt(R.id.widget_toggle, "setImageAlpha", ALPHA_ENABLED)
                    views.setInt(R.id.widget_previous, "setImageAlpha", if (snapshot.hasPrevious) ALPHA_ENABLED else ALPHA_DISABLED)
                    views.setInt(R.id.widget_next, "setImageAlpha", if (snapshot.hasNext) ALPHA_ENABLED else ALPHA_DISABLED)
                    views.setOnClickPendingIntent(R.id.widget_toggle, MediaWidgetActions.pendingIntent(context, MediaWidgetActions.ACTION_TOGGLE))
                    views.setOnClickPendingIntent(R.id.widget_previous, MediaWidgetActions.pendingIntent(context, MediaWidgetActions.ACTION_PREVIOUS))
                    views.setOnClickPendingIntent(R.id.widget_next, MediaWidgetActions.pendingIntent(context, MediaWidgetActions.ACTION_NEXT))
                } else {
                    for (btn in intArrayOf(R.id.widget_previous, R.id.widget_toggle, R.id.widget_next)) {
                        views.setInt(btn, "setImageAlpha", ALPHA_DISABLED)
                        views.setOnClickPendingIntent(btn, open)
                    }
                }
            }
            return views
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

        private fun drawCard(
            style: AestheticStyle,
            w: Int,
            h: Int,
            density: Float,
            cover: Bitmap?,
            isDark: Boolean,
            transparent: Boolean,
        ): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val surfaceAlpha = if (transparent) (if (isDark) 0xB8 else 0xC8) else 0xFF
            val baseColor = if (isDark) {
                Color.argb(surfaceAlpha, 16, 16, 20)
            } else {
                Color.argb(surfaceAlpha, 245, 240, 235)
            }
            val borderColor = if (isDark) Color.argb(0x28, 255, 255, 255) else Color.argb(0x18, 0, 0, 0)
            val ink = if (isDark) Color.WHITE else Color.parseColor("#FF111114")
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val wf = w.toFloat()
            val hf = h.toFloat()

            when (style) {
                AestheticStyle.POLAROID -> {
                    val r = 24f * density
                    val card = RectF(0f, 0f, wf, hf)
                    paint.color = baseColor
                    canvas.drawRoundRect(card, r, r, paint)
                    drawStroke(canvas, card, r, borderColor, density)

                    val pad = 12f * density
                    val artSide = min(wf * 0.56f, hf * 0.58f)
                    val artRect = RectF(pad, pad, pad + artSide, pad + artSide)
                    drawRoundedCover(canvas, cover, artRect, 14f * density)

                    // Minimal music-note emblem in the top-right corner like an editorial tile.
                    drawNoteGlyph(canvas, wf - 22f * density, 22f * density, 10f * density, ink)
                }

                AestheticStyle.VINYL -> {
                    val discSize = min(hf * 0.94f, wf * 0.36f)
                    val pillLeft = discSize * 0.42f
                    val pillRect = RectF(pillLeft, hf * 0.08f, wf, hf * 0.92f)
                    val pillR = pillRect.height() * 0.34f
                    paint.color = baseColor
                    canvas.drawRoundRect(pillRect, pillR, pillR, paint)
                    drawStroke(canvas, pillRect, pillR, borderColor, density)

                    // Subtle thin progress bar accent inside the pill above controls.
                    val barLeft = pillLeft + discSize * 0.62f
                    val barRight = wf - 18f * density
                    if (barRight > barLeft + 24f) {
                        val barY = pillRect.centerY() + 2f * density
                        paint.color = if (isDark) Color.argb(0x38, 255, 255, 255) else Color.argb(0x28, 0, 0, 0)
                        canvas.drawRoundRect(RectF(barLeft, barY - 1.5f * density, barRight, barY + 1.5f * density), 2f * density, 2f * density, paint)
                    }

                    // Overlapping circular artwork on the left with soft border rim.
                    val cx = discSize * 0.5f
                    val cy = hf * 0.5f
                    val radius = discSize * 0.46f
                    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0x30, 0, 0, 0) }
                    canvas.drawCircle(cx, cy + 2f * density, radius + 1.5f * density, shadowPaint)
                    drawRoundedCover(canvas, cover, RectF(cx - radius, cy - radius, cx + radius, cy + radius), radius)
                    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        this.style = Paint.Style.STROKE
                        strokeWidth = 1.5f * density
                        color = borderColor
                    }
                    canvas.drawCircle(cx, cy, radius, rim)
                }

                AestheticStyle.SPLIT -> {
                    val r = 24f * density
                    val card = RectF(0f, 0f, wf, hf)
                    val clip = Path().apply { addRoundRect(card, r, r, Path.Direction.CW) }
                    canvas.save()
                    canvas.clipPath(clip)
                    val splitY = hf * 0.56f
                    // Top edge-to-edge album artwork.
                    drawRoundedCover(canvas, cover, RectF(0f, 0f, wf, splitY + 4f), 0f)
                    // Crisp minimal panel underneath.
                    paint.color = baseColor
                    canvas.drawRect(0f, splitY, wf, hf, paint)
                    // Subtle thin progress bar accent across the top of the panel.
                    val barPad = 18f * density
                    val barY = splitY + 8f * density
                    paint.color = if (isDark) Color.argb(0x38, 255, 255, 255) else Color.argb(0x28, 0, 0, 0)
                    canvas.drawRoundRect(RectF(barPad, barY, wf - barPad, barY + 2.5f * density), 2f * density, 2f * density, paint)
                    canvas.restore()
                    drawStroke(canvas, card, r, borderColor, density)
                }

                AestheticStyle.MINIMAL -> {
                    val padTop = hf * 0.08f
                    val cardLeft = 10f * density
                    val card = RectF(cardLeft, padTop, wf, hf - 2f * density)
                    val r = 20f * density
                    paint.color = baseColor
                    canvas.drawRoundRect(card, r, r, paint)
                    drawStroke(canvas, card, r, borderColor, density)

                    // Thin progress bar accent line on right side.
                    val artSide = min(hf * 0.88f, wf * 0.34f)
                    val artTop = 2f * density
                    val barLeft = artSide + 14f * density
                    val barRight = wf - 18f * density
                    if (barRight > barLeft + 24f) {
                        val barY = card.centerY() + 1f * density
                        paint.color = if (isDark) Color.argb(0x38, 255, 255, 255) else Color.argb(0x28, 0, 0, 0)
                        canvas.drawRoundRect(RectF(barLeft, barY - 1.5f * density, barRight, barY + 1.5f * density), 2f * density, 2f * density, paint)
                    }

                    // Bold overlapping raised square album art on the left.
                    val artRect = RectF(2f * density, artTop, 2f * density + artSide, artTop + artSide)
                    val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0x33, 0, 0, 0) }
                    canvas.drawRoundRect(RectF(artRect.left, artRect.top + 3f * density, artRect.right, artRect.bottom + 3f * density), 14f * density, 14f * density, shadow)
                    drawRoundedCover(canvas, cover, artRect, 14f * density)
                }
            }
            return bmp
        }

        private fun drawStroke(canvas: Canvas, rect: RectF, radius: Float, color: Int, density: Float) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f * density
                this.color = color
            }
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }

        private fun drawRoundedCover(canvas: Canvas, src: Bitmap?, dest: RectF, radius: Float) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            if (src == null || src.isRecycled) {
                paint.shader = LinearGradient(
                    dest.left, dest.top, dest.right, dest.bottom,
                    0xFF2E3446.toInt(), 0xFF141824.toInt(), Shader.TileMode.CLAMP,
                )
                canvas.drawRoundRect(dest, radius, radius, paint)
                return
            }
            val w = dest.width().roundToInt().coerceAtLeast(1)
            val h = dest.height().roundToInt().coerceAtLeast(1)
            val cropped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cc = Canvas(cropped)
            val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
            val sw = (w / scale).coerceAtMost(src.width.toFloat())
            val sh = (h / scale).coerceAtMost(src.height.toFloat())
            val sl = (src.width - sw) / 2f
            val st = (src.height - sh) / 2f
            cc.drawBitmap(src, Rect(sl.toInt(), st.toInt(), (sl + sw).toInt(), (st + sh).toInt()), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))

            val shader = BitmapShader(cropped, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val matrix = android.graphics.Matrix().apply { setTranslate(dest.left, dest.top) }
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            canvas.drawRoundRect(dest, radius, radius, paint)
            cropped.recycle()
        }

        private fun drawNoteGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = r * 0.24f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(cx - r * 0.25f, cy + r * 0.45f, cx - r * 0.25f, cy - r * 0.55f, p)
            canvas.drawLine(cx + r * 0.55f, cy + r * 0.25f, cx + r * 0.55f, cy - r * 0.72f, p)
            canvas.drawLine(cx - r * 0.25f, cy - r * 0.55f, cx + r * 0.55f, cy - r * 0.72f, p)
            p.style = Paint.Style.FILL
            canvas.drawCircle(cx - r * 0.5f, cy + r * 0.48f, r * 0.28f, p)
            canvas.drawCircle(cx + r * 0.3f, cy + r * 0.28f, r * 0.28f, p)
        }
    }
}

class MediaWidgetPolaroid : MediaWidgetAesthetic() {
    override val style = AestheticStyle.POLAROID
    override val fallbackWidthDp = 160
    override val fallbackHeightDp = 160
}

class MediaWidgetVinylPill : MediaWidgetAesthetic() {
    override val style = AestheticStyle.VINYL
    override val fallbackWidthDp = 270
    override val fallbackHeightDp = 90
}

class MediaWidgetSplit : MediaWidgetAesthetic() {
    override val style = AestheticStyle.SPLIT
    override val fallbackWidthDp = 160
    override val fallbackHeightDp = 176
}

class MediaWidgetMinimal : MediaWidgetAesthetic() {
    override val style = AestheticStyle.MINIMAL
    override val fallbackWidthDp = 270
    override val fallbackHeightDp = 124
}
