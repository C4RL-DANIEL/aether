package dev.aether.control

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.aether.control.ui.AetherButton
import dev.aether.control.ui.AetherControlTheme
import dev.aether.control.ui.ButtonTone
import dev.aether.control.ui.ChoiceChip
import dev.aether.control.ui.DefaultAccent
import dev.aether.control.ui.LabelWithRule
import dev.aether.control.ui.Line
import dev.aether.control.ui.Panel
import dev.aether.control.ui.TextDim
import dev.aether.control.ui.TextMuted
import dev.aether.control.ui.TextPrimary
import dev.aether.control.ui.bounceClick

/**
 * Configuration for one widget instance: pick up to four catalog actions.
 *
 * The picker reads the catalog the app last cached, so it works before the host
 * is reachable. Choosing fewer than four leaves room empty rather than guessing.
 */
class WidgetConfigActivity : ComponentActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras
            ?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val options = WidgetActions.options(this)
        val current = WidgetActions.load(this, appWidgetId)

        setContent {
            AetherControlTheme {
                WidgetConfigScreen(
                    options = options,
                    initial = current,
                    onCancel = { finish() },
                    onSave = { slots -> save(slots) },
                )
            }
        }
    }

    private fun save(slots: List<WidgetSlot>) {
        WidgetActions.save(this, appWidgetId, slots)
        AppWidgetManager.getInstance(this)
            .updateAppWidget(appWidgetId, AetherWidgetProvider.build(this, appWidgetId))
        setResult(
            RESULT_OK,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
        )
        finish()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetConfigScreen(
    options: List<WidgetSlot>,
    initial: List<WidgetSlot>,
    onCancel: () -> Unit,
    onSave: (List<WidgetSlot>) -> Unit,
) {
    var selected by remember { mutableStateOf(initial.map { it.id }) }
    val accent = DefaultAccent

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF08090C))
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Widget buttons", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Text(
            "Choose up to four actions. They appear in this order on the home screen.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextMuted,
        )

        LabelWithRule("Actions")

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                ChoiceChip(
                    label = option.label,
                    selected = option.id in selected,
                    accent = accent,
                ) {
                    selected = when {
                        option.id in selected -> selected - option.id
                        selected.size >= 4 -> selected
                        else -> selected + option.id
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Panel)
                .border(1.dp, Line, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when (selected.size) {
                    0 -> "Nothing selected — the widget will show the transport row."
                    4 -> "Four buttons, in the order you picked them."
                    else -> "${selected.size} of 4 selected."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
        }

        Spacer(Modifier.height(4.dp))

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
                text = "Save",
                onClick = {
                    val ordered = selected.mapNotNull { id ->
                        options.firstOrNull { it.id == id }
                    }
                    onSave(ordered)
                },
                modifier = Modifier.weight(1f),
                accent = accent,
                fillWidth = true,
            )
        }
    }
}
