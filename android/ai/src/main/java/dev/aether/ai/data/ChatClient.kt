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

/**
 * One catalog action offered to the provider as a callable tool.
 *
 * [name] is the provider-safe form of [actionId]: both OpenAI and Anthropic
 * restrict function names to letters, digits, `_` and `-`, so the dots in
 * `media.playpause` cannot go on the wire.
 */
data class ToolSpec(
    val name: String,
    val description: String,
    val actionId: String,
)

/**
 * A tool call the provider asked for, mapped back to a catalog action.
 *
 * The wire fields are kept so the call can be replayed: a tool result must be
 * attached to the exact assistant tool call that produced it.
 */
data class ToolCall(
    val actionId: String,
    val arguments: JSONObject = JSONObject(),
    val callId: String = "",
    val toolName: String = "",
    val rawArguments: String = "{}",
)

/** The call plus the action's output, replayed so the model can answer it. */
data class ToolExchange(
    val call: ToolCall,
    val result: String,
    val ok: Boolean,
)

/**
 * Streams a chat completion token by token.
 *
 * Two wire formats are supported: the OpenAI chat-completions SSE dialect
 * (also used by Gemini's compatibility endpoint, OpenRouter, Groq, Ollama and
 * LM Studio) and Anthropic's native messages API.
 */
object ChatClient {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** One image, attached to the final user turn. Base64, already downscaled. */
    data class ImagePayload(val mime: String, val base64: String) {
        fun dataUrl(): String = "data:$mime;base64,$base64"
    }

    suspend fun stream(
        settings: Settings,
        history: List<Pair<String, String>>,
        image: ImagePayload? = null,
        /** Catalog actions the provider may call natively. Empty disables tools. */
        tools: List<ToolSpec> = emptyList(),
        /** A finished call whose output is being handed back to the model. */
        toolExchange: ToolExchange? = null,
        /** Provider-reported (prompt, completion) tokens, when the stream carries them. */
        onUsage: ((Long, Long) -> Unit)? = null,
        onToolCall: ((ToolCall) -> Unit)? = null,
        onDelta: (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val request = if (settings.provider.isAnthropic) {
            anthropicRequest(settings, history, image, tools, toolExchange)
        } else {
            openAiRequest(settings, history, image, tools, toolExchange)
        }

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val detail = response.body?.string().orEmpty().take(400)
                throw IOException(
                    when (response.code) {
                        401, 403 -> "The API key was rejected (${response.code}). Check it in settings."
                        404 -> "Model or endpoint not found (404). Check the model name in settings."
                        429 -> "Rate limited by the provider (429). Try again shortly."
                        in 500..599 -> "The provider is having trouble (${response.code}). Try again."
                        else -> "Request failed: ${response.code} ${response.message} $detail"
                    }.trim(),
                )
            }

            val source = response.body?.source() ?: throw IOException("Empty response body.")

            if (!settings.streamReplies) {
                val parsed = parseWhole(settings.provider, source.readUtf8())
                parsed.text?.takeIf { it.isNotEmpty() }?.let(onDelta)
                if (onToolCall != null) {
                    parsed.toolCalls.forEach { parsedCall ->
                        val spec = tools.firstOrNull { it.name == parsedCall.name } ?: return@forEach
                        onToolCall(
                            ToolCall(
                                actionId = spec.actionId,
                                arguments = parsedCall.arguments,
                                callId = parsedCall.id,
                                toolName = parsedCall.name,
                                rawArguments = parsedCall.raw,
                            ),
                        )
                    }
                }
                if (parsed.text.isNullOrBlank() && parsed.toolCalls.isEmpty()) {
                    throw IOException("The provider returned no text.")
                }
                return@use
            }

            // Anthropic reports input tokens once at the start and output tokens
            // at the end, so one of the two is held until the other arrives.
            var inputTokens = 0L

            // Tool arguments stream in fragments, keyed by the provider's block
            // index, so they are collected and only turned into a call at the end.
            val accumulator = if (onToolCall != null && tools.isNotEmpty()) {
                ToolCallAccumulator(settings.provider.isAnthropic)
            } else {
                null
            }

            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue

                if (onUsage != null) {
                    val reported = usageFrom(settings.provider, payload, inputTokens)
                    if (reported != null) {
                        if (settings.provider.isAnthropic && reported.first > 0) inputTokens = reported.first
                        onUsage(reported.first, reported.second)
                    }
                }

                accumulator?.accept(payload)

                val delta = parseDelta(settings.provider, payload)
                if (!delta.isNullOrEmpty()) onDelta(delta)
            }

