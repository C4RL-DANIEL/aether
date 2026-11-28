package dev.aether.ai.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aether.ai.data.Provider
import dev.aether.ai.data.Settings
import dev.aether.ai.data.UsageEntry
import dev.aether.ai.data.estimateCost
import dev.aether.ai.data.formatCost
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: Settings,
    accent: Accent,
    onApply: (Settings) -> Unit,
    onClose: () -> Unit,
    onClearAll: () -> Unit,
    memoryCount: Int = 0,
    onOpenMemory: () -> Unit = {},
    usage: UsageEntry = UsageEntry(),
    usageTotal: UsageEntry = UsageEntry(),
    hostNames: List<String> = emptyList(),
    syncing: Boolean = false,
    syncNote: String? = null,
    onSync: () -> Unit = {},
    approvalCount: Int = 0,
    onClearApprovals: () -> Unit = {},
) {
    var draft by remember { mutableStateOf(settings) }
    var showKey by remember { mutableStateOf(false) }
    var showRelayKey by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircleIcon(icon = { tint ->
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = tint, modifier = Modifier.size(19.dp))
                }, onClick = onClose)

                Spacer(Modifier.width(12.dp))

                Column(Modifier.weight(1f)) {
                    Text("Settings", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                    Text(
                        "${draft.provider.short} · ${draft.model}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextDim,
                    )
                }

                // The header is navigation only now. Save used to sit here,
                // competing with Back and out of reach at the end of a long form.
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                /* -------------------------------------------------- memory */

                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Panel)
                        .border(1.dp, Line, RoundedCornerShape(16.dp))
                        .bounceClick(onClick = onOpenMemory)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(9.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(accent.primary),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Memory", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text(
                            if (memoryCount == 0) {
                                "Nothing saved yet"
                            } else {
                                "$memoryCount fact${if (memoryCount == 1) "" else "s"} remembered"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextDim,
                        )
                    }
                    Text("\u203A", style = MaterialTheme.typography.titleMedium, color = TextDim)
                }

                /* ------------------------------------------------ provider */

                LabelWithRule("Provider")

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Provider.values().forEach { provider ->
                        ChoiceChip(
                            label = provider.short,
                            selected = draft.provider == provider,
                            accent = accent,
                        ) {
                            draft = draft.copy(
                                provider = provider,
                                baseUrl = provider.defaultBase,
                                model = provider.defaultModel,
                            )
                        }
                    }
                }

                Text(
                    text = draft.provider.keyHint.let {
                        if (draft.provider == Provider.LOCAL) "No key needed for a local server."
                        else "Key format: $it"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                )

                /* --------------------------------------------------- model */

                LabelWithRule("Model")

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    draft.provider.models.forEach { model ->
                        ChoiceChip(
                            label = model.substringAfterLast('/'),
                            selected = draft.model == model,
                            accent = accent,
                        ) { draft = draft.copy(model = model) }
                    }
                }

                SettingsField(
                    label = "Model id",
                    value = draft.model,
                    onValueChange = { draft = draft.copy(model = it) },
                    placeholder = draft.provider.defaultModel,
                    accent = accent,
                )

                /* ----------------------------------------------------- key */

                LabelWithRule("Credentials")

                SettingsField(
                    label = "API key",
                    value = draft.apiKey,
                    onValueChange = { draft = draft.copy(apiKey = it.trim()) },
                    placeholder = draft.provider.keyHint,
                    accent = accent,
                    secret = true,
                    showSecret = showKey,
                    onToggleSecret = { showKey = !showKey },
                )

                SettingsField(
                    label = "Base URL",
                    value = draft.baseUrl,
                    onValueChange = { draft = draft.copy(baseUrl = it.trim()) },
                    placeholder = "https://api.example.com/v1",
                    accent = accent,
                )

                /* ------------------------------------------------ behaviour */

                LabelWithRule("Behaviour")

                SettingsField(
                    label = "System prompt",
                    value = draft.systemPrompt,
                    onValueChange = { draft = draft.copy(systemPrompt = it) },
                    placeholder = "You are Aether…",
                    accent = accent,
                    minHeight = 96.dp,
                )

                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Temperature", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(Modifier.weight(1f))
                        Text(
                            String.format("%.2f", draft.temperature),
                            style = MaterialTheme.typography.labelLarge,
                            color = accent.primary,
                        )
                    }
                    Text(
                        "Lower is focused, higher is exploratory.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextDim,
                    )
                    Spacer(Modifier.height(6.dp))
                    AetherSlider(
                        value = draft.temperature,
                        range = 0f..2f,
                        accent = accent,
                        onValueChange = { draft = draft.copy(temperature = it) },
                    )
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Max reply length", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "${draft.maxTokens} tokens",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextDim,
                        )
                    }
                    Stepper(
                        value = draft.maxTokens,
                        step = 512,
                        min = 256,
                        max = 16384,
                        accent = accent,
                        onChange = { draft = draft.copy(maxTokens = it) },
                    )
                }

                ToggleRow(
                    title = "Stream replies",
                    subtitle = "Show words as they arrive",
                    checked = draft.streamReplies,
                    accent = accent,
                    onChange = { draft = draft.copy(streamReplies = it) },
                )

                ToggleRow(
                    title = "Compare two models",
                    subtitle = if (draft.compareEnabled) {
                        "One prompt, two answers side by side"
                    } else {
                        "One answer at a time"
                    },
                    checked = draft.compareEnabled,
                    accent = accent,
                    onChange = { draft = draft.copy(compareEnabled = it) },
                )

                if (draft.compareEnabled) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        draft.provider.models
                            .filter { it != draft.model }
                            .forEach { model ->
                                ChoiceChip(
                                    label = model.substringAfterLast('/'),
                                    selected = draft.compareModel == model,
                                    accent = accent,
                                ) { draft = draft.copy(compareModel = model) }
                            }
                    }
                    SettingsField(
                        label = "Second model",
                        value = draft.compareModel,
                        onValueChange = { draft = draft.copy(compareModel = it.trim()) },
                        placeholder = draft.provider.models.firstOrNull { it != draft.model }
                            ?: "model id",
                        accent = accent,
                    )
                }

                /* ------------------------------------------------- machine */

                LabelWithRule("Your machine")

                Text(
                    "Pair Aether with the same workspace you use for Aether Control. " +
                        "History syncs across your devices, and agents in this app can then run " +
                        "allow-listed actions on that machine — always after you approve them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                )

                SettingsField(
                    label = "Relay URL",
                    value = draft.relayUrl,
                    onValueChange = { draft = draft.copy(relayUrl = it.trim()) },
                    placeholder = Settings.DEFAULT_RELAY,
                    accent = accent,
                )

                SettingsField(
                    label = "Workspace key",
                    value = draft.workspaceKey,
                    onValueChange = { draft = draft.copy(workspaceKey = it.trim()) },
                    placeholder = "aeth_…",
                    accent = accent,
                    secret = true,
                    showSecret = showRelayKey,
                    onToggleSecret = { showRelayKey = !showRelayKey },
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AetherButton(
                        text = if (syncing) "Syncing…" else "Sync now",
                        onClick = onSync,
                        accent = accent,
                        tone = ButtonTone.Secondary,
                        size = ButtonSize.Compact,
                        loading = syncing,
                        // A sync with no key can only fail; don't offer it.
                        enabled = !syncing && draft.workspaceKey.isNotBlank(),
                    )
                    Text(
                        when {
                            hostNames.isEmpty() -> "No machine paired"
                            else -> hostNames.joinToString(", ")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextDim,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                syncNote?.let { note ->
                    Text(note, style = MaterialTheme.typography.bodyMedium, color = TextDim)
                }

                if (approvalCount > 0) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.03f))
                            .border(1.dp, Line, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "$approvalCount standing approval${if (approvalCount == 1) "" else "s"}",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                            )
                            Text(
                                "Actions an agent may run without asking, until they expire.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextDim,
                            )
                        }
                        AetherButton(
                            text = "Clear",
                            onClick = onClearApprovals,
                            accent = accent,
                            tone = ButtonTone.Ghost,
                            size = ButtonSize.Compact,
                        )
                    }
                }

                /* ---------------------------------------------------- look */

                LabelWithRule("Appearance")

                Row(verticalAlignment = Alignment.CenterVertically) {
                    draft.accent.let { name ->
                        val selected = accentFor(name)
                        Accents.forEach { option ->
                            Box(
                                Modifier
                                    .padding(end = 12.dp)
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(option.primary)
                                    .border(
                                        width = if (option.name == selected.name) 2.dp else 0.dp,
                                        color = if (option.name == selected.name) TextPrimary else Color.Transparent,
                                        shape = CircleShape,
                                    )
                                    .bounceClick { draft = draft.copy(accent = option.name) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (option.name == selected.name) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = Ink,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                ToggleRow(
                    title = "Animations",
                    subtitle = "Aurora, typing dots, entry transitions",
                    checked = draft.animations,
                    accent = accent,
                    onChange = { draft = draft.copy(animations = it) },
                )

                ToggleRow(
                    title = "Haptics",
                    subtitle = "Vibrate on send and stop",
                    checked = draft.haptics,
                    accent = accent,
                    onChange = { draft = draft.copy(haptics = it) },
                )

                /* ---------------------------------------------------- usage */

                LabelWithRule("Usage today")

                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Panel)
                        .border(1.dp, Line, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    UsageStat("Requests", usage.requests.toString(), accent, Modifier.weight(1f))
                    UsageStat("Tokens", usage.tokens.toString(), accent, Modifier.weight(1f))
                    UsageStat(
                        "Est. cost",
                        formatCost(estimateCost(draft.provider, draft.model, usage)),
                        accent,
                        Modifier.weight(1f),
                    )
                }

                Text(
                    "Counted on this device from what it sent and received, at public list prices. " +
                            "It is a guide, not a bill." +
                        if (usageTotal.requests > usage.requests) {
                            " ${usageTotal.requests} requests were made across every provider today."
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                )

                /* ---------------------------------------------------- data */

                LabelWithRule("Data")

                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF2A1016))
                        .border(1.dp, Danger.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .bounceClick { confirmClear = true }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = Danger, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (confirmClear) "Tap again to delete everything" else "Delete all conversations",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFFFFC9C9),
                        )
                        Text(
                            "Stored on this device only. Cannot be undone.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFB98A8A),
                        )
                    }
                }

                if (confirmClear) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Danger)
                            .bounceClick { onClearAll() }
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text("Delete all chats", color = Ink, fontWeight = FontWeight.SemiBold)
                    }
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    "Aether sends requests straight from this device to the provider you picked. " +
                        "Nothing passes through a server we run.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(30.dp))
            }

            // One primary action, pinned under the thumb where the form ends.
            SettingsActionBar(accent = accent, onSave = { onApply(draft) })
        }
    }
}

