package dev.aether.ai.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two providers split a tool call across stream chunks differently, and the
 * argument JSON is only valid once every fragment is in. These tests feed raw
 * event payloads — the same strings the SSE loop sees — and check the call that
 * comes out.
 */
class ToolCallAccumulatorTest {

    private val tools = listOf(
        ToolSpec("proc_top", "Top processes", "proc.top"),
        ToolSpec("net_ping", "Ping 1.1.1.1", "net.ping"),
    )

    @Test
    fun `openai fragments are joined into one call`() {
        val accumulator = ToolCallAccumulator(anthropic = false)

        accumulator.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"proc_top","arguments":""}}]}}]}""",
        )
        accumulator.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"pid\":"}}]}}]}""",
        )
        accumulator.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"4242}"}}]}}]}""",
        )

        val calls = accumulator.calls(tools)
        assertEquals(1, calls.size)
        val call = calls.single()
        assertEquals("proc.top", call.actionId)
        assertEquals("call_1", call.callId)
        assertEquals("proc_top", call.toolName)
        assertEquals(4242, call.arguments.getInt("pid"))
        assertEquals("""{"pid":4242}""", call.rawArguments)
    }

    @Test
    fun `anthropic input deltas are joined into one call`() {
        val accumulator = ToolCallAccumulator(anthropic = true)

        accumulator.accept(
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_9","name":"net_ping","input":{}}}""",
        )
        accumulator.accept(
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"host\":"}}""",
        )
        accumulator.accept(
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"1.1.1.1\"}"}}""",
        )

        val call = accumulator.calls(tools).single()
        assertEquals("net.ping", call.actionId)
        assertEquals("toolu_9", call.callId)
        assertEquals("1.1.1.1", call.arguments.getString("host"))
    }

    @Test
    fun `a call for an unknown tool is dropped`() {
        val accumulator = ToolCallAccumulator(anthropic = false)

        accumulator.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_x","function":{"name":"rm_rf","arguments":"{}"}}]}}]}""",
        )

        assertTrue(accumulator.calls(tools).isEmpty())
    }

    @Test
    fun `parallel calls keep their order`() {
        val accumulator = ToolCallAccumulator(anthropic = false)

        accumulator.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":1,"id":"call_b","function":{"name":"net_ping","arguments":"{}"}}]}}]}""",
        )
        accumulator.accept(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"proc_top","arguments":"{}"}}]}}]}""",
        )

        val calls = accumulator.calls(tools)
        assertEquals(listOf("call_a", "call_b"), calls.map { it.callId })
        assertEquals(listOf("proc.top", "net.ping"), calls.map { it.actionId })
    }
}
