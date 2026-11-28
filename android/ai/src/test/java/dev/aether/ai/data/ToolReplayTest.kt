package dev.aether.ai.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tool result is only accepted by the provider when it is attached to the
 * exact call that asked for it: OpenAI pairs `assistant.tool_calls[]` with a
 * `tool` message by `tool_call_id`, Anthropic pairs a `tool_use` block with a
 * `tool_result` block by `tool_use_id`. These tests read the request body that
 * would go on the wire and check the pair.
 */
class ToolReplayTest {

    private val history = listOf("user" to "Which process is eating the CPU?")

    private val exchange = ToolExchange(
        call = ToolCall(
            actionId = "proc.top",
            arguments = JSONObject("""{"pid":4242}"""),
            callId = "call_1",
            toolName = "proc_top",
            rawArguments = """{"pid":4242}""",
        ),
        result = "firefox 91.4% cpu",
        ok = true,
    )

    @Test
    fun `openai replays the call then the matching tool result`() {
        val body = ChatClient.openAiBody(
            settings = Settings(),
            history = history,
            image = null,
            tools = emptyList(),
            toolExchange = exchange,
        )

        val messages = body.getJSONArray("messages")
        val assistant = messages.getJSONObject(messages.length() - 2)
        val result = messages.getJSONObject(messages.length() - 1)

        assertEquals("assistant", assistant.getString("role"))
        val call = assistant.getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("call_1", call.getString("id"))
        assertEquals("function", call.getString("type"))
        assertEquals("proc_top", call.getJSONObject("function").getString("name"))
        assertEquals("""{"pid":4242}""", call.getJSONObject("function").getString("arguments"))

        assertEquals("tool", result.getString("role"))
        assertEquals(call.getString("id"), result.getString("tool_call_id"))
        assertEquals("firefox 91.4% cpu", result.getString("content"))
    }

    @Test
    fun `openai invents one call id for both sides when the provider sent none`() {
        val anonymous = exchange.copy(call = exchange.call.copy(callId = ""))

        val body = ChatClient.openAiBody(Settings(), history, null, emptyList(), anonymous)

        val messages = body.getJSONArray("messages")
        val assistant = messages.getJSONObject(messages.length() - 2)
        val result = messages.getJSONObject(messages.length() - 1)

        val id = assistant.getJSONArray("tool_calls").getJSONObject(0).getString("id")
        assertTrue(id.isNotEmpty())
        assertEquals(id, result.getString("tool_call_id"))
    }

    @Test
    fun `anthropic replays the tool_use block then its tool_result`() {
        val body = ChatClient.anthropicBody(
            settings = Settings(provider = Provider.ANTHROPIC, baseUrl = Provider.ANTHROPIC.defaultBase),
            history = history,
            image = null,
            tools = emptyList(),
            toolExchange = exchange,
        )

        val messages = body.getJSONArray("messages")
        val assistant = messages.getJSONObject(messages.length() - 2)
        val result = messages.getJSONObject(messages.length() - 1)

        // Anthropic turns the call into an assistant turn and the result into a user turn.
        assertEquals("assistant", assistant.getString("role"))
        val use = assistant.getJSONArray("content").getJSONObject(0)
        assertEquals("tool_use", use.getString("type"))
        assertEquals("call_1", use.getString("id"))
        assertEquals("proc_top", use.getString("name"))
        assertEquals(4242, use.getJSONObject("input").getInt("pid"))

        assertEquals("user", result.getString("role"))
        val outcome = result.getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", outcome.getString("type"))
        assertEquals(use.getString("id"), outcome.getString("tool_use_id"))
        assertEquals("firefox 91.4% cpu", outcome.getString("content"))
        assertFalse(outcome.getBoolean("is_error"))
    }

    @Test
    fun `anthropic marks a failed action as an error result`() {
        val failed = exchange.copy(result = "no such process", ok = false)

        val body = ChatClient.anthropicBody(
            Settings(provider = Provider.ANTHROPIC, baseUrl = Provider.ANTHROPIC.defaultBase),
            history,
            null,
            emptyList(),
            failed,
        )

        val messages = body.getJSONArray("messages")
        val outcome = messages.getJSONObject(messages.length() - 1)
            .getJSONArray("content")
            .getJSONObject(0)
        assertEquals("no such process", outcome.getString("content"))
        assertTrue(outcome.getBoolean("is_error"))
    }
}
