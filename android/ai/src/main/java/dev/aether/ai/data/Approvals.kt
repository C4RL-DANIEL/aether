package dev.aether.ai.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A standing permission to run one action on one machine until a deadline.
 *
 * Approving every volume change by hand is friction, and a permanent "allow
 * everything" is how a prompt-injected reply gets to lock a laptop. So a grant
 * is narrow by construction: one action id, one host, an expiry, and it is only
 * ever consulted for actions the catalog marks non-destructive.
 */
data class ApprovalGrant(
    val action: String,
    val hostId: String,
    val expiresAt: Long,
) {
    fun matches(actionId: String, host: String, now: Long = System.currentTimeMillis()): Boolean =
        hostId == host &&
            action == actionId &&
            expiresAt > now
}

class ApprovalStore(context: Context) {

    private val prefs = context.getSharedPreferences("aether_approvals", Context.MODE_PRIVATE)

    fun load(): List<ApprovalGrant> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val now = System.currentTimeMillis()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val grant = ApprovalGrant(
                        action = item.optString("action"),
                        hostId = item.optString("host"),
                        expiresAt = item.optLong("expiresAt", 0L),
                    )
                    if (grant.action.isNotBlank() && grant.expiresAt > now) add(grant)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun allows(actionId: String, hostId: String): Boolean =
        load().any { it.matches(actionId, hostId) }

    fun grant(actionId: String, hostId: String, forMs: Long) {
        val kept = load().filterNot { it.action == actionId && it.hostId == hostId }
        save(
            kept + ApprovalGrant(
                action = actionId,
                hostId = hostId,
                expiresAt = System.currentTimeMillis() + forMs,
            ),
        )
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private fun save(grants: List<ApprovalGrant>) {
        val array = JSONArray()
        grants.take(MAX).forEach { grant ->
            array.put(
                JSONObject()
                    .put("action", grant.action)
                    .put("host", grant.hostId)
                    .put("expiresAt", grant.expiresAt),
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "grants"
        const val MAX = 40
    }
}
