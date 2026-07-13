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
    val hasRemoteRoute: Boolean,
    /** Explicit user-preferred recent entry — not derived from last-success time. */
    val isPreferred: Boolean,
    /** Preferred route for reconnect; non-secret. */
    val preferredRouteKind: SavedRouteKind,
    /**
     * Preferred-route password status (legacy convenience for Recent Pools).
     * Settings should use [remotePasswordStatus] / [localPasswordStatus].
     */
    val passwordStatus: PasswordStatus,
    /** Non-secret remote route password status, or null if no remote route. */
    val remotePasswordStatus: PasswordStatus?,
    /** Non-secret local route password status, or null if no local route. */
    val localPasswordStatus: PasswordStatus?
) {
    override fun toString(): String =
        "SavedPoolSummary(id=$id, name=$displayName, route=$routeKindLabel, " +
            "passwordStatus=$passwordStatus, remote=$remotePasswordStatus, " +
            "local=$localPasswordStatus, ready=$readyToConnect, preferred=$isPreferred)"
}

enum class PasswordStatus {
    REMEMBERED,
    REQUIRED,
    NOT_NEEDED
}

/**
 * Internal vault profile. Secrets live only inside [routes] while decrypted in memory.
 * Not a data class — [toString] is redacted. Prefer [copy] for copy-on-write mutations.
 */
class SavedPoolProfile(
    val id: SavedPoolId,
    val displayName: String,
    val adapterId: String,
    val controllerIdentity: String?,
    val createdAtMs: Long,
    val lastSuccessAtMs: Long,
    val preferredRoute: SavedRouteKind,
    val routes: List<SavedRoute>,
    /** Explicit preferred flag; only successful connections update [lastSuccessAtMs]. */
    val isPreferred: Boolean = false
) {
    fun passwordIsStored(): Boolean = routes.any { it.hasPassword }

    fun passwordRequiredForConnect(kind: SavedRouteKind = preferredRoute): Boolean {
        val route = routes.find { it.kind == kind } ?: routes.firstOrNull() ?: return true
        return route.passwordRequired && !route.hasPassword
    }

    fun readyToConnect(kind: SavedRouteKind = preferredRoute): Boolean {
        val route = routes.find { it.kind == kind } ?: routes.firstOrNull() ?: return false
        return !route.passwordRequired || route.hasPassword || route.blankPasswordSucceeded
    }

    fun passwordStatus(kind: SavedRouteKind = preferredRoute): PasswordStatus {
        val route = routes.find { it.kind == kind } ?: routes.firstOrNull()
            ?: return PasswordStatus.REQUIRED
        return when {
            route.hasPassword -> PasswordStatus.REMEMBERED
            route.blankPasswordSucceeded && !route.passwordRequired -> PasswordStatus.NOT_NEEDED
            route.passwordRequired -> PasswordStatus.REQUIRED
            else -> PasswordStatus.NOT_NEEDED
        }
    }

    fun copy(
        displayName: String = this.displayName,
        controllerIdentity: String? = this.controllerIdentity,
        lastSuccessAtMs: Long = this.lastSuccessAtMs,
        preferredRoute: SavedRouteKind = this.preferredRoute,
        routes: List<SavedRoute> = this.routes,
        isPreferred: Boolean = this.isPreferred
    ): SavedPoolProfile = SavedPoolProfile(
        id = id,
        displayName = displayName,
        adapterId = adapterId,
        controllerIdentity = controllerIdentity,
        createdAtMs = createdAtMs,
        lastSuccessAtMs = lastSuccessAtMs,
        preferredRoute = preferredRoute,
        routes = routes,
        isPreferred = isPreferred
    )

    override fun toString(): String =
        "SavedPoolProfile(id=$id, name=$displayName, adapter=$adapterId, " +
            "routes=${routes.size}, preferred=$isPreferred, controllerId=${controllerIdentity?.let { "***" }}, secrets=***)"
}

