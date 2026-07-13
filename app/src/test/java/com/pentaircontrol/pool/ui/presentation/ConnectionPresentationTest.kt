package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionPresentationTest {

    private val allStatuses = listOf(
        ConnectionStatus.Disconnected,
        ConnectionStatus.Connecting,
        ConnectionStatus.ConnectedLocal("Gateway", "192.168.1.50", 80),
        ConnectionStatus.ConnectedRemote("My Pool", "1.2.3.4", 80),
        ConnectionStatus.Simulator("Demo"),
        ConnectionStatus.Reconnecting,
        ConnectionStatus.StaleOrDegraded(ConnectionPath.LOCAL_LAN, "refresh failed x3", 123L),
        ConnectionStatus.AuthenticationRequired,
        ConnectionStatus.ConnectionFailed("socket reset by peer")
    )

    @Test
    fun headlines_arePlainEnglish() {
        assertEquals(
            "Connected at home",
            summarizeConnection(
                ConnectionStatus.ConnectedLocal("GW", "10.0.0.2", 80),
                canRetry = false, hasLastKnownData = true
            ).headline
        )
        assertEquals(
            "Connected remotely",
            summarizeConnection(
                ConnectionStatus.ConnectedRemote("Pool", "1.1.1.1", 80),
                canRetry = false, hasLastKnownData = true
            ).headline
        )
        assertEquals(
            "Demo mode",
            summarizeConnection(
                ConnectionStatus.Simulator("Demo"), canRetry = false, hasLastKnownData = true
            ).headline
        )
        assertEquals(
            "Trying to reconnect",
            summarizeConnection(
                ConnectionStatus.Reconnecting, canRetry = false, hasLastKnownData = true
            ).headline
        )
        assertEquals(
            "Data may be out of date",
            summarizeConnection(
                ConnectionStatus.StaleOrDegraded(ConnectionPath.LOCAL_LAN, "x", null),
                canRetry = false, hasLastKnownData = true
            ).headline
        )
    }

    @Test
    fun primaryStrings_neverContainProtocolJargon() {
        val banned = listOf(
            "tcp", "udp", "adapter", "dispatcher", "packet", "snapshot",
            "protocol", "socket", "null", "repository", "domain"
        )
        allStatuses.forEach { status ->
            listOf(true, false).forEach { canRetry ->
                listOf(true, false).forEach { hasData ->
                    val s = summarizeConnection(status, canRetry, hasData)
                    val text = (s.headline + " " + (s.detail ?: "")).lowercase()
                    banned.forEach { word ->
                        assertFalse(
                            "'$word' must not appear in primary UI text for $status: \"$text\"",
                            text.contains(word)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun retry_onlyOfferedWhenAllowed() {
        val stale = ConnectionStatus.StaleOrDegraded(ConnectionPath.LOCAL_LAN, "x", null)
        val failed = ConnectionStatus.ConnectionFailed("boom")

        assertTrue(summarizeConnection(stale, canRetry = true, hasLastKnownData = true).showRetry)
        assertFalse(summarizeConnection(stale, canRetry = false, hasLastKnownData = true).showRetry)
        assertTrue(summarizeConnection(failed, canRetry = true, hasLastKnownData = true).showRetry)
        assertFalse(summarizeConnection(failed, canRetry = false, hasLastKnownData = true).showRetry)

        // Healthy or in-progress states never offer retry, even if session says it could.
        allStatuses
            .filter { it !is ConnectionStatus.StaleOrDegraded && it !is ConnectionStatus.ConnectionFailed }
            .forEach { status ->
                assertFalse(
                    "retry should not show for $status",
                    summarizeConnection(status, canRetry = true, hasLastKnownData = true).showRetry
                )
            }
    }

    @Test
    fun staleStates_keepLastKnownDataVisibleAsStale() {
        val stale = summarizeConnection(
            ConnectionStatus.StaleOrDegraded(ConnectionPath.LOCAL_LAN, "x", null),
            canRetry = false, hasLastKnownData = true
        )
        assertEquals(DataLiveness.STALE, stale.liveness)

        val reconnecting = summarizeConnection(
            ConnectionStatus.Reconnecting, canRetry = false, hasLastKnownData = true
        )
        assertEquals(DataLiveness.STALE, reconnecting.liveness)
        assertTrue(
            "reconnecting copy must say last status is still shown",
            (reconnecting.detail ?: "").contains("last", ignoreCase = true)
        )

        val failedWithData = summarizeConnection(
            ConnectionStatus.ConnectionFailed("x"), canRetry = true, hasLastKnownData = true
        )
        assertEquals(DataLiveness.STALE, failedWithData.liveness)

        val failedNoData = summarizeConnection(
            ConnectionStatus.ConnectionFailed("x"), canRetry = true, hasLastKnownData = false
        )
        assertEquals(DataLiveness.NONE, failedNoData.liveness)
    }

    @Test
    fun liveness_labelsAreExplicitText() {
        assertEquals("Live", livenessLabel(DataLiveness.LIVE))
        assertEquals("Demo data", livenessLabel(DataLiveness.SIMULATED))
        assertEquals("Last known", livenessLabel(DataLiveness.STALE))
        assertEquals(null, livenessLabel(DataLiveness.NONE))
    }

    @Test
    fun simulator_isAlwaysMarkedAsSimulated() {
        val s = summarizeConnection(
            ConnectionStatus.Simulator("Demo"), canRetry = false, hasLastKnownData = true
        )
        assertEquals(DataLiveness.SIMULATED, s.liveness)
        assertEquals(StatusTone.SIMULATED, s.tone)
        assertTrue((s.detail ?: "").contains("no real equipment", ignoreCase = true))
    }

    @Test
    fun lastUpdated_isFriendly() {
        val now = 1_000_000_000L
        assertEquals("Updated just now", lastUpdatedText(now - 5_000, now))
        assertEquals("Updated 5 min ago", lastUpdatedText(now - 5 * 60_000, now))
        assertEquals("No update received yet", lastUpdatedText(null, now))
        assertTrue(lastUpdatedText(now - 3 * 60 * 60_000, now).startsWith("Updated at "))
    }
}
