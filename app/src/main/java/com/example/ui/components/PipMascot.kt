package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Lightweight Canvas-drawn geometric manta ray companion ("Pip").
 * Automatically freezes its gentle glide when liteMode is enabled
 * to spare CPU and battery on Helio A20 / PowerVR GE8300 phones.
 */
@Composable
fun PipMascot(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    liteMode: Boolean = true,
    isActive: Boolean = false
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary

    val phase = if (!liteMode || isActive) {
        val transition = rememberInfiniteTransition(label = "pip_glide")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (isActive) 900 else 2600,
                    easing = FastOutSlowInEasing
                ),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pip_phase"
        )
        anim
    } else {
        0.35f
    }

    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f + (phase - 0.5f) * h * 0.08f
        val wingFlex = phase * h * 0.06f

        if (isActive) {
            drawCircle(
                color = primary.copy(alpha = 0.22f + phase * 0.14f),
                radius = minOf(w, h) * 0.48f,
                center = Offset(cx, cy)
            )
        }

        val wingPath = Path().apply {
            moveTo(cx, cy - h * 0.30f)
            cubicTo(
                cx + w * 0.18f, cy - h * 0.16f,
                cx + w * 0.38f, cy - h * 0.08f + wingFlex,
                cx + w * 0.44f, cy + h * 0.05f + wingFlex
            )
            cubicTo(
                cx + w * 0.24f, cy + h * 0.08f,
                cx + w * 0.12f, cy + h * 0.18f,
                cx, cy + h * 0.27f
            )
            lineTo(cx, cy + h * 0.42f)
            lineTo(cx - w * 0.02f, cy + h * 0.27f)
            cubicTo(
                cx - w * 0.12f, cy + h * 0.18f,
                cx - w * 0.24f, cy + h * 0.08f,
                cx - w * 0.44f, cy + h * 0.05f + wingFlex
            )
            cubicTo(
                cx - w * 0.38f, cy - h * 0.08f + wingFlex,
                cx - w * 0.18f, cy - h * 0.16f,
                cx, cy - h * 0.30f
            )
            close()
        }

        drawPath(
            path = wingPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    if (isActive) tertiary else primary,
                    secondary
                )
            )
        )
        drawPath(
            path = wingPath,
            color = primary.copy(alpha = 0.9f),
            style = Stroke(width = w * 0.035f, cap = StrokeCap.Round)
        )

        // Minimalist twin cephalic fins
        drawLine(
            color = primary,
            start = Offset(cx - w * 0.06f, cy - h * 0.26f),
            end = Offset(cx - w * 0.10f, cy - h * 0.38f),
            strokeWidth = w * 0.045f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = primary,
            start = Offset(cx + w * 0.06f, cy - h * 0.26f),
            end = Offset(cx + w * 0.10f, cy - h * 0.38f),
            strokeWidth = w * 0.045f,
            cap = StrokeCap.Round
        )
    }
}
