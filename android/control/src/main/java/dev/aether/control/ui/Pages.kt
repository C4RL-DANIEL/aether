package dev.aether.control.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aether.control.CommandEntry
import dev.aether.control.ControlState
import dev.aether.control.Mode
import dev.aether.control.net.HostAction
import dev.aether.control.net.ProcRow

/* ------------------------------------------------------------- overview */

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OverviewPage(
    state: ControlState,
    accent: Accent,
    onAction: (HostAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val stats = state.stats
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader(
            title = stats.host,
            subtitle = "${stats.platform}/${stats.arch} · kernel ${stats.release}",
            accent = accent,
        )

        GlassCard(accent = accent, padding = 18.dp) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Gauge("CPU", stats.cpuPercent, accent, modifier = Modifier.weight(1f))
                Gauge("Memory", stats.memoryPercent, accent, modifier = Modifier.weight(1f))
                Gauge("Disk", stats.diskPercent ?: 0f, accent, modifier = Modifier.weight(1f))
            }
        }

        GlassCard(accent = accent, padding = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("CPU history", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(Modifier.weight(1f))
                Text(
                    "${state.cpuHistory.size} samples",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextDim,
                )
            }
            Spacer(Modifier.height(10.dp))
            Sparkline(
                values = state.cpuHistory,
                accent = accent,
                modifier = Modifier.fillMaxWidth().height(84.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("0%", fontSize = 9.sp, color = TextDim)
                Text(
                    stats.load.joinToString("  ") { String.format("%.2f", it) }.ifBlank { "—" },
                    fontSize = 9.sp,
                    color = TextDim,
                )
                Text("100%", fontSize = 9.sp, color = TextDim)
            }
        }

        SectionCard("System", accent, trailing = "agent v${stats.agentVersion}") {
            MetricRow("Uptime", formatDuration(stats.uptimeSeconds))
            MetricRow("Cores", stats.cpuCores.toString())
            MetricRow("Memory", "${formatBytes(stats.memoryUsed)} / ${formatBytes(stats.memoryTotal)}")
            MetricRow("Disk", "${formatBytes(stats.diskUsed)} / ${formatBytes(stats.diskTotal)}")
            if (stats.relay != null) MetricRow("Relay", "connected")
        }

        if (state.actions.isNotEmpty()) {
            SectionCard("Quick actions", accent, trailing = "${state.actions.size} available") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.actions.take(6).chunked(2).forEach { pair ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { action ->
                                ActionTile(
                                    id = action.id,
                                    label = action.label,
                                    accent = accent,
                                    running = state.runningAction == action.id,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onAction(action) },
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

/* ------------------------------------------------------------ processes */

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProcessesPage(
    state: ControlState,
    accent: Accent,
    onKill: (ProcRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    // A lazy list, not a scrolling column: rows are keyed by pid, so a reshuffle
    // between polls animates into place instead of repainting in one jump.
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            PageHeader(
                title = "Processes",
                subtitle = "Top CPU consumers on ${state.stats.host}",
                accent = accent,
            )
        }

        if (state.processes.isEmpty()) {
            item {
                GlassCard(accent = accent) {
                    Text(
                        "No process sample yet. Processes refresh when you connect.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextDim,
                    )
                }
            }
        } else {
            itemsIndexed(state.processes, key = { _, row -> row.pid }) { index, row ->
                ProcCard(
                    row = row,
                    accent = accent,
                    index = index,
                    onKill = { onKill(row) },
                    modifier = Modifier.animateItemPlacement(animationSpec = Motion.settle()),
                )
            }
        }
    }
}

@Composable
private fun ProcCard(
    row: ProcRow,
    accent: Accent,
    index: Int,
    onKill: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction by animateFloatAsState(
        targetValue = (row.cpu / 100f).coerceIn(0f, 1f),
        animationSpec = Motion.meter(),
        label = "proc",
    )

    // A process that just appeared rises in; one that only moved keeps its
    // identity and slides to the new slot.
    val appeared = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = appeared,
        modifier = modifier,
        enter = Motion.riseIn(),
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth(), accent = accent, padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(accent.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${index + 1}",
                        fontSize = 11.sp,
                        color = accent.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        row.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("pid ${row.pid}", fontSize = 10.sp, color = TextDim)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        String.format("%.1f%%", row.cpu),
                        style = MaterialTheme.typography.labelLarge,
                        color = accent.primary,
                    )
                    Text("${String.format("%.1f", row.mem)}% mem", fontSize = 10.sp, color = TextDim)
                }
                Spacer(Modifier.width(6.dp))
                // Destructive, so it is never the largest thing in the row.
                AetherIconButton(
                    Icons.Rounded.DeleteOutline,
                    "Kill ${row.name}",
                    onKill,
                    tone = ButtonTone.Destructive,
                    size = 32.dp,
                )
            }
            Spacer(Modifier.height(9.dp))
            ThinProgress(fraction = fraction, accent = accent, height = 4.dp)
        }
    }
}

