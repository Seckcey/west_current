package com.pentaircontrol.pool.session

import com.pentaircontrol.pool.domain.PoolSystemAdapter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Best-effort asynchronous adapter disposal after session invalidation.
 *
 * Per-session instance (not a process-global scope). Disconnect work is bounded by
 * [timeoutMs] and cannot install or reactivate adapters. Tests inject a controllable
 * dispatcher and can [awaitIdle].
 */
class AdapterCleanupScheduler(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS
) {
    private val rootJob = SupervisorJob()
    private val scope = CoroutineScope(rootJob + dispatcher)
    private val activeJobs = ConcurrentHashMap.newKeySet<Job>()
    private val scheduledCount = AtomicInteger(0)
    private val completedCount = AtomicInteger(0)

    fun scheduleDisconnect(adapter: PoolSystemAdapter?) {
        if (adapter == null) return
        scheduledCount.incrementAndGet()
        val job = scope.launch {
            try {
                withTimeout(timeoutMs) {
                    try {
                        adapter.disconnect()
                    } catch (_: Exception) {
                    }
                }
            } catch (_: TimeoutCancellationException) {
                // Bounded: abandon after timeout.
            } catch (_: Exception) {
            } finally {
                completedCount.incrementAndGet()
            }
        }
        activeJobs.add(job)
        job.invokeOnCompletion { activeJobs.remove(job) }
    }

    /** Wait for all currently scheduled cleanups (tests). */
    suspend fun awaitIdle() {
        while (true) {
            // Iterate the concurrent set directly: its weakly consistent iterator
            // tolerates entries completing mid-iteration. (Kotlin's toList() takes a
            // size-1 fast path — listOf(iterator().next()) — that throws
            // NoSuchElementException when the last job is removed between the size
            // check and next().)
            val snapshot = mutableListOf<Job>()
            for (job in activeJobs) {
                snapshot.add(job)
            }
            if (snapshot.isEmpty()) return
            snapshot.forEach { it.join() }
        }
    }

    fun scheduledCount(): Int = scheduledCount.get()
    fun completedCount(): Int = completedCount.get()

    /**
     * Cancel outstanding cleanups. Called only when the owning session is permanently
     * done and tests need isolation — not required for normal close (work is bounded).
     */
    fun shutdown() {
        rootJob.cancel()
        activeJobs.clear()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
    }
}
