package com.music.bitchord.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.time.LocalDate
import java.time.Month
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Whether the New Year celebration cap is worn: 28 December to 15 January. */
fun isHolidaySeason(today: LocalDate = LocalDate.now()): Boolean =
    (today.month == Month.DECEMBER && today.dayOfMonth >= 28) ||
        (today.month == Month.JANUARY && today.dayOfMonth <= 15)

/**
 * The cap's drawing space. Everything in [drawCap] is in these units, the
 * pompom and the shadow it casts included, so the bitmap holds all of it.
 */
const val CAP_UNITS_W = 108f
const val CAP_UNITS_H = 108f

/** The middle of the fur brim's lower edge, as fractions of the cap's box: the point it rests on. */
const val CAP_BRIM_X = 50f / CAP_UNITS_W
const val CAP_BRIM_Y = 95.5f / CAP_UNITS_H

/** The brim's width as a fraction of the cap's box, for sizing it to what it sits on. */
const val CAP_BRIM_WIDTH = 84f / CAP_UNITS_W

/**
 * A New Year's celebration hat: midnight-navy velvet cone wrapped in champagne
 * gold foil ribbons and stars, finished with a gold tinsel brim and starburst topper.
 *
 * Drawn once into a bitmap the size of the layout and then only blitted, so
 * scrolling or wobbling the cap costs nothing. Rebuilt only when the size
 * changes. Give it the aspect [CAP_UNITS_W] : [CAP_UNITS_H].
 */
@Composable
fun SantaCap(modifier: Modifier = Modifier) {
    Spacer(
        modifier.drawWithCache {
            val image = rasterize(size) { scale(size.width / CAP_UNITS_W, size.height / CAP_UNITS_H, Offset.Zero) { drawCap() } }
            onDrawBehind { image?.let { drawImage(it) } }
        },
    )
}

/** [block] painted once into a bitmap of [size], or null for an empty size. */
private fun CacheDrawScope.rasterize(size: Size, block: DrawScope.() -> Unit): ImageBitmap? {
    val w = ceil(size.width).toInt()
    val h = ceil(size.height).toInt()
    if (w <= 0 || h <= 0) return null
    val image = ImageBitmap(w, h)
    CanvasDrawScope().draw(this, layoutDirection, Canvas(image), Size(w.toFloat(), h.toFloat()), block)
    return image
}

private fun radial(cx: Float, cy: Float, r: Float, vararg stops: Pair<Float, Color>): Brush =
    Brush.radialGradient(*stops, center = Offset(cx, cy), radius = r)

private fun linear(x0: Float, y0: Float, x1: Float, y1: Float, vararg stops: Pair<Float, Color>): Brush =
    Brush.linearGradient(*stops, start = Offset(x0, y0), end = Offset(x1, y1))

private fun quad(t: Float, a: Float, b: Float, c: Float): Float {
    val u = 1 - t
    return u * u * a + 2 * u * t * b + t * t * c
}

/** The brim's top and bottom edges, as quadratic curves: start, control, end. */
private const val BRIM_L = 8f
private const val BRIM_R = 92f
// The brim sags in the middle, as a band round a head does seen from a little
// above, and as the wordmark's top stroke it rests on does.
private const val BRIM_TOP_Y = 70f
private const val BRIM_TOP_CTRL = 84f
private const val BRIM_BOT_Y = 88f
private const val BRIM_BOT_CTRL = 103f
private const val POM_X = 93f
private const val POM_Y = 44f
private const val POM_R = 8.6f

private val GoldLit = Color(0xFFFFF3C4)
private val GoldMid = Color(0xFFF3C64E)
private val GoldShade = Color(0xFFB57C14)
private val RoseGold = Color(0xFFF49BB4)
private val SilverStar = Color(0xFFF2F5FF)

