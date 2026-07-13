package com.pentaircontrol.pool.session

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.ConnectionStatus

/**
 * Typed result of a single [SiteSession] connection attempt.
 *
 * Callers must bind post-connect actions (save, password update, last-success,
 * active profile) to [Installed] only — never to global connection state after a
 * Unit-returning connect that may have been superseded.
 */
sealed class ConnectionAttemptResult {
    abstract val generation: Int

    /**
     * This attempt owns the live session.
     * [target] is the exact target that was installed (do not log secrets).
     */
    class Installed(
        override val generation: Int,
        val target: AdapterConnectionTarget,
        val controllerIdentity: String?,
        val connectionStatus: ConnectionStatus
    ) : ConnectionAttemptResult() {
        override fun toString(): String =
            "Installed(gen=$generation, identity=${controllerIdentity?.let { "***" } ?: "null"}, " +
                "status=${connectionStatus::class.simpleName}, target=***)"
    }

    class Failed(
        override val generation: Int,
        val message: String,
        val authenticationRequired: Boolean = false
    ) : ConnectionAttemptResult() {
        override fun toString(): String =
            "Failed(gen=$generation, authRequired=$authenticationRequired, message=$message)"
    }

    /** Another connect/disconnect/close invalidated this attempt. */
    class Superseded(override val generation: Int) : ConnectionAttemptResult() {
        override fun toString(): String = "Superseded(gen=$generation)"
    }

    /**
     * Candidate connected but failed validation (e.g. controller identity mismatch)
     * and was never installed into the live session.
     */
    class Rejected(
        override val generation: Int,
        val reason: String
    ) : ConnectionAttemptResult() {
        override fun toString(): String = "Rejected(gen=$generation, reason=$reason)"
    }

    class Closed(override val generation: Int = -1) : ConnectionAttemptResult() {
        override fun toString(): String = "Closed"
    }
}
