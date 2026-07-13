package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicIds
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.ControllerTempUnitStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Encrypted saved-pool repository.
 *
 * ## Secret lifetime
 * Decrypted [SavedPoolProfile] / [SavedRoute] objects and plaintext byte arrays exist only
 * for the duration of a single repository call under [mutex]. There is **no** long-lived
 * decrypted profile cache. Immutable JVM [String] objects cannot be reliably zeroed; their
 * scope is minimized instead. Temporary [ByteArray] plaintext is zeroed in `finally`.
 *
 * ## Transaction safety
 * Mutations use copy-on-write of freshly decoded lists. A failed persist leaves the vault
 * and any prior summaries unchanged — no half-mutated in-memory cache.
 */
interface SavedPoolRepository {
    suspend fun health(): VaultHealth
    suspend fun list(): List<SavedPoolSummary>
    suspend fun loadConnection(
        profileId: SavedPoolId,
        passwordOverride: String? = null,
        preferredKind: SavedRouteKind? = null
    ): SavedPoolConnectionResult

    suspend fun expectedControllerIdentity(profileId: SavedPoolId): String?

    suspend fun saveAfterSuccessfulConnection(draft: SavedPoolDraft): SaveProfileResult
    suspend fun rename(profileId: SavedPoolId, displayName: String)
    suspend fun recordSuccessfulConnection(profileId: SavedPoolId, timestampMs: Long)
    suspend fun delete(profileId: SavedPoolId)
    suspend fun applyPasswordDecision(
        profileId: SavedPoolId,
        kind: SavedRouteKind,
        password: String?,
        decision: PasswordSaveDecision
    )
    /** Explicit preferred flag — does not alter lastSuccessAtMs. */
    suspend fun setPreferred(profileId: SavedPoolId, preferred: Boolean = true)
    suspend fun updateLocalAddress(
        profileId: SavedPoolId,
        address: String,
        port: Int,
        gatewayLabel: String,
        controllerIdentity: String?
    )
    suspend fun resetVault(): VaultResetResult
}