enum class SavedRouteKind { SCREENLOGIC_REMOTE, SCREENLOGIC_LOCAL }

/**
 * Explicit password-persistence decision (not a single ambiguous Boolean).
 */
enum class PasswordSaveDecision {
    /** New profile: do not store a non-blank password. */
    OMIT_FOR_NEW_PROFILE,
    /** Existing profile: keep whatever password is already stored. */
    PRESERVE_EXISTING,
    /** Store the provided password after successful authentication. */
    STORE_NEW,
    /** Explicitly remove any stored password after successful auth / user action. */
    REMOVE_EXISTING
}

/**
 * Vendor-owned encrypted route payload. Secrets redacted in [toString].
 */
sealed class SavedRoute {
    abstract val kind: SavedRouteKind
    abstract val hasPassword: Boolean
    /** True when a non-blank password is required for this route and is not stored. */
    abstract val passwordRequired: Boolean
    abstract val blankPasswordSucceeded: Boolean

    class ScreenLogicRemote(
        val systemCode: String,
        val password: String?,
        override val passwordRequired: Boolean,
        override val blankPasswordSucceeded: Boolean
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
        override val blankPasswordSucceeded: Boolean,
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
    val passwordDecision: PasswordSaveDecision,
    val timestampMs: Long = System.currentTimeMillis()
) {
    override fun toString(): String =
        "SavedPoolDraft(name=$displayName, adapter=$adapterId, route=${route.kind}, " +
            "passwordDecision=$passwordDecision, secrets=***)"
}

sealed class SaveProfileResult {
    class Saved(val summary: SavedPoolSummary) : SaveProfileResult() {
        override fun toString(): String = "Saved(summary=$summary)"
    }
    class ProfileLimitReached(val maxProfiles: Int) : SaveProfileResult() {
        override fun toString(): String = "ProfileLimitReached(max=$maxProfiles)"
    }
    class VaultError(val health: VaultHealth) : SaveProfileResult() {
        override fun toString(): String = "VaultError(health=$health)"
    }
}

sealed class SavedPoolConnectionResult {
    class Ready(
        val profileId: SavedPoolId,
        val displayName: String,
        /** Transient — caller must not put this in StateFlow. */
        val connectionTarget: com.pentaircontrol.pool.domain.AdapterConnectionTarget,
        /** Expected controller identity for pre-install validation, if known. */
        val expectedControllerIdentity: String?,
        val routeKind: SavedRouteKind,
        /** True when a stored password was used (auth failure should prompt replacement). */
        val usedStoredPassword: Boolean
    ) : SavedPoolConnectionResult() {
        override fun toString(): String =
            "Ready(profileId=$profileId, name=$displayName, target=***, route=$routeKind)"
    }

    class PasswordRequired(
        val profileId: SavedPoolId,
        val displayName: String,
        val routeKind: SavedRouteKind,
        /** True when a previously stored password failed and needs replacement. */
        val replacingFailedStoredPassword: Boolean = false
    ) : SavedPoolConnectionResult() {
        override fun toString(): String =
            "PasswordRequired(id=$profileId, name=$displayName, kind=$routeKind, " +
                "replacing=$replacingFailedStoredPassword)"
    }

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

/** Result of Keystore key deletion — never swallows failure. */
sealed class KeyDeleteResult {
    data object Deleted : KeyDeleteResult()
    data object AlreadyAbsent : KeyDeleteResult()
    class Failed(val health: VaultHealth, val message: String) : KeyDeleteResult() {
        override fun toString(): String = "Failed(health=$health, message=$message)"
    }
}

/** Result of vault reset — success only when file + key are both gone. */
sealed class VaultResetResult {
    data object Success : VaultResetResult()
    class PartialFailure(val health: VaultHealth, val message: String) : VaultResetResult() {
        override fun toString(): String = "PartialFailure(health=$health, message=$message)"
    }
}
