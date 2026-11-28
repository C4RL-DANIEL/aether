package dev.aether.control.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.aether.control.ControlViewModel
import dev.aether.control.Mode
import dev.aether.control.ResultSheet
import dev.aether.control.net.ProcRow

private val NAV = listOf(
    "Overview" to Icons.Rounded.Speed,
    "Processes" to Icons.Rounded.Memory,
    "Media" to Icons.Rounded.MusicNote,
    "Actions" to Icons.Rounded.Bolt,
    "Settings" to Icons.Rounded.Tune,
)

@Composable
fun ControlScreen(vm: ControlViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val accent = accentFor(state.accent)

    // Back should step out of a tab before it leaves the app.
    BackHandler(enabled = state.page != 0) { vm.setPage(0) }

    AuroraBackground(accent, state.animations) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            TopBar(
                title = if (state.connected) state.stats.host else "Aether Control",
                subtitle = when {
                    state.connected && state.mode == Mode.CLOUD -> "cloud relay · ${state.workspace}"
                    state.connected -> "local · ${state.host}"
                    state.mode == Mode.CLOUD -> "not paired · cloud relay"
                    else -> "not paired · local network"
                },
                connected = state.connected,
                accent = accent,
                onRefresh = { if (state.connected) vm.connect() else vm.setPage(4) },
                onSettings = { vm.setPage(4) },
            )

            // Persistent, not a toast: dismissing it would leave an empty dashboard
            // with no explanation. It disappears only when a host actually connects.
            if (state.connected && state.devices.isEmpty() && state.mode == Mode.CLOUD) {
                NoHostBanner(workspace = state.workspace)
            }

            Box(Modifier.weight(1f)) {
                if (!state.connected && state.page != 4) {
                    ConnectHero(
                        accent = accent,
                        mode = state.mode,
                        onPair = { vm.setPage(4) },
                    )
                } else {
                    AnimatedContent(
                        targetState = state.page,
                        // Direction-aware: forward tabs enter from the right and
                        // leave to the left, and back tabs mirror it, so the
                        // gesture and the animation agree.
                        transitionSpec = { Motion.pageChange(targetState > initialState) },
                        label = "page",
                    ) { page ->
                        when (page) {
                            0 -> OverviewPage(
                                state = state,
                                accent = accent,
                                onAction = vm::runAction,
                            )
                            1 -> ProcessesPage(
                                state = state,
                                accent = accent,
                                onKill = vm::requestKill,
                            )
                            2 -> MediaPage(state = state, accent = accent, onAction = vm::runAction)
                            3 -> ActionsPage(state = state, accent = accent, onAction = vm::runAction)
                            else -> ConnectionPage(
                                state = state,
                                accent = accent,
                                onMode = vm::setMode,
                                onHost = vm::setHost,
                                onPort = vm::setPort,
                                onToken = vm::setToken,
                                onCloudUrl = vm::setCloudUrl,
                                onCloudKey = vm::setCloudKey,
                                onConnect = vm::connect,
                                onDisconnect = vm::disconnect,
                                onSelectDevice = vm::selectDevice,
                                onAccent = vm::setAccent,
                                onAnimations = vm::setAnimations,
                                onCheckUpdate = vm::checkForUpdates,
                            )
                        }
                    }
                }
            }

            BottomNav(page = state.page, accent = accent) { vm.setPage(it) }
        }

        AnimatedVisibility(
            visible = state.result != null,
            enter = Motion.sheetIn(),
            exit = Motion.sheetOut(),
        ) {
            state.result?.let { result ->
                ResultOverlay(result = result, accent = accent, onClose = vm::clearResult)
            }
        }

        AnimatedVisibility(
            visible = state.pendingKill != null,
            enter = Motion.sheetIn(),
            exit = Motion.sheetOut(),
        ) {
            state.pendingKill?.let { row ->
                KillConfirm(
                    row = row,
                    accent = accent,
                    onCancel = vm::cancelKill,
                    onConfirm = vm::confirmKill,
                )
            }
        }

        AnimatedVisibility(
            visible = state.error != null,
            enter = Motion.dropIn(),
            exit = Motion.dropOut(),
        ) {
            state.error?.let { error ->
                ErrorToast(error = error, onDismiss = vm::dismissError)
            }
        }

    }
}

/**
 * Shown for as long as the workspace has no host. Deliberately not dismissible:
 * the state it explains persists, so the explanation should too.
 */
@Composable
private fun NoHostBanner(workspace: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF0F1A10))
            .border(1.dp, Color(0xFF7BD65A).copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(Color(0xFF7BD65A)),
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                "No host online yet",
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFFE4F5DA),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                if (workspace.isBlank()) {
                    "Paired. Start the agent on the machine you want to control — this clears on its own when it connects."
                } else {
                    "Paired with \"$workspace\". Start the agent on the machine you want to control — this clears on its own when it connects."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
        }
    }
}

/* --------------------------------------------------------------- top bar */