class DefaultSavedPoolRepository(
    private val cipher: VaultCipher,
    private val store: VaultFileStore,
    private val preferences: AppPreferencesStore? = null,
    private val maxProfiles: Int = 40,
    private val onKeyReset: (() -> KeyDeleteResult)? = null
) : SavedPoolRepository {

    private val mutex = Mutex()
    /** Non-secret diagnostics only — never decrypted routes or credentials. */
    @Volatile
    private var lastHealth: VaultHealth = VaultHealth.EMPTY

    /**
     * Test/reflection guard: repository must not declare long-lived secret fields.
     * (See SavedPoolNoCacheTest.)
     */
    @Suppress("unused")
    private fun assertNoSecretCacheFields() = Unit

    override suspend fun health(): VaultHealth = mutex.withLock {
        try {
            withProfiles { profiles ->
                lastHealth = if (profiles.isEmpty()) VaultHealth.EMPTY else VaultHealth.AVAILABLE
                lastHealth
            }
        } catch (e: VaultException) {
            lastHealth = e.health
            e.health
        }
    }

    override suspend fun list(): List<SavedPoolSummary> = mutex.withLock {
        try {
            withProfiles { profiles ->
                lastHealth = if (profiles.isEmpty()) VaultHealth.EMPTY else VaultHealth.AVAILABLE
                sortSummaries(profiles.map { it.toSummary() })
            }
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
            withProfiles { it }
        } catch (e: VaultException) {
            lastHealth = e.health
            return SavedPoolConnectionResult.VaultUnavailable(e.health)
        }
        val profile = profiles.find { it.id == profileId }
            ?: return SavedPoolConnectionResult.NotFound(profileId)
        val kind = preferredKind ?: profile.preferredRoute
        val route = profile.routes.find { it.kind == kind } ?: profile.routes.firstOrNull()
            ?: return SavedPoolConnectionResult.Failure("No connection route saved")
        val expectedId = profile.controllerIdentity

        when (route) {
            is SavedRoute.ScreenLogicRemote -> {
                val password = passwordOverride ?: route.password
                val usedStored = passwordOverride == null && route.hasPassword
                if (needsPasswordPrompt(route, password)) {
                    return SavedPoolConnectionResult.PasswordRequired(
                        profileId, profile.displayName, route.kind
                    )
                }
                SavedPoolConnectionResult.Ready(
                    profileId = profileId,
                    displayName = profile.displayName,
                    connectionTarget = ScreenLogicRemoteTarget(
                        systemCode = route.systemCode,
                        password = password.orEmpty()
                    ),
                    expectedControllerIdentity = expectedId,
                    routeKind = route.kind,
                    usedStoredPassword = usedStored
                )
            }
            is SavedRoute.ScreenLogicLocal -> {
                val password = passwordOverride ?: route.password
                val usedStored = passwordOverride == null && route.hasPassword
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
                SavedPoolConnectionResult.Ready(
                    profileId = profileId,
                    displayName = profile.displayName,
                    connectionTarget = ScreenLogicLocalTarget(gw, password.orEmpty()),
                    expectedControllerIdentity = expectedId ?: route.controllerIdentity,
                    routeKind = route.kind,
                    usedStoredPassword = usedStored
                )
            }
        }
    }

    override suspend fun expectedControllerIdentity(profileId: SavedPoolId): String? =
        mutex.withLock {
            try {
                withProfiles { it.find { p -> p.id == profileId }?.controllerIdentity }
            } catch (_: VaultException) {
                null
            }
        }

    override suspend fun saveAfterSuccessfulConnection(draft: SavedPoolDraft): SaveProfileResult =
        mutex.withLock {
            val profiles = try {
                withProfiles { it }.toMutableList()
            } catch (e: VaultException) {
                if (e.health == VaultHealth.EMPTY) mutableListOf()
                else {
                    lastHealth = e.health
                    return SaveProfileResult.VaultError(e.health)
                }
            }

            val identity = draft.controllerIdentity?.takeIf { it.isNotBlank() }
            val existingIdx = findMergeIndex(profiles, draft, identity)

            if (existingIdx >= 0) {
                val existing = profiles[existingIdx]
                val mergedRoute = applyPasswordDecisionToRoute(
                    newRoute = draft.route,
                    existing = existing.routes.find { it.kind == draft.route.kind },
                    decision = draft.passwordDecision
                )
                val newRoutes = existing.routes.toMutableList()
                val rIdx = newRoutes.indexOfFirst { it.kind == mergedRoute.kind }
                if (rIdx >= 0) newRoutes[rIdx] = mergedRoute else newRoutes += mergedRoute
                profiles[existingIdx] = existing.copy(
                    controllerIdentity = identity ?: existing.controllerIdentity,
                    lastSuccessAtMs = draft.timestampMs,
                    preferredRoute = draft.preferredRoute,
                    routes = newRoutes
                )
                try {
                    persistProfiles(profiles)
                } catch (e: VaultException) {
                    lastHealth = e.health
                    return SaveProfileResult.VaultError(e.health)
                }
                return SaveProfileResult.Saved(profiles[existingIdx].toSummary())
            }

            if (profiles.size >= maxProfiles) {
                return SaveProfileResult.ProfileLimitReached(maxProfiles)
            }

            val route = applyPasswordDecisionToRoute(
                newRoute = draft.route,
                existing = null,
                decision = when (draft.passwordDecision) {
                    PasswordSaveDecision.PRESERVE_EXISTING ->
                        PasswordSaveDecision.OMIT_FOR_NEW_PROFILE
                    else -> draft.passwordDecision
                }
            )
            val profile = SavedPoolProfile(
                id = SavedPoolId.generate(),
                displayName = draft.displayName.ifBlank { "Saved pool" },
                adapterId = draft.adapterId,
                controllerIdentity = identity,
                createdAtMs = draft.timestampMs,
                lastSuccessAtMs = draft.timestampMs,
                preferredRoute = draft.preferredRoute,
                routes = listOf(route),
                isPreferred = false
            )
            profiles += profile
            try {
                persistProfiles(profiles)
            } catch (e: VaultException) {
                lastHealth = e.health
                return SaveProfileResult.VaultError(e.health)
            }
            SaveProfileResult.Saved(profile.toSummary())
        }

    override suspend fun rename(profileId: SavedPoolId, displayName: String) = mutex.withLock {
        val name = displayName.trim()
        require(name.isNotEmpty()) { "Name required" }
        val profiles = withProfiles { it }.toMutableList()
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return@withLock
        profiles[idx] = profiles[idx].copy(displayName = name)
        persistProfiles(profiles)
    }

    override suspend fun recordSuccessfulConnection(profileId: SavedPoolId, timestampMs: Long) =
        mutex.withLock {
            val profiles = withProfiles { it }.toMutableList()
            val idx = profiles.indexOfFirst { it.id == profileId }
            if (idx < 0) return@withLock
            profiles[idx] = profiles[idx].copy(lastSuccessAtMs = timestampMs)
            persistProfiles(profiles)
        }

    override suspend fun delete(profileId: SavedPoolId) = mutex.withLock {
        val profiles = try {
            withProfiles { it }.toMutableList()
        } catch (e: VaultException) {
            if (e.health == VaultHealth.EMPTY) return@withLock
            throw e
        }
        val removed = profiles.find { it.id == profileId } ?: return@withLock
        profiles.removeAll { it.id == profileId }
        if (profiles.isEmpty()) {
            store.delete()
            lastHealth = VaultHealth.EMPTY
        } else {
            persistProfiles(profiles)
        }
        // Clear controller temp unit only if no remaining profile shares the identity.
        val identity = removed.controllerIdentity
        if (identity != null && preferences != null) {
            val stillReferenced = profiles.any { it.controllerIdentity == identity }
            if (!stillReferenced) {
                ControllerTempUnitStore.clear(preferences, identity)
            }
        }
    }

    override suspend fun applyPasswordDecision(
        profileId: SavedPoolId,
        kind: SavedRouteKind,
        password: String?,
        decision: PasswordSaveDecision
    ) = mutex.withLock {
        val profiles = withProfiles { it }.toMutableList()
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return@withLock
        val p = profiles[idx]
        val rIdx = p.routes.indexOfFirst { it.kind == kind }
        if (rIdx < 0) return@withLock
        val existing = p.routes[rIdx]
        val updated = applyPasswordDecisionToRoute(
            newRoute = when (existing) {
                is SavedRoute.ScreenLogicRemote ->
                    SavedRoute.ScreenLogicRemote(
                        existing.systemCode, password, existing.passwordRequired,
                        existing.blankPasswordSucceeded
                    )
                is SavedRoute.ScreenLogicLocal ->
                    SavedRoute.ScreenLogicLocal(
                        existing.address, existing.port, existing.gatewayLabel,
                        password, existing.passwordRequired, existing.blankPasswordSucceeded,
                        existing.controllerIdentity
                    )
            },
            existing = existing,
            decision = decision
        )
        val newRoutes = p.routes.toMutableList()
        newRoutes[rIdx] = updated
        profiles[idx] = p.copy(routes = newRoutes)
        persistProfiles(profiles)
    }

    override suspend fun setPreferred(profileId: SavedPoolId, preferred: Boolean) =
        mutex.withLock {
            val profiles = withProfiles { it }.toMutableList()
            val idx = profiles.indexOfFirst { it.id == profileId }
            if (idx < 0) return@withLock
            // Single preferred: clear others when setting preferred=true
            for (i in profiles.indices) {
                val p = profiles[i]
                val should = if (p.id == profileId) preferred else false
                if (p.isPreferred != should) {
                    profiles[i] = p.copy(isPreferred = should)
                }
            }
            persistProfiles(profiles)
        }

    override suspend fun updateLocalAddress(
        profileId: SavedPoolId,
        address: String,
        port: Int,
        gatewayLabel: String,
        controllerIdentity: String?
    ) = mutex.withLock {
        val profiles = withProfiles { it }.toMutableList()
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return@withLock
        val p = profiles[idx]
        val rIdx = p.routes.indexOfFirst { it.kind == SavedRouteKind.SCREENLOGIC_LOCAL }
        if (rIdx < 0) return@withLock
        val existing = p.routes[rIdx] as SavedRoute.ScreenLogicLocal
        val savedId = existing.controllerIdentity ?: p.controllerIdentity
        if (savedId != null && controllerIdentity != null && savedId != controllerIdentity) {
            return@withLock
        }
        // When expected identity unavailable, refuse silent replace with different device
        // unless address/port update is for the same provisional route after user selection
        // that already passed SiteSession identity validation (controllerIdentity may still be null).
        val newRoutes = p.routes.toMutableList()
        newRoutes[rIdx] = SavedRoute.ScreenLogicLocal(
            address = address.trim(),
            port = port,
            gatewayLabel = gatewayLabel,
            password = existing.password,
            passwordRequired = existing.passwordRequired,
            blankPasswordSucceeded = existing.blankPasswordSucceeded,
            controllerIdentity = controllerIdentity ?: existing.controllerIdentity
        )
        profiles[idx] = p.copy(
            routes = newRoutes,
            controllerIdentity = controllerIdentity ?: p.controllerIdentity
        )
        persistProfiles(profiles)
    }

    override suspend fun resetVault(): VaultResetResult = mutex.withLock {
        try {
            // delete is idempotent when absent; avoid exists() bypassing AtomicFile recovery
            store.delete()
        } catch (e: VaultException) {
            lastHealth = e.health
            return VaultResetResult.PartialFailure(e.health, "Vault file could not be removed")
        }
        val keyResult = try {
            onKeyReset?.invoke() ?: KeyDeleteResult.AlreadyAbsent
        } catch (e: Exception) {
            lastHealth = VaultHealth.IO_FAILURE
            return VaultResetResult.PartialFailure(
                VaultHealth.IO_FAILURE,
                "Keystore key removal failed"
            )
        }
        when (keyResult) {
            is KeyDeleteResult.Failed -> {
                lastHealth = keyResult.health
                return VaultResetResult.PartialFailure(
                    keyResult.health,
                    "Keystore key removal failed"
                )
            }
            KeyDeleteResult.Deleted, KeyDeleteResult.AlreadyAbsent -> Unit
        }
        lastHealth = VaultHealth.EMPTY
        VaultResetResult.Success
    }

    // ——— internals ———

    /**
     * Decrypt → operate → zero plaintext. Never caches decrypted profiles.
     * JVM String fields cannot be zeroed; minimize scope.
     */
    private inline fun <T> withProfiles(block: (List<SavedPoolProfile>) -> T): T {
        // Do not probe exists() separately — AtomicFile recovery is owned by read().
        val envelope = try {
            store.read()
        } catch (e: VaultException) {
            lastHealth = e.health
            throw e
        }
        if (envelope == null) {
            lastHealth = VaultHealth.EMPTY
            return block(emptyList())
        }
        var plain: ByteArray? = null
        return try {
            plain = cipher.decrypt(envelope)
            val profiles = SavedPoolCodec.decode(plain)
            lastHealth = if (profiles.isEmpty()) VaultHealth.EMPTY else VaultHealth.AVAILABLE
            block(profiles)
        } catch (e: VaultException) {
            lastHealth = e.health
            throw e
        } catch (e: Exception) {
            lastHealth = VaultHealth.AUTH_TAG_FAILURE
            throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "Decrypt failed", e)
        } finally {
            plain?.fill(0)
            envelope.fill(0)
        }
    }

    private fun persistProfiles(profiles: List<SavedPoolProfile>) {
        var plain: ByteArray? = null
        try {
            plain = SavedPoolCodec.encode(profiles)
            val envelope = cipher.encrypt(plain)
            store.writeAtomic(envelope)
            lastHealth = if (profiles.isEmpty()) VaultHealth.EMPTY else VaultHealth.AVAILABLE
        } finally {
            plain?.fill(0)
        }
    }

    /**
     * Merge precedence (1.6.2):
     * 1. Exact adapter + known controller identity
     * 2. New known identity upgrading exact-route profile with stored identity null
     * 3. Identity-null connection matching exact-route profile with stored identity null
     * 4. Otherwise separate profile
     *
     * Never merges into a profile that already has a different known identity.
     * Never merges an identity-null connection into a profile that already has a known identity.
     */
    private fun findMergeIndex(
        profiles: List<SavedPoolProfile>,
        draft: SavedPoolDraft,
        identity: String?
    ): Int {
        if (identity != null) {
            val byId = profiles.indexOfFirst {
                it.controllerIdentity == identity && it.adapterId == draft.adapterId
            }
            if (byId >= 0) return byId
            // Upgrade provisional exact-route profile (identity still null)
            val provisional = profiles.indexOfFirst { p ->
                p.adapterId == draft.adapterId &&
                    p.controllerIdentity == null &&
                    exactRouteMatch(p, draft.route)
            }
            if (provisional >= 0) return provisional
            return -1
        }
        // Identity-null connection: only merge with identity-null exact-route profile
        return profiles.indexOfFirst { p ->
            p.adapterId == draft.adapterId &&
                p.controllerIdentity == null &&
                exactRouteMatch(p, draft.route)
        }
    }

    private fun exactRouteMatch(profile: SavedPoolProfile, route: SavedRoute): Boolean {
        return when (route) {
            is SavedRoute.ScreenLogicRemote -> {
                val code = normalizeSystemCode(route.systemCode)
                profile.routes.any { r ->
                    r is SavedRoute.ScreenLogicRemote &&
                        normalizeSystemCode(r.systemCode) == code
                }
            }
            is SavedRoute.ScreenLogicLocal -> {
                profile.routes.any { r ->
                    r is SavedRoute.ScreenLogicLocal &&
                        r.address.trim() == route.address.trim() &&
                        r.port == route.port
                }
            }
        }
    }

    private fun normalizeSystemCode(code: String): String =
        code.trim().uppercase().replace("-", "").replace(" ", "")

    private fun needsPasswordPrompt(route: SavedRoute, password: String?): Boolean {
        if (!password.isNullOrEmpty()) return false
        if (route.blankPasswordSucceeded && !route.passwordRequired) return false
        return route.passwordRequired || (!route.hasPassword && !route.blankPasswordSucceeded && route.passwordRequired)
    }

    private fun applyPasswordDecisionToRoute(
        newRoute: SavedRoute,
        existing: SavedRoute?,
        decision: PasswordSaveDecision
    ): SavedRoute {
        return when (newRoute) {
            is SavedRoute.ScreenLogicRemote -> {
                val (pw, required, blankOk) = resolvePassword(
                    incoming = newRoute.password,
                    existingPassword = (existing as? SavedRoute.ScreenLogicRemote)?.password,
                    existingRequired = existing?.passwordRequired,
                    existingBlank = existing?.blankPasswordSucceeded,
                    decision = decision
                )
                SavedRoute.ScreenLogicRemote(
                    systemCode = newRoute.systemCode.trim(),
                    password = pw,
                    passwordRequired = required,
                    blankPasswordSucceeded = blankOk
                )
            }
            is SavedRoute.ScreenLogicLocal -> {
                val (pw, required, blankOk) = resolvePassword(
                    incoming = newRoute.password,
                    existingPassword = (existing as? SavedRoute.ScreenLogicLocal)?.password,
                    existingRequired = existing?.passwordRequired,
                    existingBlank = existing?.blankPasswordSucceeded,
                    decision = decision
                )
                SavedRoute.ScreenLogicLocal(
                    address = newRoute.address.trim(),
                    port = newRoute.port,
                    gatewayLabel = newRoute.gatewayLabel,
                    password = pw,
                    passwordRequired = required,
                    blankPasswordSucceeded = blankOk,
                    controllerIdentity = newRoute.controllerIdentity
                        ?: (existing as? SavedRoute.ScreenLogicLocal)?.controllerIdentity
                )
            }
        }
    }

    private fun resolvePassword(
        incoming: String?,
        existingPassword: String?,
        existingRequired: Boolean?,
        existingBlank: Boolean?,
        decision: PasswordSaveDecision
    ): Triple<String?, Boolean, Boolean> {
        val blankIncoming = incoming.isNullOrEmpty()
        return when (decision) {
            PasswordSaveDecision.OMIT_FOR_NEW_PROFILE -> {
                Triple(
                    null,
                    !blankIncoming,
                    blankIncoming
                )
            }
            PasswordSaveDecision.PRESERVE_EXISTING -> {
                if (existingPassword != null) {
                    Triple(existingPassword, false, false)
                } else if (existingBlank == true) {
                    Triple(null, false, true)
                } else {
                    Triple(
                        null,
                        existingRequired ?: !blankIncoming,
                        blankIncoming && (existingBlank ?: true)
                    )
                }
            }
            PasswordSaveDecision.STORE_NEW -> {
                if (blankIncoming) Triple(null, false, true)
                else Triple(incoming, false, false)
            }
            PasswordSaveDecision.REMOVE_EXISTING -> {
                Triple(
                    null,
                    // After removing a known-bad password, future connects should prompt
                    // if a non-blank password was involved.
                    true,
                    false
                )
            }
        }
    }

    private fun sortSummaries(list: List<SavedPoolSummary>): List<SavedPoolSummary> =
        list.sortedWith(
            compareByDescending<SavedPoolSummary> { it.isPreferred }
                .thenByDescending { it.lastSuccessAtMs }
                .thenBy { it.id.value }
        )
}

