package dev.aether.control.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aether.control.R

/* ------------------------------------------------------------------ colour */

// Warm graphite. The previous look was cool cyan/violet glass; this one is
// paper-and-ink: near-black with a warm off-white, amber and lime.
val Ink = Color(0xFF08090C)
val InkDeep = Color(0xFF060709)
val Panel = Color(0xFF101217)
val PanelHigh = Color(0xFF171A21)
val Line = Color(0x17F5F1E8)
val LineBright = Color(0x2EF5F1E8)
val TextPrimary = Color(0xFFF5F1E8)
val TextMuted = Color(0xFFA8A296)
val TextDim = Color(0xFF6E695F)
val Danger = Color(0xFFFF6B6B)
val Success = Color(0xFF9BE564)

@Immutable
data class Accent(
    val name: String,
    val primary: Color,
    val secondary: Color,
)

val Accents = listOf(
    Accent("Amber", Color(0xFFFFB454), Color(0xFFFF7A6B)),
    Accent("Lime", Color(0xFF9BE564), Color(0xFF5EEAD4)),
    Accent("Ice", Color(0xFF8AD8FF), Color(0xFF6EF3FF)),
    Accent("Rose", Color(0xFFFF8FB1), Color(0xFFC084FC)),
    Accent("Mono", Color(0xFFE8E4DA), Color(0xFF9AA3B2)),
)

val DefaultAccent = Accents.first()

fun accentFor(name: String?): Accent =
    Accents.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DefaultAccent

/* -------------------------------------------------------------------- type */

val DisplayFont = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold),
)

val CodeFont = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))

private val AetherType = Typography(
    displaySmall = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = (-1).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.6).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 15.5.sp,
        lineHeight = 23.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        letterSpacing = 1.6.sp,
    ),
)

private val AetherShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

@Composable
fun AetherControlTheme(accent: Accent = DefaultAccent, content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = accent.primary,
        onPrimary = Ink,
        secondary = accent.secondary,
        onSecondary = Ink,
        tertiary = accent.primary,
        background = Ink,
        onBackground = TextPrimary,
        surface = Panel,
        onSurface = TextPrimary,
        surfaceVariant = PanelHigh,
        onSurfaceVariant = TextMuted,
        outline = LineBright,
        error = Danger,
        onError = Ink,
    )

    MaterialTheme(
        colorScheme = scheme,
        typography = AetherType,
        shapes = AetherShapes,
        content = content,
    )
}
