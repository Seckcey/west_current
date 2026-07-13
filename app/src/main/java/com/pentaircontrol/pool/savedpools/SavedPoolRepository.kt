package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicIds
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.ControllerTempUnitStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface SavedPoolRepository {
    suspend fun health(): VaultHealth
    suspend fun list(): List<SavedPoolSummary>
    suspend fun loadConnection(
        profileId: SavedPoolId,
        passwordOverride: String? = null,
        preferredKind: SavedRouteKind? = null
    ): SavedPoolConnectionResult

    /**
     * Expected controller identity for a profile, if known.
     * Used only to reject a mismatched local reconnect — never as an encryption key.
     */
    suspend fun expectedControllerIdentity(profileId: SavedPoolId): String?

    suspend fun saveAfterSuccessfulConnection(draft: SavedPoolDraft): SavedPoolSummary
    suspend fun rename(profileId: SavedPoolId, displayName: String)
    suspend fun recordSuccessfulConnection(profileId: SavedPoolId, timestampMs: Long)
    suspend fun delete(profileId: SavedPoolId)
    suspend fun updatePasswordAfterSuccess(
        profileId: SavedPoolId,
        kind: SavedRouteKind,
        password: String?,
        rememberPassword: Boolean
    )
    /** Bump last-success so this profile sorts first among recent pools. */
    suspend fun markPreferredRecent(profileId: SavedPoolId, timestampMs: Long = System.currentTimeMillis())
    /**
     * After a successful local reconnect via a new address (e.g. DHCP change + discovery),
     * update only the local route address/port for [profileId].
     */
    suspend fun updateLocalAddress(
        profileId: SavedPoolId,
        address: String,
        port: Int,
        gatewayLabel: String,
        controllerIdentity: String?
    )
    /**
     * Explicit user-confirmed vault wipe: deletes encrypted file and invokes key reset.
     * Does not erase appearance or unrelated preferences.
     */
    suspend fun resetVault()
}

/**
 * Thread-safe repository: encrypt entire profile list on each write.
 * Fail-closed: never returns partial secrets on vault failure.
 */