fun SavedPoolProfile.toSummary(): SavedPoolSummary {
    val preferred = routes.find { it.kind == preferredRoute } ?: routes.firstOrNull()
    val preferredKind = preferred?.kind ?: preferredRoute
    val kindLabel = when (preferredKind) {
        SavedRouteKind.SCREENLOGIC_REMOTE -> "Remote"
        SavedRouteKind.SCREENLOGIC_LOCAL -> "Home Wi‑Fi"
    }
    val hasLocal = routes.any { it.kind == SavedRouteKind.SCREENLOGIC_LOCAL }
    val hasRemote = routes.any { it.kind == SavedRouteKind.SCREENLOGIC_REMOTE }
    return SavedPoolSummary(
        id = id,
        displayName = displayName,
        adapterId = adapterId,
        routeKindLabel = kindLabel,
        lastSuccessAtMs = lastSuccessAtMs,
        passwordRequired = passwordRequiredForConnect(),
        readyToConnect = readyToConnect(),
        hasLocalRoute = hasLocal,
        hasRemoteRoute = hasRemote,
        isPreferred = isPreferred,
        preferredRouteKind = preferredKind,
        passwordStatus = passwordStatus(preferredKind),
        remotePasswordStatus = if (hasRemote) {
            passwordStatus(SavedRouteKind.SCREENLOGIC_REMOTE)
        } else null,
        localPasswordStatus = if (hasLocal) {
            passwordStatus(SavedRouteKind.SCREENLOGIC_LOCAL)
        } else null
    )
}

