package dev.aether.control

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dev.aether.control.net.RemoteCommand

/**
 * The home-screen control surface.
 *
 * Four buttons, chosen per widget instance from the agent's catalog. Each button
 * broadcasts back here, which fires the same allow-listed action the app would.
 * The icon is picked from the action's group, so a configured widget still looks
 * like a control panel rather than four labels.
 */
class AetherWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id -> manager.updateAppWidget(id, build(context, id)) }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        appWidgetIds.forEach { WidgetActions.clear(context, it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_BUTTON) {
            intent.getStringExtra(EXTRA_ACTION)?.let { RemoteCommand.dispatch(context, it) }
        }
    }

    companion object {

        const val ACTION_BUTTON = "dev.aether.control.WIDGET_BUTTON"
        const val EXTRA_ACTION = "action"

        private val SLOTS = intArrayOf(
            R.id.widget_slot_1,
            R.id.widget_slot_2,
            R.id.widget_slot_3,
            R.id.widget_slot_4,
        )
        private val ICONS = intArrayOf(
            R.id.widget_icon_1,
            R.id.widget_icon_2,
            R.id.widget_icon_3,
            R.id.widget_icon_4,
        )
        private val LABELS = intArrayOf(
            R.id.widget_label_1,
            R.id.widget_label_2,
            R.id.widget_label_3,
            R.id.widget_label_4,
        )

        fun build(context: Context, appWidgetId: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_aether)
            val slots = WidgetActions.load(context, appWidgetId)

            slots.take(SLOTS.size).forEachIndexed { index, slot ->
                views.setTextViewText(LABELS[index], slot.label)
                views.setImageViewResource(ICONS[index], iconFor(slot.id))
                views.setOnClickPendingIntent(
                    SLOTS[index],
                    pending(context, slot.id, appWidgetId * 10 + index),
                )
            }

            views.setTextViewText(
                R.id.widget_state,
                if (RemoteCommand.configured(context)) "paired" else "not paired",
            )
            return views
        }

        private fun iconFor(action: String): Int = when {
            action.startsWith("media.") -> R.drawable.ic_widget_play
            action.startsWith("vol.") -> R.drawable.ic_widget_mute
            action == "sys.lock" -> R.drawable.ic_widget_lock
            action == "sys.sleep" -> R.drawable.ic_widget_sleep
            else -> R.drawable.ic_widget_action
        }

        private fun pending(context: Context, action: String, code: Int): PendingIntent {
            val intent = Intent(context, AetherWidgetProvider::class.java)
                .setAction(ACTION_BUTTON)
                .putExtra(EXTRA_ACTION, action)
            return PendingIntent.getBroadcast(
                context,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
