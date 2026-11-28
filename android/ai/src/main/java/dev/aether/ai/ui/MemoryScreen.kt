package dev.aether.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.aether.ai.data.MemoryFact
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything the assistant has decided is worth keeping, with a delete on each
 * line. Memory is only useful if the user can see and prune it.
 */
@Composable
fun MemoryScreen(
    accent: Accent,
    facts: List<MemoryFact>,
    onForget: (String) -> Unit,
    onForgetAll: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PanelHigh)
                        .border(1.dp, Line, RoundedCornerShape(12.dp))
                        .bounceClick(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = TextPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                }

                Spacer(Modifier.width(14.dp))

                Column(Modifier.weight(1f)) {
                    Text(
                        "Memory",
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (facts.isEmpty()) {
                            "Nothing saved yet"
                        } else {
                            "${facts.size} thing${if (facts.size == 1) "" else "s"} remembered"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = TextDim,
                    )
                }

                if (facts.isNotEmpty()) {
                    Text(
                        "Forget all",
                        color = accent.secondary,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .bounceClick(onClick = onForgetAll)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            if (facts.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "No memories yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Aether keeps the durable things it learns — your stack, your preferences, " +
                                "decisions you have made — and applies them to every new chat.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(facts.reversed(), key = { it.id }) { fact ->
                        MemoryRow(fact = fact, accent = accent, onForget = onForget)
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryRow(fact: MemoryFact, accent: Accent, onForget: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Panel)
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                fact.text,
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
            )
            if (fact.at > 0L) {
                Spacer(Modifier.height(6.dp))
                Text(
                    SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(fact.at)),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextDim,
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .bounceClick { onForget(fact.id) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.DeleteOutline,
                contentDescription = "Forget this",
                tint = accent.primary.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
