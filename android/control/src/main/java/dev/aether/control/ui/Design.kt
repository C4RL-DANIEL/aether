package dev.aether.control.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ---------------------------------------------------------------- surface */

/**
 * Slow drifting colour field behind everything. Drawn on a Canvas rather than
 * composed boxes so the whole background is one draw pass.
 */
@Composable
fun AuroraBackground(
    accent: Accent,
    animated: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    // Flat ink, no colour wash. The only thing that moves is a slow breath in
    // the accent grid, and only while animations are on.
    val breath = if (animated) {
        val transition = rememberInfiniteTransition(label = "grid")
        transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(Motion.GRID_MS), RepeatMode.Reverse),
            label = "breath",
        ).value
    } else {
        1f
    }

    Box(modifier.fillMaxSize().background(Ink)) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Ink)

            val w = size.width
            val h = size.height

            // faint engineering grid
            val step = 72f
            var x = 0f
            while (x < w) {
                drawLine(accent.primary.copy(alpha = 0.05f * breath), Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                x += step
            }
            var y = 0f
            while (y < h) {
                drawLine(Color.White.copy(alpha = 0.02f * breath), Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                y += step
            }
        }
        content()
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    accent: Accent = DefaultAccent,
    corner: Dp = 24.dp,
    padding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    Column(
        modifier
            .clip(shape)
            .background(Panel.copy(alpha = 0.82f))
            .border(width = 1.dp, color = accent.primary.copy(alpha = 0.16f), shape = shape)
            .padding(padding),
        content = content,
    )
}

/* ---------------------------------------------------------------- controls */

fun Modifier.bounceClick(
    enabled: Boolean = true,
    // Full-screen surfaces (a sheet, a dimming backdrop) opt out of the press
    // state: shrinking a whole drawer because a finger landed on it is noise.
    press: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val held by interaction.collectIsPressedAsState()
    // Shared press state: every tappable surface in the app gives by the same
    // amount, at the same speed, so none of them feel like a different app.
    // One animation drives both scale and dim, so they can never disagree.
    val pressProgress by animateFloatAsState(
        targetValue = if (press && held) 1f else 0f,
        animationSpec = Motion.press(),
        label = "press",
    )
    graphicsLayer {
        val scale = 1f - (1f - Motion.PRESS_SCALE) * pressProgress
        scaleX = scale
        scaleY = scale
        alpha = 1f - (1f - Motion.PRESS_ALPHA) * pressProgress
    }.clickable(
        interactionSource = interaction,
        indication = null,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
fun NeonButton(
    text: String,
    accent: Accent,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (@Composable RowScope.() -> Unit)? = null,
    onClick: () -> Unit,
) {
    // One button system for both apps: this is the same composable the chat app
    // calls, so the panel no longer builds its own accent rectangle.
    AetherButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        accent = accent,
        enabled = enabled,
        leading = icon,
    )
}

@Composable
fun GhostButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = TextPrimary,
    onClick: () -> Unit,
) {
    AetherButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        tone = if (tint == Danger) ButtonTone.Destructive else ButtonTone.Secondary,
        size = ButtonSize.Compact,
        enabled = enabled,
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, color: Color = TextDim) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        color = color,
    )
}

@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    accent: Accent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            .background(
                if (selected) accent.primary else Color.White.copy(alpha = 0.05f),
            )
            .border(1.dp, if (selected) Color.Transparent else Line, shape)
            .bounceClick(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) Ink else TextMuted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/* -------------------------------------------------------------- indicators */

@Composable
fun PulseDot(color: Color, size: Dp = 8.dp, animated: Boolean = true) {
    val scale = if (animated) {
        val transition = rememberInfiniteTransition(label = "pulse")
        transition.animateFloat(
            initialValue = 0.75f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(tween(Motion.PULSE_MS), RepeatMode.Reverse),
            label = "scale",
        ).value
    } else {
        1f
    }
    Box(
        Modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (animated) 0.6f + (scale - 0.75f) * 0.6f else 1f
            }
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun ThinProgress(
    fraction: Float,
    accent: Accent,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
) {
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = Motion.meter(),
        label = "progress",
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.07f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(animated)
                .height(height)
                .clip(RoundedCornerShape(50))
                .background(accent.primary),
        )
    }
}

/** Circular progress ring used by the control panel and settings summaries. */
@Composable
fun ProgressRing(
    fraction: Float,
    accent: Accent,
    modifier: Modifier = Modifier,
    stroke: Dp = 9.dp,
    track: Color = Color.White.copy(alpha = 0.07f),
    content: @Composable () -> Unit = {},
) {
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = Motion.meter(),
        label = "ring",
    )
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val inset = stroke.toPx() / 2f
            val arcSize = androidx.compose.ui.geometry.Size(
                size.width - stroke.toPx(),
                size.height - stroke.toPx(),
            )
            drawArc(
                color = track,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = accent.primary,
                startAngle = -90f,
                sweepAngle = 360f * animated,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke.toPx(), cap = StrokeCap.Round),
            )
        }
        content()
    }
}

/** Uppercase micro-label with a hairline that fades out to the right. */
@Composable
fun LabelWithRule(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(text)
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.10f)),
        )
    }
}

@Composable
fun StatPill(label: String, value: String, accent: Accent, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, Line, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(label.uppercase(), fontSize = 9.sp, letterSpacing = 1.4.sp, color = TextDim, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.labelLarge, color = accent.primary)
    }
}