class DefaultSavedPoolRepository(
    private val cipher: VaultCipher,
    private val store: VaultFileStore,
    private val preferences: AppPreferencesStore? = null,
    private val maxProfiles: Int = 40,
    /** Called during [resetVault] to delete the Keystore alias (production only). */
    private val onKeyReset: (() -> Unit)? = null
) : SavedPoolRepository {

    private val mutex = Mutex()
    private var cached: List<SavedPoolProfile>? = null
    private var lastHealth: VaultHealth = VaultHealth.EMPTY

    override suspend fun health(): VaultHealth = mutex.withLock {
        try {
            loadLocked()
            lastHealth
        } catch (e: VaultException) {
            lastHealth = e.health
            e.health
        }
    }

    override suspend fun list(): List<SavedPoolSummary> = mutex.withLock {
        try {
            loadLocked()
                .sortedByDescending { it.lastSuccessAtMs }
                .map { it.toSummary() }
        } catch (e: VaultException) {
            lastHealth = e.health
            if (e.health == VaultHealth.EMPTY) emptyList()
            else throw e
        }
    }

    override suspend fun loadConnection(
        profileId: SavedPoolId,
        passwordOverride: String?,
        preferredKind: SavedRouteKind?
    ): SavedPoolConnectionResult = mutex.withLock {
        val profiles = try {
            loadLocked()
        } catch (e: VaultException) {
            return SavedPoolConnectionResult.VaultUnavailable(e.health)
        }
        val profile = profiles.find { it.id == profileId }
            ?: return SavedPoolConnectionResult.NotFound(profileId)
        val kind = preferredKind ?: profile.preferredRoute
        val route = profile.routes.find { it.kind == kind } ?: profile.routes.firstOrNull()
            ?: return SavedPoolConnectionResult.Failure("No connection route saved")

        when (route) {
            is SavedRoute.ScreenLogicRemote -> {
                val password = passwordOverride ?: route.password
                if (needsPasswordPrompt(route, password)) {
                    return SavedPoolConnectionResult.PasswordRequired(
                        profileId, profile.displayName, route.kind
                    )
                }
                val target = ScreenLogicRemoteTarget(
                    systemCode = route.systemCode,
                    password = password.orEmpty()
                )
                SavedPoolConnectionResult.Ready(profileId, profile.displayName, target)
            }
            is SavedRoute.ScreenLogicLocal -> {
                val password = passwordOverride ?: route.password
                if (needsPasswordPrompt(route, password)) {
                    return SavedPoolConnectionResult.PasswordRequired(
                        profileId, profile.displayName, route.kind
                    )
                }
                val gw = DiscoveredGateway(
                    id = "saved-local",
                    displayName = route.gatewayLabel.ifBlank { "Saved local pool" },
                    address = route.address,
                    port = route.port
                )
                val target = ScreenLogicLocalTarget(gw, password.orEmpty())
                SavedPoolConnectionResult.Ready(profileId, profile.displayName, target)
            }
        }
    }

    override suspend fun expectedControllerIdentity(profileId: SavedPoolId): String? =
        mutex.withLock {
            try {
                loadLocked().find { it.id == profileId }?.controllerIdentity
            } catch (_: VaultException) {
                null
            }
        }

    override suspend fun saveAfterSuccessfulConnection(draft: SavedPoolDraft): SavedPoolSummary =
        mutex.withLock {
            val profiles = try {
                loadLocked().toMutableList()
            } catch (e: VaultException) {
                if (e.health == VaultHealth.EMPTY) mutableListOf()
                else throw e
            }

            val route = normalizeRoute(draft.route, draft.rememberPassword)
            val identity = draft.controllerIdentity?.takeIf { it.isNotBlank() }

            val existing = when {
                identity != null ->
                    profiles.find {
                        it.controllerIdentity == identity && it.adapterId == draft.adapterId
                    }
                else -> null
            }

            val profile: SavedPoolProfile
            if (existing != null) {
                profile = existing
                // Never overwrite a user-facing name on merge; only routes / times update.
                mergeRoute(profile, route)
                if (identity != null) profile.controllerIdentity = identity
                profile.lastSuccessAtMs = draft.timestampMs
                profile.preferredRoute = draft.preferredRoute
            } else {
                if (profiles.size >= maxProfiles) {
                    // Drop oldest by last success
                    profiles.sortBy { it.lastSuccessAtMs }
                    profiles.removeAt(0)
                }
                profile = SavedPoolProfile(
                    id = SavedPoolId.generate(),
                    displayName = draft.displayName.ifBlank { "Saved pool" },
                    adapterId = draft.adapterId,
                    controllerIdentity = identity,
                    createdAtMs = draft.timestampMs,
                    lastSuccessAtMs = draft.timestampMs,
                    preferredRoute = draft.preferredRoute,
                    routes = mutableListOf(route)
                )
                profiles += profile
            }
            persistLocked(profiles)
            profile.toSummary()
        }

    override suspend fun rename(profileId: SavedPoolId, displayName: String) = mutex.withLock {
        val name = displayName.trim()
        require(name.isNotEmpty()) { "Name required" }
        val profiles = loadLocked().toMutableList()
        val p = profiles.find { it.id == profileId } ?: return@withLock
        p.displayName = name
        // mark as user-renamed via preference flag is optional; name is enough
        persistLocked(profiles)
    }

    override suspend fun recordSuccessfulConnection(profileId: SavedPoolId, timestampMs: Long) =
        mutex.withLock {
            val profiles = loadLocked().toMutableList()
            val p = profiles.find { it.id == profileId } ?: return@withLock
            p.lastSuccessAtMs = timestampMs
            persistLocked(profiles)
        }

    override suspend fun delete(profileId: SavedPoolId) = mutex.withLock {
        val profiles = try {
            loadLocked().toMutableList()
        } catch (e: VaultException) {
            if (e.health == VaultHealth.EMPTY) return@withLock
            throw e
        }
        val removed = profiles.find { it.id == profileId }
        profiles.removeAll { it.id == profileId }
        if (profiles.isEmpty()) {
            store.delete()
            cached = emptyList()
            lastHealth = VaultHealth.EMPTY
        } else {
            persistLocked(profiles)
        }
        // Clear per-controller temp unit when identity known
        val identity = removed?.controllerIdentity
        if (identity != null && preferences != null) {
            ControllerTempUnitStore.clear(preferences, identity)
        }
    }

    override suspend fun updatePasswordAfterSuccess(
        profileId: SavedPoolId,
        kind: SavedRouteKind,
        password: String?,
        rememberPassword: Boolean
    ) = mutex.withLock {
        val profiles = loadLocked().toMutableList()
        val p = profiles.find { it.id == profileId } ?: return@withLock
        val idx = p.routes.indexOfFirst { it.kind == kind }
        if (idx < 0) return@withLock
        when (val r = p.routes[idx]) {
            is SavedRoute.ScreenLogicRemote -> {
                p.routes[idx] = r.copyRoute(
                    password = if (rememberPassword) password else null,
                    passwordRequired = !password.isNullOrEmpty() && !rememberPassword,
                    blankPasswordSucceeded = password.isNullOrEmpty()
                )
            }
            is SavedRoute.ScreenLogicLocal -> {
                p.routes[idx] = r.copyRoute(
                    password = if (rememberPassword) password else null,
                    passwordRequired = !password.isNullOrEmpty() && !rememberPassword,
                    blankPasswordSucceeded = password.isNullOrEmpty()
                )
            }
        }
        persistLocked(profiles)
    }

    override suspend fun markPreferredRecent(profileId: SavedPoolId, timestampMs: Long) =
        recordSuccessfulConnection(profileId, timestampMs)

    override suspend fun updateLocalAddress(
        profileId: SavedPoolId,
        address: String,
        port: Int,
        gatewayLabel: String,
        controllerIdentity: String?
    ) = mutex.withLock {
        val profiles = loadLocked().toMutableList()
        val p = profiles.find { it.id == profileId } ?: return@withLock
        val idx = p.routes.indexOfFirst { it.kind == SavedRouteKind.SCREENLOGIC_LOCAL }
        if (idx < 0) return@withLock
        val existing = p.routes[idx] as SavedRoute.ScreenLogicLocal
        // Conservative: if both identities are known and conflict, refuse the update.
        val savedId = existing.controllerIdentity ?: p.controllerIdentity
        if (savedId != null && controllerIdentity != null && savedId != controllerIdentity) {
            return@withLock
        }
        p.routes[idx] = SavedRoute.ScreenLogicLocal(
            address = address.trim(),
            port = port,
            gatewayLabel = gatewayLabel,
            password = existing.password,
            passwordRequired = existing.passwordRequired,
            blankPasswordSucceeded = existing.blankPasswordSucceeded,
            controllerIdentity = controllerIdentity ?: existing.controllerIdentity
        )
        if (controllerIdentity != null) p.controllerIdentity = controllerIdentity
        persistLocked(profiles)
    }

    override suspend fun resetVault() = mutex.withLock {
        store.delete()
        try {
            onKeyReset?.invoke()
        } catch (_: Exception) {
        }
        cached = emptyList()
        lastHealth = VaultHealth.EMPTY
    }

    private fun needsPasswordPrompt(route: SavedRoute, password: String?): Boolean {
        if (!password.isNullOrEmpty()) return false
        return when (route) {
            is SavedRoute.ScreenLogicRemote ->
                route.passwordRequired && !route.blankPasswordSucceeded
            is SavedRoute.ScreenLogicLocal ->
                route.passwordRequired && !route.blankPasswordSucceeded
        }
    }

    private fun normalizeRoute(route: SavedRoute, rememberPassword: Boolean): SavedRoute {
        return when (route) {
            is SavedRoute.ScreenLogicRemote -> {
                val pw = route.password
                val blank = pw.isNullOrEmpty()
                SavedRoute.ScreenLogicRemote(
                    systemCode = route.systemCode,
                    password = if (rememberPassword && !blank) pw else null,
                    passwordRequired = !blank && !rememberPassword,
                    blankPasswordSucceeded = blank
                )
            }
            is SavedRoute.ScreenLogicLocal -> {
                val pw = route.password
                val blank = pw.isNullOrEmpty()
                SavedRoute.ScreenLogicLocal(
                    address = route.address,
                    port = route.port,
                    gatewayLabel = route.gatewayLabel,
                    password = if (rememberPassword && !blank) pw else null,
                    passwordRequired = !blank && !rememberPassword,
                    blankPasswordSucceeded = blank,
                    controllerIdentity = route.controllerIdentity
                )
            }
        }
    }

    private fun mergeRoute(profile: SavedPoolProfile, route: SavedRoute) {
        val idx = profile.routes.indexOfFirst { it.kind == route.kind }
        if (idx >= 0) {
            profile.routes[idx] = route
        } else {
            profile.routes += route
        }
    }

    private fun SavedRoute.ScreenLogicRemote.copyRoute(
        password: String?,
        passwordRequired: Boolean,
        blankPasswordSucceeded: Boolean
    ) = SavedRoute.ScreenLogicRemote(
        systemCode = systemCode,
        password = password,
        passwordRequired = passwordRequired,
        blankPasswordSucceeded = blankPasswordSucceeded
    )

    private fun SavedRoute.ScreenLogicLocal.copyRoute(
        password: String?,
        passwordRequired: Boolean,
        blankPasswordSucceeded: Boolean
    ) = SavedRoute.ScreenLogicLocal(
        address = address,
        port = port,
        gatewayLabel = gatewayLabel,
        password = password,
        passwordRequired = passwordRequired,
        blankPasswordSucceeded = blankPasswordSucceeded,
        controllerIdentity = controllerIdentity
    )

    private fun loadLocked(): List<SavedPoolProfile> {
        cached?.let { return it }
        if (!store.exists()) {
            lastHealth = VaultHealth.EMPTY
            cached = emptyList()
            return emptyList()
        }
        val envelope = store.read()
            ?: run {
                lastHealth = VaultHealth.EMPTY
                cached = emptyList()
                return emptyList()
            }
        if (envelope.isEmpty()) {
            lastHealth = VaultHealth.EMPTY
            cached = emptyList()
            return emptyList()
        }
        val plain = try {
            cipher.decrypt(envelope)
        } catch (e: VaultException) {
            lastHealth = e.health
            throw e
        } catch (e: Exception) {
            lastHealth = VaultHealth.AUTH_TAG_FAILURE
            throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "Decrypt failed", e)
        }
        val profiles = SavedPoolCodec.decode(plain)
        lastHealth = if (profiles.isEmpty()) VaultHealth.EMPTY else VaultHealth.AVAILABLE
        cached = profiles
        return profiles
    }

    private fun persistLocked(profiles: List<SavedPoolProfile>) {
        val plain = SavedPoolCodec.encode(profiles)
        val envelope = cipher.encrypt(plain)
        store.writeAtomic(envelope)
        cached = profiles.toList()
        lastHealth = if (profiles.isEmpty()) VaultHealth.EMPTY else VaultHealth.AVAILABLE
    }
}

