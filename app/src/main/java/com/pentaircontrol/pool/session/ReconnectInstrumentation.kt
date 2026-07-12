package com.pentaircontrol.pool.session

import java.util.concurrent.atomic.AtomicInteger

/**
 * Optional counters for deterministic reconnect concurrency tests.
 * Production uses a no-op instance.
 */
class ReconnectInstrumentation {
    val reconnectCycleStarts = AtomicInteger(0)
    val concurrentReconnect = AtomicInteger(0)
    val maxConcurrentReconnect = AtomicInteger(0)
    val adapterCreations = AtomicInteger(0)
    val connectCalls = AtomicInteger(0)
    val successfulInstalls = AtomicInteger(0)

    fun onReconnectCycleStart() {
        reconnectCycleStarts.incrementAndGet()
        val now = concurrentReconnect.incrementAndGet()
        maxConcurrentReconnect.updateAndGet { maxOf(it, now) }
    }

    fun onReconnectCycleEnd() {
        concurrentReconnect.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    fun onAdapterCreated() {
        adapterCreations.incrementAndGet()
    }

    fun onConnectCall() {
        connectCalls.incrementAndGet()
    }

    fun onSuccessfulInstall() {
        successfulInstalls.incrementAndGet()
    }

    companion object {
        val NOOP = ReconnectInstrumentation()
    }
}