@Composable
private fun TopBar(
    title: String,
    subtitle: String,
    connected: Boolean,
    accent: Accent,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(accent.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text("Æ", color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }

        Spacer(Modifier.width(11.dp))

        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulseDot(if (connected) Success else TextDim, size = 5.dp, animated = connected)
                Spacer(Modifier.width(6.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        AetherIconButton(Icons.Rounded.Refresh, "Refresh", onRefresh, size = 38.dp)

        Spacer(Modifier.width(8.dp))

        // Tinted, not primary: settings is a mode, not the screen's action.
        AetherIconButton(
            Icons.Rounded.Tune,
            "Settings",
            onSettings,
            accent = accent,
            tone = ButtonTone.Tinted,
            size = 38.dp,
        )
    }
}

/* ---------------------------------------------------------------- bottom */

@Composable
private fun BottomNav(page: Int, accent: Accent, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF080B13).copy(alpha = 0.94f))
            .border(1.dp, Line, RoundedCornerShape(24.dp))
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NAV.forEachIndexed { index, (label, icon) ->
            NavItem(
                label = label,
                icon = icon,
                selected = page == index,
                accent = accent,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(index) },
            )
        }
    }
}

@Composable
private fun NavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    accent: Accent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.12f else 1f,
        animationSpec = Motion.press(),
        label = "nav",
    )
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (selected) accent.primary.copy(alpha = 0.14f) else Color.Transparent,
            )
            .bounceClick(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) accent.primary else TextDim,
            modifier = Modifier
                .size(21.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        )
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            fontSize = 9.sp,
            color = if (selected) accent.primary else TextDim,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ----------------------------------------------------------------- hero */

@Composable
private fun ConnectHero(accent: Accent, mode: Mode, onPair: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(62.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(accent.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text("Æ", color = Ink, fontWeight = FontWeight.Bold, fontSize = 28.sp)
        }

        Spacer(Modifier.height(22.dp))

        Text(
            "Your machine,\nin your hand.",
            style = MaterialTheme.typography.displaySmall,
            color = TextPrimary,
        )

        Spacer(Modifier.height(10.dp))

        Text(
            if (mode == Mode.CLOUD) {
                "The relay lets you reach your PC from anywhere — no port forwarding, no static IP."
            } else {
                "Run the agent on your computer, then pair this phone with the token it prints."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = TextMuted,
        )

        Spacer(Modifier.height(24.dp))

        NeonButton(text = "Pair a machine", accent = accent, onClick = onPair)

        Spacer(Modifier.height(14.dp))

        GlassCard(accent = accent, padding = 16.dp) {
            Text("Quick start", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Spacer(Modifier.height(8.dp))
            Text(
                "node host-agent/agent.js\n\n" +
                    "It prints a pairing token. Keep it running while you use the app.",
                fontFamily = CodeFont,
                fontSize = 11.5.sp,
                color = TextDim,
                lineHeight = 18.sp,
            )
        }
    }
}

/* --------------------------------------------------------------- result */

@Composable
private fun ResultOverlay(result: ResultSheet, accent: Accent, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .bounceClick(press = false, onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .clip(RoundedCornerShape(28.dp, 28.dp, 0.dp, 0.dp))
                .background(Color(0xFF080B13))
                .border(1.dp, Line, RoundedCornerShape(28.dp, 28.dp, 0.dp, 0.dp))
                .bounceClick(press = false, onClick = {})
                .navigationBarsPadding()
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulseDot(if (result.ok) Success else Danger, size = 7.dp, animated = false)
                Spacer(Modifier.width(9.dp))
                Text(
                    result.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                AetherIconButton(Icons.Rounded.Close, "Close", onClose, size = 32.dp)
            }

            Spacer(Modifier.height(14.dp))

            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.5f))
                    .border(1.dp, Line, RoundedCornerShape(16.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                Text(
                    text = result.body.ifBlank { "Done." },
                    fontFamily = CodeFont,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                    color = if (result.ok) Color(0xFFCBD5F0) else Color(0xFFFFC9C9),
                )
            }
        }
    }
}

@Composable
private fun ErrorToast(error: String, onDismiss: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier
                .statusBarsPadding()
                .padding(14.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF2A1016))
                .border(1.dp, Danger.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Danger))
            Spacer(Modifier.width(10.dp))
            Text(
                error,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFFD7D7),
                modifier = Modifier.weight(1f),
            )
            AetherIconButton(
                Icons.Rounded.Close,
                "Dismiss",
                onDismiss,
                accent = accentFor("Rose"),
                tone = ButtonTone.Destructive,
                size = 30.dp,
            )
        }
    }
}

/* --------------------------------------------------------------- kill */

/**
 * The confirmation for ending a process. Deliberately a separate step from the
 * row's icon: an icon tap is easy to miss, and SIGTERM is not undoable.
 */
@Composable
private fun KillConfirm(
    row: ProcRow,
    accent: Accent,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .bounceClick(press = false, onClick = onCancel),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp, 28.dp, 0.dp, 0.dp))
                .background(Color(0xFF080B13))
                .border(1.dp, Line, RoundedCornerShape(28.dp, 28.dp, 0.dp, 0.dp))
                .bounceClick(press = false, onClick = {})
                .navigationBarsPadding()
                .padding(20.dp),
        ) {
            Text("End this process?", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            Spacer(Modifier.height(6.dp))
            Text(
                "${row.name} · pid ${row.pid}",
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "The agent sends SIGTERM, which lets the app save and exit. Anything unsaved is lost.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AetherButton(
                    text = "Cancel",
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                    accent = accent,
                    tone = ButtonTone.Ghost,
                    fillWidth = true,
                )
                AetherButton(
                    text = "Kill",
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    accent = accent,
                    tone = ButtonTone.Destructive,
                    fillWidth = true,
                )
            }
        }
    }
}
