package dev.aether.ai.data

import android.content.Context

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One action the paired host agent will run, as published by its catalog. */
data class RemoteAction(
    val id: String,
    val label: String,
    val group: String,
    val confirm: Boolean,
)

data class RemoteHost(
    val id: String,
    val name: String,
    val online: Boolean,
    val actions: List<RemoteAction>,
)

data class ToolResult(val ok: Boolean, val output: String)

/**
 * The chat app's side of the relay.
 *
 * Agents are prompt packs, which meant the assistant could only *describe* what
 * to do on the user's machine. This is the missing half: the relay already
 * queues allow-listed actions for the host agent, so with a workspace key the
 * chat can propose an action and, after the user approves it, have the agent
 * actually run it and report the output back into the transcript.
 *
 * Nothing here executes anything on the phone, and nothing runs without an
 * explicit approval tap: the model can only *ask*, the user decides.
 */
class HostBridge {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** Machines registered to the workspace, with the catalog each publishes. */
    suspend fun hosts(settings: Settings): List<RemoteHost> = withContext(Dispatchers.IO) {
        val root = get("${settings.relayUrl.trimEnd('/')}/api/devices", settings.workspaceKey)
        val array = root.optJSONArray("devices") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val stats = item.optJSONObject("stats")
                val actions = buildList {
                    val list = stats?.optJSONArray("actions")
                    if (list != null) {
                        for (a in 0 until list.length()) {
                            val action = list.optJSONObject(a) ?: continue
                            val id = action.optString("id")
                            if (id.isNotBlank()) {
                                add(
                                    RemoteAction(
                                        id = id,
                                        label = action.optString("label", id),
                                        group = action.optString("group", "Other"),
                                        confirm = action.optBoolean("confirm", false),
                                    ),
                                )
                            }
                        }
                    }
                }
                add(
                    RemoteHost(
                        id = item.optString("id"),
                        name = item.optString("name", "host"),
                        online = item.optBoolean("online", false),
                        actions = actions,
                    ),
                )
            }
        }
    }

    /** Queues an action and returns the command id the relay assigned. */
    suspend fun queue(
        settings: Settings,
        deviceId: String,
        action: String,
        args: JSONObject? = null,
    ): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("action", action)
        if (args != null && args.length() > 0) body.put("args", args)
        val root = post(
            "${settings.relayUrl.trimEnd('/')}/api/devices/$deviceId/command",
            settings.workspaceKey,
            body.toString(),
        )
        root.optJSONObject("command")?.optString("id").orEmpty().ifBlank {
            throw IOException("The relay did not return a command id.")
        }
    }

    /**
     * Waits for the host to pick the command up and finish it.
     *
     * The agent polls every two seconds, so a queued command normally finishes
     * within a few seconds. The timeout is bounded: a user staring at a spinner
     * deserves a straight "the machine did not answer" rather than a hang.
     */
    suspend fun await(
        settings: Settings,
        commandId: String,
        timeoutMs: Long = 25_000,
    ): ToolResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMs) {
            val root = get(
                "${settings.relayUrl.trimEnd('/')}/api/commands?limit=20",
                settings.workspaceKey,
            )
            val array = root.optJSONArray("commands")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val row = array.optJSONObject(i) ?: continue
                    if (row.optString("id") != commandId) continue
                    when (row.optString("status")) {
                        "done" -> return@withContext ToolResult(true, row.optString("output"))
                        "error" -> return@withContext ToolResult(false, row.optString("output"))
                    }
                }
            }
            delay(1_200)
        }
        ToolResult(false, "The machine did not answer in time. Check that the agent is running.")
    }

    private fun get(url: String, key: String): JSONObject = execute(
        Request.Builder().url(url).addHeader("X-Aether-Key", key).get().build(),
    )

    private fun post(url: String, key: String, body: String): JSONObject = execute(
        Request.Builder()
            .url(url)
            .addHeader("X-Aether-Key", key)
            .post(body.toRequestBody(jsonType))
            .build(),
    )

    private fun execute(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == 401) {
                throw IOException("The relay rejected that workspace key.")
            }
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw IOException(detail?.ifBlank { null } ?: "Relay answered ${response.code}.")
            }
            return runCatching { JSONObject(text) }
                .getOrElse { throw IOException("The relay did not return JSON.") }
        }
    }
}

/** The model asking to run one catalog action. */
data class ToolRequest(
    val action: RemoteAction,
    val host: RemoteHost,
    /** Arguments from a native tool call; a <run> tag carries none. */
    val args: JSONObject? = null,
    /** The provider call this came from, so its output can be handed back. */
    val call: ToolCall? = null,
)

/** Everything the user has approved, so the app can show what it did. */
data class ToolRun(
    val id: String = java.util.UUID.randomUUID().toString(),
    val action: String,
    val label: String,
    val host: String,
    val ok: Boolean,
    val output: String,
    val at: Long = System.currentTimeMillis(),
)

/**
 * How the assistant is told what it can run.
 *
 * Only the ids and labels go into the prompt, and only when a host is actually
 * paired, so a chat with no relay is not burdened with a catalog it cannot use.
 */
object ToolPrompt {

    private val TAG = Regex(
        "<run>(.*?)</run>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    /**
     * A catalog id as a provider-safe tool name. OpenAI and Anthropic both
     * restrict function names to letters, digits, `_` and `-`.
     */
    fun toolName(actionId: String): String = buildString {
        actionId.forEach { ch ->
            append(if (ch.isLetterOrDigit() || ch == '_' || ch == '-') ch else '_')
        }
    }

    fun catalog(hosts: List<RemoteHost>): String {
        val online = hosts.filter { it.online && it.actions.isNotEmpty() }
        if (online.isEmpty()) return ""
        return buildString {
            append("\n\nActions you may propose on the user's machine. ")
            append("You cannot run them yourself; the user approves each one. ")
            append("When an action would genuinely answer the request, call the matching tool. ")
            append("If tools are unavailable, end your reply with <run>action.id</run> and nothing ")
            append("after it. Never invent an id, and do not propose an action when a sentence ")
            append("would do.\n")
            online.forEach { host ->
                append("\n${host.name}:\n")
                host.actions.forEach { action ->
                    append("- ${action.id} — ${action.label} (${action.group})\n")
                }
            }
        }
    }

    fun extract(reply: String): Pair<String, String?> {
        val match = TAG.find(reply) ?: return reply to null
        val id = match.groupValues[1].trim().take(48)
        val cleaned = reply.replace(match.value, "").trimEnd()
        return cleaned to id.ifBlank { null }
    }
}

/**
 * The local audit trail for actions an agent ran on a machine.
 *
 * Kept on the phone and capped, because the point is that the user can see what
 * an assistant did on their behalf after the conversation has scrolled away.
 */
class ToolLogStore(context: Context) {

    private val prefs = context.getSharedPreferences("aether_tools", Context.MODE_PRIVATE)

    fun load(): List<ToolRun> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    add(
                        ToolRun(
                            id = item.optString("id"),
                            action = item.optString("action"),
                            label = item.optString("label"),
                            host = item.optString("host"),
                            ok = item.optBoolean("ok", false),
                            output = item.optString("output"),
                            at = item.optLong("at", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(runs: List<ToolRun>) {
        val array = JSONArray()
        runs.takeLast(MAX).forEach { run ->
            array.put(
                JSONObject()
                    .put("id", run.id)
                    .put("action", run.action)
                    .put("label", run.label)
                    .put("host", run.host)
                    .put("ok", run.ok)
                    .put("output", run.output)
                    .put("at", run.at),
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "runs"
        const val MAX = 50
    }
}
