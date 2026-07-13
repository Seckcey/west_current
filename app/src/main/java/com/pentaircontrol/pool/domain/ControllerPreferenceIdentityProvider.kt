package com.pentaircontrol.pool.domain

/**
 * Optional adapter contract: a stable, non-secret identity for per-controller
 * preferences (for example a remembered temperature scale).
 *
 * The identity must be derived **only** from data the controller itself reports
 * (e.g. a controller ID inside its configuration payload). It must never be
 * derived from access credentials, system codes, passwords, network addresses,
 * ports, display labels, or connection targets — those change with the
 * connection path (DHCP, remote vs. local) and can leak secret material into
 * preference storage.
 *
 * Returns null while no trustworthy controller-reported identity is available
 * (including sentinel/placeholder IDs an adapter chooses not to trust); callers
 * must then keep preferences session-only and must not persist any fallback
 * identity.
 *
 * Residual risk: controller-reported IDs are only as unique as the vendor makes
 * them. Adapters should namespace the identity (e.g. "pentair.screenlogic:…")
 * and reject known placeholder values, but two controllers reporting the same
 * genuine ID would share non-secret preferences (temperature scale only).
 */
interface ControllerPreferenceIdentityProvider {
    fun controllerPreferenceIdentity(): String?
}