/* ---------------------------------------------------------------- media */

@Composable
fun MediaPage(
    state: ControlState,
    accent: Accent,
    onAction: (HostAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val byId = state.actions.associateBy { it.id }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader("Media", "Transport controls on ${state.stats.host}", accent)

        GlassCard(accent = accent, padding = 18.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Ink, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Now playing", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        "Whatever your desktop is playing",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextDim,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TransportButton(
                    icon = Icons.Rounded.SkipPrevious,
                    label = "Prev",
                    accent = accent,
                    modifier = Modifier.weight(1f),
                ) { byId["media.prev"]?.let(onAction) }

                TransportButton(
                    icon = Icons.Rounded.Pause,
                    label = "Play",
                    accent = accent,
                    modifier = Modifier.weight(1.2f),
                    primary = true,
                ) { byId["media.playpause"]?.let(onAction) }

                TransportButton(
                    icon = Icons.Rounded.SkipNext,
                    label = "Next",
                    accent = accent,
                    modifier = Modifier.weight(1f),
                ) { byId["media.next"]?.let(onAction) }
            }
        }

        SectionCard("Volume", accent, trailing = "system mixer") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TransportButton(
                    icon = Icons.Rounded.VolumeDown,
                    label = "Down",
                    accent = accent,
                    modifier = Modifier.weight(1f),
                ) { byId["vol.down"]?.let(onAction) }
                TransportButton(
                    icon = Icons.Rounded.VolumeOff,
                    label = "Mute",
                    accent = accent,
                    modifier = Modifier.weight(1f),
                ) { byId["vol.mute"]?.let(onAction) }
                TransportButton(
                    icon = Icons.Rounded.VolumeUp,
                    label = "Up",
                    accent = accent,
                    modifier = Modifier.weight(1f),
                ) { byId["vol.up"]?.let(onAction) }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Linux uses playerctl and amixer, macOS uses AppleScript, Windows sends media keys.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
        }

        Spacer(Modifier.height(20.dp))
    }
}

