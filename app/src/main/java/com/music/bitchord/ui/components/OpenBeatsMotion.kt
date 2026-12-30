package com.music.bitchord.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings

/**
 * Subtle, GPU-only spring press feedback for interactive OpenBeats controls
 * layered over BitChord's existing layout and component geometry.
 *
 * Strictly preserves component shape, bounds, and click semantics.
 * Honors [AppSettings.reduceAnimation].
 */
@Composable
fun Modifier.openBeatsBounce(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
): Modifier {
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reduceAnimation) pressedScale else 1f,
        animationSpec = if (reduceAnimation) {
            snap()
        } else {
            spring(
                dampingRatio = 0.62f,
                stiffness = Spring.StiffnessMedium,
            )
        },
        label = "openBeatsBounce",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Subtle translucent glass overlay that strictly preserves the caller's exact
 * [shape] (never converts buttons/cards into pills or alters corner radii).
 *
 * Uses lightweight tint + hairline border + directional rim highlight when
 * Liquid Glass is active, avoiding extra offscreen backdrop passes on cards.
 */
@Composable
fun Modifier.openBeatsGlassCard(
    shape: CornerBasedShape,
    baseColor: Color = MaterialTheme.colorScheme.surfaceVariant,
): Modifier {
    val useGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val fill = when {
        !useGlass || reduceDynamicBlur -> baseColor
        isLight -> Color.White.copy(alpha = 0.68f)
        else -> baseColor.copy(alpha = 0.72f)
    }
    val borderColor = when {
        !useGlass || reduceDynamicBlur -> Color.Transparent
        isLight -> Color.Black.copy(alpha = 0.06f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    return background(fill, shape)
        .then(
            if (useGlass && !reduceDynamicBlur) {
                border(0.5.dp, borderColor, shape).liquidGlassRim(shape)
            } else {
                this
            },
        )
}

/**
 * Apple-style 12-spoke fading activity spinner (matching iOS UIActivityIndicatorView).
 * Used for update checks, buffering, and background loading rows.
 */
@Composable
fun AppleActivitySpinner(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "appleSpinner")
    val step by if (reduceAnimation) {
        androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    } else {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 12f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                animation = androidx.compose.animation.core.tween(
                    durationMillis = 900,
                    easing = androidx.compose.animation.core.LinearEasing,
                ),
            ),
            label = "appleSpinnerStep",
        )
    }
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val count = 12
        val activeIndex = step.toInt() % count
        val radius = size.minDimension / 2f
        val inner = radius * 0.48f
        val outer = radius * 0.94f
        val strokeW = radius * 0.17f
        for (i in 0 until count) {
            val angleDeg = i * 30.0
            val angleRad = Math.toRadians(angleDeg)
            val distance = (activeIndex - i + count) % count
            val alpha = when (distance) {
                0 -> 1.0f
                1 -> 0.82f
                2 -> 0.66f
                3 -> 0.52f
                4 -> 0.40f
                else -> 0.20f
            }
            val start = androidx.compose.ui.geometry.Offset(
                x = center.x + (inner * kotlin.math.cos(angleRad)).toFloat(),
                y = center.y + (inner * kotlin.math.sin(angleRad)).toFloat(),
            )
            val end = androidx.compose.ui.geometry.Offset(
                x = center.x + (outer * kotlin.math.cos(angleRad)).toFloat(),
                y = center.y + (outer * kotlin.math.sin(angleRad)).toFloat(),
            )
            drawLine(
                color = color.copy(alpha = alpha),
                start = start,
                end = end,
                strokeWidth = strokeW,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }
    }
}
