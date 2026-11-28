package dev.aether.ai.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Role(val wire: String) {
    USER("user"),
    ASSISTANT("assistant"),
}

data class Message(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val text: String,
    val streaming: Boolean = false,
    val at: Long = System.currentTimeMillis(),
    /** Thumbnail and OCR text only — the full image is never persisted. */
    val image: AttachmentMeta? = null,
    /** Which model produced this reply; set when comparing two answers. */
    val model: String? = null,
) {
    /** Rough token estimate — good enough for a live counter. */
    val tokens: Int get() = (text.length / 4) + 1
}

data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New chat",
    val agentId: String? = null,
    val messages: List<Message> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val preview: String
        get() = messages.lastOrNull { it.text.isNotBlank() }?.text
            ?.replace('\n', ' ')
            ?.take(72)
            ?: "No messages yet"

    val tokens: Int get() = messages.sumOf { it.tokens }
}

/**
 * One JSON shape for a conversation, used by the on-device store, the export
 * path and the relay sync. Three separate serialisers is how a field ends up
 * saved on one path and silently dropped on another.
 */
object ConversationCodec {

    fun encodeOne(conversation: Conversation, includeMessages: Boolean = true): JSONObject {
        val messages = JSONArray()
        if (includeMessages) {
            conversation.messages.takeLast(MAX_MESSAGES).forEach { message ->
                messages.put(
                    JSONObject()
                        .put("id", message.id)
                        .put("role", message.role.wire)
                        .put("text", message.text)
                        .put("image", message.image?.toJson() ?: JSONObject.NULL)
                        .put("model", message.model ?: "")
                        .put("at", message.at),
                )
            }
        }
        return JSONObject()
            .put("id", conversation.id)
            .put("title", conversation.title)
            // Empty string, not JSONObject.NULL: optString turns NULL into the
            // literal text "null".
            .put("agentId", conversation.agentId ?: "")
            .put("updatedAt", conversation.updatedAt)
            .put("messages", messages)
    }

    fun decodeOne(item: JSONObject): Conversation {
        val messages = item.optJSONArray("messages") ?: JSONArray()
        return Conversation(
            id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
            title = item.optString("title", "New chat").ifBlank { "New chat" },
            agentId = item.optString("agentId").ifBlank { null },
            updatedAt = item.optLong("updatedAt", 0L),
            messages = buildList {
                for (m in 0 until messages.length()) {
                    val message = messages.optJSONObject(m) ?: continue
                    val text = message.optString("text", "")
                    if (text.isEmpty() && message.isNull("image")) continue
                    add(
                        Message(
                            id = message.optString("id").ifBlank { UUID.randomUUID().toString() },
                            role = if (message.optString("role") == "user") Role.USER else Role.ASSISTANT,
                            text = text,
                            image = message.optJSONObject("image")?.let { attachmentFromJson(it) },
                            model = message.optString("model").ifBlank { null },
                            at = message.optLong("at", 0L),
                        ),
                    )
                }
            },
        )
    }

    fun encode(conversations: List<Conversation>): String {
        val array = JSONArray()
        conversations.forEach { array.put(encodeOne(it)) }
        return array.toString()
    }

    fun decode(raw: String?): List<Conversation> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let { add(decodeOne(it)) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private const val MAX_MESSAGES = 240
}

/**
 * Conversations live in SharedPreferences as one JSON blob. That is plenty for
 * a client-side chat history and keeps the app dependency-free.
 */
class ConversationStore(context: Context) {

    private val prefs = context.getSharedPreferences("aether_conversations", Context.MODE_PRIVATE)

    fun load(): List<Conversation> = ConversationCodec.decode(prefs.getString(KEY, null))

    fun save(conversations: List<Conversation>) {
        val trimmed = conversations
            .sortedByDescending { it.updatedAt }
            .take(MAX_CONVERSATIONS)
        prefs.edit().putString(KEY, ConversationCodec.encode(trimmed)).apply()
    }

    /**
     * Tombstones: id to the moment it was deleted.
     *
     * Without them, sync cannot tell a chat the user deleted from a chat this
     * device has not uploaded yet, so the next pull puts it back. They are kept
     * for [TOMBSTONE_DAYS] because a device that has been offline longer than
     * that has bigger problems than a returning conversation.
     */
    fun deletions(): Map<String, Long> {
        val raw = prefs.getString(KEY_DELETED, null) ?: return emptyMap()
        val cutoff = System.currentTimeMillis() - TOMBSTONE_DAYS * 86_400_000L
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { id ->
                    val at = json.optLong(id, 0L)
                    if (at >= cutoff) put(id, at)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun saveDeletions(map: Map<String, Long>) {
        val cutoff = System.currentTimeMillis() - TOMBSTONE_DAYS * 86_400_000L
        val json = JSONObject()
        map.filterValues { it >= cutoff }.forEach { (id, at) -> json.put(id, at) }
        prefs.edit().putString(KEY_DELETED, json.toString()).apply()
    }

    private companion object {
        const val KEY = "conversations"
        const val KEY_DELETED = "deleted"
        const val MAX_CONVERSATIONS = 40
        const val TOMBSTONE_DAYS = 90
    }
}

/* ------------------------------------------------------------------ search */

data class MessageHit(
    val conversationId: String,
    val conversationTitle: String,
    val role: Role,
    val snippet: String,
    val at: Long,
)

/**
 * Full-text search over message bodies.
 *
 * The history drawer used to match only a title and the last message, so a
 * detail buried three replies deep was effectively unfindable. This walks every
 * stored message and returns a window around each match, newest conversation
 * first.
 */
object MessageSearch {

    fun find(
        conversations: List<Conversation>,
        query: String,
        limit: Int = 60,
    ): List<MessageHit> {
        val needle = query.trim()
        if (needle.length < 2) return emptyList()
        val hits = buildList {
            conversations.sortedByDescending { it.updatedAt }.forEach { conversation ->
                conversation.messages
                    .filter { it.text.contains(needle, ignoreCase = true) }
                    .forEach { message ->
                        add(
                            MessageHit(
                                conversationId = conversation.id,
                                conversationTitle = conversation.title,
                                role = message.role,
                                snippet = snippet(message.text, needle),
                                at = message.at,
                            ),
                        )
                    }
            }
        }
        return hits.take(limit)
    }

    /** ~120 characters centred on the match, with the query kept intact. */
    private fun snippet(text: String, needle: String): String {
        val flat = text.replace('\n', ' ')
        val index = flat.indexOf(needle, ignoreCase = true)
        if (index < 0) return flat.take(120)
        val start = (index - 40).coerceAtLeast(0)
        val end = (index + needle.length + 80).coerceAtMost(flat.length)
        return buildString {
            if (start > 0) append("…")
            append(flat.substring(start, end).trim())
            if (end < flat.length) append("…")
        }
    }
}

/** Starter prompts shown on an empty chat. */
data class PromptIdea(val label: String, val prompt: String)

val PromptIdeas = listOf(
    PromptIdea("Explain a codebase", "Explain what this code does and where the risky parts are:\n\n"),
    PromptIdea("Debug an error", "I hit this error. Walk me through the cause and the fix:\n\n"),
    PromptIdea("Write a spec", "Write a concise technical spec for:\n\n"),
    PromptIdea("Refactor", "Refactor this for clarity without changing behaviour:\n\n"),
    PromptIdea("Compare options", "Compare these options on cost, speed and risk:\n\n"),
)