/* -------------------------------------------------------------- actions */

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionsPage(
    state: ControlState,
    accent: Accent,
    onAction: (HostAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val groups = state.actions.groupBy { it.group }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader("Actions", "Everything the agent will run for you", accent)

        if (groups.isEmpty()) {
            GlassCard(accent = accent) {
                Text(
                    "Connect to load the agent's action catalog.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                )
            }
        }

        groups.forEach { (group, actions) ->
            SectionCard(group, accent, trailing = "${actions.size}") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.chunked(2).forEach { pair ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { action ->
                                ActionTile(
                                    id = action.id,
                                    label = action.label,
                                    accent = accent,
                                    running = state.runningAction == action.id,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onAction(action) },
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

/* ----------------------------------------------------------- connection */

@Composable
fun ConnectionPage(
    state: ControlState,
    accent: Accent,
    onMode: (Mode) -> Unit,
    onHost: (String) -> Unit,
    onPort: (String) -> Unit,
    onToken: (String) -> Unit,
    onCloudUrl: (String) -> Unit,
    onCloudKey: (String) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onAccent: (String) -> Unit,
    onAnimations: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            // Without this the keyboard covers the pairing fields. imePadding keeps
            // the scrollable area above the keyboard.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader("Settings", "Pairing, appearance and history", accent)

        SectionCard(
            "App update",
            accent,
            trailing = if (state.checkingUpdate) "checking" else "v${state.appVersion}",
        ) {
            NeonButton(
                text = if (state.checkingUpdate) "Checking…" else "Check for updates",
                accent = accent,
                enabled = !state.checkingUpdate,
                onClick = onCheckUpdate,
            )
            state.update?.let { message ->
                Spacer(Modifier.height(10.dp))
                Text(message, style = MaterialTheme.typography.bodyMedium, color = TextDim)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Compares this build with the version the relay publishes at /api/version.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
        }

        SectionCard("Connection", accent, trailing = if (state.connected) "live" else "offline") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("Local network", state.mode == Mode.LAN, accent) { onMode(Mode.LAN) }
                ChoiceChip("Cloud relay", state.mode == Mode.CLOUD, accent) { onMode(Mode.CLOUD) }
            }

            Spacer(Modifier.height(14.dp))

            if (state.mode == Mode.LAN) {
                Field("Host address", state.host, onHost, "192.168.1.20", accent)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        Field("Port", state.port, onPort, "7777", accent)
                    }
                    Box(Modifier.weight(2f)) {
                        Field("Pairing token", state.token, onToken, "from agent.js", accent, secret = true)
                    }
                }
            } else {
                Field("Relay URL", state.cloudUrl, onCloudUrl, "https://…freebuff.site", accent)
                Spacer(Modifier.height(10.dp))
                Field("Workspace API key", state.cloudKey, onCloudKey, "aeth_…", accent, secret = true)
                Spacer(Modifier.height(10.dp))
                Text(
                    "The agent dials out to the relay, so this works on mobile data and behind any router.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.connected) {
                    GhostButton("Disconnect", tint = Danger, onClick = onDisconnect)
                } else {
                    NeonButton(
                        text = if (state.busy) "Connecting…" else "Connect",
                        accent = accent,
                        enabled = !state.busy,
                        onClick = onConnect,
                    )
                }
            }
        }

        if (state.mode == Mode.CLOUD && state.devices.isNotEmpty()) {
            SectionCard("Machines", accent, trailing = state.workspace) {
                state.devices.forEach { device ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (device.id == state.deviceId) accent.primary.copy(alpha = 0.12f)
                                else Color.White.copy(alpha = 0.03f),
                            )
                            .border(
                                1.dp,
                                if (device.id == state.deviceId) accent.primary.copy(alpha = 0.4f) else Line,
                                RoundedCornerShape(14.dp),
                            )
                            .bounceClick { onSelectDevice(device.id) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PulseDot(if (device.online) Success else TextDim, size = 6.dp, animated = device.online)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                            Text(
                                "${device.platform}/${device.arch} · seen ${timeAgo(device.lastSeen)}",
                                fontSize = 10.sp,
                                color = TextDim,
                            )
                        }
                        Text(
                            if (device.online) "online" else "offline",
                            fontSize = 10.sp,
                            color = if (device.online) Success else TextDim,
                        )
                    }
                }
            }
        }

        SectionCard("Appearance", accent) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Accents.forEach { option ->
                    Box(
                        Modifier
                            .padding(end = 12.dp)
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(option.primary)
                            .border(
                                if (option.name == accent.name) 2.dp else 0.dp,
                                if (option.name == accent.name) TextPrimary else Color.Transparent,
                                CircleShape,
                            )
                            .bounceClick { onAccent(option.name) },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Animations", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text("Aurora, gauges, transitions", style = MaterialTheme.typography.bodyMedium, color = TextDim)
                }
                ControlSwitch(state.animations, accent) { onAnimations(it) }
            }
        }

        if (state.history.isNotEmpty()) {
            SectionCard("Recent commands", accent, trailing = "${state.history.size}") {
                state.history.take(8).forEach { entry ->
                    HistoryRow(entry, accent)
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun HistoryRow(entry: CommandEntry, accent: Accent) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PulseDot(
            when (entry.status) {
                "done" -> Success
                "error" -> Danger
                else -> accent.primary
            },
            size = 5.dp,
            animated = entry.status == "queued" || entry.status == "running",
        )
        Spacer(Modifier.width(9.dp))
        Text(entry.label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
        Spacer(Modifier.weight(1f))
        Text(timeAgo(entry.at), fontSize = 10.sp, color = TextDim)
    }
}

/* --------------------------------------------------------------- pieces */

@Composable
fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    accent: Accent,
    secret: Boolean = false,
) {
    Column {
        SectionLabel(label)
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(13.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .border(1.dp, Line, RoundedCornerShape(13.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = TextDim.copy(alpha = 0.7f))
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                    cursorBrush = SolidColor(accent.primary),
                    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
fun ControlSwitch(checked: Boolean, accent: Accent, onChange: (Boolean) -> Unit) {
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
            .background(Color.White.copy(alpha = 0.08f))
            .bounceClick { onChange(!checked) },
    ) {
        Box(
            Modifier
                .fillMaxSize()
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
