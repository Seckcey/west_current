package com.pentaircontrol.pool.session

/**
 * Bounded reconnection timing. Production defaults use multi-second backoff;
 * tests inject [FAST_TEST] (or a custom policy with zero/near-zero delays).
 */
data class ReconnectPolicy(
    /** Consecutive refresh failures required before starting a reconnect cycle. */
    val failuresBeforeReconnect: Int = 2,
    /** Maximum connect attempts in one automatic reconnect cycle. */
    val maxAttempts: Int = 4,
    /**
     * Delay **before** attempt [attemptIndex] (0-based).
     * Attempt 0 is typically immediate (0 ms).
     * Values are clamped to [maxBackoffMs].
     */
    val backoffBeforeAttemptMs: (attemptIndex: Int) -> Long = PRODUCTION_BACKOFF,
    /** Hard upper bound for any single backoff delay. */
    val maxBackoffMs: Long = 30_000L
) {
    fun delayBeforeAttempt(attemptIndex: Int): Long {
        val raw = backoffBeforeAttemptMs(attemptIndex).coerceAtLeast(0L)
        return raw.coerceAtMost(maxBackoffMs)
    }

    companion object {
        /**
         * Production: after 2 consecutive refresh failures,
         * attempt 1 immediate, then ~2s, ~5s, ~10s (4 attempts total).
         */
        val PRODUCTION_BACKOFF: (Int) -> Long = { attempt ->
            when (attempt) {
                0 -> 0L
                1 -> 2_000L
                2 -> 5_000L
                else -> 10_000L
            }
        }

        val PRODUCTION = ReconnectPolicy(
            failuresBeforeReconnect = 2,
            maxAttempts = 4,
            backoffBeforeAttemptMs = PRODUCTION_BACKOFF,
            maxBackoffMs = 30_000L
        )

        /** Near-zero delays for deterministic unit tests. */
        val FAST_TEST = ReconnectPolicy(
            failuresBeforeReconnect = 2,
            maxAttempts = 3,
            backoffBeforeAttemptMs = { attempt -> if (attempt <= 0) 0L else 1L },
            maxBackoffMs = 50L
        )
    }
}
