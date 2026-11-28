package dev.aether.control.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The button system.
 *
 * Every tappable thing that has a label, an icon or a destructive effect comes
 * from this file. Screens choose a *tone* and a *size*; they never pick a
 * background, a radius or a height themselves. That is what was missing: the
 * app had labels inside hand-built boxes, so `Save` in a header, `Start a
 * session` inside a card and a `+` in the top bar were three different objects
 * with three different weights.
 *
 * The rules, in the order they matter:
 *
 *  1. One [ButtonTone.Primary] per screen. It is the action the screen exists
 *     for ("Send", "Save changes", "Connect"). If two compete, one of them is
 *     actually secondary navigation.
 *  2. Chrome is an icon button, not a labeled one: History, Close, Back, New
 *     chat. Labels in the top bar are what made it feel like a toolbar instead
 *     of a chat.
 *  3. [ButtonTone.Tinted] marks the *current mode* (an active agent), never an
 *     action. It reads as state, not as "tap me".
 *  4. [ButtonTone.Destructive] is used once, at the end of a flow, after a
 *     confirmation step. It never sits next to the primary action.
 *  5. Anything that is navigation stays [ButtonTone.Ghost]/[ButtonTone.Quiet];
 *     a screen should not look like it has four primary buttons.
 *
 * Sizes: [ButtonSize.Regular] is a 48dp thumb target for a screen's main
 * actions. [ButtonSize.Compact] is a 40dp target for rows and inline actions.
 * Icon buttons are 40dp for chrome, 46dp for a composer's send control.
 *
 * Motion and press feedback come from [Motion] through `bounceClick`, so a
 * button, a card and a chip all give under the finger by the same amount.
 */
enum class ButtonTone {
    /** The one action a screen exists for. Filled with the accent. */
    Primary,

    /** A real action, but not the main one. Outlined, quiet surface. */
    Secondary,

    /** Navigation or a low-emphasis action. Transparent until pressed. */
    Ghost,

    /** Inline utility (attach, dismiss, stepper). Barely visible at rest. */
    Quiet,

    /** Marks the active mode. Accent tint, accent text. Not a call to action. */
    Tinted,

    /** Irreversible. Always after a confirmation, never beside Primary. */
    Destructive,
}

enum class ButtonSize(val minHeight: Dp, val horizontal: Dp, val corner: Dp) {
    /** A screen's primary actions: a comfortable 48dp target. */
    Regular(48.dp, 20.dp, 16.dp),

    /** Rows, chips and inline actions: 40dp, tighter radius. */
    Compact(40.dp, 14.dp, 12.dp),
}

/** The labeled button every screen shares. */
@Composable
fun AetherButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Accent = DefaultAccent,
    tone: ButtonTone = ButtonTone.Primary,
    size: ButtonSize = ButtonSize.Regular,
    enabled: Boolean = true,
    loading: Boolean = false,
    fillWidth: Boolean = false,
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(size.corner)
    Row(
        modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            // min height, not fixed: at a 2x font scale a 48dp box clips the label.
            .heightIn(min = size.minHeight)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(shape)
            .background(toneFill(tone, accent))
            .then(
                if (tone == ButtonTone.Secondary || tone == ButtonTone.Ghost) {
                    Modifier.border(1.dp, Line, shape)
                } else {
                    Modifier
                },
            )
            .bounceClick(enabled = enabled && !loading, onClick = onClick)
            .padding(horizontal = size.horizontal, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = toneContent(tone, accent),
            )
            Spacer(Modifier.width(8.dp))
        } else if (leading != null) {
            leading()
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = toneContent(tone, accent),
            maxLines = 1,
        )
    }
}

/** Circular chrome: back, close, history, new chat, attach, send. */
@Composable
fun AetherIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Accent = DefaultAccent,
    tone: ButtonTone = ButtonTone.Quiet,
    size: Dp = 40.dp,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .clip(CircleShape)
            .background(toneFill(tone, accent))
            .then(
                if (tone == ButtonTone.Quiet) Modifier.border(1.dp, Line, CircleShape) else Modifier,
            )
            .bounceClick(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * Icon-button overload for the common case. The icon is sized from the button
 * so call sites stop hard-coding 17dp/18dp/19dp and drifting apart.
 */
@Composable
fun AetherIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Accent = DefaultAccent,
    tone: ButtonTone = ButtonTone.Quiet,
    size: Dp = 40.dp,
    enabled: Boolean = true,
) {
    AetherIconButton(
        onClick = onClick,
        modifier = modifier,
        accent = accent,
        tone = tone,
        size = size,
        enabled = enabled,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = toneContent(tone, accent),
            modifier = Modifier.size(size * 0.47f),
        )
    }
}

/* ------------------------------------------------------------------ tokens */

internal fun toneFill(tone: ButtonTone, accent: Accent): Color = when (tone) {
    ButtonTone.Primary -> accent.primary
    ButtonTone.Secondary -> Color.White.copy(alpha = 0.06f)
    ButtonTone.Ghost -> Color.Transparent
    ButtonTone.Quiet -> Color.White.copy(alpha = 0.045f)
    ButtonTone.Tinted -> accent.primary.copy(alpha = 0.14f)
    ButtonTone.Destructive -> Danger.copy(alpha = 0.14f)
}

internal fun toneContent(tone: ButtonTone, accent: Accent): Color = when (tone) {
    ButtonTone.Primary -> Ink
    ButtonTone.Secondary -> TextPrimary
    ButtonTone.Ghost -> accent.primary
    ButtonTone.Quiet -> TextMuted
    ButtonTone.Tinted -> accent.primary
    ButtonTone.Destructive -> Danger
}

/**
 * A square-ish tile: icon above a label, used for transport controls on the
 * phone and action tiles on the panel. It shares the tones with [AetherButton]
 * so a "play" tile and a "connect" button are visibly the same family.
 */
@Composable
fun AetherTile(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Accent = DefaultAccent,
    tone: ButtonTone = ButtonTone.Secondary,
    corner: Dp = 18.dp,
    caption: String? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(corner)
    Column(
        modifier
            .clip(shape)
            .background(toneFill(tone, accent))
            .then(
                if (tone == ButtonTone.Secondary || tone == ButtonTone.Ghost) {
                    Modifier.border(1.dp, Line, shape)
                } else {
                    Modifier
                },
            )
            .bounceClick(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            icon()
            Spacer(Modifier.height(7.dp))
        }
        Text(
            text = label,
            fontSize = 11.sp,
            color = toneContent(tone, accent),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        if (caption != null) {
            Text(
                text = caption,
                fontSize = 9.sp,
                color = toneContent(tone, accent).copy(alpha = 0.62f),
                maxLines = 1,
            )
        }
    }
}