            if (onToolCall != null) {
                accumulator?.calls(tools)?.forEach(onToolCall)
            }
        }
    }

    private fun openAiRequest(
        settings: Settings,
        history: List<Pair<String, String>>,
        image: ImagePayload?,
        tools: List<ToolSpec>,
        toolExchange: ToolExchange?,
    ): Request {
        val body = openAiBody(settings, history, image, tools, toolExchange)
        val url = settings.baseUrl.trimEnd('/') + "/chat/completions"
        return Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${settings.apiKey}")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON))
            .build()
    }

    /** The request body, built apart from the HTTP call so tests can inspect the replay. */
    internal fun openAiBody(
        settings: Settings,
        history: List<Pair<String, String>>,
        image: ImagePayload?,
        tools: List<ToolSpec>,
        toolExchange: ToolExchange?,
    ): JSONObject {
        val messages = JSONArray()
        if (settings.systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", settings.systemPrompt))
        }
        history.forEachIndexed { index, (role, content) ->
            // Vision models want an array of parts; text-only models still get a
            // plain string, which is why the image rides on the last turn only.
            if (image != null && index == history.lastIndex) {
                val parts = JSONArray()
                    .put(JSONObject().put("type", "text").put("text", content))
                    .put(
                        JSONObject()
                            .put("type", "image_url")
                            .put("image_url", JSONObject().put("url", image.dataUrl())),
                    )
                messages.put(JSONObject().put("role", role).put("content", parts))
            } else {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
        }

        // A tool message is only valid directly after the assistant call that
        // asked for it, so both turns are replayed together.
        toolExchange?.let { exchange ->
            val callId = wireCallId(exchange.call)
            val function = JSONObject()
                .put("name", wireToolName(exchange.call))
                .put("arguments", exchange.call.rawArguments.ifBlank { "{}" })
            messages.put(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", "")
                    .put(
                        "tool_calls",
                        JSONArray().put(
                            JSONObject()
                                .put("id", callId)
                                .put("type", "function")
                                .put("function", function),
                        ),
                    ),
            )
            messages.put(
                JSONObject()
                    .put("role", "tool")
                    .put("tool_call_id", callId)
                    .put("content", exchange.result),
            )
        }

        val body = JSONObject()
            .put("model", settings.model)
            .put("stream", settings.streamReplies)
            .put("temperature", settings.temperature.toDouble())
            .put("max_tokens", settings.maxTokens)
            .put("messages", messages)

        if (tools.isNotEmpty()) {
            val array = JSONArray()
            tools.forEach { tool ->
                array.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", tool.name)
                                .put("description", tool.description)
                                .put("parameters", emptySchema()),
                        ),
                )
            }
            body.put("tools", array)
        }

        return body
    }

    private fun anthropicRequest(
        settings: Settings,
        history: List<Pair<String, String>>,
        image: ImagePayload?,
        tools: List<ToolSpec>,
        toolExchange: ToolExchange?,
    ): Request {
        val body = anthropicBody(settings, history, image, tools, toolExchange)
        val base = settings.baseUrl.trimEnd('/').removeSuffix("/v1")
        return Request.Builder()
            .url("$base/v1/messages")
            .addHeader("x-api-key", settings.apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON))
            .build()
    }

    /** The request body, built apart from the HTTP call so tests can inspect the replay. */
    internal fun anthropicBody(
        settings: Settings,
        history: List<Pair<String, String>>,
        image: ImagePayload?,
        tools: List<ToolSpec>,
        toolExchange: ToolExchange?,
    ): JSONObject {
        val messages = JSONArray()
        history.forEachIndexed { index, (role, content) ->
            if (image != null && index == history.lastIndex) {
                val parts = JSONArray()
                    .put(JSONObject().put("type", "text").put("text", content))
                    .put(
                        JSONObject()
                            .put("type", "image")
                            .put(
                                "source",
                                JSONObject()
                                    .put("type", "base64")
                                    .put("media_type", image.mime)
                                    .put("data", image.base64),
                            ),
                    )
                messages.put(JSONObject().put("role", role).put("content", parts))
            } else {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
        }

        val body = JSONObject()
            .put("model", settings.model)
            .put("max_tokens", settings.maxTokens)
            .put("temperature", settings.temperature.toDouble())
            .put("stream", settings.streamReplies)
            .put("messages", messages)

        // Anthropic answers a `tool_use` block with a user turn that carries a
        // `tool_result` block for the same id. Same rule: the pair travels
        // together, right after the message that prompted the call.
        toolExchange?.let { exchange ->
            val callId = wireCallId(exchange.call)
            val input = runCatching {
                JSONObject(exchange.call.rawArguments.ifBlank { "{}" })
            }.getOrDefault(exchange.call.arguments)
            messages.put(
                JSONObject()
                    .put("role", "assistant")
                    .put(
                        "content",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "tool_use")
                                .put("id", callId)
                                .put("name", wireToolName(exchange.call))
                                .put("input", input),
                        ),
                    ),
            )
            messages.put(
                JSONObject()
                    .put("role", "user")
                    .put(
                        "content",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "tool_result")
                                .put("tool_use_id", callId)
                                .put("content", exchange.result)
                                .put("is_error", !exchange.ok),
                        ),
                    ),
            )
        }

        if (settings.systemPrompt.isNotBlank()) body.put("system", settings.systemPrompt)

        if (tools.isNotEmpty()) {
            val array = JSONArray()
            tools.forEach { tool ->
                array.put(
                    JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("input_schema", emptySchema()),
                )
            }
            body.put("tools", array)
        }

        return body
    }

    /**
     * Pulls a usage block out of a stream event.
     *
     * Not every provider sends one, and not every provider sends it in streaming
     * mode, so a null here is normal: the caller falls back to its own estimate.
     */
    private fun usageFrom(provider: Provider, payload: String, knownInput: Long): Pair<Long, Long>? =
        runCatching {
            val json = JSONObject(payload)
            if (provider.isAnthropic) {
                when (json.optString("type")) {
                    "message_start" -> {
                        val usage = json.optJSONObject("message")?.optJSONObject("usage")
                        usage?.optLong("input_tokens", 0L)?.takeIf { it > 0 }?.let { it to 0L }
                    }
                    "message_delta" -> {
                        val out = json.optJSONObject("usage")?.optLong("output_tokens", 0L) ?: 0L
                        if (out > 0) knownInput to out else null
                    }
                    else -> null
                }
            } else {
                val usage = json.optJSONObject("usage") ?: return@runCatching null
                val prompt = usage.optLong("prompt_tokens", 0L)
                val completion = usage.optLong("completion_tokens", 0L)
                if (prompt > 0 || completion > 0) prompt to completion else null
            }
        }.getOrNull()

    private fun parseDelta(provider: Provider, payload: String): String? = runCatching {
        val json = JSONObject(payload)
        if (provider.isAnthropic) {
            when (json.optString("type")) {
                "content_block_delta" -> json.optJSONObject("delta")?.optString("text")
                "message_delta", "message_stop", "ping", "message_start", "content_block_start" -> null
                "error" -> throw IOException(
                    json.optJSONObject("error")?.optString("message") ?: "Stream error",
                )
                else -> null
            }
        } else {
            val choices = json.optJSONArray("choices") ?: return@runCatching null
            val first = choices.optJSONObject(0) ?: return@runCatching null
            first.optJSONObject("delta")?.optString("content")
                ?: first.optJSONObject("message")?.optString("content")
        }
    }.getOrNull()

    /** Catalog actions have no declared arguments, so the schema stays closed. */
    private fun emptySchema(): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", JSONObject())
        .put("additionalProperties", false)

    /** A call id has to match on both sides of the exchange; make one if needed. */
    private fun wireCallId(call: ToolCall): String =
        call.callId.ifBlank { "aether_" + call.actionId.replace('.', '_') }

    private fun wireToolName(call: ToolCall): String = call.toolName.ifBlank {
        buildString {
            call.actionId.forEach { ch ->
                append(if (ch.isLetterOrDigit() || ch == '_' || ch == '-') ch else '_')
            }
        }
    }

    private class ParsedCall(
        val name: String,
        val id: String,
        val raw: String,
        val arguments: JSONObject,
    )

    private class ParsedResponse(
        val text: String?,
        val toolCalls: List<ParsedCall>,
    )

    private fun parseWhole(provider: Provider, body: String): ParsedResponse = runCatching {
        val json = JSONObject(body)
        if (provider.isAnthropic) {
            val content = json.optJSONArray("content")
                ?: return@runCatching ParsedResponse(null, emptyList())
            val text = StringBuilder()
            val calls = mutableListOf<ParsedCall>()
            for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                if (block.optString("type") == "tool_use") {
                    calls += ParsedCall(
                        name = block.optString("name"),
                        id = block.optString("id"),
                        raw = (block.optJSONObject("input") ?: JSONObject()).toString(),
                        arguments = block.optJSONObject("input") ?: JSONObject(),
                    )
                } else {
                    text.append(block.optString("text", ""))
                }
            }
            ParsedResponse(text.toString().ifEmpty { null }, calls)
        } else {
            val choices = json.optJSONArray("choices")
                ?: return@runCatching ParsedResponse(null, emptyList())
            val message = choices.optJSONObject(0)?.optJSONObject("message")
            val calls = mutableListOf<ParsedCall>()
            val array = message?.optJSONArray("tool_calls")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val entry = array.optJSONObject(i) ?: continue
                    val function = entry.optJSONObject("function") ?: continue
                    val name = function.optString("name")
                    if (name.isBlank()) continue
                    val raw = function.optString("arguments").ifBlank { "{}" }
                    val arguments = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                    calls += ParsedCall(name, entry.optString("id"), raw, arguments)
                }
            }
            ParsedResponse(message?.optString("content")?.takeIf { it.isNotBlank() }, calls)
        }
    }.getOrDefault(ParsedResponse(null, emptyList()))
}