fun SavedPoolProfile.toSummary(): SavedPoolSummary {
    val preferred = routes.find { it.kind == preferredRoute } ?: routes.firstOrNull()
    val kindLabel = when (preferred?.kind) {
        SavedRouteKind.SCREENLOGIC_REMOTE -> "Remote"
        SavedRouteKind.SCREENLOGIC_LOCAL -> "Home Wi‑Fi"
        null -> "Saved"
    }
    val passwordRequired = passwordRequiredForConnect()
    return SavedPoolSummary(
        id = id,
        displayName = displayName,
        adapterId = adapterId,
        routeKindLabel = kindLabel,
        lastSuccessAtMs = lastSuccessAtMs,
        passwordRequired = passwordRequired,
        readyToConnect = readyToConnect(),
        hasLocalRoute = routes.any { it.kind == SavedRouteKind.SCREENLOGIC_LOCAL },
        hasRemoteRoute = routes.any { it.kind == SavedRouteKind.SCREENLOGIC_REMOTE }
    )
}

/**
 * Helpers to build drafts from successful ScreenLogic connections.
 *
 * Password is kept on the draft route until [DefaultSavedPoolRepository] normalizes it
 * via [ConnectSaveOptions]-equivalent [SavedPoolDraft.rememberPassword]. That way a
 * non-blank password with remember=false still records passwordRequired correctly.
 */
