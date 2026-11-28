package dev.aether.ai.data

/**
 * The merge rules for conversation sync, in one place.
 *
 * Two things forced this out of the view model: background sync needs the same
 * logic as a manual sync, and deletion needed a rule that survives a device
 * being offline. A conversation is only ever removed because a *tombstone* says
 * so — never because it was absent from the relay, which is what a device that
 * has not uploaded yet also looks like.
 */
object SyncEngine {

    suspend fun run(
        settings: Settings,
        conversations: List<Conversation>,
        facts: List<MemoryFact>,
        deletions: Map<String, Long>,
    ): SyncMerge {
        val client = SyncClient()
        client.push(settings, conversations, facts, deletions)
        return merge(conversations, facts, deletions, client.pull(settings))
    }

    fun merge(
        local: List<Conversation>,
        localFacts: List<MemoryFact>,
        localDeletions: Map<String, Long>,
        remote: SyncSnapshot,
    ): SyncMerge {
        val deletions = mergeDeletions(localDeletions, remote.deletions)

        val newest = (local + remote.conversations)
            .groupBy { it.id }
            .mapNotNull { (_, group) -> group.maxByOrNull { it.updatedAt } }

        val kept = newest
            .filter { conversation ->
                // A delete wins over any version that predates it. A version
                // edited after the delete (on another device) survives, which
                // is the least surprising reading of "I deleted it, then said
                // something else in it".
                (deletions[conversation.id] ?: 0L) < conversation.updatedAt
            }
            .sortedByDescending { it.updatedAt }

        return SyncMerge(
            conversations = kept,
            facts = mergeFacts(localFacts, remote.facts),
            deletions = deletions,
        )
    }

    /** Latest timestamp per id, so an older device cannot resurrect a delete. */
    fun mergeDeletions(local: Map<String, Long>, remote: Map<String, Long>): Map<String, Long> =
        (local.keys + remote.keys).associateWith { id ->
            maxOf(local[id] ?: 0L, remote[id] ?: 0L)
        }

    private fun mergeFacts(local: List<MemoryFact>, remote: List<MemoryFact>?): List<MemoryFact> {
        if (remote.isNullOrEmpty()) return local
        val seen = mutableSetOf<String>()
        return (local + remote)
            .sortedByDescending { it.at }
            .filter { seen.add(it.text.lowercase()) }
            .sortedBy { it.at }
            .take(MAX_FACTS)
    }

    private const val MAX_FACTS = 200
}

data class SyncMerge(
    val conversations: List<Conversation>,
    val facts: List<MemoryFact>,
    val deletions: Map<String, Long>,
)
