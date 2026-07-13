package com.pentaircontrol.pool.savedpools

/**
 * Explicit user consent for saving a successful connection.
 * Defaults are intentionally off — nothing is stored without opt-in.
 *
 * Contains no secrets. Passwords / system codes stay in the connection call only.
 */
class ConnectSaveOptions(
    val savePool: Boolean = false,
    val rememberPassword: Boolean = false
) {
    override fun toString(): String =
        "ConnectSaveOptions(savePool=$savePool, rememberPassword=$rememberPassword)"
}

/**
 * Why the password prompt is shown. Non-secret; must survive through the successful
 * override connection so Remember-off can remove a known-bad stored password.
 */
enum class PasswordPromptReason {
    /** Route has no stored password (or blank never succeeded). */
    MISSING_PASSWORD,
    /** A remembered password was rejected; user is supplying a replacement. */
    REPLACE_REJECTED_STORED_PASSWORD
}

/**
 * Non-secret UI state for a password-only reconnect prompt.
 * Never carries system code, address, or decrypted route material.
 */
class SavedPoolPasswordPrompt(
    val profileId: SavedPoolId,
    val displayName: String,
    val routeKind: SavedRouteKind,
    val reason: PasswordPromptReason = PasswordPromptReason.MISSING_PASSWORD,
    /** ViewModel request epoch that created this prompt — stale prompts are ignored. */
    val requestEpoch: Int = 0
) {
    val isReplacement: Boolean
        get() = reason == PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD

    override fun toString(): String =
        "SavedPoolPasswordPrompt(id=$profileId, name=$displayName, kind=$routeKind, " +
            "reason=$reason, epoch=$requestEpoch)"
}

/**
 * Vault health presented to UI — never includes ciphertext or plaintext.
 */
sealed class SavedPoolsListState {
    data object Loading : SavedPoolsListState()
    data class Available(val pools: List<SavedPoolSummary>) : SavedPoolsListState()
    data class Unreadable(val health: VaultHealth) : SavedPoolsListState() {
        override fun toString(): String = "Unreadable(health=$health)"
    }
}

/**
 * Non-secret UI state for saved-local address recovery after last-known address fails.
 * No background scanning — discovery only after explicit user request.
 */
sealed class LocalRecoveryState {
    data object Idle : LocalRecoveryState()
    class NeedsDiscovery(
        val profileId: SavedPoolId,
        val message: String
    ) : LocalRecoveryState() {
        override fun toString(): String =
            "NeedsDiscovery(id=$profileId, message=$message)"
    }
    class Discovering(val profileId: SavedPoolId) : LocalRecoveryState() {
        override fun toString(): String = "Discovering(id=$profileId)"
    }
    class GatewaysFound(
        val profileId: SavedPoolId,
        val gateways: List<com.pentaircontrol.pool.domain.DiscoveredGateway>
    ) : LocalRecoveryState() {
        override fun toString(): String =
            "GatewaysFound(id=$profileId, count=${gateways.size})"
    }
}
