package com.pentaircontrol.pool.domain

import kotlinx.coroutines.flow.StateFlow

/**
 * Vendor adapter boundary. UI and domain services never talk to vendor protocols directly.
 * Future Jandy / IntelliCenter adapters implement this without UI rewrites.
 */
interface PoolSystemAdapter {
    val adapterId: String
    val displayName: String

    val connection: StateFlow<ConnectionStatus>
    val snapshot: StateFlow<SiteSnapshot?>

    /** Coarse capability flags for UI chrome; detailed sets live on [SiteSnapshot.capabilities]. */
    val capabilities: Set<Capability>

    suspend fun connect(target: ConnectionTarget)
    suspend fun disconnect()

    /**
     * Best-effort refresh of reported equipment state.
     * Does not imply command success.
     */
    suspend fun refresh(): SiteSnapshot

    /**
     * Send a domain command to equipment.
     * Returns only after the adapter believes the write was accepted by the transport/session —
     * NOT after equipment state is confirmed. Confirmation is the orchestrator's job.
     */
    suspend fun sendCommand(command: DomainCommand)

    /**
     * Optional local discovery (ScreenLogic LAN, etc.). Default empty.
     */
    suspend fun discoverGateways(): List<DiscoveredGateway> = emptyList()
}
