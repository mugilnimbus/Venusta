package com.venusta.app.ui

import android.graphics.BlurMaskFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.venusta.app.ui.theme.VenustaVisuals
import kotlin.math.hypot

/**
 * The assistant page opens as an aurora ripple that spreads from the message bar, and closes back into it.
 * [progress] runs from 0 (only the bar's centre) to 1 (the whole page). The ripple's edge glows in the
 * accent colours and fades as it reaches the corners.
 */
fun Modifier.auroraReveal(progress: Float, origin: (width: Float, height: Float) -> Offset): Modifier = composed {
    val accents = VenustaVisuals.accents
    val start = accents.gradientStart
    val end = accents.gradientEnd
    drawWithContent {
        val scope = this
        if (progress >= 1f) { drawContent(); return@drawWithContent }
        val centre = origin(size.width, size.height)
        val reach = maxOf(
            hypot(centre.x, centre.y), hypot(size.width - centre.x, centre.y),
            hypot(centre.x, size.height - centre.y), hypot(size.width - centre.x, size.height - centre.y)
        )
        val radius = reach * progress
        val circle = Path().apply { addOval(androidx.compose.ui.geometry.Rect(centre, radius)) }
        clipPath(circle) { scope.drawContent() }
        // The glowing edge of the ripple: a soft band and a bright line, both fading as the ripple grows.
        val fade = (1f - progress).coerceIn(0f, 1f)
        val band = 46.dp.toPx() * (0.4f + progress)
        drawCircle(
            Brush.radialGradient(
                0f to Color.Transparent,
                ((radius - band) / maxOf(radius, 1f)).coerceIn(0f, 1f) to Color.Transparent,
                1f to end.copy(alpha = .55f * fade),
                radius = maxOf(radius, 1f), center = centre
            ),
            radius = radius, center = centre
        )
        drawCircle(
            Brush.sweepGradient(listOf(start, end, start), centre),
            radius = radius, center = centre, alpha = .9f * fade,
            style = Stroke(2.5.dp.toPx())
        )
    }
}

/**
 * A light that travels around the message bar's edge while the assistant listens or thinks, in the accent
 * colours, with a soft glow outside. [energy] (0 to 1, such as the voice level) makes it brighter and wider.
 * When not [active], the edge is the plain gradient border.
 */
@Composable
fun Modifier.auroraEdge(cornerRadius: Dp, active: Boolean, energy: Float = 0f): Modifier {
    val accents = VenustaVisuals.accents
    val strength by animateFloatAsState(if (active) 1f else 0f, tween(420), label = "edge strength")
    val lift by animateFloatAsState(energy.coerceIn(0f, 1f), spring(dampingRatio = .6f, stiffness = 380f), label = "edge energy")
    val spin = rememberInfiniteTransition(label = "edge spin")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(2_600, easing = LinearEasing), RepeatMode.Restart), label = "edge angle")
    val start = accents.gradientStart
    val end = accents.gradientEnd
    return this.drawWithContent {
        drawContent()
        val corner = cornerRadius.toPx()
        val outline = Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, corner, corner))
        }
        // The resting border.
        drawPath(outline, Brush.linearGradient(listOf(start.copy(alpha = .9f), end.copy(alpha = .9f))), alpha = 1f - strength * .7f, style = Stroke(1.5.dp.toPx()))
        if (strength <= 0.01f) return@drawWithContent
        val cx = size.width / 2
        val cy = size.height / 2
        val clear = Color.Transparent.toArgb()
        val colours = intArrayOf(clear, start.toArgb(), end.toArgb(), Color.White.copy(alpha = .9f).toArgb(), clear, clear, end.toArgb(), clear)
        val stops = floatArrayOf(0f, .12f, .26f, .32f, .42f, .58f, .78f, 1f)
        val shader = SweepGradient(cx, cy, colours, stops).apply { setLocalMatrix(Matrix().apply { setRotate(angle, cx, cy) }) }
        val width = (1.8f + 2.2f * lift).dp.toPx()
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val path = outline.asAndroidPath()
            // Outer glow, outside the bar only.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.shader = shader
                    style = Paint.Style.STROKE
                    strokeWidth = width * 3
                    alpha = (255 * strength * (.55f + .45f * lift)).toInt()
                    maskFilter = BlurMaskFilter((10f + 14f * lift).dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                }
                native.save()
                native.clipOutPath(path)
                native.drawPath(path, glow)
                native.restore()
            }
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.shader = shader
                style = Paint.Style.STROKE
                strokeWidth = width
                alpha = (255 * strength).toInt()
            }
            native.drawPath(path, line)
        }
    }
}
