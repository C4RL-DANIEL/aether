package dev.aether.control.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun Gauge(
    label: String,
    percent: Float,
    accent: Accent,
    modifier: Modifier = Modifier,
    size: Dp? = null,
    detail: String? = null,
) {
    val animated by animateFloatAsState(
        targetValue = percent.coerceIn(0f, 100f),
        animationSpec = Motion.meter(),
        label = "gauge",
    )
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        ProgressRing(
            fraction = animated / 100f,
            accent = accent,
            // Fixed dp overflows a 320dp phone when three sit side by side, so the
            // default is to fill whatever width the caller gives us.
            modifier = if (size != null) {
                Modifier.size(size)
            } else {
                Modifier.fillMaxWidth().aspectRatio(1f)
            },
            stroke = 8.dp,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = animated.toInt().toString(),
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary,
                )
                Text(
                    text = "%",
                    fontSize = 10.sp,
                    color = TextDim,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = TextDim)
        if (detail != null) {
            Text(detail, fontSize = 11.sp, color = TextMuted)
        }
    }
}

@Composable
fun Sparkline(
    values: List<Float>,
    accent: Accent,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        if (values.size < 2) {
            drawLine(
                color = Color.White.copy(alpha = 0.12f),
                start = Offset(0f, size.height / 2f),
                end = Offset(size.width, size.height / 2f),
                strokeWidth = 2f,
            )
            return@Canvas
        }

        val stepX = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { index, value ->
            val x = index * stepX
            val y = size.height - (value.coerceIn(0f, 100f) / 100f) * size.height
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        val fill = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }

        // Flat fill, solid stroke: the line is the data, not decoration.
        drawPath(path = fill, color = accent.primary.copy(alpha = 0.14f))
        drawPath(
            path = path,
            color = accent.primary,
            style = Stroke(width = 2.5f, cap = StrokeCap.Round),
        )
    }
}

@Composable
fun TransportButton(
    icon: ImageVector,
    label: String,
    accent: Accent,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    // The tile primitive from the shared button file: one tone, one press
    // response, one corner radius, in both apps.
    AetherTile(
        label = label,
        onClick = onClick,
        modifier = modifier,
        accent = accent,
        tone = if (primary) ButtonTone.Primary else ButtonTone.Secondary,
        corner = 20.dp,
        icon = {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (primary) Ink else TextPrimary,
                modifier = Modifier.size(if (primary) 30.dp else 24.dp),
            )
        },
    )
}

@Composable
fun ActionTile(
    id: String,
    label: String,
    accent: Accent,
    running: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    AetherTile(
        label = label,
        onClick = onClick,
        modifier = modifier,
        accent = accent,
        tone = if (running) ButtonTone.Tinted else ButtonTone.Secondary,
        corner = 16.dp,
        caption = id,
        icon = {
            PulseDot(if (running) accent.secondary else accent.primary, size = 6.dp, animated = running)
        },
    )
}

@Composable
fun PageHeader(title: String, subtitle: String, accent: Accent) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(accent.primary),
            )
            Spacer(Modifier.width(7.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextDim)
        }
    }
}

@Composable
fun MetricRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The label yields to the value instead of pushing it off screen when a
        // long host string or path is shown.
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = TextMuted,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SectionCard(
    title: String,
    accent: Accent,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    GlassCard(modifier = modifier.fillMaxWidth(), accent = accent, padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Spacer(Modifier.weight(1f))
            if (trailing != null) {
                Text(trailing, style = MaterialTheme.typography.labelSmall, color = TextDim)
            }
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/* --------------------------------------------------------------- format */

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "—"
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    val rounded = if (value >= 100) value.toInt().toString() else String.format("%.1f", value)
    return "$rounded ${units[index]}"
}

fun formatDuration(seconds: Long): String {
    val days = seconds / 86400
    val hours = (seconds % 86400) / 3600
    val minutes = (seconds % 3600) / 60
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

fun timeAgo(at: Long): String {
    if (at <= 0) return "—"
    val delta = System.currentTimeMillis() - at
    return when {
        delta < 60_000 -> "now"
        delta < 3_600_000 -> "${delta / 60_000}m"
        delta < 86_400_000 -> "${delta / 3_600_000}h"
        else -> "${delta / 86_400_000}d"
    }
}

/** Empty-state block used by pages that need a live connection first. */
@Composable
fun NeedConnection(message: String, accent: Accent, onConnect: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "Not connected",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
            Spacer(Modifier.height(18.dp))
            NeonButton(text = "Connect", accent = accent, onClick = onConnect)
        }
    }
}