private fun DrawScope.drawCap() {
    val all = Size(CAP_UNITS_W + 4, CAP_UNITS_H + 4)

    // Its soft shadow on whatever it sits on.
    scale(1f, 0.22f, pivot = Offset(50f, 97f)) {
        drawCircle(
            radial(50f, 97f, 46f, 0f to Color.Black.copy(alpha = 0.30f), 1f to Color.Transparent),
            radius = 46f,
            center = Offset(50f, 97f),
        )
    }

    // Midnight-navy velvet party cone tilted gracefully toward the upper right tip.
    val tipX = 70f
    val tipY = 14f
    val cone = Path().apply {
        moveTo(14f, 80f)
        lineTo(tipX, tipY)
        lineTo(87f, 80f)
        cubicTo(64f, 91f, 38f, 91f, 14f, 80f)
        close()
    }
    drawPath(
        cone,
        linear(
            18f, 30f, 88f, 76f,
            0f to Color(0xFF3A357A),
            0.38f to Color(0xFF1F1D4C),
            0.78f to Color(0xFF121232),
            1f to Color(0xFF0A0A1E),
        ),
    )
    clipPath(cone) {
        // Subtle velvet highlight along the left edge.
        drawRect(radial(38f, 46f, 32f, 0f to Color(0x4D7B73FF), 1f to Color.Transparent), size = all)
        // Diagonal champagne-gold foil ribbons wrapping the party hat.
        val ribbonBrush = linear(14f, 0f, 88f, 0f, 0f to GoldShade, 0.45f to GoldLit, 1f to GoldMid)
        drawPath(
            Path().apply {
                moveTo(22f, 64f)
                cubicTo(42f, 72f, 62f, 62f, 78f, 44f)
            },
            ribbonBrush,
            style = Stroke(width = 5.4f, cap = StrokeCap.Round),
        )
        drawPath(
            Path().apply {
                moveTo(40f, 38f)
                cubicTo(54f, 45f, 68f, 37f, 77f, 24f)
            },
            ribbonBrush,
            style = Stroke(width = 4.2f, cap = StrokeCap.Round),
        )
        // Small rose-gold & silver confetti dots on the cone.
        drawCircle(RoseGold.copy(alpha = 0.9f), radius = 2.6f, center = Offset(34f, 52f))
        drawCircle(GoldLit.copy(alpha = 0.95f), radius = 2.2f, center = Offset(62f, 72f))
        drawCircle(SilverStar.copy(alpha = 0.85f), radius = 2.0f, center = Offset(48f, 64f))
        // Crisp 4-point sparkles on the velvet.
        sparkle(56f, 30f, 5.0f, GoldLit)
        sparkle(38f, 70f, 4.4f, GoldLit)
        sparkle(70f, 58f, 4.2f, SilverStar)
        // Brim shadow cast onto the lower cone.
        drawRect(linear(0f, 62f, 0f, 80f, 0f to Color.Transparent, 1f to Color(0x88000000)), size = all)
    }

    // Gold foil tinsel brim with soft curved sheen.
    val brim = Path().apply {
        moveTo(BRIM_L, BRIM_TOP_Y)
        cubicTo(36f, 79.33f, 64f, 79.33f, BRIM_R, BRIM_TOP_Y)
        cubicTo(98.5f, 71.5f, 98.5f, 87f, BRIM_R, BRIM_BOT_Y)
        cubicTo(64f, 98f, 36f, 98f, BRIM_L, BRIM_BOT_Y)
        cubicTo(1.5f, 87f, 1.5f, 71.5f, BRIM_L, BRIM_TOP_Y)
        close()
    }
    drawPath(brim, linear(BRIM_L, 70f, BRIM_R, 94f, 0f to GoldShade, 0.35f to GoldLit, 0.7f to GoldMid, 1f to GoldShade))
    val r = Random(2027)
    fun brimX(t: Float) = quad(t, BRIM_L, 50f, BRIM_R)
    fun brimTop(t: Float) = quad(t, BRIM_TOP_Y, BRIM_TOP_CTRL, BRIM_TOP_Y)
    fun brimBottom(t: Float) = quad(t, BRIM_BOT_Y, BRIM_BOT_CTRL, BRIM_BOT_Y)
    // Shimmering gold & rose-gold tinsel puffs along the brim.
    for (i in 0..28) {
        val t = i / 28f
        val px = brimX(t) + (r.nextFloat() - 0.5f) * 1.4f
        val py = brimTop(t) + (brimBottom(t) - brimTop(t)) * (0.18f + r.nextFloat() * 0.65f)
        val pr = 2.0f + r.nextFloat() * 1.8f
        val c = when {
            i % 7 == 0 -> RoseGold
            i % 3 == 0 -> GoldLit
            else -> GoldMid
        }
        drawCircle(
            radial(px - pr * 0.25f, py - pr * 0.25f, pr, 0f to Color.White.copy(alpha = 0.9f), 0.55f to c.copy(alpha = 0.85f), 1f to c.copy(alpha = 0f)),
            radius = pr,
            center = Offset(px, py),
        )
    }

    // Golden starburst pompom crowning the tip of the party hat.
    drawCircle(
        radial(tipX, tipY, 16f, 0f to GoldLit.copy(alpha = 0.55f), 0.55f to GoldMid.copy(alpha = 0.18f), 1f to Color.Transparent),
        radius = 16f,
        center = Offset(tipX, tipY),
    )
    for (k in 0 until 8) {
        val a = k * PI.toFloat() / 4f + 0.18f
        val len = if (k % 2 == 0) 11.5f else 7.2f
        drawLine(
            color = if (k % 2 == 0) GoldLit else GoldMid,
            start = Offset(tipX, tipY),
            end = Offset(tipX + cos(a) * len, tipY + sin(a) * len),
            strokeWidth = if (k % 2 == 0) 2.6f else 1.8f,
            cap = StrokeCap.Round,
        )
    }
    drawCircle(
        radial(tipX - 1.5f, tipY - 1.5f, 6.2f, 0f to Color.White, 0.55f to GoldLit, 1f to GoldMid),
        radius = 5.4f,
        center = Offset(tipX, tipY),
    )
}