object SavedPoolDraftFactory {
    fun fromRemote(
        systemCode: String,
        password: String,
        displayName: String,
        controllerIdentity: String?,
        savePassword: Boolean,
        timestampMs: Long = System.currentTimeMillis()
    ): SavedPoolDraft {
        val blank = password.isEmpty()
        return SavedPoolDraft(
            displayName = displayName.ifBlank { "Remote pool" },
            adapterId = ScreenLogicIds.ADAPTER_ID,
            controllerIdentity = controllerIdentity,
            route = SavedRoute.ScreenLogicRemote(
                systemCode = systemCode.trim(),
                // Keep password for normalizeRoute; repository strips when not remembered.
                password = if (blank) null else password,
                passwordRequired = !blank && !savePassword,
                blankPasswordSucceeded = blank
            ),
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            rememberPassword = savePassword,
            timestampMs = timestampMs
        )
    }

    fun fromLocal(
        gateway: DiscoveredGateway,
        password: String,
        controllerIdentity: String?,
        savePassword: Boolean,
        displayName: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ): SavedPoolDraft {
        val blank = password.isEmpty()
        return SavedPoolDraft(
            displayName = displayName ?: gateway.displayName.ifBlank { "Home pool" },
            adapterId = ScreenLogicIds.ADAPTER_ID,
            controllerIdentity = controllerIdentity,
            route = SavedRoute.ScreenLogicLocal(
                address = gateway.address.trim(),
                port = gateway.port,
                gatewayLabel = gateway.displayName,
                password = if (blank) null else password,
                passwordRequired = !blank && !savePassword,
                blankPasswordSucceeded = blank,
                controllerIdentity = controllerIdentity
            ),
            preferredRoute = SavedRouteKind.SCREENLOGIC_LOCAL,
            rememberPassword = savePassword,
            timestampMs = timestampMs
        )
    }
}