object SavedPoolDraftFactory {
    fun fromRemote(
        systemCode: String,
        password: String,
        displayName: String,
        controllerIdentity: String?,
        passwordDecision: PasswordSaveDecision,
        timestampMs: Long = System.currentTimeMillis()
    ): SavedPoolDraft {
        val blank = password.isEmpty()
        return SavedPoolDraft(
            displayName = displayName.ifBlank { "Remote pool" },
            adapterId = ScreenLogicIds.ADAPTER_ID,
            controllerIdentity = controllerIdentity,
            route = SavedRoute.ScreenLogicRemote(
                systemCode = systemCode.trim(),
                password = if (blank) null else password,
                passwordRequired = !blank,
                blankPasswordSucceeded = blank
            ),
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            passwordDecision = passwordDecision,
            timestampMs = timestampMs
        )
    }

    fun fromLocal(
        gateway: DiscoveredGateway,
        password: String,
        controllerIdentity: String?,
        passwordDecision: PasswordSaveDecision,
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
                passwordRequired = !blank,
                blankPasswordSucceeded = blank,
                controllerIdentity = controllerIdentity
            ),
            preferredRoute = SavedRouteKind.SCREENLOGIC_LOCAL,
            passwordDecision = passwordDecision,
            timestampMs = timestampMs
        )
    }

    /**
     * Decision for a connection that may merge into an existing profile.
     * Remember off → preserve any existing stored password (repository translates to omit
     * when creating a brand-new profile with nothing to preserve).
     */
    fun decisionForConnection(rememberPassword: Boolean, passwordBlank: Boolean): PasswordSaveDecision =
        when {
            rememberPassword && !passwordBlank -> PasswordSaveDecision.STORE_NEW
            rememberPassword && passwordBlank -> PasswordSaveDecision.STORE_NEW // records blank-ok
            else -> PasswordSaveDecision.PRESERVE_EXISTING
        }

    /** @deprecated Use [decisionForConnection] for any path that may merge. */
    fun decisionForNewProfile(rememberPassword: Boolean, passwordBlank: Boolean): PasswordSaveDecision =
        decisionForConnection(rememberPassword, passwordBlank)
}
