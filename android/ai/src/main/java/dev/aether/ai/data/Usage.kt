package dev.aether.ai.data

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What one day of requests cost, per provider. */
data class UsageEntry(
    val requests: Int = 0,
    val promptTokens: Long = 0L,
    val replyTokens: Long = 0L,
) {
    val tokens: Long get() = promptTokens + replyTokens
    val empty: Boolean get() = requests == 0
}

/**
 * A per-day, per-provider counter kept beside the settings.
 *
 * This is deliberately local and approximate: it counts what the app sent and
 * received, not what a provider billed. It exists so a session has a visible
 * cost instead of a surprise invoice, and so "which model am I actually using"
 * has a number attached to it.
 *
 * Token counts are estimated at four characters per token, the same estimate the
 * composer shows. Prices are public list prices per million tokens, rounded, and
 * are only used to label the estimate as a range.
 */
class UsageStore(context: Context) {

    private val prefs = context.getSharedPreferences("aether_usage", Context.MODE_PRIVATE)

    fun today(provider: Provider): UsageEntry {
        val raw = prefs.getString(key(provider), null) ?: return UsageEntry()
        val parts = raw.split(',')
        return UsageEntry(
            requests = parts.getOrNull(0)?.toIntOrNull() ?: 0,
            promptTokens = parts.getOrNull(1)?.toLongOrNull() ?: 0L,
            replyTokens = parts.getOrNull(2)?.toLongOrNull() ?: 0L,
        )
    }

    /** All providers, for the settings summary. */
    fun todayTotal(): UsageEntry = Provider.values().fold(UsageEntry()) { sum, provider ->
        val entry = today(provider)
        UsageEntry(
            requests = sum.requests + entry.requests,
            promptTokens = sum.promptTokens + entry.promptTokens,
            replyTokens = sum.replyTokens + entry.replyTokens,
        )
    }

    fun record(provider: Provider, promptTokens: Long, replyTokens: Long) {
        val current = today(provider)
        prefs.edit()
            .putString(
                key(provider),
                listOf(
                    current.requests + 1,
                    current.promptTokens + promptTokens,
                    current.replyTokens + replyTokens,
                ).joinToString(","),
            )
            // Old days are useless and would accumulate forever.
            .apply()
        prune()
    }

    fun reset() {
        prefs.edit().clear().apply()
    }

    private fun prune() {
        val today = day()
        prefs.all.keys
            .filter { it.startsWith("d.") && !it.startsWith("d.$today.") }
            .forEach { stale -> prefs.edit().remove(stale).apply() }
    }

    private fun key(provider: Provider): String = "d.${day()}.${provider.name}"

    private fun day(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}

/** Public list prices, USD per million tokens (input, output). */
private val PRICES: List<Triple<String, Double, Double>> = listOf(
    Triple("gpt-4o-mini", 0.15, 0.60),
    Triple("gpt-4o", 2.50, 10.00),
    Triple("gpt-4.1-mini", 0.40, 1.60),
    Triple("gpt-4.1", 2.00, 8.00),
    Triple("o3-mini", 1.10, 4.40),
    Triple("claude-3-5-haiku", 0.80, 4.00),
    Triple("claude-sonnet", 3.00, 15.00),
    Triple("claude-opus", 15.00, 75.00),
    Triple("gemini-2.0-flash", 0.10, 0.40),
    Triple("gemini-2.5-flash", 0.30, 2.50),
    Triple("gemini-2.5-pro", 1.25, 10.00),
    Triple("llama", 0.20, 0.20),
    Triple("deepseek", 0.30, 1.20),
)

/**
 * Estimated spend for an entry, or null when the price is genuinely unknown
 * (a local model, or a model id nothing matches). A null is better than a
 * made-up zero: "free" and "not priced here" are different claims.
 */
fun estimateCost(provider: Provider, model: String, entry: UsageEntry): Double? {
    if (provider == Provider.LOCAL) return 0.0
    val id = model.lowercase()
    val match = PRICES.firstOrNull { id.contains(it.first) } ?: return null
    return (entry.promptTokens / 1_000_000.0) * match.second +
        (entry.replyTokens / 1_000_000.0) * match.third
}

fun formatCost(value: Double?): String = when {
    value == null -> "unpriced"
    value == 0.0 -> "free"
    value < 0.01 -> "<$0.01"
    value < 1.0 -> String.format(Locale.US, "$%.3f", value)
    else -> String.format(Locale.US, "$%.2f", value)
}
