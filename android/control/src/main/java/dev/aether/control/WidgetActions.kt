package dev.aether.control

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One button on the home-screen widget. */
data class WidgetSlot(val id: String, val label: String)

/**
 * Which actions a widget shows.
 *
 * The widget used to be a fixed transport row. The catalog is bigger than four
 * buttons, so each widget instance stores its own picks — and falls back to the
 * transport row when it has never been configured or the actions were removed
 * from the agent.
 */
object WidgetActions {

    private val DEFAULTS = listOf(
        WidgetSlot("media.playpause", "Play"),
        WidgetSlot("vol.mute", "Mute"),
        WidgetSlot("sys.lock", "Lock"),
        WidgetSlot("sys.sleep", "Sleep"),
    )

    /** Everything the paired agent last published, for the picker. */
    fun options(context: Context): List<WidgetSlot> {
        val raw = prefs(context).getString(KEY_CATALOG, null) ?: return DEFAULTS
        val parsed = runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    if (id.isNotBlank()) {
                        add(WidgetSlot(id, item.optString("label", id)))
                    }
                }
            }
        }.getOrDefault(emptyList())
        return parsed.ifEmpty { DEFAULTS }
    }

    fun load(context: Context, appWidgetId: Int): List<WidgetSlot> {
        val raw = prefs(context).getString(key(appWidgetId), null) ?: return DEFAULTS
        val stored = runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    if (id.isNotBlank()) add(WidgetSlot(id, item.optString("label", id)))
                }
            }
        }.getOrDefault(emptyList())
        if (stored.isEmpty()) return DEFAULTS
        // Keep the stored four, but drop actions the agent no longer offers.
        val known = options(context).map { it.id }.toSet()
        return stored.filter { it.id in known }.ifEmpty { DEFAULTS }.take(4)
    }

    fun save(context: Context, appWidgetId: Int, slots: List<WidgetSlot>) {
        val array = JSONArray()
        slots.take(4).forEach { slot ->
            array.put(JSONObject().put("id", slot.id).put("label", slot.label))
        }
        prefs(context).edit().putString(key(appWidgetId), array.toString()).apply()
    }

    fun clear(context: Context, appWidgetId: Int) {
        prefs(context).edit().remove(key(appWidgetId)).apply()
    }

    /** Called by the app whenever the catalog changes, so the picker is current. */
    fun cacheCatalog(context: Context, json: String) {
        prefs(context).edit().putString(KEY_CATALOG, json).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("aether_control", Context.MODE_PRIVATE)

    private fun key(appWidgetId: Int) = "widget_$appWidgetId"

    private const val KEY_CATALOG = "catalog"
}