@Composable
private fun UsageStat(
    label: String,
    value: String,
    accent: Accent,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(
            label.uppercase(),
            fontSize = 9.sp,
            letterSpacing = 1.2.sp,
            color = TextDim,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = accent.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SettingsActionBar(accent: Accent, onSave: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Ink)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
        AetherButton(
            text = "Save changes",
            onClick = onSave,
            accent = accent,
            fillWidth = true,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/* ------------------------------------------------------------- controls */

@Composable
fun SettingsField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    accent: Accent,
    secret: Boolean = false,
    showSecret: Boolean = false,
    onToggleSecret: (() -> Unit)? = null,
    minHeight: androidx.compose.ui.unit.Dp = 0.dp,
) {
    Column {
        SectionLabel(label)
        Spacer(Modifier.height(7.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .border(1.dp, Line, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = if (minHeight > 0.dp) Alignment.Top else Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .then(if (minHeight > 0.dp) Modifier.heightIn(min = minHeight) else Modifier),
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyLarge,
                        color = TextDim.copy(alpha = 0.7f),
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                    cursorBrush = SolidColor(accent.primary),
                    singleLine = minHeight == 0.dp,
                    visualTransformation = if (secret && !showSecret) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (onToggleSecret != null) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .bounceClick(onClick = onToggleSecret),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (showSecret) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = "Toggle visibility",
                        tint = TextDim,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            if (secret) {
                Icon(Icons.Rounded.Key, contentDescription = null, tint = TextDim, modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
fun AetherSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Accent,
    onValueChange: (Float) -> Unit,
) {
    val span = range.endInclusive - range.start
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
    val animated by animateFloatAsState(fraction, Motion.snap(), label = "slider")

    Box(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .pointerInput(range) {
                detectTapGestures { offset ->
                    val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onValueChange(range.start + f * span)
                }
            }
            .pointerInput(range) {
                detectHorizontalDragGestures { change, _ ->
                    val f = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onValueChange(range.start + f * span)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.fillMaxWidth().height(38.dp)) {
            val cy = size.height / 2f
            val trackHeight = 6.dp.toPx()
            drawRoundRect(
                color = Color.White.copy(alpha = 0.08f),
                topLeft = Offset(0f, cy - trackHeight / 2f),
                size = androidx.compose.ui.geometry.Size(size.width, trackHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight),
            )
            drawRoundRect(
                color = accent.primary,
                topLeft = Offset(0f, cy - trackHeight / 2f),
                size = androidx.compose.ui.geometry.Size(size.width * animated, trackHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight),
            )
            val thumbX = (size.width * animated).coerceIn(10.dp.toPx(), size.width - 10.dp.toPx())
            drawCircle(Color.White, radius = 9.dp.toPx(), center = Offset(thumbX, cy))
            drawCircle(
                color = accent.primary.copy(alpha = 0.35f),
                radius = 14.dp.toPx(),
                center = Offset(thumbX, cy),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    }
}

@Composable
fun Stepper(
    value: Int,
    step: Int,
    min: Int,
    max: Int,
    accent: Accent,
    onChange: (Int) -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, Line, RoundedCornerShape(14.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .bounceClick { onChange((value - step).coerceAtLeast(min)) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Remove, contentDescription = "Decrease", tint = TextMuted, modifier = Modifier.size(17.dp))
        }
        Text(
            value.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = accent.primary,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Box(
            Modifier
                .size(40.dp)
                .bounceClick { onChange((value + step).coerceAtMost(max)) },
            contentAlignment = Alignment.Center,
        ) {
            Text("+", fontSize = 18.sp, color = TextMuted)
        }
    }
}

@Composable
fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Accent,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .bounceClick { onChange(!checked) }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextDim)
        }
        AetherSwitch(checked = checked, accent = accent)
    }
}

@Composable
fun AetherSwitch(checked: Boolean, accent: Accent) {
    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = Motion.snap(),
        label = "switch",
    )
    Box(
        Modifier
            .width(46.dp)
            .height(27.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.08f)),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(50))
                .background(accent.primary.copy(alpha = progress)),
        )
        Box(
            Modifier
                .padding(3.dp)
                .size(21.dp)
                .offset(x = (progress * 19).dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}
