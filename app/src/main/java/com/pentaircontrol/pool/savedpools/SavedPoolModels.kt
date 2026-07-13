package com.pentaircontrol.pool.savedpools

import java.util.UUID

/** Opaque stable profile identifier. Not derived from credentials. */
@JvmInline
value class SavedPoolId(val value: String) {
    override fun toString(): String = value

    companion object {
        fun generate(): SavedPoolId = SavedPoolId(UUID.randomUUID().toString())
    }
}

/**
 * Non-secret UI summary. Never contains system code, password, full address, or routes.
 */
class SavedPoolSummary(
    val id: SavedPoolId,
    val displayName: String,
    val adapterId: String,
    val routeKindLabel: String,
    val lastSuccessAtMs: Long,
    val passwordRequired: Boolean,
    val readyToConnect: Boolean,
    val hasLocalRoute: Boolean,
    val hasRemoteRoute: Boolean
) {
    override fun toString(): String =
        "SavedPoolSummary(id=$id, name=$displayName, route=$routeKindLabel, " +
            "passwordRequired=$passwordRequired, ready=$readyToConnect)"
}

/**
 * Internal vault profile. Secrets live only inside [routes] while decrypted in memory.
 * Not a data class — [toString] is redacted.
 */
class SavedPoolProfile(
    val id: SavedPoolId,
    var displayName: String,
    val adapterId: String,
    var controllerIdentity: String?,
    val createdAtMs: Long,
    var lastSuccessAtMs: Long,
    var preferredRoute: SavedRouteKind,
    var routes: MutableList<SavedRoute>
) {
    fun passwordIsStored(): Boolean = routes.any { it.hasPassword }
    fun passwordRequiredForConnect(kind: SavedRouteKind = preferredRoute): Boolean {
        val route = routes.find { it.kind == kind } ?: routes.firstOrNull() ?: return true
        return route.passwordRequired && !route.hasPassword
    }

    fun readyToConnect(kind: SavedRouteKind = preferredRoute): Boolean {
        val route = routes.find { it.kind == kind } ?: routes.firstOrNull() ?: return false
        return !route.passwordRequired || route.hasPassword
    }

    override fun toString(): String =
        "SavedPoolProfile(id=$id, name=$displayName, adapter=$adapterId, " +
            "routes=${routes.size}, controllerId=${controllerIdentity?.let { "***" }}, secrets=***)"
}

enum class SavedRouteKind { SCREENLOGIC_REMOTE, SCREENLOGIC_LOCAL }

/**
 * Vendor-owned encrypted route payload. Secrets redacted in [toString].
 */
sealed class SavedRoute {
    abstract val kind: SavedRouteKind
    abstract val hasPassword: Boolean
    /** True when a non-blank password is required for this route and is not stored. */
    abstract val passwordRequired: Boolean

    class ScreenLogicRemote(
        val systemCode: String,
        val password: String?,
        override val passwordRequired: Boolean,
        val blankPasswordSucceeded: Boolean
    ) : SavedRoute() {
        override val kind: SavedRouteKind = SavedRouteKind.SCREENLOGIC_REMOTE
        override val hasPassword: Boolean get() = !password.isNullOrEmpty()
        override fun toString(): String =
            "ScreenLogicRemote(systemCode=***, password=${if (hasPassword) "***" else "none"}, " +
                "passwordRequired=$passwordRequired)"
    }

    class ScreenLogicLocal(
        val address: String,
        val port: Int,
        val gatewayLabel: String,
        val password: String?,
        override val passwordRequired: Boolean,
        val blankPasswordSucceeded: Boolean,
        val controllerIdentity: String?
    ) : SavedRoute() {
        override val kind: SavedRouteKind = SavedRouteKind.SCREENLOGIC_LOCAL
        override val hasPassword: Boolean get() = !password.isNullOrEmpty()
        override fun toString(): String =
            "ScreenLogicLocal(address=***, port=***, label=$gatewayLabel, " +
                "password=${if (hasPassword) "***" else "none"}, passwordRequired=$passwordRequired)"
    }
}

/** Draft captured from a successful connection for optional save. */
class SavedPoolDraft(
    val displayName: String,
    val adapterId: String,
    val controllerIdentity: String?,
    val route: SavedRoute,
    val preferredRoute: SavedRouteKind,
    val rememberPassword: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
) {
    override fun toString(): String =
        "SavedPoolDraft(name=$displayName, adapter=$adapterId, route=${route.kind}, " +
            "rememberPassword=$rememberPassword, secrets=***)"
}

sealed class SavedPoolConnectionResult {
    class Ready(
        val profileId: SavedPoolId,
        val displayName: String,
        /** Transient — caller must not put this in StateFlow. */
        val connectionTarget: com.pentaircontrol.pool.domain.AdapterConnectionTarget
    ) : SavedPoolConnectionResult() {
        override fun toString(): String =
            "Ready(profileId=$profileId, name=$displayName, target=***)"
    }

    class PasswordRequired(
        val profileId: SavedPoolId,
        val displayName: String,
        val routeKind: SavedRouteKind
    ) : SavedPoolConnectionResult()

    class NotFound(val profileId: SavedPoolId) : SavedPoolConnectionResult()
    class VaultUnavailable(val health: VaultHealth) : SavedPoolConnectionResult()
    class IdentityMismatch(val message: String) : SavedPoolConnectionResult()
    class Failure(val message: String) : SavedPoolConnectionResult() {
        override fun toString(): String = "Failure(message=$message)"
    }
}

enum class VaultHealth {
    AVAILABLE,
    EMPTY,
    KEYSTORE_MISSING,
    KEY_INVALIDATED,
    AUTH_TAG_FAILURE,
    UNSUPPORTED_SCHEMA,
    CORRUPT,
    IO_FAILURE,
    LOCKED_OR_UNAVAILABLE
}

class VaultException(
    val health: VaultHealth,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    override fun toString(): String = "VaultException(health=$health, message=$message)"
}
