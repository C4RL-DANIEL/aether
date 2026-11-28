package dev.aether.ai.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aether.ai.data.AgentSkill
import dev.aether.ai.data.Agents
import kotlinx.coroutines.delay

@Composable
fun AgentsScreen(
    accent: Accent,
    activeAgentId: String?,
    onUse: (AgentSkill) -> Unit,
    onClose: () -> Unit,
) {
    var category by remember { mutableStateOf("All") }
    val visible = Agents.inCategory(category)

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF05070D))
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Agent skills", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                Text(
                    "${Agents.all.size} modes · tap one to apply it to this chat",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                )
            }
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(1.dp, Line, CircleShape)
                    .bounceClick(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = TextMuted, modifier = Modifier.size(17.dp))
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Agents.categories.forEach { option ->
                ChoiceChip(
                    label = option,
                    selected = category == option,
                    accent = accent,
                ) { category = option }
            }
        }

        Spacer(Modifier.height(14.dp))

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp,
                end = 16.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(visible, key = { _, agent -> agent.id }) { index, agent ->
                AgentCard(
                    agent = agent,
                    index = index,
                    accent = accent,
                    active = agent.id == activeAgentId,
                    onUse = { onUse(agent) },
                )
            }
        }
    }
}

/**
 * One real icon per skill. The data layer's `glyph` strings ("{ }", "Σ", "⛨")
 * read as missing artwork; the mapping belongs to the UI, next to the cards
 * that draw it.
 */
fun agentIcon(id: String): ImageVector = when (id) {
    "code" -> Icons.Rounded.Code
    "debug" -> Icons.Rounded.BugReport
    "research" -> Icons.Rounded.TravelExplore
    "game" -> Icons.Rounded.SportsEsports
    "balance" -> Icons.Rounded.Tune
    "write" -> Icons.Rounded.Edit
    "data" -> Icons.Rounded.BarChart
    "security" -> Icons.Rounded.Shield
    "product" -> Icons.Rounded.Description
    else -> Icons.Rounded.Palette
}

@Composable
private fun AgentCard(
    agent: AgentSkill,
    index: Int,
    accent: Accent,
    active: Boolean,
    onUse: () -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(agent.id) {
        // A short stagger makes a grid of cards read as a list arriving rather
        // than a screen repainting.
        delay(index.coerceAtMost(8) * Motion.STAGGER_MS)
        shown = true
    }

    val alpha by animateFloatAsState(if (shown) 1f else 0f, Motion.fadeInSpec(Motion.LIST_ENTER_FADE_MS), label = "alpha")
    val rise by animateFloatAsState(if (shown) 0f else 26f, Motion.settle(), label = "rise")

    val glow = rememberInfiniteTransition(label = "glow")
    val pulse by glow.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(tween(Motion.GLOW_MS), RepeatMode.Reverse),
        label = "pulse",
    )

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                this.alpha = alpha
                translationY = rise
            }
            .bounceClick(onClick = onUse),
        accent = accent,
        padding = 16.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(accent.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = agentIcon(agent.id),
                    contentDescription = null,
                    tint = accent.primary,
                    modifier = Modifier.size(26.dp),
                )
            }

            Spacer(Modifier.width(13.dp))

            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        agent.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (active) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .graphicsLayer { this.alpha = pulse }
                                .clip(RoundedCornerShape(6.dp))
                                .background(accent.primary)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text("ACTIVE", fontSize = 8.sp, color = Ink, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Text(
                    agent.tagline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(accent.primary.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(agent.category.uppercase(), fontSize = 8.5.sp, letterSpacing = 1.2.sp, color = accent.primary)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "${agent.starters.size} starters",
                fontSize = 10.sp,
                color = TextDim,
            )
        }

        Spacer(Modifier.height(10.dp))

        agent.starters.take(1).forEach { starter ->
            Text(
                text = "“" + starter.trim().removeSuffix(":").replace("\n", " ") + "”",
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(12.dp))

        // The card itself is the action now. A second "Start a session" button
        // inside the card asked the same question twice.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (active) "In use in this chat" else "Tap to use in this chat",
                style = MaterialTheme.typography.labelLarge,
                color = if (active) accent.primary else TextMuted,
            )
            Spacer(Modifier.weight(1f))
            Icon(
                Icons.Rounded.ArrowForward,
                contentDescription = null,
                tint = if (active) accent.primary else TextDim,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