/**
 * Reassembles a provider tool call from its stream fragments.
 *
 * Both APIs split a call across chunks — OpenAI by `delta.tool_calls[]` index,
 * Anthropic by content-block index — so the argument JSON is only valid once
 * the stream ends. This is pure JSON handling with no network in it, which is
 * what the JVM tests exercise.
 */
internal class ToolCallAccumulator(private val anthropic: Boolean) {

    private class Partial {
        var id: String = ""
        var name: String = ""
        val arguments = StringBuilder()
    }

    private val partials = mutableMapOf<Int, Partial>()

    fun accept(payload: String) {
        if (anthropic) acceptAnthropic(payload) else acceptOpenAi(payload)
    }

    /** Only known tools survive: an invented name never reaches the relay. */
    fun calls(tools: List<ToolSpec>): List<ToolCall> {
        val byName = tools.associateBy { it.name }
        return partials.entries.sortedBy { it.key }.mapNotNull { (_, partial) ->
            val spec = byName[partial.name] ?: return@mapNotNull null
            val raw = partial.arguments.toString().ifBlank { "{}" }
            val arguments = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            ToolCall(
                actionId = spec.actionId,
                arguments = arguments,
                callId = partial.id,
                toolName = partial.name,
                rawArguments = raw,
            )
        }
    }

