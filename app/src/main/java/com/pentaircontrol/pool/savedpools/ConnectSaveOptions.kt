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
 * Non-secret UI state for a password-only reconnect prompt.
 * Never carries system code, address, or decrypted route material.
 */
class SavedPoolPasswordPrompt(
    val profileId: SavedPoolId,
    val displayName: String,
    val routeKind: SavedRouteKind
) {
    override fun toString(): String =
        "SavedPoolPasswordPrompt(id=$profileId, name=$displayName, kind=$routeKind)"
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