/** A crisp 4-point celebration star sparkle. */
private fun DrawScope.sparkle(cx: Float, cy: Float, r: Float, color: Color) {
    val inner = r * 0.28f
    val path = Path().apply {
        moveTo(cx, cy - r)
        lineTo(cx + inner, cy - inner)
        lineTo(cx + r, cy)
        lineTo(cx + inner, cy + inner)
        lineTo(cx, cy + r)
        lineTo(cx - inner, cy + inner)
        lineTo(cx - r, cy)
        lineTo(cx - inner, cy - inner)
        close()
    }
    drawPath(path, color)
}

/* ------------------------------------------------------------------------ */

/** How long one flurry lasts, its last [SNOW_FADE] seconds fading out. */
private const val SNOW_SECONDS = 9f
private const val SNOW_FADE = 1.4f
private const val FLAKES = 72
/** The sprites' side, in px: big enough for the largest flake on a dense screen. */
private const val SPRITE_PX = 64

/**
 * A flurry of snow over [modifier]'s bounds, started each time [burst] changes
 * to a new non-zero value; zero is no snow.
 *
 * Built to sit over a page while a song is starting: nothing here recomposes
 * per frame. The clock is a float state read only in the draw phase, so a frame
 * is one redraw of this layer — FLAKES bitmap blits from two sprites painted
 * once, no allocation. When the flurry ends the layer leaves composition, and
 * touches pass straight through it while it runs.
 */
@Composable
fun Snowfall(burst: Int, modifier: Modifier = Modifier) {
    // Seconds into the flurry, or -1 when there is none.
    val clock = remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(burst) {
        if (burst == 0) return@LaunchedEffect
        val start = withFrameNanos { it }
        do {
            val t = (withFrameNanos { it } - start) / 1_000_000_000f
            clock.floatValue = t
        } while (t < SNOW_SECONDS)
        clock.floatValue = -1f
    }
    val snowing by remember { derivedStateOf { clock.floatValue >= 0f } }
    if (!snowing) return
    val flakes = remember(burst) { Flakes(Random(burst)) }
    Spacer(
        modifier
            .fillMaxSize()
            .drawWithCache { snow(flakes) { clock.floatValue } },
    )
}

