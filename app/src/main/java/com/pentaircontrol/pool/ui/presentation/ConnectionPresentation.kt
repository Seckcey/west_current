package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.ConnectionStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Plain-language presentation of connection state. Pure Kotlin (no Compose imports)
 * so wording and retry gating are verifiable in unit tests.
 *
 * Primary-UI strings here must stay free of protocol/developer vocabulary
 * (TCP, adapter, dispatcher, packet, snapshot, protocol, null, …). Technical
 * detail belongs in [technicalDetail], which only Diagnostics shows.
 */

/** How trustworthy the data on screen is right now. */
enum class DataLiveness { LIVE, SIMULATED, STALE, NONE }

/** Which semantic status color/icon family a summary should use. */
enum class StatusTone { POSITIVE, PROGRESS, CAUTION, PROBLEM, NEUTRAL, SIMULATED }

data class ConnectionSummary(
    /** Short headline, e.g. "Connected at home". */
    val headline: String,
    /** One supporting sentence in plain English, or null. */
    val detail: String?,
    val liveness: DataLiveness,
    val tone: StatusTone,
    /** True only when a user-initiated retry is currently possible. */
    val showRetry: Boolean,
    /** Raw technical description for the Diagnostics section only. */
    val technicalDetail: String
)

fun summarizeConnection(
    status: ConnectionStatus,
    canRetry: Boolean,
    hasLastKnownData: Boolean
): ConnectionSummary = when (status) {
    ConnectionStatus.Disconnected -> ConnectionSummary(
        headline = "Not connected",
        detail = "Choose a way to connect to see your pool.",
        liveness = DataLiveness.NONE,
        tone = StatusTone.NEUTRAL,
        showRetry = false,
        technicalDetail = status.displayLabel
    )
    ConnectionStatus.Connecting -> ConnectionSummary(
        headline = "Connecting…",
        detail = "Reaching your pool controller.",
        liveness = DataLiveness.NONE,
        tone = StatusTone.PROGRESS,
        showRetry = false,
        technicalDetail = status.displayLabel
    )
    is ConnectionStatus.ConnectedLocal -> ConnectionSummary(
        headline = "Connected at home",
        detail = "Using your home Wi-Fi.",
        liveness = DataLiveness.LIVE,
        tone = StatusTone.POSITIVE,
        showRetry = false,
        technicalDetail = "Local ${status.gatewayLabel} at ${status.address}:${status.port}"
    )
    is ConnectionStatus.ConnectedRemote -> ConnectionSummary(
        headline = "Connected remotely",
        detail = "Using the away-from-home service.",
        liveness = DataLiveness.LIVE,
        tone = StatusTone.POSITIVE,
        showRetry = false,
        technicalDetail = "Remote ${status.systemName} via ${status.address}:${status.port}"
    )
    is ConnectionStatus.Simulator -> ConnectionSummary(
        headline = "Demo mode",
        detail = "Sample pool only — no real equipment is connected.",
        liveness = DataLiveness.SIMULATED,
        tone = StatusTone.SIMULATED,
        showRetry = false,
        technicalDetail = "Simulator profile: ${status.profileName}"
    )
    ConnectionStatus.Reconnecting -> ConnectionSummary(
        headline = "Trying to reconnect",
        detail = "Controls are paused. Your last pool status is still shown.",
        liveness = DataLiveness.STALE,
        tone = StatusTone.CAUTION,
        showRetry = false,
        technicalDetail = status.displayLabel
    )
    is ConnectionStatus.StaleOrDegraded -> ConnectionSummary(
        headline = "Data may be out of date",
        detail = "Showing the last update WestCurrent received.",
        liveness = DataLiveness.STALE,
        tone = StatusTone.CAUTION,
        showRetry = canRetry,
        technicalDetail = "Stale (${status.lastPath}): ${status.reason}"
    )
    ConnectionStatus.AuthenticationRequired -> ConnectionSummary(
        headline = "Sign-in needed",
        detail = "Check the remote password for your system and try again.",
        liveness = DataLiveness.NONE,
        tone = StatusTone.PROBLEM,
        showRetry = false,
        technicalDetail = status.displayLabel
    )
    is ConnectionStatus.ConnectionFailed -> ConnectionSummary(
        headline = "Connection lost",
        detail = if (hasLastKnownData) {
            "WestCurrent can't reach your pool right now. Your last pool status is still shown."
        } else {
            "WestCurrent couldn't reach your pool. Check that you're on the right Wi-Fi or try again."
        },
        liveness = if (hasLastKnownData) DataLiveness.STALE else DataLiveness.NONE,
        tone = StatusTone.PROBLEM,
        showRetry = canRetry,
        technicalDetail = "Failed: ${status.message}"
    )
}

/** Short badge text for the current data liveness, always shown as text (never color alone). */
fun livenessLabel(liveness: DataLiveness): String? = when (liveness) {
    DataLiveness.LIVE -> "Live"
    DataLiveness.SIMULATED -> "Demo data"
    DataLiveness.STALE -> "Last known"
    DataLiveness.NONE -> null
}

/**
 * Friendly "last updated" text. [nowMs] is a parameter so tests are deterministic.
 */
fun lastUpdatedText(asOfMs: Long?, nowMs: Long): String {
    if (asOfMs == null) return "No update received yet"
    val ageMs = nowMs - asOfMs
    return when {
        ageMs < 0 -> "Updated just now"
        ageMs < 60_000 -> "Updated just now"
        ageMs < 60 * 60_000 -> "Updated ${ageMs / 60_000} min ago"
        else -> "Updated at " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(asOfMs))
    }
}
