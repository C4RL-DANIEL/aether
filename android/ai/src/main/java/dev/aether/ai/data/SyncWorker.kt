package dev.aether.ai.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Background sync.
 *
 * Foreground sync only runs while the app is open, which is exactly when two
 * phones are least likely to be used at the same time. This job pulls and pushes
 * on a six-hour cadence, on any network, using the same merge rules as the
 * button in Settings.
 *
 * It writes the stores directly and does not touch the UI: the next launch reads
 * what it merged. Retries are bounded so a relay outage does not turn into a
 * permanent wake-lock.
 */
class SyncWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val settings = SettingsStore(context).load()
        if (!settings.relayReady) return Result.success()

        val conversations = ConversationStore(context)
        val memory = MemoryStore(context)

        return try {
            val merged = SyncEngine.run(
                settings = settings,
                conversations = conversations.load(),
                facts = memory.load(),
                deletions = conversations.deletions(),
            )
            conversations.save(merged.conversations)
            conversations.saveDeletions(merged.deletions)
            memory.save(merged.facts)
            Result.success()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

object SyncScheduler {

    private const val NAME = "aether-sync"

    /** Idempotent: KEEP leaves an existing schedule alone on every app start. */
    fun ensure(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