/** Each flake's fixed character, as parallel arrays so a frame touches no objects. */
private class Flakes(r: Random) {
    val x = FloatArray(FLAKES)
    val delay = FloatArray(FLAKES)
    val size = FloatArray(FLAKES)
    val speed = FloatArray(FLAKES)
    val sway = FloatArray(FLAKES)
    val swayRate = FloatArray(FLAKES)
    val phase = FloatArray(FLAKES)
    val spin = FloatArray(FLAKES)
    val alpha = FloatArray(FLAKES)
    val crystal = BooleanArray(FLAKES)

    init {
        for (i in 0 until FLAKES) {
            // Mostly far, small and slow; a few near, big and quick.
            val depth = r.nextFloat().pow(1.4f)
            x[i] = r.nextFloat()
            delay[i] = r.nextFloat() * 2.6f
            crystal[i] = depth > 0.4f && r.nextFloat() < 0.75f
            size[i] = if (crystal[i]) 7f + depth * 11f else 3f + depth * 6f // dp
            speed[i] = 70f + depth * 150f + r.nextFloat() * 30f // dp / s
            sway[i] = 6f + r.nextFloat() * 18f // dp
            swayRate[i] = (0.25f + r.nextFloat() * 0.45f) * 2 * PI.toFloat()
            phase[i] = r.nextFloat() * 2 * PI.toFloat()
            spin[i] = (r.nextFloat() - 0.5f) * 90f // degrees / s
            alpha[i] = 0.55f + depth * 0.45f
        }
    }
}

private fun CacheDrawScope.snow(flakes: Flakes, time: () -> Float): DrawResult {
    val spriteSize = Size(SPRITE_PX.toFloat(), SPRITE_PX.toFloat())
    val soft = rasterize(spriteSize) { softFlake() }!!
    val star = rasterize(spriteSize) { crystalFlake() }!!
    val src = IntSize(SPRITE_PX, SPRITE_PX)
    val dp = density
    return onDrawBehind {
        val t = time()
        if (t < 0f) return@onDrawBehind
        val fade = ((SNOW_SECONDS - t) / SNOW_FADE).coerceIn(0f, 1f)
        val height = size.height
        for (i in 0 until FLAKES) {
            val local = t - flakes.delay[i]
            if (local < 0f) continue
            val side = flakes.size[i] * dp
            val cy = -side + local * flakes.speed[i] * dp
            if (cy - side > height) continue
            val cx = flakes.x[i] * size.width + sin(local * flakes.swayRate[i] + flakes.phase[i]) * flakes.sway[i] * dp
            val px = side.roundToInt().coerceAtLeast(1)
            val dst = IntOffset((cx - px / 2f).roundToInt(), (cy - px / 2f).roundToInt())
            val a = flakes.alpha[i] * fade
            if (flakes.crystal[i]) {
                rotate(flakes.spin[i] * local, pivot = Offset(cx, cy)) {
                    drawImage(star, IntOffset.Zero, src, dst, IntSize(px, px), alpha = a)
                }
            } else {
                drawImage(soft, IntOffset.Zero, src, dst, IntSize(px, px), alpha = a)
            }
        }
    }
}

/** A glowing golden/rose New Year sparkle. */
private fun DrawScope.softFlake() {
    val c = center
    drawCircle(
        Brush.radialGradient(
            0f to GoldLit,
            0.35f to RoseGold.copy(alpha = 0.78f),
            1f to Color.Transparent,
            center = c,
            radius = size.minDimension / 2,
        ),
        radius = size.minDimension / 2,
        center = c,
    )
}

/** A crisp 4-point champagne-gold New Year starburst. */
private fun DrawScope.crystalFlake() {
    val c = center
    val r = size.minDimension / 2
    drawCircle(
        Brush.radialGradient(
            0f to GoldLit.copy(alpha = 0.45f),
            1f to Color.Transparent,
            center = c,
            radius = r,
        ),
        radius = r,
        center = c,
    )
    sparkle(c.x, c.y, r * 0.85f, GoldLit)
    sparkle(c.x, c.y, r * 0.48f, Color.White)
}
