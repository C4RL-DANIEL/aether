package dev.aether.ai.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.exp
import kotlin.math.ln

/** One durable thing the assistant was told about the user. */
data class MemoryFact(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val at: Long = System.currentTimeMillis(),
)

/**
 * Facts that outlive a conversation.
 *
 * Conversations are already stored on the device; this is the part that carries
 * across them. It lives in SharedPreferences next to the history so there is no
 * database and nothing leaves the phone unless it goes in a prompt.
 */
class MemoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("aether_memory", Context.MODE_PRIVATE)

    fun load(): List<MemoryFact> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val text = item.optString("text").trim()
                    if (text.isNotEmpty()) {
                        add(
                            MemoryFact(
                                id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                                text = text,
                                at = item.optLong("at", 0L),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(facts: List<MemoryFact>) {
        val array = JSONArray()
        facts.take(MAX).forEach { fact ->
            array.put(
                JSONObject()
                    .put("id", fact.id)
                    .put("text", fact.text)
                    .put("at", fact.at),
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "facts"
        const val MAX = 200
    }
}

/**
 * Retrieval over saved facts.
 *
 * Every fact used to be injected on every turn. That is fine at ten facts and
 * actively harmful at two hundred: the prompt grows, the relevant detail gets
 * buried, and the model starts answering an earlier conversation. This ranks
 * facts with BM25 over their words, then gives a small bonus to recent ones so
 * a decision made today outranks the older version of the same decision.
 *
 * There is no model here and nothing leaves the phone. If nothing matches, the
 * most recent facts are used rather than an empty prompt, because some context
 * is usually better than none.
 */
object MemoryRank {

    private const val K1 = 1.2
    private const val B = 0.75

    private val STOP = setOf(
        "the", "a", "an", "and", "or", "of", "to", "in", "is", "it", "for", "on",
        "that", "with", "my", "me", "i", "you", "we", "was", "are", "be", "this",
        "they", "their", "at", "as", "but", "not", "do", "does", "did", "have", "has",
    )

    private val WORD = Regex("[a-z0-9']{2,}")

    private fun terms(text: String): List<String> =
        WORD.findAll(text.lowercase()).map { it.value }.filter { it !in STOP }.toList()

    fun select(
        facts: List<MemoryFact>,
        query: String,
        limit: Int = 12,
        now: Long = System.currentTimeMillis(),
    ): List<MemoryFact> {
        if (facts.size <= limit) return facts
        val queryTerms = terms(query).distinct()
        if (queryTerms.isEmpty()) return facts.takeLast(limit).reversed()

        val docs = facts.map { it to terms(it.text) }
        val average = docs.map { it.second.size }.average().coerceAtLeast(1.0)

        val scored = docs.map { (fact, tokens) ->
            var score = 0.0
            queryTerms.forEach { term ->
                // Prefix matching, so "deploy" finds "deployment" without a stemmer.
                val frequency = tokens.count { it == term || it.startsWith(term) }
                if (frequency == 0) return@forEach
                val containing = docs.count { doc -> doc.second.any { it == term || it.startsWith(term) } }
                val idf = ln(1.0 + (docs.size - containing + 0.5) / (containing + 0.5))
                val norm = frequency * (K1 + 1) /
                    (frequency + K1 * (1 - B + B * tokens.size / average))
                score += idf * norm
            }
            val ageDays = ((now - fact.at).coerceAtLeast(0L)) / 86_400_000.0
            val freshness = 1.0 + 0.2 * exp(-ageDays / 30.0)
            fact to score * freshness
        }

        val matched = scored
            .filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }

        return matched.ifEmpty { facts.takeLast(limit).reversed() }
    }
}

/**
 * How memory gets in and out of a prompt.
 *
 * Asking the model to emit a tag is the only way to decide what is worth keeping
 * without a second API call per turn. The tag is stripped before the reply is
 * shown or stored, so it never reaches the transcript.
 */
object MemoryPrompt {

    private val TAG = Regex(
        "<remember>(.*?)</remember>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private const val INSTRUCTION =
        "Some things about this person are remembered from earlier conversations and listed above. " +
            "Use them without announcing that you remember. " +
            "When they tell you something durable — a preference, a constraint, a detail of their " +
            "setup, a decision they have made — end your reply with " +
            "<remember>one short sentence</remember>. Skip it for one-off requests. " +
            "Never mention or quote the tag."

    fun augment(systemPrompt: String, facts: List<MemoryFact>, query: String = ""): String {
        // Only the facts that relate to this turn are injected. Sending all 200
        // on every request made long memories dilute the prompt and cost tokens
        // for facts the user never asked about.
        val selected = if (query.isBlank()) facts.takeLast(40) else MemoryRank.select(facts, query)
        val known = if (selected.isEmpty()) {
            ""
        } else {
            "\n\nWhat you remember about them:\n" +
                selected.joinToString("\n") { "- ${it.text}" } + "\n"
        }
        return systemPrompt.trimEnd() + known + "\n\n" + INSTRUCTION
    }

    /** Returns the reply to show and the fact to keep, if the model offered one. */
    fun extract(reply: String): Pair<String, String?> {
        val match = TAG.find(reply) ?: return reply to null
        val fact = match.groupValues[1]
            .trim()
            .replace(Regex("\\s+"), " ")
            .take(240)
        val cleaned = reply.replace(match.value, "").trimEnd()
        return cleaned to fact.ifBlank { null }
    }
}
