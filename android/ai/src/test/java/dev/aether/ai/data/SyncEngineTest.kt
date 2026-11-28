package dev.aether.ai.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The delete rules are the part of sync that is easy to get wrong, because a
 * tombstone and a conversation copy both describe the same id.
 */
class SyncEngineTest {

    private fun chat(id: String, updatedAt: Long) = Conversation(
        id = id,
        title = "Chat",
        messages = listOf(Message(role = Role.USER, text = "hello", at = updatedAt)),
        updatedAt = updatedAt,
    )

    @Test
    fun `a delete newer than a remote copy removes it`() {
        val deletedAt = 2_000L
        val merged = SyncEngine.merge(
            local = emptyList(),
            localFacts = emptyList(),
            localDeletions = mapOf("c1" to deletedAt),
            remote = SyncSnapshot(conversations = listOf(chat("c1", 1_000L)), facts = null),
        )

        assertTrue(merged.conversations.isEmpty())
        assertEquals(deletedAt, merged.deletions["c1"] ?: 0L)
    }

    @Test
    fun `a remote edit newer than the delete survives`() {
        val deletedAt = 1_000L
        val merged = SyncEngine.merge(
            local = emptyList(),
            localFacts = emptyList(),
            localDeletions = mapOf("c1" to deletedAt),
            remote = SyncSnapshot(conversations = listOf(chat("c1", 2_000L)), facts = null),
        )

        assertEquals(listOf("c1"), merged.conversations.map { it.id })
        assertEquals(deletedAt, merged.deletions["c1"] ?: 0L)
    }
}
