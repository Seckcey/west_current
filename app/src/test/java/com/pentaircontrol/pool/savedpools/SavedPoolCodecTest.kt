package com.pentaircontrol.pool.savedpools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPoolCodecTest {

    @Test
    fun version1_singleProfile_roundTrip() {
        val original = listOf(sampleRemoteProfile())
        val bytes = SavedPoolCodec.encode(original)
        val decoded = SavedPoolCodec.decode(bytes)
        assertEquals(1, decoded.size)
        assertEquals(original[0].id, decoded[0].id)
        assertEquals(original[0].displayName, decoded[0].displayName)
        assertEquals(original[0].adapterId, decoded[0].adapterId)
        assertEquals(original[0].controllerIdentity, decoded[0].controllerIdentity)
        val r = decoded[0].routes[0] as SavedRoute.ScreenLogicRemote
        assertEquals("AB-CD-EF", r.systemCode)
        assertNull(r.password)
        assertTrue(r.passwordRequired)
    }

    @Test
    fun multipleProfiles_roundTrip() {
        val original = listOf(
            sampleRemoteProfile(id = "p1", name = "Home"),
            sampleLocalProfile(id = "p2", name = "Cabin")
        )
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(original))
        assertEquals(2, decoded.size)
        assertEquals("Home", decoded[0].displayName)
        assertEquals("Cabin", decoded[1].displayName)
        assertTrue(decoded[1].routes[0] is SavedRoute.ScreenLogicLocal)
    }

    @Test
    fun remoteAndLocalRoutes_roundTrip() {
        val profile = SavedPoolProfile(
            id = SavedPoolId("both"),
            displayName = "Both",
            adapterId = "pentair.screenlogic",
            controllerIdentity = "ctrl-1",
            createdAtMs = 1L,
            lastSuccessAtMs = 2L,
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            routes = mutableListOf(
                SavedRoute.ScreenLogicRemote("CODE11", "secret", false, false),
                SavedRoute.ScreenLogicLocal(
                    address = "192.168.1.10",
                    port = 80,
                    gatewayLabel = "GW",
                    password = null,
                    passwordRequired = false,
                    blankPasswordSucceeded = true,
                    controllerIdentity = "ctrl-1"
                )
            )
        )
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(listOf(profile)))
        assertEquals(2, decoded[0].routes.size)
        assertEquals("CODE11", (decoded[0].routes[0] as SavedRoute.ScreenLogicRemote).systemCode)
        assertEquals("secret", (decoded[0].routes[0] as SavedRoute.ScreenLogicRemote).password)
        assertEquals(
            "192.168.1.10",
            (decoded[0].routes[1] as SavedRoute.ScreenLogicLocal).address
        )
    }

    @Test
    fun missingOptionalPassword_roundTrip() {
        val p = sampleRemoteProfile(password = null, passwordRequired = true)
        val r = SavedPoolCodec.decode(SavedPoolCodec.encode(listOf(p)))[0]
            .routes[0] as SavedRoute.ScreenLogicRemote
        assertNull(r.password)
        assertTrue(r.passwordRequired)
    }

    @Test
    fun unknownFutureVersion_rejected() {
        val good = SavedPoolCodec.encode(listOf(sampleRemoteProfile()))
        // Bump schema version at bytes[4..5]
        val bad = good.copyOf()
        bad[4] = 0
        bad[5] = 99 // version 99
        val ex = assertThrows(VaultException::class.java) {
            SavedPoolCodec.decode(bad)
        }
        assertEquals(VaultHealth.UNSUPPORTED_SCHEMA, ex.health)
    }

    @Test
    fun truncatedPayload_rejected() {
        val good = SavedPoolCodec.encode(listOf(sampleRemoteProfile()))
        val truncated = good.copyOf(good.size / 2)
        val ex = assertThrows(VaultException::class.java) {
            SavedPoolCodec.decode(truncated)
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun corruptMagic_rejected() {
        val good = SavedPoolCodec.encode(listOf(sampleRemoteProfile()))
        good[0] = 'X'.code.toByte()
        val ex = assertThrows(VaultException::class.java) {
            SavedPoolCodec.decode(good)
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun malformedStringLength_rejectedWithoutHugeAllocation() {
        // Build minimal header then huge length
        val baos = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(baos).use { out ->
            out.writeBytes("WCSV")
            out.writeShort(1)
            out.writeInt(1)
            out.writeInt(Int.MAX_VALUE) // invalid string length
        }
        val ex = assertThrows(VaultException::class.java) {
            SavedPoolCodec.decode(baos.toByteArray())
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun duplicateProfileIds_rejectedOnEncode() {
        val a = sampleRemoteProfile(id = "dup")
        val b = sampleRemoteProfile(id = "dup", name = "Other")
        assertThrows(IllegalArgumentException::class.java) {
            SavedPoolCodec.encode(listOf(a, b))
        }
    }

    @Test
    fun toString_redactsSecrets() {
        val remote = SavedRoute.ScreenLogicRemote("SECRET-CODE", "hunter2", true, false)
        val text = remote.toString()
        assertTrue(!text.contains("SECRET-CODE"))
        assertTrue(!text.contains("hunter2"))
        assertTrue(text.contains("***"))

        val local = SavedRoute.ScreenLogicLocal(
            "10.0.0.5", 80, "GW", "pw", true, false, null
        )
        val localText = local.toString()
        assertTrue(!localText.contains("10.0.0.5"))
        assertTrue(!localText.contains("pw"))
    }

    companion object {
        fun sampleRemoteProfile(
            id: String = "id-1",
            name: String = "Pool",
            password: String? = null,
            passwordRequired: Boolean = true
        ) = SavedPoolProfile(
            id = SavedPoolId(id),
            displayName = name,
            adapterId = "pentair.screenlogic",
            controllerIdentity = null,
            createdAtMs = 100L,
            lastSuccessAtMs = 200L,
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            routes = mutableListOf(
                SavedRoute.ScreenLogicRemote(
                    systemCode = "AB-CD-EF",
                    password = password,
                    passwordRequired = passwordRequired,
                    blankPasswordSucceeded = false
                )
            )
        )

        fun sampleLocalProfile(
            id: String = "id-2",
            name: String = "Local"
        ) = SavedPoolProfile(
            id = SavedPoolId(id),
            displayName = name,
            adapterId = "pentair.screenlogic",
            controllerIdentity = "ctrl-local",
            createdAtMs = 100L,
            lastSuccessAtMs = 300L,
            preferredRoute = SavedRouteKind.SCREENLOGIC_LOCAL,
            routes = mutableListOf(
                SavedRoute.ScreenLogicLocal(
                    address = "192.168.0.50",
                    port = 80,
                    gatewayLabel = "ScreenLogic",
                    password = null,
                    passwordRequired = false,
                    blankPasswordSucceeded = true,
                    controllerIdentity = "ctrl-local"
                )
            )
        )
    }
}
