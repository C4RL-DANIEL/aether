package dev.aether.ai.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SyncSnapshot(
    val conversations: List<Conversation>,
    val facts: List<MemoryFact>?,
    val deletions: Map<String, Long> = emptyMap(),
)

/**
 * Conversation, memory and deletion sync through the workspace relay.
 *
 * Documents are last-write-wins by `updatedAt`. Deletions are their own
 * document kind rather than a missing conversation, because "not uploaded yet"
 * and "deleted" look identical to a merge that only sees the current set.
 *
 * Only the local store's own JSON is uploaded, so sync cannot quietly change the
 * shape of a conversation. Memory is one document; deletions are one document
 * per conversation, so two devices deleting different chats both survive.
 */
class SyncClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun push(
        settings: Settings,
        conversations: List<Conversation>,
        facts: List<MemoryFact>,
        deletions: Map<String, Long> = emptyMap(),
    ): Int = withContext(Dispatchers.IO) {
        if (!settings.relayReady) return@withContext 0
        var sent = 0

        // Batched so one large history is a handful of requests, not forty.
        conversations
            .sortedByDescending { it.updatedAt }
            .take(MAX_CONVERSATIONS)
            .chunked(6)
            .forEach { chunk ->
                val docs = JSONArray()
                chunk.forEach { conversation ->
                    docs.put(
                        JSONObject()
                            .put("id", conversation.id)
                            .put("updatedAt", conversation.updatedAt)
                            .put("payload", ConversationCodec.encodeOne(conversation).toString()),
                    )
                }
                post(
                    settings,
                    JSONObject().put("kind", "conversation").put("docs", docs).toString(),
                )
                sent += chunk.size
            }

        if (deletions.isNotEmpty()) {
            val docs = JSONArray()
            deletions.entries
                .sortedByDescending { it.value }
                .take(6)
                .forEach { (id, at) ->
                    docs.put(
                        JSONObject()
                            .put("id", id)
                            .put("updatedAt", at)
                            .put("payload", JSONObject().put("at", at).toString()),
                    )
                }
            post(settings, JSONObject().put("kind", "deletion").put("docs", docs).toString())
        }

        if (facts.isNotEmpty()) {
            val array = JSONArray()
            facts.forEach { fact ->
                array.put(
                    JSONObject().put("id", fact.id).put("text", fact.text).put("at", fact.at),
                )
            }
            val docs = JSONArray().put(
                JSONObject()
                    .put("id", "facts")
                    .put("updatedAt", System.currentTimeMillis())
                    .put("payload", array.toString()),
            )
            post(settings, JSONObject().put("kind", "memory").put("docs", docs).toString())
        }
        sent
    }

    suspend fun pull(settings: Settings, since: Long = 0L): SyncSnapshot =
        withContext(Dispatchers.IO) {
            if (!settings.relayReady) return@withContext SyncSnapshot(emptyList(), null)

            val conversations = mutableListOf<Conversation>()
            var facts: List<MemoryFact>? = null
            val deletions = mutableMapOf<String, Long>()

            listOf("conversation", "memory", "deletion").forEach { kind ->
                val root = get(
                    "${settings.relayUrl.trimEnd('/')}/api/sync?kind=$kind&since=$since",
                    settings.workspaceKey,
                )
                val docs = root.optJSONArray("docs") ?: return@forEach
                for (i in 0 until docs.length()) {
                    val doc = docs.optJSONObject(i) ?: continue
                    val payload = doc.optString("payload")
                    val id = doc.optString("id")
                    if (payload.isBlank() || id.isBlank()) continue
                    when (kind) {
                        "conversation" -> runCatching { ConversationCodec.decodeOne(JSONObject(payload)) }
                            .getOrNull()
                            ?.let { conversations += it }
                        "memory" -> facts = decodeFacts(payload)
                        "deletion" -> {
                            val at = runCatching {
                                JSONObject(payload).optLong("at", doc.optLong("updatedAt", 0L))
                            }.getOrDefault(doc.optLong("updatedAt", 0L))
                            if (at > 0) deletions[id] = at
                        }
                    }
                }
            }
            SyncSnapshot(conversations, facts, deletions)
        }

    private fun decodeFacts(payload: String): List<MemoryFact> = runCatching {
        val array = JSONArray(payload)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val text = item.optString("text").trim()
                if (text.isNotEmpty()) {
                    add(
                        MemoryFact(
                            id = item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                            text = text,
                            at = item.optLong("at", 0L),
                        ),
                    )
                }
            }
        }
    }.getOrDefault(emptyList())

    private fun post(settings: Settings, body: String) {
        val request = Request.Builder()
            .url("${settings.relayUrl.trimEnd('/')}/api/sync")
            .addHeader("X-Aether-Key", settings.workspaceKey)
            .post(body.toRequestBody(jsonType))
            .build()
        execute(request)
    }

    private fun get(url: String, key: String): JSONObject = execute(
        Request.Builder().url(url).addHeader("X-Aether-Key", key).get().build(),
    )

    private fun execute(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == 401) throw IOException("The relay rejected that workspace key.")
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw IOException(detail?.ifBlank { null } ?: "Sync failed (${response.code}).")
            }
            return runCatching { JSONObject(text) }
                .getOrElse { throw IOException("The relay did not return JSON.") }
        }
    }

    private companion object {
        const val MAX_CONVERSATIONS = 20
    }
}