    /** OpenAI streams `delta.tool_calls[]`, one fragment per chunk. */
    private fun acceptOpenAi(payload: String) {
        runCatching {
            val choices = JSONObject(payload).optJSONArray("choices") ?: return@runCatching
            val delta = choices.optJSONObject(0)?.optJSONObject("delta") ?: return@runCatching
            val calls = delta.optJSONArray("tool_calls") ?: return@runCatching
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val entry = partials.getOrPut(call.optInt("index", i)) { Partial() }
                if (call.optString("id").isNotBlank()) entry.id = call.optString("id")
                val function = call.optJSONObject("function") ?: continue
                if (function.optString("name").isNotBlank()) entry.name = function.optString("name")
                if (function.has("arguments")) entry.arguments.append(function.optString("arguments"))
            }
        }
    }

    /** Anthropic opens a `tool_use` block, then streams `input_json_delta`. */
    private fun acceptAnthropic(payload: String) {
        runCatching {
            val json = JSONObject(payload)
            val index = json.optInt("index", 0)
            when (json.optString("type")) {
                "content_block_start" -> {
                    val block = json.optJSONObject("content_block") ?: return@runCatching
                    if (block.optString("type") != "tool_use") return@runCatching
                    val entry = partials.getOrPut(index) { Partial() }
                    entry.id = block.optString("id")
                    entry.name = block.optString("name")
                    val input = block.optJSONObject("input")
                    if (input != null && input.length() > 0) entry.arguments.append(input.toString())
                }
                "content_block_delta" -> {
                    val delta = json.optJSONObject("delta") ?: return@runCatching
                    if (delta.optString("type") != "input_json_delta") return@runCatching
                    partials.getOrPut(index) { Partial() }
                        .arguments.append(delta.optString("partial_json"))
                }
            }
        }
    }
}
